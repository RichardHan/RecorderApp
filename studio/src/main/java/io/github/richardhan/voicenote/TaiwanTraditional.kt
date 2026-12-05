package io.github.richardhan.voicenote

import openccjava.OpenCC

/**
 * Converts Simplified Chinese to Traditional Chinese with Taiwan phrasing
 * (OpenCC `s2twp`, for example 软件 → 軟體). Applied only to on-device ASR
 * output, once, at the decoder, so stored text, captions and exports stay consistent.
 */
internal object TaiwanTraditional {
	private val converter by lazy { OpenCC("s2twp") }

	fun convert(text: String): String {
		if (text.isEmpty()) return text
		synchronized(converter) { return converter.s2twp(text, false) }
	}
}

internal fun SpeechDecoder.withTaiwanTraditional(enabled: () -> Boolean): SpeechDecoder {
	val source = this
	return object : SpeechDecoder {
		override fun words(samples: FloatArray): String {
			val text = source.words(samples)
			return if (enabled()) TaiwanTraditional.convert(text) else text
		}
		override fun close() = source.close()
	}
}
