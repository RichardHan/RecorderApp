package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class LiveSupplementTest {
	@Test fun localLinesShowUntilTheCloudCoversTheirAudio() {
		val captions = ProvisionalCaptions()
		captions.addLocal(0.0, 8.0, "大家好")
		captions.addLocal(8.0, 16.0, "今天討論 roadmap")
		assertEquals("大家好 今天討論 roadmap", captions.display())
		captions.cover(8.0)
		assertEquals("今天討論 roadmap", captions.display())
		captions.cover(60.0)
		assertEquals("", captions.display())
	}

	@Test fun emptyCloudChunkStillReplacesCoveredLocalText() {
		val captions = ProvisionalCaptions()
		captions.addLocal(0.0, 8.0, "嗯")
		captions.cover(60.0)
		assertEquals("", captions.display())
	}

	@Test fun lineHalfCoveredOrMoreIsDropped() {
		val captions = ProvisionalCaptions()
		captions.addLocal(56.0, 64.0, "跨界 A")
		captions.addLocal(58.0, 66.0, "跨界 B")
		captions.cover(60.0)
		assertEquals("跨界 B", captions.display())
	}

	@Test fun localLinesAlreadyCoveredAreNeverShown() {
		val captions = ProvisionalCaptions()
		captions.cover(60.0)
		captions.addLocal(40.0, 48.0, "晚到的本機文字")
		captions.addLocal(60.0, 68.0, "新的")
		assertEquals("新的", captions.display())
	}

	@Test fun coverageNeverMovesBackward() {
		val captions = ProvisionalCaptions()
		captions.cover(120.0)
		captions.cover(60.0)
		assertEquals(120.0, captions.coveredUntil, 0.0)
	}

	@Test fun restartStartsCoverageWhereCloudJoined() {
		val captions = ProvisionalCaptions()
		captions.addLocal(0.0, 8.0, "舊")
		captions.restart(30.0)
		captions.addLocal(24.0, 32.0, "在雲端開始前")
		captions.addLocal(32.0, 40.0, "之後")
		assertEquals("之後", captions.display())
	}

	@Test fun blankLocalTextIsIgnored() {
		val captions = ProvisionalCaptions()
		captions.addLocal(0.0, 8.0, "  ")
		assertEquals("", captions.display())
	}

	@Test fun longProvisionalTextKeepsTheNewestWords() {
		val captions = ProvisionalCaptions()
		repeat(40) { captions.addLocal(it * 8.0, it * 8.0 + 8, "第${it}段") }
		val shown = captions.display(20)
		assertTrue(shown.startsWith("…"))
		assertTrue(shown.endsWith("第39段"))
	}

	@Test fun refinementThatOnlyFixesPunctuationAndSpacingIsAccepted() {
		val original = "我們下週要 review這個PR 然後 dead line是 週五"
		val reply = "我們下週要 review 這個 PR，然後 deadline 是週五。"
		assertEquals(reply, acceptRefinement(original, reply))
	}

	@Test fun refinementStripsCodeFences() {
		assertEquals("好的，我們開始。", acceptRefinement("好的 我們開始", "```\n好的，我們開始。\n```"))
	}

	@Test fun failedOrEmptyRefinementKeepsOriginal() {
		assertEquals("原文", acceptRefinement("原文", null))
		assertEquals("原文", acceptRefinement("原文", "   "))
	}

	@Test fun refinementThatAddsContentIsRejected() {
		val original = "我們下週要 review 這個 PR"
		assertEquals(original, acceptRefinement(original, "我們下週要 review 這個 PR，並且請 Alice 負責後續追蹤與測試報告"))
	}

	@Test fun refinementThatDropsContentIsRejected() {
		val original = "我們下週要 review 這個 PR 然後週五上線"
		assertEquals(original, acceptRefinement(original, "我們下週要 review"))
	}

	@Test fun refinementThatTranslatesIsRejected() {
		val original = "我們下週要 review 這個 PR"
		assertEquals(original, acceptRefinement(original, "We will review this PR next week"))
	}

	@Test fun refinementCannotInventNumbersTimestampsOrSpeakers() {
		val original = "預算大概是三百萬 我們再確認一次時程和細節"
		assertEquals(original, acceptRefinement(original, "預算大概是 300 萬，我們再確認一次時程和細節。"))
		assertEquals(original, acceptRefinement(original, "[00:12] 預算大概是三百萬，我們再確認一次時程和細節。"))
		assertEquals(original, acceptRefinement(original, "Richard：預算大概是三百萬，我們再確認一次時程和細節。"))
	}

	@Test fun refineLineReplacesOnlyTheTargetLineWithContext() {
		val transcript = LiveTranscript()
		transcript.add(0.0, 60.0, "第一段結束在這裡 我們接著")
		val index = transcript.add(60.0, 120.0, "討論 launch plan 和 QA 時程")
		var sent = ""
		val revised = refineLine(transcript, index) { material, instruction ->
			sent = material
			assertSame(REFINE_INSTRUCTION, instruction)
			"討論 launch plan 和 QA 時程。"
		}
		assertEquals("討論 launch plan 和 QA 時程。", revised)
		assertTrue(sent.contains("第一段結束在這裡"))
		assertTrue(sent.endsWith("討論 launch plan 和 QA 時程"))
		assertEquals("第一段結束在這裡 我們接著", transcript.text(0))
		assertEquals(listOf(0.0 to 60.0, 60.0 to 120.0), transcript.snapshot().map { it.start to it.end })
	}

	@Test fun refineLineKeepsOriginalWhenTheRequestFails() {
		val transcript = LiveTranscript()
		val index = transcript.add(0.0, 60.0, "原本的文字")
		assertNull(refineLine(transcript, index) { _, _ -> throw java.io.IOException("offline") })
		assertEquals("原本的文字", transcript.text(index))
	}

	@Test fun refineLineDoesNotOverwriteALineChangedMeanwhile() {
		val transcript = LiveTranscript()
		val index = transcript.add(0.0, 60.0, "原本 的文字")
		val revised = refineLine(transcript, index) { _, _ ->
			transcript.replace(index, "原本 的文字", "已校正的文字")
			"原本的文字。"
		}
		assertNull(revised)
		assertEquals("已校正的文字", transcript.text(index))
	}

	@Test fun firstSegmentIsSentWithoutContext() {
		val transcript = LiveTranscript()
		val index = transcript.add(0.0, 60.0, "開始")
		var sent = ""
		refineLine(transcript, index) { material, _ -> sent = material; "開始" }
		assertFalse(sent.contains("Previous segment"))
	}
}
