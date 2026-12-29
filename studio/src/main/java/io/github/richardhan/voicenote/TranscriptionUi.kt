package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ConnectionPanel(speech: SpeechConnection) {
	var editing by remember { mutableStateOf(false) }
	var menu by remember { mutableStateOf(false) }
	OutlinedButton(onClick = { editing = true }, enabled = !speech.busy) {
		Text(stringResource(R.string.configure) + " · " + speech.model.ifBlank { stringResource(R.string.custom) })
	}
	if (speech.error != 0) Text(
		if (speech.error == R.string.http_error) stringResource(speech.error, speech.httpStatus) else stringResource(speech.error),
		color = MaterialTheme.colorScheme.error
	)
	if (!editing) return
	AlertDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.configure)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(if (speech.custom) stringResource(R.string.custom) else stringResource(R.string.standard))
				StudioToggle(label = stringResource(R.string.custom), checked = speech.custom, enabled = !speech.busy, onCheckedChange = speech::setCustomMode)
				FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
					for (mode in SpeechProtocol.entries.filter { speech.custom || it != SpeechProtocol.Gemini }) {
						FilterChip(selected = speech.protocol == mode, onClick = { speech.protocol = mode }, label = { Text(mode.label) })
					}
				}
				if (speech.custom) OutlinedTextField(speech.base, speech::changeBase, singleLine = true,
					label = { Text(stringResource(R.string.base)) })
				var reveal by remember { mutableStateOf(false) }
				StudioToggle(label = stringResource(R.string.ai_show_key), checked = reveal, onCheckedChange = { reveal = it })
				OutlinedTextField(speech.key, { speech.key = it }, singleLine = true, visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
					label = { Text(stringResource(R.string.key)) })
				OutlinedTextField(speech.model, { speech.model = it }, singleLine = true, label = { Text(stringResource(R.string.model_id)) })
				if (speech.protocol != SpeechProtocol.Multipart) {
					SecondsField(R.string.ai_segment_seconds, speech.segmentSeconds, cloudSegmentSeconds) { speech.segmentSeconds = it }
					Text(stringResource(R.string.parallel_requests, speech.concurrentRequests))
					FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) { for (count in 1..6) OutlinedButton(onClick = { speech.concurrentRequests = count }) { Text(count.toString()) } }
					StudioToggle(label = stringResource(R.string.skip_silence), checked = speech.skipSilence, onCheckedChange = { speech.skipSilence = it })
				}
				OutlinedTextField(speech.vocabulary, { speech.vocabulary = it }, label = { Text(stringResource(R.string.vocabulary)) })
				OutlinedTextField(speech.people, { speech.people = it }, label = { Text(stringResource(R.string.person_names)) })
				if (speech.protocol == SpeechProtocol.Chat) FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
					for (id in listOf("gemini-4-hydrogen", "gemini-3.8-flash", "gemini-3.5-transcribe")) {
						OutlinedButton(onClick = { speech.model = id; speech.speakerLabels = id == "gemini-3.5-transcribe" }) { Text(id) }
					}
				}
				StudioToggle(label = stringResource(R.string.ai_separate), checked = speech.separateText, onCheckedChange = { speech.separateText = it })
				if (speech.separateText) {
					OutlinedTextField(speech.textBase, speech::setTextAddress, singleLine = true, label = { Text(stringResource(R.string.ai_text_endpoint)) })
					OutlinedTextField(speech.textKey, { speech.textKey = it }, singleLine = true, visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(), label = { Text(stringResource(R.string.ai_text_key)) })
					var reuse by remember { mutableStateOf(false) }
					OutlinedButton(enabled = speech.canReuseKey(), onClick = { reuse = true }) { Text(stringResource(R.string.ai_reuse)) }
					if (reuse) AlertDialog(onDismissRequest = { reuse = false }, text = { Text(stringResource(R.string.ai_reuse_notice, speech.textBase)) },
						confirmButton = { TextButton(onClick = { reuse = false; speech.reuseKey() }) { Text(stringResource(R.string.ai_reuse)) } },
						dismissButton = { TextButton(onClick = { reuse = false }) { Text(stringResource(R.string.cancel)) } })
					FilterChip(selected = speech.textGemini, onClick = { speech.textGemini = !speech.textGemini }, label = { Text("Gemini") })
				}
				OutlinedTextField(speech.chatModel, { speech.chatModel = it }, singleLine = true, label = { Text(stringResource(R.string.chat_model)) })
				FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
					for (id in if (speech.custom) listOf("gemini-4-hydrogen", "gemini-3.8-flash") else listOf("google/gemini-2.5-flash")) {
						OutlinedButton(onClick = { speech.chatModel = id }) { Text(id) }
					}
				}
				if (speech.protocol != SpeechProtocol.Multipart) StudioToggle(label = stringResource(R.string.meeting_speaker_labels), checked = speech.speakerLabels, onCheckedChange = { speech.speakerLabels = it })
				if (speech.protocol != SpeechProtocol.Gemini) {
					Text(stringResource(R.string.meeting_reasoning))
					FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
						for (level in listOf("", "low", "medium", "high")) FilterChip(selected = speech.effort == level,
							onClick = { speech.effort = level }, label = { Text(level.ifEmpty { stringResource(R.string.meeting_off) }) })
					}

					val off = stringResource(R.string.meeting_off)
					Text(stringResource(R.string.meeting_effective_effort, speech.effectiveEffort(speech.model, true) ?: off, speech.effectiveEffort(speech.chatModel) ?: off))
				}
				for (output in listOf(false, true)) {
					var rate by remember(speech.textDestination, speech.chatModel, output) { mutableStateOf(speech.chatPrice(output)) }
					if (speech.chatModel.isNotBlank()) OutlinedTextField(rate, {
						rate = it
						if (it.isBlank() || reportedCostUsd(it) != null) speech.setChatPrice(it, output)
					}, isError = rate.isNotBlank() && reportedCostUsd(rate) == null,
						label = { Text(stringResource(if (output) R.string.ai_output_rate else R.string.meeting_model_price)) }, singleLine = true)
				}

				OutlinedButton(enabled = !speech.busy && speech.canSave(), onClick = { speech.saveConnection() }) { Text(stringResource(R.string.save_connection)) }
				var probe by remember { mutableStateOf<Boolean?>(null) }
				for (summary in listOf(false, true)) OutlinedButton(enabled = !speech.busy && speech.hasSavedConnection && speech.savedProfile == speech.profileId() && (if (summary) speech.canAnalyze() else speech.valid()), onClick = { probe = summary }) {
					Text(stringResource(if (summary) R.string.ai_test_summary else R.string.ai_test_transcribe))
				}
				probe?.let { summary ->
					AlertDialog(onDismissRequest = { probe = null }, text = { Text(stringResource(R.string.ai_probe_notice, if (summary) speech.textDestination else speech.base, if (summary) speech.chatModel else speech.model)) },
						confirmButton = { TextButton(onClick = { probe = null; speech.probe(summary) }) { Text(stringResource(R.string.ai_test)) } },
						dismissButton = { TextButton(onClick = { probe = null }) { Text(stringResource(R.string.cancel)) } })
				}
				if (speech.probeResult.isNotEmpty()) Text(speech.probeResult)
				if (speech.busy) CancelRunning(speech)
				AdvancedAiSettings(speech)
				AutoPanel(speech)
				if (speech.hasSavedConnection) OutlinedButton(enabled = !speech.busy, onClick = { speech.forgetConnection() }) { Text(stringResource(R.string.forget_connection)) }
				if (!speech.custom) {
					Box {
						OutlinedButton(onClick = { speech.loadModels(); menu = true }, enabled = !speech.busy) { Text(stringResource(R.string.refresh)) }
						DropdownMenu(expanded = menu && !speech.busy && speech.models.isNotEmpty(), onDismissRequest = { menu = false }) {
							speech.models.forEach { id ->
								DropdownMenuItem(text = { Text(id) }, onClick = { speech.model = id; menu = false })
							}
						}
					}
				}
				if (speech.error != 0) Text(if (speech.error == R.string.http_error) stringResource(speech.error, speech.httpStatus) else stringResource(speech.error))
			}
		}, confirmButton = { TextButton(onClick = { editing = false }) { Text(stringResource(R.string.done)) } })
}

