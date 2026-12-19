package io.github.richardhan.voicenote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

internal const val PLAYER_SKIP_MS = 10_000L

/** Where a ±10 s jump lands: never before the start or past the end of the recording. */
internal fun skipTarget(position: Long, delta: Long, duration: Int): Long =
	(position + delta).coerceIn(0L, duration.coerceAtLeast(0).toLong())

/** The page after a horizontal swipe on the recording screen: left goes to the next page, right to the previous one. */
internal fun swipedPage(page: RecordingPage, dragPx: Float, thresholdPx: Float): RecordingPage = when {
	dragPx <= -thresholdPx -> RecordingPage.entries.getOrElse(page.ordinal + 1) { page }
	dragPx >= thresholdPx -> RecordingPage.entries.getOrElse(page.ordinal - 1) { page }
	else -> page
}

/** Centered "錄音 | 逐字稿 | AI" switch at the top of a recording, styled like a music player's song/lyrics header. */
@Composable
internal fun RecordingPageSwitch(page: RecordingPage, select: (RecordingPage) -> Unit) {
	Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
		for ((index, entry) in RecordingPage.entries.withIndex()) {
			if (index > 0) VerticalDivider(Modifier.padding(vertical = 14.dp), thickness = 1.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
			val selected = entry == page
			Box(Modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab, onClick = { select(entry) }).padding(horizontal = 18.dp),
				contentAlignment = Alignment.Center) {
				Text(stringResource(entry.label), style = MaterialTheme.typography.titleLarge,
					fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
					color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f))
			}
		}
	}
}

/** Music-player style playback for one recording: cover, waveform, ±10 s around the seek bar and a large play/pause button. */
@Composable
internal fun PlayerPanel(library: RecordingLibrary, file: File) {
	val context = LocalContext.current
	val playing = library.playingFile == file
	val stored by produceState(0, file) {
		value = withContext(Dispatchers.IO) { recordingDurationMs(file)?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: 0 }
	}
	val duration = if (playing && library.playbackDuration > 0) library.playbackDuration else stored
	val position by produceState(0L, playing, library.playbackPaused, library.seekRevision) {
		if (!playing) { value = 0L; return@produceState }
		do {
			value = library.playbackPosition()
			delay(250)
		} while (!library.playbackPaused)
	}
	var drag by remember(file) { mutableStateOf<Float?>(null) }
	val canStart = library.started == 0L
	val shown = drag?.toLong() ?: position
	val running = playing && !library.playbackPaused
	Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally,
		verticalArrangement = Arrangement.spacedBy(12.dp)) {
		PlayerCover(running)
		PlaybackWaveform(file, duration, if (playing) shown else 0)
		Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
			SkipButton(forward = false, enabled = playing && duration > 0) {
				library.seekPlayback(skipTarget(library.playbackPosition(), -PLAYER_SKIP_MS, duration))
			}
			Slider(value = shown.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = { drag = it },
				modifier = Modifier.weight(1f), enabled = duration > 0 && (playing || canStart),
				valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
				onValueChangeFinished = {
					drag?.let { ms -> if (playing) library.seekPlayback(ms.toLong()) else context.playRecording(file, ms.toLong()) }
					drag = null
				})
			SkipButton(forward = true, enabled = playing && duration > 0) {
				library.seekPlayback(skipTarget(library.playbackPosition(), PLAYER_SKIP_MS, duration))
			}
		}
		Surface(shape = CircleShape, color = MaterialTheme.colorScheme.secondaryContainer) {
			Text(formatClipTime(shown.toInt()) + " / " + formatClipTime(duration), Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
				style = MaterialTheme.typography.labelLarge)
		}
		Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
			Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) { PlaybackSpeedMenu(library) }
			FilledIconButton(onClick = { if (playing) library.pausePlayback(!library.playbackPaused) else context.playRecording(file) },
				modifier = Modifier.size(76.dp), enabled = playing || canStart, shape = CircleShape) {
				Icon(painterResource(if (running) R.drawable.ic_pause else R.drawable.ic_play),
					stringResource(if (running) R.string.pause_playback else R.string.play), Modifier.size(36.dp))
			}
			Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) {
				IconButton(enabled = playing, onClick = { context.playRecording(file) }) {
					Icon(painterResource(R.drawable.ic_stop), stringResource(R.string.stop_playback))
				}
			}
		}
		if (playing) Column(Modifier.fillMaxWidth()) {
			StudioToggle(label = stringResource(R.string.play_mute), checked = library.muted, onCheckedChange = { library.mute(it) })
			StudioToggle(label = stringResource(R.string.play_repeat), checked = library.repeatTrack, onCheckedChange = { library.repeatTrack(it) })
			StudioToggle(label = stringResource(R.string.play_skip_silence), checked = library.skipPlaybackSilence, onCheckedChange = { library.skipPlaybackSilence(it) })
		}
	}
}

@Composable
private fun PlayerCover(active: Boolean) {
	val colors = MaterialTheme.colorScheme
	Box(Modifier.widthIn(max = 300.dp).fillMaxWidth(0.72f).aspectRatio(1f).clip(RoundedCornerShape(28.dp))
		.background(Brush.linearGradient(listOf(colors.primary, colors.tertiary, colors.secondaryContainer))),
		contentAlignment = Alignment.Center) {
		Icon(painterResource(R.drawable.ic_microphone), null, Modifier.size(88.dp),
			tint = colors.onPrimary.copy(alpha = if (active) 0.95f else 0.7f))
	}
}

@Composable
private fun SkipButton(forward: Boolean, enabled: Boolean, onClick: () -> Unit) {
	IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(52.dp)) {
		Box(contentAlignment = Alignment.Center) {
			Icon(painterResource(R.drawable.ic_replay), stringResource(if (forward) R.string.skip_forward_10 else R.string.skip_back_10),
				Modifier.size(34.dp).graphicsLayer { scaleX = if (forward) -1f else 1f })
			Text("10", Modifier.padding(top = 3.dp), fontSize = 9.sp, fontWeight = FontWeight.Bold)
		}
	}
}
