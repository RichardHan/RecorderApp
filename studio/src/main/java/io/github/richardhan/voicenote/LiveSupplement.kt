package io.github.richardhan.voicenote

/**
 * On-device lines kept on screen as provisional text for audio the cloud has not transcribed yet.
 * Times are seconds from the start of the recording, shared by the local and cloud readers.
 */
internal class ProvisionalCaptions {
	private data class Piece(val start: Double, val end: Double, val text: String)
	private val pieces = mutableListOf<Piece>()
	var coveredUntil = 0.0
		private set

	@Synchronized fun addLocal(start: Double, end: Double, text: String) {
		if (text.isNotBlank() && end > start && uncovered(start, end)) pieces += Piece(start, end, text.trim())
	}

	/** The cloud has returned (possibly empty) text for audio up to [end]; drop local lines it now covers. */
	@Synchronized fun cover(end: Double) {
		if (end <= coveredUntil) return
		coveredUntil = end
		pieces.removeAll { !uncovered(it.start, it.end) }
	}

	@Synchronized fun restart(at: Double) { pieces.clear(); coveredUntil = at }

	/** Newest provisional text, shortened from the front so the latest words stay visible. */
	@Synchronized fun display(maxChars: Int = 240): String {
		val text = pieces.joinToString(" ") { it.text }
		return if (text.length <= maxChars) text else "…" + text.takeLast(maxChars)
	}

	// A line stays provisional while more than half of its audio is still beyond the cloud's reach.
	private fun uncovered(start: Double, end: Double) = end - maxOf(start, coveredUntil) > (end - start) / 2
}

/** Cloud lines of one live session with their times; refinements land on a line only if it is still unchanged. */
internal class LiveTranscript {
	internal data class Line(val start: Double, val end: Double, val text: String)
	private val lines = mutableListOf<Line>()

	@Synchronized fun add(start: Double, end: Double, text: String): Int { lines += Line(start, end, text); return lines.lastIndex }
	@Synchronized fun text(index: Int) = lines[index].text
	@Synchronized fun previous(index: Int) = lines.getOrNull(index - 1)?.text.orEmpty()
	@Synchronized fun last() = lines.lastOrNull()?.text.orEmpty()
	@Synchronized fun isLast(index: Int) = index == lines.lastIndex
	@Synchronized fun isEmpty() = lines.isEmpty()
	@Synchronized fun snapshot() = lines.toList()
	@Synchronized fun replace(index: Int, expected: String, text: String): Boolean {
		if (lines.getOrNull(index)?.text != expected) return false
		lines[index] = lines[index].copy(text = text)
		return true
	}
}

internal const val REFINE_INSTRUCTION = "You tidy live speech-to-text output. The user message has the end of the previous segment, for context only, " +
	"and the current segment. Return only the current segment, with its sentence breaks and punctuation fixed where it joins the previous one " +
	"and with mixed Chinese and English spacing, casing and split English words fixed. Keep every word, number and language as written: " +
	"do not add, remove, translate, summarize or reorder content, do not repeat the previous segment, and do not add timestamps, speaker names or labels. " +
	"If unsure, return the current segment unchanged."

internal fun refineMaterial(previous: String, current: String) = buildString {
	if (previous.isNotBlank()) append("Previous segment (context only, do not return):\n").append(previous.takeLast(300)).append("\n\n")
	append("Current segment:\n").append(current)
}

private val timestamp = Regex("""\d{1,2}:\d{2}|\[\s*\d""")
private val speakerLabel = Regex("""(^|\n)\s*[^\s:：]{1,24}[:：]""")

/**
 * The refined text when it only re-punctuates, re-spaces or re-cases the original; otherwise the original.
 * Nothing is accepted that adds or drops content, introduces digits, timestamps or speaker labels, or is empty.
 */
internal fun acceptRefinement(original: String, reply: String?): String {
	val text = reply?.trim()?.removePrefix("```")?.removeSuffix("```")?.trim().orEmpty()
	if (text.isEmpty() || original.isBlank()) return original
	val before = content(original)
	val after = content(text)
	if (before.isEmpty() || after.length < before.length * 0.85 || after.length > before.length * 1.15) return original
	val have = before.groupingBy { it }.eachCount()
	val got = after.groupingBy { it }.eachCount()
	val shared = got.entries.sumOf { (c, n) -> minOf(n, have[c] ?: 0) }
	if (shared < before.length * 0.9 || shared < after.length * 0.9) return original
	if (got.any { (c, n) -> c.isDigit() && n > (have[c] ?: 0) }) return original
	if (timestamp.containsMatchIn(text) && !timestamp.containsMatchIn(original)) return original
	if (speakerLabel.containsMatchIn(text) && !speakerLabel.containsMatchIn(original)) return original
	return text
}

private fun content(text: String) = text.lowercase().filter(Char::isLetterOrDigit)

/** Refines one cloud line with [complete] (instruction-following text model). Returns the new text, or null if kept. */
internal fun refineLine(transcript: LiveTranscript, index: Int, complete: (String, String) -> String): String? {
	val original = transcript.text(index)
	val reply = try { complete(refineMaterial(transcript.previous(index), original), REFINE_INSTRUCTION) } catch (_: Exception) { return null }
	val merged = acceptRefinement(original, reply)
	return merged.takeIf { it != original && transcript.replace(index, original, it) }
}
