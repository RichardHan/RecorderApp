package io.github.richardhan.voicenote

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TranscriptionStopTest {
	@Test fun stopAbortsEveryOpenCallOnceAndRefusesNewOnes() {
		val signal = StopSignal()
		var first = 0
		var second = 0
		var closed = 0
		signal.onStop { first++ }
		signal.onStop { second++ }
		signal.onStop { closed++ }.close()
		signal.check()
		signal.stop()
		signal.stop()
		assertTrue(signal.stopped)
		assertEquals(1, first)
		assertEquals(1, second)
		assertEquals("A call that already finished is not aborted", 0, closed)
		assertThrows(CancellationException::class.java) { signal.onStop { } }
		assertThrows(CancellationException::class.java) { signal.check() }
	}

	@Test fun aFailingAbortDoesNotKeepTheOthersOpen() {
		val signal = StopSignal()
		var aborted = false
		signal.onStop { error("socket already closed") }
		signal.onStop { aborted = true }
		signal.stop()
		assertTrue(aborted)
	}

	@Test fun sourceTellsDeviceCloudAndLiveTranscriptsApart() {
		assertEquals(TranscriptSource(TranscriptOrigin.Device, "SenseVoice Small"),
			transcriptSource(TranscriptionReceipt("SenseVoice Small · offline", 7980, "0")))
		assertEquals(TranscriptSource(TranscriptOrigin.Cloud, "openai/whisper-large-v3-turbo", "openrouter.ai"),
			transcriptSource(TranscriptionReceipt("openai/whisper-large-v3-turbo", 1000, "0.01", provider = "openrouter.ai")))
		assertEquals(TranscriptSource(TranscriptOrigin.Cloud, "google/gemini-2.5-flash"),
			transcriptSource(TranscriptionReceipt("google/gemini-2.5-flash", 1000, null)))
		assertEquals(TranscriptSource(TranscriptOrigin.LiveDevice, "SenseVoice Small"),
			transcriptSource(TranscriptionReceipt("SenseVoice Small · live", 1000, "0")))
		assertEquals(TranscriptSource(TranscriptOrigin.LiveCloud, "speech"),
			transcriptSource(TranscriptionReceipt("speech · live", 1000, null)))
		assertEquals(TranscriptOrigin.Unknown, transcriptSource(null).origin)
	}
}
