package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import java.io.File

/**
 * Review material made from one recording, next to the highlights and to-dos: a short multiple-choice quiz
 * and a set of flip cards. Each is saved as the recording's Quiz or Cards result, so the AI backup and
 * transcript corrections treat it like any other result, and making it again replaces it.
 *
 * Storage: a quiz question keeps the question in group, the right answer in text and every choice in choices;
 * a card keeps its front in group and its back in text.
 */
internal const val maxQuizQuestions = 8
internal const val maxStudyCards = 12

internal fun studyInstruction(tool: MeetingTool, language: String) = when (tool) {
	MeetingTool.Quiz -> """Use the numbered passages as quoted evidence. Write up to $maxQuizQuestions multiple-choice questions that check understanding of the most important points, in the order they come up.
		Reply in $language.
		Return only a JSON array of objects, each with question, choices (3 or 4 short, distinct options), answer (exactly one of the choices, copied verbatim), source (one-based passage number) and quote (exact nonempty substring of that passage). Only ask about what the passages say. Do not invent facts, people, numbers or times. Return [] if nothing is worth asking.""".trimIndent()
	MeetingTool.Cards -> """Use the numbered passages as quoted evidence. Write up to $maxStudyCards review flashcards for the key terms, names, numbers and ideas, in the order they come up.
		Reply in $language.
		Return only a JSON array of objects, each with front (a short term or question), back (the answer in one or two sentences), source (one-based passage number) and quote (exact nonempty substring of that passage). Only use what the passages say. Do not invent facts, people, numbers or times. Return [] if nothing is worth reviewing.""".trimIndent()
	else -> error("Not a study set")
}

/** Keeps the rows that are complete; fails only when the reply is not a JSON array or every row is broken. */
internal fun parseStudySet(tool: MeetingTool, raw: String, passages: List<MeetingPassage>, shuffle: (List<String>) -> List<String> = { it.shuffled() }): MeetingOutput {
	require(tool.isStudySet)
	val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
	val rows = JSONArray(body)
	val limit = if (tool == MeetingTool.Quiz) maxQuizQuestions else maxStudyCards
	val points = (0 until rows.length()).mapNotNull { i ->
		val row = rows.optJSONObject(i) ?: return@mapNotNull null
		val index = row.optInt("source", 0) - 1
		val quote = row.optString("quote").trim()
		val verified = index.takeIf { it in passages.indices && quote.isNotEmpty() && passages[it].text.contains(quote) }
		val evidence = if (verified != null) quote else ""
		if (tool == MeetingTool.Quiz) {
			val question = row.optString("question").trim()
			val list = row.optJSONArray("choices") ?: return@mapNotNull null
			val choices = (0 until list.length()).map { list.optString(it).trim() }.filter(String::isNotEmpty).distinct()
			val answer = row.optString("answer").trim()
			if (question.isEmpty() || choices.size !in 2..5 || answer !in choices) null
			else MeetingPoint(answer, verified, question, evidence, choices = shuffle(choices))
		} else {
			val front = row.optString("front").trim()
			val back = row.optString("back").trim()
			if (front.isEmpty() || back.isEmpty()) null else MeetingPoint(back, verified, front, evidence)
		}
	}.take(limit)
	require(points.isNotEmpty() || rows.length() == 0)
	return MeetingOutput(points)
}

/** Sends the transcript once and saves the quiz or cards. Call on an IO dispatcher. */
internal suspend fun writeStudySet(file: File, transcript: String, tool: MeetingTool, complete: (String, String) -> String, language: String, mask: Boolean) {
	val passages = meetingPassages(file, transcript).map { if (mask) it.copy(text = maskIdentifiers(it.text)) else it }
	require(passages.isNotEmpty())
	val input = passages.mapIndexed { i, passage -> "[${i + 1}] ${passage.text}" }.joinToString("\n")
	val result = parseStudySet(tool, complete(input, studyInstruction(tool, language)), passages)
	kotlinx.coroutines.currentCoroutineContext().ensureActive()
	check(file.exists() && readTranscript(file) == transcript)
	MeetingNotes(file, transcript).save(tool, result)
}