/** Cancel for the running request. After a press it reads "Stopping…" until the work has really ended. */
@Composable
internal fun CancelRunning(speech: SpeechConnection) {
	OutlinedButton(enabled = !speech.stopping, onClick = speech::cancel) {
		Text(stringResource(if (speech.stopping) R.string.transcription_stopping else R.string.cancel))
	}
}

/** Progress, Cancel and the stopping note, shown next to the actions that start a transcription. */
@Composable
internal fun TranscriptionProgress(speech: SpeechConnection) {
	if (!speech.busy) return
	LinearProgressIndicator(Modifier.fillMaxWidth())
	CancelRunning(speech)
	if (speech.stopping) StatusNote(stringResource(R.string.transcription_stopping_hint))
}

/** A small secondary line under an action, indented to line up with the text of the TextButtons above it. */
@Composable
internal fun StatusNote(text: String, modifier: Modifier = Modifier) {
	Text(text, modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun TranscriptionRow(file: File, recordedAt: String, speech: SpeechConnection, local: LocalSummary, offline: OfflineSpeechModels, showText: Boolean = true) {
	var confirm by remember { mutableStateOf(false) }
	var offlineConfirm by remember { mutableStateOf(false) }
	var edit by remember { mutableStateOf(false) }
	val video = file.extension == "youtube"
	val link = if (video) produceState("", file) {
		value = withContext(Dispatchers.IO) {
			try { file.readText() } catch (_: IOException) { "" }
		}
	}.value else ""
	if (link.isNotEmpty()) Text(link)
	// Null until the first read, so Import doesn't flash up on a recording that already has a transcript.
	val loaded by produceState<SavedTranscript?>(null, file, speech.revision) {
		value = withContext(Dispatchers.IO) { loadSavedTranscript(file) }
	}
	val saved = loaded ?: SavedTranscript("")
	// Importing only makes sense while there is nothing to replace.
	if (loaded?.text?.isBlank() == true) ImportTranscript(file, speech)
	if (!video && offline.installed) OutlinedButton(enabled = !speech.busy && !offline.busy, onClick = {
		if (saved.text.isBlank()) speech.recognize(file, offline) else offlineConfirm = true
	}) { Text(stringResource(R.string.offline_asr)) }
	// Both ways to transcribe sit together, with their progress and Cancel right under them.
	val canSend = !speech.busy && if (video) !speech.custom && speech.key.isNotBlank() && link.isNotBlank() else speech.valid()
	OutlinedButton(onClick = { confirm = true }, enabled = canSend) { Text(stringResource(R.string.upload)) }
	TranscriptionProgress(speech)
	if (offlineConfirm) AlertDialog(onDismissRequest = { offlineConfirm = false }, text = { Text(stringResource(R.string.replace_transcript)) },
		confirmButton = { TextButton(onClick = { offlineConfirm = false; speech.recognize(file, offline) }) { Text(stringResource(R.string.offline_asr)) } },
		dismissButton = { TextButton(onClick = { offlineConfirm = false }) { Text(stringResource(R.string.cancel)) } })
	if (saved.text.isNotEmpty()) {
		OutlinedButton(enabled = !speech.busy, onClick = { edit = true }) { Text(stringResource(R.string.edit_transcript)) }
		if (edit) {
			var draft by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(saved.text) }
			AlertDialog(onDismissRequest = { edit = false }, title = { Text(stringResource(R.string.edit_transcript)) },
				text = { OutlinedTextField(draft, { draft = it }) },
				confirmButton = { TextButton(enabled = draft.isNotBlank() && !speech.busy, onClick = { speech.edit(file, draft); edit = false }) { Text(stringResource(R.string.done)) } },
				dismissButton = { TextButton(onClick = { edit = false }) { Text(stringResource(R.string.cancel)) } })
		}
		saved.receipt?.let { receipt ->
			// Receipt details are small secondary notes under Edit, not headings; the cost estimate reads first.
			receipt.estimateUsd?.let { Text(stringResource(R.string.cost_estimate, it), style = MaterialTheme.typography.bodyMedium) }
			StatusNote(stringResource(R.string.receipt_model, receipt.model))
			if (receipt.unusual.isNotBlank()) StatusNote(stringResource(R.string.ai_unusual, receipt.unusual))
			if (receipt.settings.isNotBlank()) StatusNote(receipt.settings)
			receipt.provider?.let { StatusNote(it) }
			receipt.requests?.let { StatusNote(stringResource(R.string.receipt_requests, it)) }
			receipt.totalTokens?.let { StatusNote(stringResource(R.string.receipt_tokens, it)) }
			val timing by produceState(emptyList<TimedText>(), file, saved.text) { value = withContext(Dispatchers.IO) { readTiming(file) } }
			val audioHours = timing.maxOfOrNull { it.end }?.div(3600.0)
			if (audioHours != null && audioHours > 0 && receipt.costUsd != null) StatusNote(stringResource(R.string.ai_hour_cost, receipt.costUsd.toDouble() / audioHours))
			val fee = receipt.costUsd?.let { stringResource(R.string.receipt_fee, it) } ?: stringResource(R.string.receipt_no_fee)
			StatusNote(stringResource(R.string.receipt_time, receipt.elapsedMs / 1000.0) + " · " + fee)
		}
		if (showText) SelectionContainer { Text(saved.text) }
		TranscriptDocuments(file, saved.text)
		SlackShare(file, saved.text)
		TranscriptHistory(file, saved.text, speech.revision, speech)
		TranscriptTools(file, saved.text, speech)
		TranscriptTimeline(file, speech.revision, speech)
		TranscriptChat(file, saved.text, speech)
		key(saved.text) { SummaryAction(local, file, saved.text) }
	}
	if (!confirm) return
	var videoModel by remember { mutableStateOf("google/gemini-2.5-flash") }
	var timestamps by remember { mutableStateOf(false) }
	AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(if (video) R.string.confirm_video else R.string.confirm)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(recordedAt, style = MaterialTheme.typography.titleMedium)
				if (video) {
					Text(link)
					Text(stringResource(R.string.video_disclose))
					OutlinedTextField(videoModel, { videoModel = it }, singleLine = true, label = { Text(stringResource(R.string.video_model)) })
				} else {
					Text(stringResource(R.string.disclose, speech.base, speech.model))
					if (speech.protocol == SpeechProtocol.Multipart) StudioToggle(label = stringResource(R.string.turn_timing), checked = timestamps, onCheckedChange = { timestamps = it })
				}
			}
		},
		confirmButton = {
			Button(enabled = canSend && (!video || videoModel.isNotBlank()), onClick = {
				confirm = false
				if (video) speech.youtube(file, link, videoModel.trim()) else speech.transcribe(file, timestamps)
			}) { Text(stringResource(R.string.upload)) }
		},
		dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}
