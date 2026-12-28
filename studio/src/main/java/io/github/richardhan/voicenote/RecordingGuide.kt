package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource

@Composable
internal fun RecordingGuide() {
	var step by rememberSaveable { mutableIntStateOf(-1) }
	OutlinedButton(onClick = { step = 0 }) { Text(stringResource(R.string.capture_guide)) }
	if (step < 0) return
	val titles = listOf(R.string.record, R.string.library, R.string.meeting_workspace)
	val body = listOf(R.string.guide_microphone, R.string.get_started, R.string.meeting_empty)
	AlertDialog(onDismissRequest = { step = -1 }, title = { Text(stringResource(titles[step])) },
		text = { Column { Text(stringResource(body[step])) } },
		confirmButton = { TextButton(onClick = { step = if (step == titles.lastIndex) -1 else step + 1 }) {
			Text(stringResource(if (step == titles.lastIndex) R.string.done else R.string.guide_next))
		} }, dismissButton = { TextButton(onClick = { step = -1 }) { Text(stringResource(R.string.cancel)) } })
}
