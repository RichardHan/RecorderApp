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
	StudioToggle(label = stringResource(R.string.ai_highlight_connection), checked = speech.followSpeechForHighlights, onCheckedChange = { speech.followSpeechForHighlights = it })
	StudioToggle(label = stringResource(R.string.ai_correction_destination, speech.textDestination), checked = speech.correctLive, onCheckedChange = { speech.correctLive = it })
	StudioToggle(label = stringResource(R.string.ai_compress), checked = speech.compressAudio, onCheckedChange = { speech.compressAudio = it })
	StudioToggle(label = stringResource(R.string.ai_warn), checked = speech.warnLength, onCheckedChange = { speech.warnLength = it })
	StudioToggle(label = stringResource(R.string.ai_retry_segments), checked = speech.retrySegments, onCheckedChange = { speech.retrySegments = it })
	StudioToggle(label = stringResource(R.string.ai_use_agenda), checked = speech.summaryNotes, onCheckedChange = { speech.summaryNotes = it })
	OutlinedTextField(speech.defaultSummary, { speech.defaultSummary = it }, label = { Text(stringResource(R.string.ai_custom_summary)) })
}
