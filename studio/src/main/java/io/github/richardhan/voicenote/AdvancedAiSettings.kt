package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions

@Composable
internal fun SecondsField(label: Int, value: Int, range: IntRange, update: (Int) -> Unit) {
	var draft by remember { mutableStateOf(value.toString()) }
	OutlinedTextField(draft, { draft = it; it.toIntOrNull()?.takeIf(range::contains)?.let(update) },
		label = { Text(stringResource(label) + " (${range.first}–${range.last} s)") }, singleLine = true,
		isError = draft.toIntOrNull()?.let(range::contains) != true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
internal fun AdvancedAiSettings(speech: SpeechConnection) {
	var open by remember { mutableStateOf(false) }
	OutlinedButton(onClick = { open = !open }) { Text(stringResource(R.string.ai_advanced)) }
	if (!open) return
	SecondsField(R.string.ai_live_interval, speech.liveSeconds, 15..600) { speech.liveSeconds = it }
	SecondsField(R.string.ai_overlap, speech.overlapSeconds, 0..5) { speech.overlapSeconds = it }
	SecondsField(R.string.meeting_live_highlights, speech.highlightSeconds, 15..600) { speech.highlightSeconds = it }
	SecondsField(R.string.ai_first, speech.firstHighlightSeconds, 0..1800) { speech.firstHighlightSeconds = it }
	OutlinedTextField(speech.highlightPrompt, { speech.highlightPrompt = it }, label = { Text(stringResource(R.string.ai_highlight_prompt)) })
	if (speech.highlightPrompt.isNotEmpty()) OutlinedButton(onClick = { speech.highlightPrompt = "" }) { Text(stringResource(R.string.ai_restore_prompt)) }
	StudioToggle(label = stringResource(R.string.ai_highlight_connection), checked = speech.followSpeechForHighlights, onCheckedChange = { speech.followSpeechForHighlights = it })
	StudioToggle(label = stringResource(R.string.ai_cloud_first), checked = speech.cloudFirst, onCheckedChange = { speech.cloudFirst = it })
	StudioToggle(label = stringResource(R.string.ai_cloud_default), checked = speech.defaultCloud, onCheckedChange = { speech.defaultCloud = it })
	StudioToggle(label = stringResource(R.string.ai_correction_destination, speech.textDestination), checked = speech.correctLive, onCheckedChange = { speech.correctLive = it })
	StudioToggle(label = stringResource(R.string.ai_offline_supplement), checked = speech.offlineSupplement, onCheckedChange = { speech.offlineSupplement = it })
	StudioToggle(label = stringResource(R.string.ai_refine_boundaries, speech.textDestination), checked = speech.refineBoundaries, onCheckedChange = { speech.refineBoundaries = it })
	StudioToggle(label = stringResource(R.string.ai_provisional_highlights), checked = speech.provisionalHighlights, onCheckedChange = { speech.provisionalHighlights = it })
	StudioToggle(label = stringResource(R.string.ai_compress), checked = speech.compressAudio, onCheckedChange = { speech.compressAudio = it })
	StudioToggle(label = stringResource(R.string.ai_warn), checked = speech.warnLength, onCheckedChange = { speech.warnLength = it })
	StudioToggle(label = stringResource(R.string.ai_retry_segments), checked = speech.retrySegments, onCheckedChange = { speech.retrySegments = it })
	StudioToggle(label = stringResource(R.string.ai_use_agenda), checked = speech.summaryNotes, onCheckedChange = { speech.summaryNotes = it })
	OutlinedTextField(speech.defaultSummary, { speech.defaultSummary = it }, label = { Text(stringResource(R.string.ai_custom_summary)) })
}
