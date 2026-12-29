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
		var update = stream.accept(batch(spoken("Hello", start = 500, end = 750), spoken(" every", final = false)))
		assertTrue(update.lines.isEmpty())
		assertEquals("Hello every", stream.partial)
		update = stream.accept(batch(spoken(" everyone", start = 800, end = 1250), spoken("<end>")))
		assertEquals(listOf(LiveStreamTokens.Line("Hello everyone", 10.5, 11.25)), update.lines)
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
		val start = streamStartRequest(StreamConfig(StreamProvider.Soniox, "k", translate = true, terms = listOf("Kubernetes")))
		assertEquals("stt-rt-v6", start.getString("model"))
		assertEquals(16000, start.getInt("sample_rate"))
		assertEquals("zh", start.getJSONObject("translation").getString("target_language"))
		assertEquals("Kubernetes", start.getJSONObject("context").getJSONArray("terms").getString(0))
		assertFalse(start.has("api_key"))
		assertFalse(streamStartRequest(StreamConfig(StreamProvider.Soniox, "k", translate = false, terms = emptyList())).has("translation"))
	}

	@Test fun turnTextShowsUntilTheTurnEnds() {
		val stream = LiveStreamTokens(5.0)
		assertTrue(stream.turn(0, "My name", false, 0, 0).lines.isEmpty())
		assertEquals("My name", stream.partial)
		stream.turn(0, "My name is", false, 0, 0)
		assertEquals("My name is", stream.partial)
		val update = stream.turn(0, "my name is sonny", true, 1250, 4500)
		assertEquals(listOf(LiveStreamTokens.Line("my name is sonny", 6.25, 9.5)), update.lines)
		assertEquals("", stream.partial)
	}

	@Test fun formattedCopyOfAnEndedTurnRevisesItsLine() {
		val stream = LiveStreamTokens()
		stream.turn(0, "my name is sonny", true, 0, 1000)
		assertEquals("My name is Sonny.", stream.turn(0, "My name is Sonny.", true, 0, 1000).revised)
		assertNull(stream.turn(0, "My name is Sonny.", true, 0, 1000).revised)
		assertTrue(stream.turn(1, "Next", false, 0, 0).lines.isEmpty())
		assertEquals("Next", stream.partial)
	}

	@Test fun openRouterAddressCarriesModelAndAudioFormat() {
		val url = openRouterStreamUrl(StreamProvider.OpenRouterAssembly)
		assertTrue(url.startsWith("wss://openrouter.ai/api/alpha/realtime?"))
		assertTrue(url.contains("model=assemblyai%2Fassemblyai-stt-3-7-realtime") || url.contains("model=assemblyai/assemblyai-stt-3-7-realtime"))
		assertTrue(url.contains("sample_rate=16000"))
		assertTrue(url.contains("encoding=pcm_s16le"))
	}

	@Test fun scribeAddressAsksForPauseCommits() {
		val url = openRouterStreamUrl(StreamProvider.OpenRouterScribe)
		assertTrue(url.contains("scribe-v3-live"))
		assertTrue(url.contains("audio_format=pcm_16000"))
		assertTrue(url.contains("commit_strategy=vad"))
	}

	@Test fun geminiSetupAsksForInputTranscriptsOnly() {
		val setup = geminiSetup(StreamConfig(StreamProvider.Gemini, "k", true, listOf("Kubernetes"))).getJSONObject("setup")
		assertEquals("models/gemini-3.5-transcribe-live", setup.getString("model"))
		assertEquals("TEXT", setup.getJSONObject("generationConfig").getJSONArray("responseModalities").getString(0))
		assertEquals("Kubernetes", setup.getJSONObject("inputAudioTranscription").getJSONArray("customVocabulary").getString(0))
	}

	@Test fun translationRequestKeepsThePreviousLineAsContext() {
		assertEquals("Caption: Hello", captionToTranslate("Hello", ""))
		assertEquals("Previous: Hi\nCaption: Hello", captionToTranslate("Hello", "Hi"))
	}
}
