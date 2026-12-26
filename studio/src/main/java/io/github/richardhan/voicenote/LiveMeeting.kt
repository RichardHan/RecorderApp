package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource

@Composable
internal fun LiveMeeting(library: RecordingLibrary, speech: SpeechConnection) {
	var edit by rememberSaveable { mutableStateOf(false) }
	var confirm by rememberSaveable { mutableStateOf(false) }
	val recording = library.captureTarget
	if (recording == null || library.started != 0L) {
		TextButton(onClick = { edit = true }) { Text(stringResource(R.string.meeting_agenda)) }
	}
	if (edit) {
		var draft by rememberSaveable { mutableStateOf(library.agenda) }
		AlertDialog(onDismissRequest = { edit = false }, title = { Text(stringResource(R.string.meeting_agenda)) },
			text = { OutlinedTextField(draft, { draft = it }) },
			confirmButton = { TextButton(onClick = { library.updateAgenda(draft); edit = false }) { Text(stringResource(R.string.done)) } },
			dismissButton = { TextButton(onClick = { edit = false }) { Text(stringResource(R.string.cancel)) } })
	}
	if (recording == null) {
		StudioToggle(label = stringResource(R.string.live_captions_switch), checked = library.liveReadyNext,
			detail = stringResource(R.string.live_captions_hint), onCheckedChange = { library.next.setLiveReady(it, library.liveReady) })
		Text(stringResource(R.string.next_recording_only), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
		if (library.next.active) TextButton(onClick = library.next::consume) { Text(stringResource(R.string.next_recording_reset)) }
		return
	}
	if (!library.aiCapture) {
		Text(stringResource(R.string.ai_next_recording))
		return
	}
	val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as StudioApplication
	var approveCloud by remember { mutableStateOf(false) }
	var approveSlack by remember { mutableStateOf(false) }
	Column {
		if (app.offline.installed) StudioToggle(label = stringResource(R.string.live_asr), checked = library.localCaptions, onCheckedChange = { library.setLocalCaptions(it) })
		if (library.allowRemote && speech.valid() && speech.protocol != SpeechProtocol.Multipart && speech.hasSavedConnection && speech.savedProfile == speech.profileId()) {
			StudioToggle(label = stringResource(R.string.live_cloud), checked = library.cloudCaptions, onCheckedChange = { if (it) approveCloud = true else library.setCloudCaptions(false, "") })
		}
		if (library.allowRemote && app.slackPrefs().contains("generation")) StudioToggle(label = "Slack", checked = library.sessionSlack, onCheckedChange = { if (it) approveSlack = true else library.setSessionSlack(false) })
	}
	if (approveCloud || approveSlack) AlertDialog(onDismissRequest = { approveCloud = false; approveSlack = false }, text = {
		Column {
			if (approveSlack) app.slackPrefs().getString("channelLabel", null)?.takeIf(String::isNotBlank)?.let { Text(it) }
			Text(if (approveCloud) stringResource(R.string.live_cloud_confirm, speech.base, speech.model) else stringResource(R.string.slack_session))
			if (approveCloud && speech.correctLive) Text(stringResource(R.string.ai_correction_destination, speech.textDestination))
			if (approveCloud && speech.refineBoundaries && speech.canAnalyze()) Text(stringResource(R.string.live_refine_confirm, speech.textDestination, speech.chatModel))
		}
	}, confirmButton = { TextButton(onClick = {
		if (approveCloud) library.setCloudCaptions(true, speech.savedProfile) else library.setSessionSlack(true)
		approveCloud = false; approveSlack = false
	}) { Text(stringResource(R.string.slack_allow)) } }, dismissButton = { TextButton(onClick = { approveCloud = false; approveSlack = false }) { Text(stringResource(R.string.cancel)) } })
	if (!library.supportsHighlights) return
	if (library.highlightsEnabled) TextButton(onClick = library::stopHighlights) { Text(stringResource(R.string.meeting_stop_highlights)) }
	else TextButton(enabled = speech.canHighlight() && speech.hasSavedConnection && speech.profileId() == speech.savedProfile, onClick = { confirm = true }) {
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
