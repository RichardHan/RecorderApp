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
	val stream = app.liveStream
	val canCloud = library.allowRemote && (stream.ready(speech) || speech.valid() && speech.protocol != SpeechProtocol.Multipart &&
		speech.hasSavedConnection && speech.savedProfile == speech.profileId())
	val cloudLabel = stringResource(if (stream.ready(speech)) R.string.captions_stream else R.string.captions_cloud)
	val cloud: (Boolean) -> Unit = { if (it) approve = true else library.setCloudCaptions(false, "") }
	if (chips) {
		if (canLocal || canCloud || library.streaming) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
			if (canLocal) FilterChip(selected = library.localCaptions, onClick = { library.setLocalCaptions(!library.localCaptions) },
				label = { Text(stringResource(R.string.captions_local)) })
			if (canCloud) FilterChip(selected = library.cloudCaptions, onClick = { cloud(!library.cloudCaptions) },
				label = { Text(cloudLabel) })
			// Translation and key points switch on their own during the recording; the recording goes on.
			if (library.streaming) FilterChip(selected = library.translateLive, onClick = { library.setLiveTranslation(!library.translateLive) },
				label = { Text(stringResource(R.string.stream_chip_translate)) })
			if (library.streaming && library.supportsHighlights) FilterChip(selected = library.highlightsEnabled,
				onClick = { library.setStreamHighlights(!library.highlightsEnabled) }, label = { Text(stringResource(R.string.stream_chip_summary)) })
		}
	} else {
		if (canLocal) StudioToggle(label = stringResource(R.string.captions_local), checked = library.localCaptions,
			detail = stringResource(R.string.captions_local_hint), onCheckedChange = { library.setLocalCaptions(it) })
		if (canCloud) StudioToggle(label = cloudLabel, checked = library.cloudCaptions,
			detail = stringResource(if (stream.ready(speech)) R.string.stream_hint else R.string.captions_cloud_hint), onCheckedChange = cloud)
	}
	if (approve) AlertDialog(onDismissRequest = { approve = false }, text = {
		if (stream.ready(speech)) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { StreamConsent(stream, speech) }
		else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
			Text(stringResource(R.string.live_cloud_confirm, speech.base, speech.model))
			Text(stringResource(R.string.captions_cloud_hint))
			if (speech.correctLive) Text(stringResource(R.string.ai_correction_destination, speech.textDestination))
			if (speech.refineBoundaries && speech.canAnalyze()) Text(stringResource(R.string.live_refine_confirm, speech.textDestination, speech.chatModel))
		}
	}, confirmButton = { TextButton(onClick = { approve = false; library.setCloudCaptions(true, if (stream.ready(speech)) STREAM_PROFILE else speech.savedProfile) }) { Text(stringResource(R.string.slack_allow)) } },
		dismissButton = { TextButton(onClick = { approve = false }) { Text(stringResource(R.string.cancel)) } })
}

/** What turning on streaming captions sends where: audio to Soniox, and new lines to the summary model if key points are on. */
@Composable
internal fun StreamConsent(stream: LiveStreamSettings, speech: SpeechConnection) {
	val provider = stream.provider
	val service = when { provider.openRouter -> "OpenRouter"; provider == StreamProvider.OpenAi -> "OpenAI"; provider == StreamProvider.Gemini -> "Google Gemini"; else -> "Soniox" }
	Text(stringResource(R.string.live_cloud_confirm, service, provider.label))
	val openAi = stream.openAiText()
	if (stream.translate && !provider.nativeTranslation) {
		if (openAi != null) Text(stringResource(R.string.stream_translate_destination, "OpenAI", openAi.model))
		else if (speech.canAnalyze()) Text(stringResource(R.string.stream_translate_destination, speech.textDestination, speech.chatModel))
	}
	if (stream.summarize) {
		if (openAi != null) Text(stringResource(R.string.meeting_highlights_disclose, "OpenAI", openAi.model))
		else if (speech.hasSavedConnection && speech.canHighlight())
			Text(stringResource(R.string.meeting_highlights_disclose, speech.highlightDestination, speech.highlightModel))
	}
}
