package io.github.richardhan.voicenote

import org.json.JSONArray

/**
 * Turns the token stream of a live transcription socket into caption lines.
 *
 * Final spoken tokens collect into the current line until the service marks the end of an utterance (`<end>`), or
 * until the line is long and reaches a sentence end. Non-final tokens are sent again with every response, so they
 * only ever form the muted text after the line. Translated tokens follow their spoken tokens in order but are not
 * aligned one to one, so the translation in progress belongs to the oldest line that has none yet; it closes on a
 * translation `<end>`, or once a newer line is waiting and the translation reaches a sentence end.
 */
internal class LiveStreamTokens(private val offsetSeconds: Double = 0.0) {
	internal data class Line(val text: String, val start: Double, val end: Double)
	/** New lines, closed translations, and [revised]: a better text for the newest line. */
	internal class Update(val lines: List<Line>, val translations: List<String>, val revised: String? = null)

	private val spoken = StringBuilder()
	private var start = -1.0
	private var end = 0.0
	private var spokenPending = ""
	private val translated = StringBuilder()
	private var translatedPending = ""
	/** Lines already handed out whose translation has not closed yet. */
	var waiting = 0
		private set

	/** Spoken text not yet part of a line: final words first, then the guess that may still change. */
	val partial get() = (spoken.toString() + spokenPending).trim()
	/** Translation in progress, for the oldest waiting line or, with none waiting, for [partial]. */
	val partialTranslation get() = (translated.toString() + translatedPending).trim()

	fun accept(tokens: JSONArray): Update {
		val lines = mutableListOf<Line>()
		val done = mutableListOf<String>()
		val guess = StringBuilder()
		val translatedGuess = StringBuilder()
		for (i in 0 until tokens.length()) {
			val token = tokens.optJSONObject(i) ?: continue
			val text = token.optString("text")
			val isTranslation = token.optString("translation_status") == "translation"
			val final = token.optBoolean("is_final")
			if (text == "<end>" || text == "<fin>") {
				if (!final) continue
				if (isTranslation) close(done) else commit(lines)
				continue
			}
			if (text.length > 2 && text.startsWith("<") && text.endsWith(">")) continue
			when {
				isTranslation -> if (final) translated.append(text) else translatedGuess.append(text)
				final -> {
					if (start < 0 && text.isNotBlank() && token.has("start_ms")) start = offsetSeconds + token.optLong("start_ms") / 1000.0
					if (token.has("end_ms")) end = offsetSeconds + token.optLong("end_ms") / 1000.0
					spoken.append(text)
					if (spoken.length > 240 && endsSentence(spoken)) commit(lines)
				}
				else -> guess.append(text)
			}
		}
		spokenPending = guess.toString()
		translatedPending = translatedGuess.toString()
		if (waiting >= 2 && endsSentence(translated)) close(done)
		// A translation that never closes should not hold every later line back.
		while (waiting >= 4) close(done)
		return Update(lines, done)
	}

	private var lastTurn = -1
	private var lastTurnText = ""

	/**
	 * A turn-based service sends the whole current text of a turn each time. It shows after the lines until the
	 * service ends the turn; a later copy of an ended turn (for example with punctuation added) revises its line.
	 */
	fun turn(order: Int, text: String, final: Boolean, startMs: Long, endMs: Long): Update {
		val clean = text.trim()
		if (order <= lastTurn) {
			if (order == lastTurn && final && clean.isNotEmpty() && clean != lastTurnText) {
				lastTurnText = clean
				return Update(emptyList(), emptyList(), clean)
			}
			return Update(emptyList(), emptyList())
		}
		if (!final) { spokenPending = clean; return Update(emptyList(), emptyList()) }
		spokenPending = ""
		lastTurn = order
		lastTurnText = clean
		if (clean.isEmpty()) return Update(emptyList(), emptyList())
		val begin = offsetSeconds + startMs / 1000.0
		return Update(listOf(Line(clean, begin, maxOf(begin, offsetSeconds + endMs / 1000.0))), emptyList())
	}

	/** At the end of the stream: the rest of the speech becomes a line, and waiting lines get what translation there is. */
	fun finish(): Update {
		val lines = mutableListOf<Line>()
		val done = mutableListOf<String>()
		spoken.append(spokenPending); spokenPending = ""
		translated.append(translatedPending); translatedPending = ""
		commit(lines)
		while (waiting > 0) close(done)
		return Update(lines, done)
	}

	private fun commit(lines: MutableList<Line>) {
		val text = spoken.toString().trim()
		spoken.clear()
		if (text.isNotEmpty()) {
			lines += Line(text, maxOf(start, offsetSeconds), maxOf(end, start, offsetSeconds))
			waiting++
		}
		start = -1.0
	}

	private fun close(done: MutableList<String>) {
		if (waiting == 0) return
		done += translated.toString().trim()
		translated.clear()
		waiting--
	}
}

private fun endsSentence(text: CharSequence): Boolean {
	val last = text.trimEnd().lastOrNull() ?: return false
	return last in ".?!。？！…"
}
