package io.github.richardhan.voicenote

import android.content.Intent
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Highlights and to-dos for one recording, made in a single request once the transcript exists.
 * They are saved as the recording's Summary and Actions results, so the AI tools, the AI backup and the
 * transcript-correction rules treat them like any other result, and a new run replaces them.
 */
internal data class RecordingDigest(val highlights: MeetingOutput, val todos: MeetingOutput)

internal fun digestInstruction(language: String) =
	"""Use the numbered passages as quoted evidence. Write the highlights: the important points of the recording, one per item.
		Then write the to-dos: concrete follow-up actions that were agreed or clearly assigned. Include owners and due dates only when stated.
		Reply in $language.
		Return only a JSON object with two arrays, "highlights" and "todos". Each array holds objects with text, source (one-based passage number) and quote (exact nonempty substring of that passage). Do not invent source text, people, decisions or times. Use an empty array when nothing qualifies.""".trimIndent()

internal fun parseDigest(raw: String, passages: List<MeetingPassage>, label: String): RecordingDigest {
	val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
	val doc = JSONObject(body)
	fun part(key: String, tool: MeetingTool, option: String) =
		parseMeetingOutput(tool, doc.optJSONArray(key)?.toString() ?: "[]", passages, option)
	return RecordingDigest(part("highlights", MeetingTool.Summary, label), part("todos", MeetingTool.Actions, ""))
}

/** Plain text for the Android share sheet: title, then highlights as bullets and to-dos as boxes. */
internal fun digestShareText(title: String, highlightsLabel: String, highlights: List<String>, todosLabel: String, todos: List<String>) = buildString {
	appendLine(title)
	if (highlights.isNotEmpty()) {
		appendLine()
		appendLine(highlightsLabel)
		for (line in highlights) appendLine("• $line")
	}
	if (todos.isNotEmpty()) {
		appendLine()
		appendLine(todosLabel)
		for (line in todos) appendLine("☐ $line")
	}
}.trimEnd()

/** Lines of a plain-text summary (the older automatic summary), without list markers. */
internal fun plainSummaryLines(text: String) = text.lines()
	.map { it.trim().trimStart('#', '-', '*', '•', ' ').trim() }
	.filter(String::isNotBlank)

internal fun hasDigest(file: File, transcript: String): Boolean {
	val notes = MeetingNotes(file, transcript)
	return notes.read(MeetingTool.Summary) != null || notes.read(MeetingTool.Actions) != null
}

/** Sends the transcript once and saves the result. Call on an IO dispatcher. */
internal suspend fun writeDigest(file: File, transcript: String, complete: (String, String) -> String, language: String, mask: Boolean, label: String) {
	val passages = meetingPassages(file, transcript).map { if (mask) it.copy(text = maskIdentifiers(it.text)) else it }
	require(passages.isNotEmpty())
	val input = passages.mapIndexed { i, passage -> "[${i + 1}] ${passage.text}" }.joinToString("\n")
	val digest = parseDigest(complete(input, digestInstruction(language)), passages, label)
	kotlinx.coroutines.currentCoroutineContext().ensureActive()
	check(file.exists() && readTranscript(file) == transcript)
	val notes = MeetingNotes(file, transcript)
	notes.save(MeetingTool.Summary, digest.highlights)
	notes.save(MeetingTool.Actions, digest.todos)
}

/** Top of the AI page: highlights and to-dos, with generate again and one-tap share. */
@Composable
internal fun RecordingDigestCard(file: File, transcript: String, speech: SpeechConnection, library: RecordingLibrary) {
	val context = LocalContext.current
	val language = androidx.compose.ui.platform.LocalConfiguration.current.locales[0].toLanguageTag()
	val label = stringResource(R.string.digest_title)
	val notes = remember(file, transcript) { MeetingNotes(file, transcript) }
	val content by produceState<Pair<List<String>, List<String>>?>(null, notes, speech.revision, library.transcriptRevision) {
		value = withContext(Dispatchers.IO) {
			val highlights = notes.read(MeetingTool.Summary)?.points?.map { it.text }
				?: plainSummaryLines(summaryFile(file, transcript).takeIf(File::isFile)?.readText().orEmpty())
			val todos = notes.read(MeetingTool.Actions)?.points?.map { it.text }.orEmpty()
			highlights to todos
		}
	}
	var confirm by rememberSaveable { mutableStateOf(false) }
	var mask by rememberSaveable { mutableStateOf(false) }
	var generating by remember { mutableStateOf(false) }
	LaunchedEffect(speech.busy) { if (!speech.busy) generating = false }
	val (highlights, todos) = content ?: (emptyList<String>() to emptyList())
	val empty = highlights.isEmpty() && todos.isEmpty()
	StudioSection(R.string.digest_title) {
		if (content != null && empty) {
			Text(stringResource(if (library.catalog.value(file, "quickAi") == "off") R.string.digest_ai_was_off else R.string.digest_empty),
				style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
		}
		if (highlights.isNotEmpty()) {
			Text(stringResource(R.string.digest_highlights), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
			SelectionContainer { Column { for (line in highlights) Text("• $line") } }
		}
		if (todos.isNotEmpty()) {
			Text(stringResource(R.string.digest_todos), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
			SelectionContainer { Column { for (line in todos) Text("☐ $line") } }
		} else if (highlights.isNotEmpty()) {
			Text(stringResource(R.string.digest_no_todos), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
		}
		if (generating && speech.busy) LinearProgressIndicator()
		if (!speech.canAnalyze()) Text(stringResource(R.string.meeting_needs_connection), style = MaterialTheme.typography.bodySmall)
		val shareTitle = library.catalog.title(file)
		val highlightsLabel = stringResource(R.string.digest_highlights)
		val todosLabel = stringResource(R.string.digest_todos)
		val chooserTitle = stringResource(R.string.digest_share)
		FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
			FilledTonalButton(enabled = speech.canAnalyze() && !speech.busy && transcript.isNotBlank(), onClick = { confirm = true }) {
				Text(stringResource(if (empty) R.string.digest_generate else R.string.digest_regenerate))
			}
			OutlinedButton(enabled = !empty, onClick = {
				val send = Intent(Intent.ACTION_SEND).setType("text/plain")
					.putExtra(Intent.EXTRA_SUBJECT, shareTitle)
					.putExtra(Intent.EXTRA_TEXT, digestShareText(shareTitle, highlightsLabel, highlights, todosLabel, todos))
				context.startActivity(Intent.createChooser(send, chooserTitle))
			}) { Text(chooserTitle) }
		}
	}
	if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(label) }, text = {
		Column {
			Text(stringResource(R.string.meeting_disclose, speech.textDestination, speech.chatModel))
			if (!empty) Text(stringResource(R.string.digest_replaces))
			StudioToggle(label = stringResource(R.string.mask_contacts), checked = mask, onCheckedChange = { mask = it })
		}
	}, confirmButton = { TextButton(onClick = {
		confirm = false
		generating = true
		speech.generateDigest(file, transcript, language, mask, label)
	}) { Text(stringResource(R.string.meeting_generate)) } },
		dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}
