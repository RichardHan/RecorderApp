package io.github.richardhan.voicenote

import android.os.BatteryManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun recordingDurationMs(file: File): Long? {
	val media = android.media.MediaMetadataRetriever()
	return try {
		media.setDataSource(file.path)
		media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
	} catch (_: RuntimeException) { null } finally { media.release() }
}

internal fun exportTranscripts(out: OutputStream, recordings: List<File>, titles: Map<File, String> = emptyMap()) {
	ZipOutputStream(out.buffered()).use { zip ->
		val index = StringBuilder()
		val csv = StringBuilder("\uFEFFrecording_id,title,recorded_at,duration_seconds,has_transcript,has_summary\r\n")
		fun csvRow(file: File, transcript: Boolean, summary: Boolean) {
			val duration = recordingDurationMs(file)?.div(1000)
			val cells = listOf(file.name, titles[file] ?: file.nameWithoutExtension, java.time.Instant.ofEpochMilli(file.lastModified()).toString(),
				duration?.toString().orEmpty(), transcript.toString(), summary.toString())
			csv.append(cells.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }).append("\r\n")
		}
		for (file in recordings.distinct()) {
			val text = transcriptFile(file)
			val transcript = text.takeIf(File::isFile)?.readText().orEmpty()
			if (text.isFile) {
				zip.putNextEntry(ZipEntry(file.name + ".txt"))
				zip.write(transcript.toByteArray())
				zip.closeEntry()
				index.appendLine(file.name)
			}
			val notes = MeetingNotes(file, transcript)
			fun document(suffix: String, body: String) {
				if (body.isBlank()) return
				zip.putNextEntry(ZipEntry(file.name + "." + suffix + ".txt"))
				zip.write(body.toByteArray(Charsets.UTF_8))
				zip.closeEntry()
			}
			val generated = notes.read(MeetingTool.Summary)?.points?.joinToString("\n") { it.text }
			val summary = generated ?: summaryFile(file, transcript).takeIf(File::isFile)?.readText().orEmpty()
			csvRow(file, transcript.isNotBlank(), summary.isNotBlank())
			document("summary", summary)
			for (chat in recordingChats(file)) {
				val messages = readMessages(chat)
				val textLog = (0 until messages.length()).joinToString("\n\n") { i ->
					val row = messages.getJSONObject(i)
					row.getString("question") + "\n" + row.getString("answer")
				}
				document(chat.name.removePrefix(file.name + "."), textLog)
			}
			for (tool in listOf(MeetingTool.Decisions, MeetingTool.Chapters, MeetingTool.Outline, MeetingTool.Cleanup)) {
				notes.read(tool)?.let { document(tool.name.lowercase(), it.points.joinToString("\n") { point -> point.text }) }
			}
			for (lang in listOf("English", "繁體中文", "简体中文", "日本語")) {
				notes.read(MeetingTool.Translation, lang)?.let { document("translation-$lang", meetingDocument(MeetingTool.Translation, it, meetingPassages(file, transcript))) }
			}
			notes.draft()?.let { document("follow-up", it.first) }
			document("tasks", notes.tasks().joinToString("\n") { (if (it.done) "[x] " else "[ ] ") + it.text })
		}
		zip.putNextEntry(ZipEntry("index.csv"))
		zip.write(csv.toString().toByteArray(Charsets.UTF_8))
		zip.closeEntry()
		zip.putNextEntry(ZipEntry("index.txt"))
		zip.write(index.toString().toByteArray(Charsets.UTF_8))
		zip.closeEntry()
	}
}

internal const val collectionTextLimit = 48_000

internal fun collectionExcerpt(sources: List<Pair<String, String>>, limit: Int = collectionTextLimit): String {
	val quota = limit / sources.size.coerceAtLeast(1)
	return sources.mapIndexed { index, (name, words) ->
		val prefix = "#${index + 1} $name"
		val material = words.take(quota)
		transcriptPassages(material).joinToString("\n") { "$prefix · $it" } + if (words.length > quota) "\n[…]" else ""
	}.joinToString("\n\n")
}

