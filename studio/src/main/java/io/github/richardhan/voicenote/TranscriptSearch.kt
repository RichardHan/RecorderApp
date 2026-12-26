package io.github.richardhan.voicenote

import java.io.File
import java.io.FileNotFoundException

internal data class TranscriptHit(val recording: File, val excerpt: String, val matches: List<TranscriptMatch> = emptyList(), val total: Int = matches.size)

/**
 * One place where the query occurs in a transcript: a one-line excerpt around it, where the query sits inside that
 * excerpt (for highlighting), and when it is said in the audio if the transcript has segment times.
 */
internal data class TranscriptMatch(val offset: Int, val excerpt: String, val highlightStart: Int, val highlightLength: Int, val timeMs: Long?)

internal fun readTranscript(recording: File): String = try {
	transcriptFile(recording).readText()
} catch (_: FileNotFoundException) {
	""
}

internal fun findExcerpt(text: String, query: String): String? {
	if (query.isBlank()) return null
	val match = text.indexOf(query, ignoreCase = true)
	if (match < 0) return null
	return excerptAround(text, match, query.length).first
}

/** A one-line excerpt around [offset], and where the matched text starts inside it. */
private fun excerptAround(text: String, offset: Int, length: Int, before: Int = 45, after: Int = 70): Pair<String, Int> {
	val start = text.safeBoundary((offset - before).coerceAtLeast(0), forward = false)
	val end = text.safeBoundary((offset + length + after).coerceAtMost(text.length), forward = true)
	val prefix = if (start > 0) "…" else ""
	val suffix = if (end < text.length) "…" else ""
	return prefix + text.substring(start, end).replace('\n', ' ') + suffix to prefix.length + offset - start
}

// Never cut an emoji or other supplementary character in half.
private fun String.safeBoundary(index: Int, forward: Boolean): Int =
	if (index in 1 until length && this[index].isLowSurrogate() && this[index - 1].isHighSurrogate()) index + if (forward) 1 else -1 else index

/**
 * When the text at [offset] is said, in milliseconds, from the transcript's timed segments. Segments are located in
 * reading order, so a phrase that repeats maps to its own segment each time. Null when no segment covers the offset.
 */
internal fun segmentTimeAt(text: String, timed: List<TimedText>, offset: Int): Long? {
	var from = 0
	for (segment in timed) {
		if (segment.text.isEmpty()) continue
		val start = text.indexOf(segment.text, from)
		if (start < 0) continue
		val end = start + segment.text.length
		if (offset < start) return null
		if (offset < end) return (segment.start * 1000).toLong().coerceAtLeast(0L)
		from = end
	}
	return null
}

/** Every occurrence of [query] with its excerpt and time, the first [limit] only, in reading order. */
internal fun transcriptMatches(text: String, timed: List<TimedText>, query: String, limit: Int = Int.MAX_VALUE): List<TranscriptMatch> =
	transcriptMatchOffsets(text, query).take(limit).map { offset ->
		val (excerpt, highlight) = excerptAround(text, offset, query.length)
		TranscriptMatch(offset, excerpt, highlight, query.length, segmentTimeAt(text, timed, offset))
	}

internal fun transcriptMatchOffsets(text: String, query: String): List<Int> {
	if (query.isBlank()) return emptyList()
	return buildList {
		var offset = text.indexOf(query, ignoreCase = true)
		while (offset >= 0) {
			add(offset)
			offset = text.indexOf(query, startIndex = offset + query.length, ignoreCase = true)
		}
	}
}
