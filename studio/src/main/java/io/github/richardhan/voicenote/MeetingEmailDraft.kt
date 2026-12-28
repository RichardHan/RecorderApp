package io.github.richardhan.voicenote

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

// Limit the handoff to ordinary explicit mailbox addresses, not display names or mailto parameters.
private val mailbox = Regex("[A-Za-z0-9_+%-]+(?:\\.[A-Za-z0-9_+%-]+)*@[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)+")
private const val MAX_DRAFT_URI_LENGTH = 128 * 1024

internal fun meetingEmailRecipients(input: String): List<String>? {
	if (input.any { it.isISOControl() }) return null
	val addresses = input.split(',').map(String::trim)
	return addresses.takeIf { list -> list.size <= 50 && list.all { it.length <= 254 && mailbox.matches(it) } }?.distinct()
}

internal fun meetingEmailDraftIntent(input: String, subject: String, body: String): Intent? {
	val recipients = meetingEmailRecipients(input) ?: return null
	if (body.isBlank() || body.length > MAX_DRAFT_URI_LENGTH) return null
	val safeSubject = subject.replace(Regex("[\\r\\n]+"), " ")
	val to = recipients.joinToString(",") { Uri.encode(it, "@") }
	val uri = "mailto:$to?subject=${Uri.encode(safeSubject)}&body=${Uri.encode(body)}"
	if (uri.length > MAX_DRAFT_URI_LENGTH) return null
	return Intent(Intent.ACTION_SENDTO, Uri.parse(uri))
}

@Composable
internal fun MeetingEmailDraftButton(subject: String, body: String) {
	val context = LocalContext.current
	var selectedBody by remember { mutableStateOf<String?>(null) }
	var selectedSubject by remember { mutableStateOf("") }
	OutlinedButton(enabled = body.isNotBlank(), onClick = { selectedSubject = subject; selectedBody = body }) {
		Text(stringResource(R.string.meeting_email_review))
	}
	val snapshot = selectedBody ?: return
	var recipients by remember { mutableStateOf("") }
	var error by remember { mutableIntStateOf(0) }
	val valid = meetingEmailRecipients(recipients) != null
	AlertDialog(
		onDismissRequest = { selectedBody = null },
		title = { Text(stringResource(R.string.meeting_email_review)) },
		text = {
			Column(Modifier.verticalScroll(rememberScrollState())) {
				Text(stringResource(R.string.meeting_email_manual))
				Text(selectedSubject)
				OutlinedTextField(
					value = recipients, onValueChange = { recipients = it; error = 0 },
					label = { Text(stringResource(R.string.meeting_email_to)) },
					singleLine = true, isError = recipients.isNotEmpty() && !valid
				)
				SelectionContainer { Text(snapshot) }
				if (error != 0) Text(stringResource(error))
			}
		},
		confirmButton = {
			TextButton(enabled = valid, onClick = {
				val draft = meetingEmailDraftIntent(recipients, selectedSubject, snapshot)
				if (draft == null) {
					error = R.string.meeting_email_too_long
				} else try {
					context.startActivity(draft)
					selectedBody = null
				} catch (_: ActivityNotFoundException) {
					error = R.string.meeting_email_no_app
				}
			}) { Text(stringResource(R.string.meeting_email_open)) }
		},
		dismissButton = { TextButton(onClick = { selectedBody = null }) { Text(stringResource(R.string.cancel)) } },
	)
}