@Composable
internal fun LibraryReview(library: RecordingLibrary, speech: SpeechConnection, revision: Int, candidates: List<File>? = null) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	var open by rememberSaveable { mutableStateOf(false) }
	var selection by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
	var combined by remember { mutableStateOf("") }
	var previous by remember { mutableStateOf("") }
	val collectionFile = remember(context) { File(context.noBackupFilesDir, "library-chats/collection") }
	var failed by remember { mutableStateOf(false) }
	val archive = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
		if (uri != null) {
			val files = (candidates ?: library.files).filter { it in library.files && it.name in selection }
			val titles = files.associateWith { library.catalog.title(it) }
			scope.launch {
				try { withContext(Dispatchers.IO) { exportTranscripts(requireNotNull(context.contentResolver.openOutputStream(uri, "wt")), files, titles) } }
				catch (e: CancellationException) { throw e }
				catch (_: Exception) { failed = true }
			}
		}
	}
	OutlinedButton(onClick = { open = true; combined = "" }) { Text(stringResource(if (candidates == null) R.string.library_review else R.string.ask_selected)) }
	if (!open) return
	var days by rememberSaveable { mutableIntStateOf(0) }
	val files = (candidates ?: library.files).filter { it in library.files && (days == 0 || it.lastModified() >= if (days == -1) java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() else System.currentTimeMillis() - days * 86400000L) }
	val receipts by produceState(emptyMap<File, SavedTranscript>(), files, revision) {
		value = withContext(Dispatchers.IO) { files.mapNotNull { file ->
			val saved = loadSavedTranscript(file)
			if (saved.text.isBlank()) null else file to saved.copy(text = saved.text.take(160))
		}.toMap() }
	}
	val reviews by produceState(emptyMap<File, Pair<String, List<CheckedTask>>>(), files, revision) {
		value = withContext(Dispatchers.IO) {
			files.associateWith { file ->
				val transcript = readTranscript(file)
				val notes = MeetingNotes(file, transcript)
				val abstract = notes.read(MeetingTool.Summary)?.points?.joinToString("\n") { it.text }
					?: summaryFile(file, transcript).takeIf(File::isFile)?.readText().orEmpty()
				abstract to notes.tasks().filterNot { it.done }
			}
		}
	}
	val known = receipts.values.mapNotNull { it.receipt?.costUsd?.toBigDecimalOrNull() }
	val stats = stringResource(R.string.library_stats, files.size, receipts.size, files.sumOf(File::length) / 1048576.0)
	val battery = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.library_review)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) { for (n in listOf(0,-1,7,30)) FilterChip(selected = days == n, onClick = { days = n; combined = ""; selection = arrayListOf() }, label = { Text(if (n == 0) stringResource(R.string.ai_all_dates) else if (n == -1) stringResource(R.string.day_today) else stringResource(R.string.ai_days, n)) }) }
			Text(stats)
			if (candidates == null) CollectionChatsPanel(collectionFile)
			val recap = reviews.entries.joinToString("\n\n") { (file, data) ->
				listOf(library.catalog.title(file), data.first, data.second.joinToString("\n") { "☐ " + it.text }).filter(String::isNotBlank).joinToString("\n")
			}
			OutlinedButton(enabled = recap.isNotBlank(), onClick = { context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("", recap)) }) { Text(stringResource(R.string.ai_copy_review)) }
			if (known.isNotEmpty()) Text(stringResource(R.string.reported_total, known.sumOf { it }.toPlainString(), known.size))
			if (battery != null && battery in 0..100) Text(stringResource(R.string.device_stats, context.filesDir.usableSpace / 1048576, battery))
			OutlinedButton(enabled = files.isNotEmpty(), onClick = { selection = ArrayList(files.map { it.name }); archive.launch("studio-transcripts.zip") }) { Text(stringResource(R.string.ai_export_all)) }
			for ((file, saved) in receipts) {
				val checked = file.name in selection
				FilterChip(selected = checked, onClick = {
					selection = ArrayList(if (checked) selection - file.name else selection + file.name)
					combined = ""
				}, label = { Text(library.catalog.title(file)) })
				val review = reviews[file]
				if (review != null) {
					if (review.first.isNotBlank()) Text(review.first.take(400), style = MaterialTheme.typography.bodyMedium)
					for (task in review.second) Text("☐ " + task.text)
				}
				Text(saved.text.take(160), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
			}
			val selected = receipts.filterKeys { it.name in selection }
			if (selected.isNotEmpty()) {
				OutlinedButton(onClick = { archive.launch("studio-transcripts.zip") }) { Text(stringResource(R.string.export_selected)) }
				OutlinedButton(onClick = {
					val sources = selected.keys.associateWith { library.catalog.title(it) }
					scope.launch {
						val (current, archived) = withContext(Dispatchers.IO) {
							val texts = sources.map { (file, name) -> name to readTranscript(file) }
							val current = collectionExcerpt(texts)
							val legacy = collectionExcerpt(texts, 30_000)
							current to legacy.takeIf { it != current && chatFile(collectionFile, it).isFile }.orEmpty()
						}
						combined = current
						previous = archived
					}
				}) { Text(stringResource(R.string.ask_selected)) }
			}
			if (combined.isNotEmpty()) {
				collectionFile.parentFile?.mkdirs()
				TranscriptChat(collectionFile, combined, speech, sourceLimit = combined.length)
				if (previous.isNotEmpty()) TranscriptChat(collectionFile, previous, speech, buttonLabel = R.string.ai_previous_chat)
			}
			if (failed) Text(stringResource(R.string.document_error))
		}
	}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}

@Composable
internal fun AiRecordingStatus(file: File, revision: Int) {
	val flags by produceState(Triple(false, false, 0), file, revision) {
		value = withContext(Dispatchers.IO) {
			val text = readTranscript(file)
			val notes = MeetingNotes(file, text)
			Triple(text.isNotBlank(), notes.read(MeetingTool.Summary) != null || summaryFile(file,text).exists(), notes.tasks().count { !it.done })
		}
	}
	val labels = mutableListOf<String>()
	if (flags.first) labels.add(stringResource(R.string.transcript))
	if (flags.second) labels.add(stringResource(R.string.meeting_summary))
	if (flags.third > 0) labels.add(stringResource(R.string.meeting_actions) + " · " + flags.third)
	if (labels.isNotEmpty()) Text(labels.joinToString(" / "), style = MaterialTheme.typography.labelMedium)
}
