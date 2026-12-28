package io.github.richardhan.voicenote

import android.media.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private fun MediaExtractor.selectAacTrack(): MediaFormat? {
	for (track in 0 until trackCount) {
		val format = getTrackFormat(track)
		if (format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC) {
			selectTrack(track)
			return format
		}
	}
	return null
}

internal fun aacTrackDurationUs(file: File): Long? {
	val extractor = MediaExtractor()
	return try {
		extractor.setDataSource(file.path)
		extractor.selectAacTrack()?.getLong(MediaFormat.KEY_DURATION)
	} finally { extractor.release() }
}

internal suspend fun saveClip(context: android.content.Context, file: File, spans: List<ClipSpan>, stem: String, compress: Boolean = file.extension != "wav"): File {
	require(spans.isNotEmpty())
	val temp = File.createTempFile("clip-", ".part", file.parentFile)
	val extractor = MediaExtractor()
	try {
		extractor.setDataSource(file.path)
		val format = extractor.selectAacTrack()
		val amrTrack = if (format != null) null else (0 until extractor.trackCount).firstOrNull {
			extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) in setOf(MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB)
		}
		val extension = when {
			format != null -> "m4a"
			amrTrack == null -> if (compress) "m4a" else "wav"
			extractor.getTrackFormat(amrTrack).getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AMR_WB -> "awb"
			else -> "amr"
		}
		val target = File(file.parentFile, "$stem.$extension")
		if (format == null) {
			if (amrTrack == null && compress) writeAacClip(context, file, temp, spans)
			else if (amrTrack == null) writePcmClip(file, temp, spans)
			else {
				extractor.selectTrack(amrTrack)
				temp.outputStream().buffered().use { out ->
					out.write((if (extension == "awb") "#!AMR-WB\n" else "#!AMR\n").toByteArray(Charsets.US_ASCII))
					val sample = ByteBuffer.allocate(8192)
					var wrote = false
					for (span in spans) {
						extractor.seekTo(span.start * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
						while (extractor.sampleTime in 0 until span.end * 1000L) {
							currentCoroutineContext().ensureActive()
							if (extractor.sampleTime >= span.start * 1000L) {
								sample.clear()
								val size = extractor.readSampleData(sample, 0)
								require(size in 1..sample.capacity())
								out.write(sample.array(), 0, size)
								wrote = true
							}
							if (!extractor.advance()) break
						}
					}
					require(wrote)
				}
			}
			java.nio.file.Files.move(temp.toPath(), target.toPath())
			return target
		}
		val muxer = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
		try {
			val output = muxer.addTrack(format)
			muxer.start()
			val data = ByteBuffer.allocateDirect(65536)
			val info = MediaCodec.BufferInfo()
			var offset = 0L
			var wrote = false
			for (span in spans) {
				extractor.seekTo(span.start * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
				val start = span.start * 1000L
				val end = span.end * 1000L
				while (extractor.sampleTime in 0 until end) {
					val time = extractor.sampleTime
					if (time >= start) {
						require(extractor.sampleSize <= data.capacity())
						data.clear()
						val bytes = extractor.readSampleData(data, 0)
						if (bytes <= 0) break
						info.set(0, bytes, offset + time - start, 0)
						muxer.writeSampleData(output, data, info)
						wrote = true
					}
					if (!extractor.advance()) break
				}
				offset += end - start
			}
			require(wrote)
			muxer.stop()
		} finally { muxer.release() }
		java.nio.file.Files.move(temp.toPath(), target.toPath())
		return target
	} finally { extractor.release(); temp.delete() }
}

internal suspend fun RecordingLibrary.saveEditedClip(file: File, output: List<ClipSpan>, compress: Boolean = file.extension != "wav"): File {
	val defaults = names.defaults()
	val artist = withContext(Dispatchers.Main.immediate) { catalog.value(file, "artist").ifBlank { defaults.artist } }
	val edited = withContext(Dispatchers.IO) { saveClip(app, file, output, names.nextStem(requireNotNull(file.parentFile), defaults, clip = true), compress) }
	withContext(Dispatchers.Main.immediate) { registerGenerated(edited, artist)
		catalog.update(edited, "clipSource" to file.name, "clipStart" to output.first().start.toString())
		refresh() }
	return edited
}

@Composable
internal fun TrimAction(file: File, library: RecordingLibrary) {
	if (file.extension !in audioTypes) return
	var open by rememberSaveable { mutableStateOf(false) }
	var initialMs by rememberSaveable { mutableLongStateOf(0) }
	OutlinedButton(enabled = library.started == 0L, onClick = {
		initialMs = if (library.playingFile == file) library.playbackPosition() else 0
		library.stopPlayback()
		open = true
	}) { Text(stringResource(R.string.trim)) }
	if (!open) return
	val scope = rememberCoroutineScope()
	var duration by remember { mutableIntStateOf(0) }
	var startText by rememberSaveable { mutableStateOf("0:00") }
	var endInput by rememberSaveable { mutableStateOf<String?>(null) }
	var previewing by remember { mutableStateOf(false) }
	var error by remember { mutableIntStateOf(0) }
	var saving by remember { mutableStateOf(false) }
	var compress by rememberSaveable(file.name) { mutableStateOf(file.extension != "wav") }
	LaunchedEffect(file) {
		try {
			val durationUs = withContext(Dispatchers.IO) {
				recordingDurationMs(file)?.times(1000L)
			}
			when {
				durationUs == null -> error = R.string.clip_error
				durationUs !in 1L..Int.MAX_VALUE * 1000L -> error = R.string.clip_error
				else -> duration = ((durationUs + 999) / 1000).toInt()
			}
		} catch (e: CancellationException) {
			throw e
		} catch (_: Exception) {
			error = R.string.clip_error
		}
	}

	val endText = endInput ?: formatClipTime(duration)
	val start = parseClipTime(startText)
	val end = parseClipTime(endText)
	val valid = duration > 0 && start != null && end != null && start < end && end <= duration
	val editable = duration > 0 && !previewing && !saving
	val sliderStart = (start ?: 0).coerceAtMost(duration)
	val sliderEnd = (end ?: duration).coerceIn(sliderStart, duration)

	var history by rememberSaveable(duration) { mutableStateOf(arrayListOf("0:$duration")) }
	var step by rememberSaveable(duration) { mutableIntStateOf(0) }
	val spans = if (duration == 0) emptyList() else history[step].split(",").map {
		ClipSpan(it.substringBefore(':').toInt(), it.substringAfter(':').toInt())
	}
	fun applySelection(remove: Boolean) {
		if (start == null || end == null || !valid) return
		val next = selectClip(spans, ClipSpan(start, end), remove)
		if (next.isEmpty() || next == spans) return
		history = ArrayList(history.take(step + 1) + next.joinToString(",") { "${it.start}:${it.end}" })
		step++
	}

	if (previewing && start != null && end != null) {
		AudioRangePreview(file, start.toLong(), end.toLong(),
			onStop = { previewing = false },
			onError = { error = R.string.clip_error; previewing = false })
	}

	AlertDialog(
		onDismissRequest = { if (!saving) open = false },
		title = { Text(stringResource(R.string.trim)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				PlaybackWaveform(file, duration, sliderEnd.toLong(), sliderStart.toLong())
				if (editable) {
					OutlinedButton(onClick = { startText = formatClipTime(initialMs.coerceAtMost(duration.toLong()).toInt()); endInput = formatClipTime((initialMs + 30000).coerceAtMost(duration.toLong()).toInt()) }) { Text(stringResource(R.string.clip_from_playback)) }
					var bookmarks by remember { mutableStateOf(false) }
					val markers = library.catalog.markers(file)
					if (markers.isNotEmpty()) {
						OutlinedButton(onClick = { bookmarks = !bookmarks }) { Text(stringResource(R.string.clip_from_marker)) }
						if (bookmarks) for (marker in markers) OutlinedButton(onClick = {
							startText = formatClipTime((marker.ms - 15000).coerceIn(0L, duration.toLong()).toInt())
							endInput = formatClipTime((marker.ms + 15000).coerceIn(0L, duration.toLong()).toInt())
							bookmarks = false
						}) { Text(formatClipTime(marker.ms.toInt()) + " " + marker.label) }
					}
				}
				RangeSlider(
					value = sliderStart.toFloat()..sliderEnd.toFloat(),
					valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
					enabled = editable,
					onValueChange = { range ->
						startText = formatClipTime(range.start.roundToInt().coerceAtMost(duration))
						endInput = formatClipTime(range.endInclusive.roundToInt().coerceAtMost(duration))
						error = 0
					}
				)
				OutlinedTextField(value = startText, onValueChange = { startText = it; error = 0 },
					label = { Text(stringResource(R.string.clip_start)) }, enabled = editable, singleLine = true)
				OutlinedTextField(value = endText, onValueChange = { endInput = it; error = 0 },
					label = { Text(stringResource(R.string.clip_end)) }, enabled = editable, singleLine = true)
				if (duration > 0) {
					Text(stringResource(R.string.clip_time_hint, formatClipTime(duration)), style = MaterialTheme.typography.bodySmall)
					if (valid) Text(stringResource(R.string.clip_length, formatClipTime(end - start)))
					else Text(stringResource(R.string.clip_invalid_range), color = MaterialTheme.colorScheme.error)
				}
				OutlinedButton(enabled = valid && !saving, onClick = { error = 0; previewing = !previewing }) {
					Text(stringResource(if (previewing) R.string.stop_preview else R.string.preview_clip))
				}
				if (valid) {
					val selection = ClipSpan(start, end)
					for (remove in listOf(false, true)) {
						val next = selectClip(spans, selection, remove)
						OutlinedButton(enabled = editable && next.isNotEmpty() && next != spans, onClick = { applySelection(remove) }) {
							Text(stringResource(if (remove) R.string.cut_range else R.string.keep_range))
						}
					}
				}
				androidx.compose.foundation.layout.Row {
					OutlinedButton(enabled = editable && step > 0, onClick = { step-- }) { Text(stringResource(R.string.undo)) }
					OutlinedButton(enabled = editable && step + 1 < history.size, onClick = { step++ }) { Text(stringResource(R.string.redo)) }
				}
				if (step > 0) Text(spans.joinToString(" · ") { formatClipTime(it.start) + "–" + formatClipTime(it.end) })
				if (file.extension !in setOf("amr", "awb", "3gp", "m4a", "aac")) {
					SingleChoiceSegmentedButtonRow {
						listOf("AAC (M4A)", "WAV (16 kHz)").forEachIndexed { i, label ->
							SegmentedButton(shape = SegmentedButtonDefaults.itemShape(i, 2), selected = compress == (i == 0),
								enabled = editable, onClick = { compress = i == 0 }) { Text(label) }
						}
					}
				}

				if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
			}
		},
		confirmButton = {
			TextButton(enabled = valid && editable, onClick = {
				if (start == null || end == null) return@TextButton
				saving = true
				scope.launch {
					try {
						val output = if (step == 0) listOf(ClipSpan(start, end)) else spans
						library.saveEditedClip(file, output, compress)
						open = false
					} catch (e: CancellationException) {
						throw e
					} catch (_: Exception) {
						error = R.string.clip_error
					} finally {
						saving = false
					}
				}
			}) { Text(stringResource(R.string.save_clip)) }
		},
		dismissButton = { TextButton(enabled = !saving, onClick = { open = false }) { Text(stringResource(R.string.cancel)) } }
	)
}
