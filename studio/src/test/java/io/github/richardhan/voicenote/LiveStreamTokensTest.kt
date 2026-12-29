package io.github.richardhan.voicenote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LiveStreamTokensTest {
	private fun spoken(text: String, final: Boolean = true, start: Long = 0, end: Long = 0) =
		JSONObject().put("text", text).put("is_final", final).put("start_ms", start).put("end_ms", end).put("translation_status", "original")
	private fun translated(text: String, final: Boolean = true) =
		JSONObject().put("text", text).put("is_final", final).put("translation_status", "translation")
	private fun batch(vararg tokens: JSONObject) = JSONArray(tokens.toList())

	@Test fun finalWordsBecomeALineAtTheEndMarker() {
		val stream = LiveStreamTokens(10.0)
		var update = stream.accept(batch(spoken("Hello", start = 600, end = 760), spoken(" every", final = false)))
		assertTrue(update.lines.isEmpty())
		assertEquals("Hello every", stream.partial)
		update = stream.accept(batch(spoken(" everyone", start = 800, end = 1200), spoken("<end>")))
		assertEquals(listOf(LiveStreamTokens.Line("Hello everyone", 10.6, 11.2)), update.lines)
		assertEquals("", stream.partial)
		assertEquals(1, stream.waiting)
	}

	@Test fun nonFinalWordsAreReplacedByTheNextReply() {
		val stream = LiveStreamTokens()
		stream.accept(batch(spoken("We", final = false)))
		stream.accept(batch(spoken("We will", final = false)))
		assertEquals("We will", stream.partial)
	}

	@Test fun translationGoesToTheOldestLineWithoutOne() {
		val stream = LiveStreamTokens()
		stream.accept(batch(spoken("Hello everyone."), spoken("<end>")))
		stream.accept(batch(translated("大家"), translated("好", final = false)))
		assertEquals("大家好", stream.partialTranslation)
		val update = stream.accept(batch(translated("好。"), translated("<end>")))
		assertEquals(listOf("大家好。"), update.translations)
		assertEquals(0, stream.waiting)
	}

	@Test fun sentenceEndClosesATranslationOnceANewerLineWaits() {
		val stream = LiveStreamTokens()
		stream.accept(batch(spoken("First point."), spoken("<end>"), translated("第一點。")))
		assertEquals(1, stream.waiting)
		val update = stream.accept(batch(spoken("Second."), spoken("<end>")))
		assertEquals(listOf("第一點。"), update.translations)
		assertEquals(1, stream.waiting)
	}

	@Test fun finishFlushesWhatIsLeft() {
		val stream = LiveStreamTokens()
		stream.accept(batch(spoken("Thanks"), spoken(" all", final = false), translated("謝謝", final = false)))
		val update = stream.finish()
		assertEquals("Thanks all", update.lines.single().text)
		assertEquals(listOf("謝謝"), update.translations)
	}

	@Test fun startRequestAsksForEnglishAndChineseTranslation() {
		val start = streamStartRequest(StreamConfig("k", translate = true, terms = listOf("Kubernetes")))
		assertEquals(STREAM_MODEL, start.getString("model"))
		assertEquals(16000, start.getInt("sample_rate"))
		assertEquals("zh", start.getJSONObject("translation").getString("target_language"))
		assertEquals("Kubernetes", start.getJSONObject("context").getJSONArray("terms").getString(0))
		assertFalse(start.has("api_key"))
		assertFalse(streamStartRequest(StreamConfig("k", translate = false, terms = emptyList())).has("translation"))
	}
}
