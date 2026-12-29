package io.github.richardhan.voicenote

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RecorderHome(library: RecordingLibrary, speech: SpeechConnection, scroll: ScrollState,
	liveCloudOption: (@Composable () -> Unit)?, addPhoto: AddPhoto, toggle: () -> Unit, meeting: () -> Unit) {
	val context = LocalContext.current
	val active = library.started != 0L
	val paused = library.isPaused
	var options by rememberSaveable { mutableStateOf(false) }
	var discard by rememberSaveable { mutableStateOf(false) }
	val elapsed by produceState(0L, library.started, paused) {
		do {
			value = library.recordedDurationMs() / 1000
			if (!active || paused) break
			delay(250)
		} while (true)
	}
	// Streaming captions get most of the screen; the big timer and button make way for them.
	val liveMode = active && library.streaming
	val captionsShown = active && (library.localCaptions || library.cloudCaptions || library.localLines.isNotEmpty() || library.cloudLines.isNotEmpty() || library.streamText.isNotBlank())
	val colors = MaterialTheme.colorScheme
	BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
		val height = maxHeight
		Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(scroll).heightIn(min = height)
			.padding(horizontal = if (liveMode) 12.dp else 22.dp, vertical = if (liveMode) 8.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
			if (!liveMode) Spacer(Modifier.weight(1f))
			if (liveMode) {
				// Live captions with translation: a slim bar with the controls, and the captions take the rest.
				LiveModeBar(library, elapsed, paused, toggle)
				if (library.aiCapture) LiveCaptionSwitches(library, speech, chips = true)
				LiveCaptionPanel(library, Modifier.padding(top = 4.dp).height(maxOf(360.dp, height - 250.dp)))
				LiveHighlights(library)
			} else {
				// The timer and the stop button already say a recording is running; only a pause needs saying.
				if (paused) {
					PlayerPill(stringResource(R.string.recording_paused), leading = {
						Spacer(Modifier.size(8.dp).background(colors.outline, CircleShape))
					})
					Spacer(Modifier.height(12.dp))
				}
				Box(Modifier.fillMaxWidth().height(72.dp).clip(RoundedCornerShape(20.dp)).background(coverBrush()).padding(horizontal = 16.dp),
					contentAlignment = Alignment.Center) {
					LiveWaveform(library, coverInk())
				}
				Spacer(Modifier.height(12.dp))
				androidx.compose.foundation.text.BasicText(String.format(Locale.ROOT, "%02d:%02d:%02d", elapsed / 3600, elapsed / 60 % 60, elapsed % 60),
					style = MaterialTheme.typography.displayMedium.copy(fontFamily = FontFamily.Monospace,
						color = colors.onSurface, fontWeight = FontWeight.Light, letterSpacing = (-1.5).sp), maxLines = 1, softWrap = false,
					autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = if (captionsShown) 44.sp else 58.sp))
				Column(Modifier.clickable(role = Role.Button, onClick = toggle).padding(horizontal = 16.dp, vertical = 8.dp),
					horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
					Box(Modifier.size(88.dp).border(1.5.dp, colors.primary.copy(alpha = 0.35f), CircleShape).padding(6.dp)
						.background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
						if (active) Box(Modifier.size(24.dp).background(colors.onPrimary, RoundedCornerShape(5.dp)))
						else Icon(painterResource(R.drawable.ic_microphone), null, Modifier.size(32.dp), tint = colors.onPrimary)
					}
					Text(stringResource(if (active) R.string.stop else R.string.record),
						style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
				}
				if (active) {
					OutlinedButton(onClick = { context.controlCapture(if (paused) CaptureAction.RESUME else CaptureAction.PAUSE) }) {
						Text(stringResource(if (paused) R.string.resume_recording else R.string.pause_recording))
					}
					// Captions can be switched here without opening the options sheet.
					if (library.aiCapture) LiveCaptionSwitches(library, speech, chips = true)
					if (captionsShown) LiveCaptionPanel(library, Modifier.padding(top = 8.dp).height(300.dp))
					if (library.highlightsEnabled) Text(
						if (library.highlights.isNotBlank()) library.highlights else stringResource(R.string.meeting_no_highlights),
						color = if (library.highlights.isNotBlank()) colors.onSurface else colors.onSurfaceVariant
					)
				}
			}
			// One-recording switches from the options sheet are otherwise invisible until the sheet is opened.
			if (!active && library.next.active) Text(stringResource(R.string.next_recording_badge),
				style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
			Spacer(Modifier.height(20.dp))
			Spacer(Modifier.weight(1f))
			Surface(shape = RoundedCornerShape(24.dp), color = colors.surfaceContainerHigh.copy(alpha = 0.9f)) {
				Column {
					StudioActionRow(R.string.session_options, R.drawable.ic_sliders, R.drawable.ic_next) { options = true }
					HorizontalDivider(Modifier.padding(start = 54.dp, end = 16.dp), color = colors.outlineVariant)
					StudioActionRow(R.string.meeting_workspace, R.drawable.ic_meeting, R.drawable.ic_next, meeting)
				}
			}
		}
	}
	if (options) ModalBottomSheet(onDismissRequest = { options = false }) {
		Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
			verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Text(stringResource(R.string.session_options), style = MaterialTheme.typography.titleLarge)
			LiveMeeting(library, speech, liveCloudOption.takeIf { !active })
			library.captureTarget?.let { PhotoActions(library, it, addPhoto) }
			if (active) OutlinedButton(onClick = { options = false; discard = true }) {
				Text(stringResource(R.string.discard_capture), color = colors.error)
			}
		}
	}
	if (discard && active) AlertDialog(onDismissRequest = { discard = false }, text = { Text(stringResource(R.string.discard_session)) },
		confirmButton = { TextButton(onClick = { discard = false; context.controlCapture(CaptureAction.DISCARD) }) { Text(stringResource(R.string.discard_capture)) } },
		dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.cancel)) } })
}

