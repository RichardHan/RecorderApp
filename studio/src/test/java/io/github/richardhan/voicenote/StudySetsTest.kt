package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class StudySetsTest {
	private val passages = listOf(
		MeetingPassage("期中考範圍是第一章到第四章。", 0L),
		MeetingPassage("光合作用把光能轉成化學能。", 6000L)
	)

	@Test fun quizKeepsValidQuestionsAndVerifiesQuotes() {
		val raw = """```json
			[{"question":"期中考考到哪一章？","choices":["第三章","第四章","第五章"],"answer":"第四章","source":1,"quote":"第一章到第四章"},
			 {"question":"答案不在選項裡","choices":["甲","乙"],"answer":"丙","source":1,"quote":"期中考"},
			 {"question":"光合作用做什麼？","choices":["轉成化學能","轉成熱能"],"answer":"轉成化學能","source":2,"quote":"不存在"}]
			```""".trimIndent()
		val quiz = parseStudySet(MeetingTool.Quiz, raw, passages) { it }
		assertEquals(listOf("期中考考到哪一章？", "光合作用做什麼？"), quiz.points.map { it.group })
		assertEquals("第四章", quiz.points[0].text)
		assertEquals(listOf("第三章", "第四章", "第五章"), quiz.points[0].choices)
		assertEquals(0, quiz.points[0].source)
		// A quote that is not in the passage is not kept as evidence.
		assertNull(quiz.points[1].source)
	}

	@Test fun cardsNeedFrontAndBack() {
		val raw = """[{"front":"光合作用","back":"把光能轉成化學能","source":2,"quote":"光能轉成化學能"},{"front":"","back":"沒有正面"}]"""
		val cards = parseStudySet(MeetingTool.Cards, raw, passages)
		assertEquals(1, cards.points.size)
		assertEquals("光合作用", cards.points.single().group)
		assertEquals("把光能轉成化學能", cards.points.single().text)
		assertEquals(1, cards.points.single().source)
	}

	@Test fun emptyArrayIsNothingButAllBrokenRowsFail() {
		assertTrue(parseStudySet(MeetingTool.Cards, "[]", passages).points.isEmpty())
		assertThrows(IllegalArgumentException::class.java) { parseStudySet(MeetingTool.Cards, """[{"front":"x"}]""", passages) }
	}

	@Test fun quizIsCapped() {
		val row = """{"question":"Q","choices":["a","b"],"answer":"a"}"""
		val raw = (1..20).joinToString(",", "[", "]") { row.replace("Q", "Q$it") }
		assertEquals(maxQuizQuestions, parseStudySet(MeetingTool.Quiz, raw, passages).points.size)
	}

	@Test fun shareTextListsChoicesThenAnswer() {
		val quiz = listOf(MeetingPoint("第四章", 0, "考到哪一章？", choices = listOf("第三章", "第四章")))
		assertEquals("生物課 · 小測驗\n\n1. 考到哪一章？\n  A. 第三章\n  B. 第四章\n答案：第四章",
			studyShareText("生物課 · 小測驗", MeetingTool.Quiz, quiz, "答案："))
		val cards = listOf(MeetingPoint("把光能轉成化學能", 1, "光合作用"))
		assertEquals("生物課\n\n1. 光合作用\n   把光能轉成化學能", studyShareText("生物課", MeetingTool.Cards, cards, "答案："))
	}

	@Test fun studySetsStayOutOfTheToolMenu() {
		assertEquals(listOf(MeetingTool.Quiz, MeetingTool.Cards), MeetingTool.entries.filter { it.isStudySet })
	}
}
