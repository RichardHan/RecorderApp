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
import androidx.compose.ui.graphics.Color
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
	val colors = MaterialTheme.colorScheme
	BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
		val height = maxHeight
		Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(scroll).heightIn(min = height)
			.padding(horizontal = 22.dp, vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
			Spacer(Modifier.weight(1f))
			Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
				Spacer(Modifier.size(8.dp).background(if (active && !paused) colors.primary else colors.outline, CircleShape))
				Text(stringResource(when { paused -> R.string.recording_paused; active -> R.string.active; else -> R.string.ready }),
					style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant)
			}
			Spacer(Modifier.height(8.dp))
			androidx.compose.foundation.text.BasicText(String.format(Locale.ROOT, "%02d:%02d:%02d", elapsed / 3600, elapsed / 60 % 60, elapsed % 60),
				style = MaterialTheme.typography.displayMedium.copy(fontFamily = FontFamily.Monospace,
					color = colors.onSurface, fontWeight = FontWeight.Light, letterSpacing = (-1.5).sp), maxLines = 1, softWrap = false,
				autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(minFontSize = 22.sp, maxFontSize = 58.sp))
			Box(Modifier.widthIn(max = 330.dp).fillMaxWidth()) { LiveWaveform(library, colors.primary) }
			val red = Color(0xFFF27159)
			Column(Modifier.clickable(role = Role.Button, onClick = toggle).padding(horizontal = 16.dp, vertical = 8.dp),
				horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
				Box(Modifier.size(88.dp).border(1.dp, red.copy(alpha = 0.65f), CircleShape).padding(6.dp)
					.background(red, CircleShape), contentAlignment = Alignment.Center) {
					if (active) Box(Modifier.size(24.dp).background(Color(0xFF351814), RoundedCornerShape(5.dp)))
					else Icon(painterResource(R.drawable.ic_microphone), null, Modifier.size(32.dp), tint = Color(0xFF351814))
				}
				Text(stringResource(if (active) R.string.stop else R.string.record),
					style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
			}
			if (active) {
				FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
					OutlinedButton(onClick = { context.controlCapture(if (paused) CaptureAction.RESUME else CaptureAction.PAUSE) }) {
						Text(stringResource(if (paused) R.string.resume_recording else R.string.pause_recording))
					}
					TextButton(onClick = library::captureBookmark) { Text(stringResource(R.string.bookmark) + " (" + library.bookmarkCount + ")") }
				}
				if (library.liveText.isNotBlank()) Text(library.liveText)
				if (library.supplementing) {
					// On-device words the cloud has not reached yet; replaced as each cloud chunk arrives.
					if (library.provisionalText.isNotBlank()) Text(library.provisionalText, color = colors.onSurfaceVariant)
				} else if (library.localCaptions && library.localCaption.isNotBlank() &&
					!(library.cloudReplacesCaption && library.cloudCaptions && library.liveText.isNotBlank())) Text(library.localCaption)
				if (library.highlightsEnabled) Text(
					if (library.highlights.isNotBlank()) library.highlights else stringResource(R.string.meeting_no_highlights),
					color = if (library.highlights.isNotBlank()) colors.onSurface else colors.onSurfaceVariant
				)
			}
			Spacer(Modifier.height(20.dp))
			Spacer(Modifier.weight(1f))
			Surface(shape = RoundedCornerShape(20.dp), color = colors.surfaceContainer) {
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
			if (!active) liveCloudOption?.invoke()
			LiveMeeting(library, speech)
			library.captureTarget?.let { PhotoActions(library, it, addPhoto) }
			Text(stringResource(R.string.foreground), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
			if (active) TextButton(onClick = { options = false; discard = true }) {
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