@Composable
internal fun StudioActionRow(label: Int, icon: Int?, endIcon: Int, onClick: () -> Unit) {
	Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 54.dp)
		.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(14.dp)) {
		if (icon != null) Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(21.dp))
		Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
		Icon(painterResource(endIcon), contentDescription = null, modifier = Modifier.size(18.dp),
			tint = MaterialTheme.colorScheme.onSurfaceVariant)
	}
}

/** The recording controls in one slim row, for live captions: waveform, time, pause and finish. */
@Composable
private fun LiveModeBar(library: RecordingLibrary, elapsed: Long, paused: Boolean, toggle: () -> Unit) {
	val context = LocalContext.current
	Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
		Box(Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(12.dp)).background(coverBrush()).padding(horizontal = 8.dp),
			contentAlignment = Alignment.Center) { LiveWaveform(library, coverInk()) }
		Column(horizontalAlignment = Alignment.End) {
			Text(String.format(Locale.ROOT, "%02d:%02d:%02d", elapsed / 3600, elapsed / 60 % 60, elapsed % 60),
				style = MaterialTheme.typography.titleMedium.copy(fontFamily = FontFamily.Monospace), maxLines = 1)
			// A running estimate, so the cost is never a surprise.
			if (library.liveCostUsd > 0) Text(stringResource(R.string.cost_running, estimateText(library.liveCostUsd)),
				style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
		}
		FilledTonalButton(onClick = { context.controlCapture(if (paused) CaptureAction.RESUME else CaptureAction.PAUSE) },
			contentPadding = PaddingValues(horizontal = 12.dp)) {
			Text(stringResource(if (paused) R.string.resume_recording else R.string.pause_recording), maxLines = 1)
		}
		Button(onClick = toggle, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.stop), maxLines = 1) }
	}
}
