package io.github.richardhan.voicenote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class OpenAiStreamTest {
	@Test fun resamplingMakesThreeSamplesForEveryTwo() {
		val resample = Resample16To24()
		var total = 0
		repeat(10) { total += resample.convert(ShortArray(1600) { 1000 }).size }
		assertEquals(24000.0, total.toDouble(), 3.0)
	}

	@Test fun resamplingInterpolatesBetweenSamples() {
		val out = Resample16To24().convert(shortArrayOf(0, 300, 600))
		assertEquals(listOf<Short>(0, 200, 400), out.take(3))
	}

	@Test fun aTurnClosesAfterSpeechAndAPause() {
		val turns = TurnDetector()
		val loud = ShortArray(1600) { if (it % 2 == 0) 4000 else -4000 }
		val quiet = ShortArray(1600)
		assertFalse(turns.add(quiet))
		repeat(5) { assertFalse(turns.add(loud)) }
		repeat(5) { assertFalse(turns.add(quiet)) }
		assertTrue(turns.add(quiet))
	}

	@Test fun longSilenceIsIdleAndNeverCommits() {
		val turns = TurnDetector()
		repeat(100) { assertFalse(turns.add(ShortArray(1600))) }
		assertTrue(turns.idle())
	}

	@Test fun itemsBecomeLinesInTheOrderTheyStarted() {
		val order = ItemOrder()
		order.delta("a", "Hello", 0)
		order.delta("b", "Second", 2000)
		var turns = order.completed("b", "Second one.", 3000)
		assertEquals("Hello Second one.", turns.single().text)
		assertFalse(turns.single().final)
		turns = order.completed("a", "Hello there.", 3100)
		assertEquals(listOf("Hello there.", "Second one."), turns.map { it.text })
		assertTrue(turns.all { it.final })
		assertEquals(listOf(0, 1), turns.map { it.order })
		assertFalse(order.pending)
	}

	@Test fun sessionUpdateAsksForTranscriptionOnly() {
		val update = openAiSessionUpdate(StreamConfig(StreamProvider.OpenAi, "k", true, listOf("Kubernetes")))
		val session = update.getJSONObject("session")
		assertEquals("transcription", session.getString("type"))
		val input = session.getJSONObject("audio").getJSONObject("input")
		assertEquals(24000, input.getJSONObject("format").getInt("rate"))
		assertEquals("gpt-live-transcribe", input.getJSONObject("transcription").getString("model"))
		assertTrue(input.isNull("turn_detection"))
	}

	@Test fun responseTextJoinsOutputText() {
		val reply = JSONObject("""{"output":[{"type":"reasoning"},{"type":"message","content":[{"type":"output_text","text":"大家好"}]}]}""")
		assertEquals("大家好", responseText(reply))
	}
}
