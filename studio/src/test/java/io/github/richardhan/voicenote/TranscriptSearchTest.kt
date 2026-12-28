package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TranscriptSearchTest {
	@get:Rule val temp = TemporaryFolder()

	@Test fun matchesWordsWithinCjkSentencesAndLiteralEnglishPunctuation() {
		val text = "核准年度預算。批准年度预算。見積書を確認。 BUDGET [v2.1] C++."
		for (query in listOf("預算", "预算", "見積", "budget", "[v2.1]", "C++")) {
			assertNotNull(query, findExcerpt(text, query))
		}
		assertNull(findExcerpt(text, ".*"))
		assertNull(findExcerpt(text, " "))
	}

	@Test fun excerptUsesFirstMatchInLongTranscript() {
		val text = "x".repeat(20_000) + "Target first line\nsecond line" + "y".repeat(200) + "Target again"
		val snippet = requireNotNull(findExcerpt(text, "target"))
		assertTrue(snippet.startsWith("…"))
		assertTrue(snippet.endsWith("…"))
		assertTrue(snippet.contains("Target first line second line"))
		assertFalse(snippet.contains("again"))
	}

	@Test fun readsCurrentSidecarAndHandlesDeletion() {
		val recording = temp.newFile("meeting.m4a")
		val sidecar = File(recording.parentFile, "meeting.txt")
		assertEquals("", readTranscript(recording))
		sidecar.writeText("old transcript")
		assertNotNull(findExcerpt(readTranscript(recording), "old"))
		sidecar.writeText("更新された内容")
		assertNull(findExcerpt(readTranscript(recording), "old"))
		assertNotNull(findExcerpt(readTranscript(recording), "内容"))
		assertTrue(sidecar.delete())
		assertEquals("", readTranscript(recording))
	}

	@Test fun findsEveryNonOverlappingLiteralOccurrenceInReadingOrder() {
		val text = "預算 ｜ BUDGET [v2.1] 🗓️ " + "段落".repeat(800) + "預算 budget [v2.1] 見積見積"
		for (word in listOf("預算", "budget", "[v2.1]", "見積")) {
			assertEquals(listOf(text.indexOf(word, ignoreCase = true), text.lastIndexOf(word, ignoreCase = true)),
				transcriptMatchOffsets(text, word))
		}
		assertEquals(listOf(0, 2), transcriptMatchOffsets("aaaaa", "aa"))
		assertTrue(transcriptMatchOffsets(text, " ").isEmpty())
		assertTrue(transcriptMatchOffsets(text, "absent").isEmpty())
	}

	@Test fun matchTimesFollowTheSegmentThatContainsEachOccurrence() {
		val timed = listOf(TimedText(0.0, 4.0, "大家好，今天談預算。"), TimedText(4.0, 9.5, "先看行銷。"), TimedText(62.25, 70.0, "最後確認預算。"))
		val text = timed.joinToString("\n") { it.text }
		val matches = transcriptMatches(text, timed, "預算")
		assertEquals(listOf(0L, 62_250L), matches.map { it.timeMs })
		assertEquals(2, matches.size)
		for (match in matches) {
			assertEquals("預算", match.excerpt.substring(match.highlightStart, match.highlightStart + match.highlightLength))
		}
		assertEquals(4_000L, segmentTimeAt(text, timed, text.indexOf("行銷")))
	}

	@Test fun matchesWithoutTimingStillListExcerptsAndRespectTheLimit() {
		val text = "Budget review. " + "filler ".repeat(40) + "budget again\nand BUDGET last"
		val matches = transcriptMatches(text, emptyList(), "budget", limit = 2)
		assertEquals(2, matches.size)
		assertTrue(matches.all { it.timeMs == null })
		assertEquals(transcriptMatchOffsets(text, "budget").take(2), matches.map { it.offset })
		val second = matches[1]
		assertTrue(second.excerpt.startsWith("…"))
		assertFalse(second.excerpt.contains('\n'))
		assertEquals("budget", second.excerpt.substring(second.highlightStart, second.highlightStart + second.highlightLength))
	}

	@Test fun textOutsideEveryTimedSegmentHasNoTime() {
		val timed = listOf(TimedText(1.0, 2.0, "segment one"))
		val text = "Notes header\nsegment one\ntrailing note"
		assertNull(segmentTimeAt(text, timed, text.indexOf("header")))
		assertEquals(1_000L, segmentTimeAt(text, timed, text.indexOf("one")))
		assertNull(segmentTimeAt(text, timed, text.indexOf("trailing")))
	}

	@Test fun excerptsNeverSplitAnEmoji() {
		val text = "🗓️".repeat(40) + "預算" + "🙂".repeat(60)
		val match = transcriptMatches(text, emptyList(), "預算").single()
		val body = match.excerpt.removePrefix("…").removeSuffix("…")
		assertFalse(body.first().isLowSurrogate())
		assertFalse(body.last().isHighSurrogate())
		assertEquals("預算", match.excerpt.substring(match.highlightStart, match.highlightStart + 2))
	}
}
