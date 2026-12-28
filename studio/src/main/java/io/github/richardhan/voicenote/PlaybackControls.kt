package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Compact player under a playing row in the recordings list, in the same style as the recording screen. */
@Composable
internal fun PlaybackControls(library: RecordingLibrary) {
	val position by produceState(0L, library.playingFile, library.playbackPaused, library.seekRevision) {
		do {
			value = library.playbackPosition()
			delay(250)
		} while (!library.playbackPaused)
	}
	var drag by remember { mutableStateOf<Float?>(null) }
	val duration = library.playbackDuration
	val shown = drag?.toLong() ?: position
	val running = !library.playbackPaused
	library.playingFile?.let { PlaybackWaveform(it, duration, shown) }
	Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
		SkipButton(forward = false, enabled = duration > 0) { library.seekPlayback(skipTarget(library.playbackPosition(), -PLAYER_SKIP_MS, duration)) }
		Slider(value = shown.toFloat().coerceIn(0f, duration.toFloat()), onValueChange = { drag = it }, modifier = Modifier.weight(1f),
			enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
			onValueChangeFinished = { drag?.let { library.seekPlayback(it.toLong()) }; drag = null })
		SkipButton(forward = true, enabled = duration > 0) { library.seekPlayback(skipTarget(library.playbackPosition(), PLAYER_SKIP_MS, duration)) }
	}
	Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
		PlayerPill(formatClipTime(shown.toInt()) + " / " + formatClipTime(duration))
		FilledIconButton(onClick = { library.pausePlayback(running) }, modifier = Modifier.size(56.dp), shape = CircleShape) {
			Icon(painterResource(if (running) R.drawable.ic_pause else R.drawable.ic_play),
				stringResource(if (running) R.string.pause_playback else R.string.play), Modifier.size(28.dp))
		}
		PlaybackSpeedMenu(library)
	}
	StudioToggle(label = stringResource(R.string.play_mute), checked = library.muted, onCheckedChange = { library.mute(it) })
	StudioToggle(label = stringResource(R.string.play_repeat), checked = library.repeatTrack, onCheckedChange = { library.repeatTrack(it) })
	StudioToggle(label = stringResource(R.string.play_skip_silence), checked = library.skipPlaybackSilence, onCheckedChange = { library.skipPlaybackSilence(it) })
}

@Composable
internal fun PlaybackSpeedMenu(library: RecordingLibrary) {
	var open by remember { mutableStateOf(false) }
	Box {
		OutlinedButton(onClick = { open = true }) { Text("${library.playbackSpeed}×") }
		DropdownMenu(open, { open = false }) {
			for (step in listOf(-1, 1)) {
				val adjusted = ((library.playbackSpeed * 10).toInt() + step).coerceIn(1, 20) / 10f
				DropdownMenuItem(text = { Text(if (step < 0) "−0.1×" else "+0.1×") }, onClick = { library.setSpeed(adjusted); open = false })
			}
			for (speed in listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)) DropdownMenuItem(text = { Text("${speed}×") }, onClick = {
				library.setSpeed(speed); open = false
			})
		}
	}
}