/** Plain text for the share sheet. A quiz lists its choices and then the answer; a card is front, then back. */
internal fun studyShareText(title: String, tool: MeetingTool, points: List<MeetingPoint>, answerLabel: String) = buildString {
	appendLine(title)
	for ((i, point) in points.withIndex()) {
		appendLine()
		if (tool == MeetingTool.Quiz) {
			appendLine("${i + 1}. ${point.group}")
			for ((j, choice) in point.choices.withIndex()) appendLine("  ${'A' + j}. $choice")
			appendLine("$answerLabel${point.text}")
		} else {
			appendLine("${i + 1}. ${point.group}")
			appendLine("   ${point.text}")
		}
	}
}.trimEnd()

/** Questions with tappable choices; a tap shows right or wrong and the answer. Plays the passage when it has a time. */
@Composable
internal fun QuizView(file: File, points: List<MeetingPoint>, passages: List<MeetingPassage>, library: RecordingLibrary) {
	val picked = remember(points) { mutableStateMapOf<Int, String>() }
	val right = points.indices.count { picked[it] == points[it].text }
	if (picked.isNotEmpty()) Text(stringResource(R.string.study_score, right, picked.size, points.size),
		style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
	for ((i, point) in points.withIndex()) {
		HorizontalDivider()
		Text("${i + 1}. ${point.group}", style = MaterialTheme.typography.titleSmall)
		val choice = picked[i]
		for (option in point.choices) {
			val mark = when {
				choice == null -> ""
				option == point.text -> "✓ "
				option == choice -> "✗ "
				else -> ""
			}
			if (choice == null) OutlinedButton(onClick = { picked[i] = option }, Modifier.fillMaxWidth()) { Text(option, Modifier.fillMaxWidth()) }
			else if (option == point.text) FilledTonalButton(onClick = {}, Modifier.fillMaxWidth()) { Text(mark + option, Modifier.fillMaxWidth()) }
			else OutlinedButton(onClick = {}, Modifier.fillMaxWidth(), enabled = false) { Text(mark + option, Modifier.fillMaxWidth()) }
		}
		if (choice != null) {
			val correct = choice == point.text
			Text(if (correct) stringResource(R.string.study_right) else stringResource(R.string.study_wrong, point.text),
				color = if (correct) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
				style = MaterialTheme.typography.bodyMedium)
			StudySourceButton(file, point, passages, library)
		}
	}
	if (picked.isNotEmpty()) OutlinedButton(onClick = { picked.clear() }) { Text(stringResource(R.string.study_retry)) }
}

/** One card at a time: tap the card or Flip to see the back, then move to the next one. */
@Composable
internal fun CardsView(file: File, points: List<MeetingPoint>, passages: List<MeetingPassage>, library: RecordingLibrary) {
	var index by rememberSaveable(points.size) { mutableIntStateOf(0) }
	var flipped by remember(points, index) { mutableStateOf(false) }
	val point = points.getOrNull(index) ?: return
	Text(stringResource(R.string.study_card_count, index + 1, points.size), style = MaterialTheme.typography.labelLarge,
		color = MaterialTheme.colorScheme.primary)
	ElevatedCard(onClick = { flipped = !flipped }, modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
		colors = if (flipped) CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
			else CardDefaults.elevatedCardColors()) {
		Box(Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(20.dp), contentAlignment = Alignment.Center) {
			SelectionContainer {
				Text(if (flipped) point.text else point.group, textAlign = TextAlign.Center,
					style = if (flipped) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleLarge)
			}
		}
	}
	FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
		OutlinedButton(enabled = index > 0, onClick = { index-- }) { Text(stringResource(R.string.study_previous)) }
		FilledTonalButton(onClick = { flipped = !flipped }) { Text(stringResource(R.string.study_flip)) }
		OutlinedButton(enabled = index < points.lastIndex, onClick = { index++ }) { Text(stringResource(R.string.study_next)) }
	}
	if (flipped) StudySourceButton(file, point, passages, library)
}

@Composable
private fun StudySourceButton(file: File, point: MeetingPoint, passages: List<MeetingPassage>, library: RecordingLibrary) {
	val context = LocalContext.current
	val ms = point.source?.let(passages::getOrNull)?.ms ?: return
	OutlinedButton(enabled = library.started == 0L && file.extension in audioTypes, onClick = { context.playRecording(file, ms) }) {
		Text(stringResource(R.string.study_listen, formatClipTime(ms.toInt())))
	}
}
