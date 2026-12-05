package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class TaiwanTraditionalTest {
	@Test fun convertsTaiwanPhrases() {
		assertEquals("軟體", TaiwanTraditional.convert("软件"))
		assertEquals("資訊", TaiwanTraditional.convert("信息"))
		assertEquals("影片", TaiwanTraditional.convert("视频"))
		assertEquals("網路", TaiwanTraditional.convert("网络"))
	}

	@Test fun keepsEnglishDigitsAndPunctuation() {
		assertEquals(
			"Please review 這個 PR 和 軟體 roadmap 123.",
			TaiwanTraditional.convert("Please review 这个 PR 和 软件 roadmap 123.")
		)
	}

	@Test fun leavesEmptyAndEnglishOnlyTextUnchanged() {
		assertEquals("", TaiwanTraditional.convert(""))
		assertEquals("Hello world 123!", TaiwanTraditional.convert("Hello world 123!"))
	}

	@Test fun isIdempotentOnAlreadyTraditionalText() {
		val once = TaiwanTraditional.convert("软件信息视频网络")
		assertEquals("軟體資訊影片網路", once)
		assertEquals(once, TaiwanTraditional.convert(once))
	}

	@Test fun doesNotAlterTimestampsOrSpeakerLabels() {
		assertEquals(
			"00:12:03 Speaker 1: 這是軟體資訊",
			TaiwanTraditional.convert("00:12:03 Speaker 1: 这是软件信息")
		)
	}

	@Test fun decoderWrapperConvertsOnlyWhenEnabled() {
		val source = object : SpeechDecoder {
			override fun words(samples: FloatArray) = "软件信息"
			override fun close() {}
		}
		var enabled = true
		val wrapped = source.withTaiwanTraditional { enabled }
		assertEquals("軟體資訊", wrapped.words(FloatArray(0)))
		enabled = false
		assertEquals("软件信息", wrapped.words(FloatArray(0)))
	}

	@Test fun decoderWrapperClosesTheSource() {
		var closed = false
		val source = object : SpeechDecoder {
			override fun words(samples: FloatArray) = "软件"
			override fun close() { closed = true }
		}
		source.withTaiwanTraditional { true }.close()
		assertTrue(closed)
	}
}
