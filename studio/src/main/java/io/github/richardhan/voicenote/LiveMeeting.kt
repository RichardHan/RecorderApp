package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun LiveMeeting(library: RecordingLibrary, speech: SpeechConnection, cloudOption: (@Composable () -> Unit)? = null) {
	var edit by rememberSaveable { mutableStateOf(false) }
	var confirm by rememberSaveable { mutableStateOf(false) }
	val recording = library.captureTarget
	val app = LocalContext.current.applicationContext as StudioApplication
	if (recording == null || library.started != 0L) AgendaRow(library.agenda) { edit = true }
	if (edit) {
		var draft by rememberSaveable { mutableStateOf(library.agenda) }
		AlertDialog(onDismissRequest = { edit = false }, title = { Text(stringResource(R.string.meeting_agenda)) },
			text = { OutlinedTextField(draft, { draft = it }) },
			confirmButton = { TextButton(onClick = { library.updateAgenda(draft); edit = false }) { Text(stringResource(R.string.done)) } },
			dismissButton = { TextButton(onClick = { edit = false }) { Text(stringResource(R.string.cancel)) } })
	}
	if (recording == null) {
		// Applies to the next recording only; the home screen shows a badge while any of these differ from Settings.
		val installed = app.offline.installed
		StudioToggle(label = stringResource(R.string.captions_local), checked = installed && library.localNext, enabled = installed,
			detail = stringResource(if (installed) R.string.captions_local_hint else R.string.captions_local_missing),
			onCheckedChange = { library.next.setLocal(it, library.liveEnabled) })
		cloudOption?.invoke()
		if (library.next.active || library.translateNext != null) OutlinedButton(onClick = { library.next.consume(); library.clearTranslateNext() }) {
			Text(stringResource(R.string.next_recording_reset))
		}
		return
	}
	if (!library.aiCapture) {
		Text(stringResource(R.string.ai_next_recording))
		return
	}
	var approveSlack by remember { mutableStateOf(false) }
	LiveCaptionSwitches(library, speech, chips = false)
	if (library.allowRemote && app.slackPrefs().contains("generation")) StudioToggle(label = "Slack", checked = library.sessionSlack, onCheckedChange = { if (it) approveSlack = true else library.setSessionSlack(false) })
	if (approveSlack) AlertDialog(onDismissRequest = { approveSlack = false }, text = {
		Column {
			app.slackPrefs().getString("channelLabel", null)?.takeIf(String::isNotBlank)?.let { Text(it) }
			Text(stringResource(R.string.slack_session))
		}
	}, confirmButton = { TextButton(onClick = { library.setSessionSlack(true); approveSlack = false }) { Text(stringResource(R.string.slack_allow)) } },
		dismissButton = { TextButton(onClick = { approveSlack = false }) { Text(stringResource(R.string.cancel)) } })
	if (!library.supportsHighlights) return
	if (library.highlightsEnabled) OutlinedButton(onClick = library::stopHighlights) { Text(stringResource(R.string.meeting_stop_highlights)) }
	else OutlinedButton(enabled = speech.canHighlight() && speech.hasSavedConnection && speech.profileId() == speech.savedProfile, onClick = { confirm = true }) {
		Text(stringResource(R.string.meeting_live_highlights))
	}
	if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.meeting_live_highlights)) },
		text = {
			Column {
				Text(stringResource(R.string.meeting_highlights_disclose, speech.highlightDestination, speech.highlightModel))
				if (speech.provisionalHighlights) Text(stringResource(R.string.meeting_highlights_provisional))
			}
		},
		confirmButton = { TextButton(onClick = { confirm = false; library.startHighlights(speech.savedProfile) }) { Text(stringResource(R.string.meeting_live_highlights)) } },
		dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}

/** A list row for the agenda: what it is, what is in it so far, and a chevron, like the other rows in the sheet. */
@Composable
private fun AgendaRow(agenda: String, onClick: () -> Unit) {
	val colors = MaterialTheme.colorScheme
	// A filled, rounded surface so it reads as something to tap, not a bare text link.
	Surface(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHigh) {
	Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
		verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
		Icon(painterResource(R.drawable.ic_meeting), contentDescription = null, modifier = Modifier.size(21.dp))
		Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
			Text(stringResource(R.string.meeting_agenda), style = MaterialTheme.typography.bodyMedium)
			val first = agenda.lineSequence().map(String::trim).firstOrNull(String::isNotEmpty)
			Text(first ?: stringResource(R.string.agenda_empty), style = MaterialTheme.typography.bodySmall,
				color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
		}
		Icon(painterResource(R.drawable.ic_next), contentDescription = null, modifier = Modifier.size(18.dp), tint = colors.onSurfaceVariant)
	}
	}
}
