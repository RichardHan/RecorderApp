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

/** Settings for word-by-word live captions with translation: the user's Soniox key and three plain switches. */
@Composable
internal fun LiveStreamPanel() {
	val app = LocalContext.current.applicationContext as StudioApplication
	val stream = app.liveStream
	var open by remember { mutableStateOf(false) }
	var failed by remember { mutableStateOf(false) }
	OutlinedButton(onClick = { open = true }) {
		Text(stringResource(R.string.captions_stream) + " · " + stringResource(if (stream.ready) R.string.stream_on else R.string.stream_off))
	}
	if (!open) return
	// Switches take effect at once when a key is already saved; a new key waits for Save.
	fun keep() { if (stream.ready && !stream.changed) failed = runCatching { stream.save() }.isFailure }
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.captions_stream)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
				Text(stringResource(R.string.stream_intro))
				var reveal by remember { mutableStateOf(false) }
				OutlinedTextField(stream.key, { stream.key = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
					visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
					label = { Text(stringResource(R.string.stream_key)) })
				StudioToggle(label = stringResource(R.string.ai_show_key), checked = reveal, onCheckedChange = { reveal = it })
				StudioToggle(label = stringResource(R.string.stream_translate), checked = stream.translate,
					onCheckedChange = { stream.translate = it; keep() })
				StudioToggle(label = stringResource(R.string.stream_summary), checked = stream.summarize,
					detail = stringResource(R.string.stream_summary_hint), onCheckedChange = { stream.summarize = it; keep() })
				StudioToggle(label = stringResource(R.string.stream_always), checked = stream.alwaysOn,
					onCheckedChange = { stream.alwaysOn = it; keep() })
				Button(enabled = stream.key.isNotBlank() && (stream.changed || !stream.ready), onClick = { failed = runCatching { stream.save() }.isFailure }) {
					Text(stringResource(R.string.stream_save))
				}
				if (stream.ready && !stream.changed) Text(stringResource(R.string.stream_saved), color = MaterialTheme.colorScheme.primary)
				if (failed) Text(stringResource(R.string.connection_error), color = MaterialTheme.colorScheme.error)
				if (stream.saved) OutlinedButton(onClick = { failed = runCatching { stream.forget() }.isFailure }) { Text(stringResource(R.string.stream_remove)) }
			}
		}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}
