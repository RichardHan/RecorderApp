package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * On-device and cloud caption switches for the recording in progress. On-device captions are free but use the
 * phone's CPU and battery; cloud transcription sends audio to the user's own provider, so turning it on asks first.
 * [chips] draws compact chips for the recording screen; otherwise list rows for the options sheet.
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun LiveCaptionSwitches(library: RecordingLibrary, speech: SpeechConnection, chips: Boolean) {
	val app = LocalContext.current.applicationContext as StudioApplication
	var approve by remember { mutableStateOf(false) }
	val canLocal = app.offline.installed
	val canCloud = library.allowRemote && speech.valid() && speech.protocol != SpeechProtocol.Multipart &&
		speech.hasSavedConnection && speech.savedProfile == speech.profileId()
	val cloud: (Boolean) -> Unit = { if (it) approve = true else library.setCloudCaptions(false, "") }
	if (chips) {
		if (canLocal || canCloud) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			if (canLocal) FilterChip(selected = library.localCaptions, onClick = { library.setLocalCaptions(!library.localCaptions) },
				label = { Text(stringResource(R.string.captions_local)) })
			if (canCloud) FilterChip(selected = library.cloudCaptions, onClick = { cloud(!library.cloudCaptions) },
				label = { Text(stringResource(R.string.captions_cloud)) })
		}
	} else {
		if (canLocal) StudioToggle(label = stringResource(R.string.captions_local), checked = library.localCaptions,
			detail = stringResource(R.string.captions_local_hint), onCheckedChange = { library.setLocalCaptions(it) })
		if (canCloud) StudioToggle(label = stringResource(R.string.captions_cloud), checked = library.cloudCaptions,
			detail = stringResource(R.string.captions_cloud_hint), onCheckedChange = cloud)
	}
	if (approve) AlertDialog(onDismissRequest = { approve = false }, text = {
		Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Text(stringResource(R.string.live_cloud_confirm, speech.base, speech.model))
			Text(stringResource(R.string.captions_cloud_hint))
			if (speech.correctLive) Text(stringResource(R.string.ai_correction_destination, speech.textDestination))
			if (speech.refineBoundaries && speech.canAnalyze()) Text(stringResource(R.string.live_refine_confirm, speech.textDestination, speech.chatModel))
		}
	}, confirmButton = { TextButton(onClick = { approve = false; library.setCloudCaptions(true, speech.savedProfile) }) { Text(stringResource(R.string.slack_allow)) } },
		dismissButton = { TextButton(onClick = { approve = false }) { Text(stringResource(R.string.cancel)) } })
}
