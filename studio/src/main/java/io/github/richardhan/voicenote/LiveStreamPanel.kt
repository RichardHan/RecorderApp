package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Settings for word-by-word live captions with translation: which service listens, and plain switches. OpenRouter
 * services use the OpenRouter key already saved for transcription; Soniox needs the user's own key.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LiveStreamPanel(speech: SpeechConnection) {
	val app = LocalContext.current.applicationContext as StudioApplication
	val stream = app.liveStream
	var open by remember { mutableStateOf(false) }
	var failed by remember { mutableStateOf(false) }
	OutlinedButton(onClick = { open = true }) {
		Text(stringResource(R.string.captions_stream) + " · " + stringResource(if (stream.ready(speech)) R.string.stream_on else R.string.stream_off))
	}
	if (!open) return
	// Switches are kept at once; a typed key waits for Save.
	fun keep() { failed = runCatching { stream.save() }.isFailure }
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.captions_stream)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(stringResource(R.string.stream_intro))
				StudioToggle(label = stringResource(R.string.stream_use), checked = stream.enabled, onCheckedChange = { stream.enabled = it; keep() })
				Text(stringResource(R.string.stream_service), style = MaterialTheme.typography.titleSmall)
				FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
					for (choice in StreamProvider.entries) FilterChip(selected = stream.provider == choice,
						onClick = { failed = runCatching { stream.choose(choice) }.isFailure }, label = { Text(choice.label) })
				}
				if (stream.provider.openRouter) {
					val hasKey = speech.openRouterKey() != null
					Text(stringResource(if (hasKey) R.string.stream_openrouter_key else R.string.stream_needs_openrouter),
						color = if (hasKey) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
				} else {
					var reveal by remember { mutableStateOf(false) }
					OutlinedTextField(stream.key, { stream.key = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
						visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
						label = { Text(stringResource(R.string.stream_key, when (stream.provider) { StreamProvider.OpenAi -> "OpenAI"; StreamProvider.Gemini -> "Gemini"; else -> "Soniox" })) })
					StudioToggle(label = stringResource(R.string.ai_show_key), checked = reveal, onCheckedChange = { reveal = it })
					Button(enabled = stream.key.isNotBlank() && stream.keyChanged, onClick = { keep() }) { Text(stringResource(R.string.stream_save)) }
					if (stream.key.isNotBlank() && !stream.keyChanged) Text(stringResource(R.string.stream_saved), color = MaterialTheme.colorScheme.primary)
					if (stream.keyFor(speech) != null) OutlinedButton(onClick = { failed = runCatching { stream.forgetKey() }.isFailure }) {
						Text(stringResource(R.string.stream_remove))
					}
				}
				if (stream.savedKey(StreamProvider.OpenAi).isNotBlank()) {
					StudioToggle(label = stringResource(R.string.stream_text_openai), checked = stream.textViaOpenAi,
						onCheckedChange = { stream.textViaOpenAi = it; keep() })
					if (stream.textViaOpenAi) OutlinedTextField(stream.openAiTextModel, { stream.openAiTextModel = it; if (it.isNotBlank()) keep() },
						singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.stream_text_model)) })
				}
				StudioToggle(label = stringResource(R.string.stream_translate), checked = stream.translate,
					detail = if (stream.provider.nativeTranslation || stream.openAiText() != null) null else stringResource(R.string.stream_translate_hint),
					onCheckedChange = { stream.translate = it; keep() })
				StudioToggle(label = stringResource(R.string.stream_summary), checked = stream.summarize,
					detail = if (stream.openAiText() != null) null else stringResource(R.string.stream_summary_hint), onCheckedChange = { stream.summarize = it; keep() })
				StudioToggle(label = stringResource(R.string.stream_always), checked = stream.alwaysOn,
					onCheckedChange = { stream.alwaysOn = it; keep() })
				if (failed) Text(stringResource(R.string.connection_error), color = MaterialTheme.colorScheme.error)
			}
		}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}
