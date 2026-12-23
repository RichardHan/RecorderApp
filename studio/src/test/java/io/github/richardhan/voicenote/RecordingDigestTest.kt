package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class RecordingDigestTest {
	private val passages = listOf(
		MeetingPassage("我們決定下週二上線新版本。", 0L),
		MeetingPassage("小明負責在週五前寫好測試報告。", 4000L)
	)

	@Test fun parsesHighlightsAndTodosAndVerifiesQuotes() {
		val raw = """```json
			{"highlights":[{"text":"下週二上線新版本","source":1,"quote":"下週二上線"}],
			 "todos":[{"text":"小明週五前寫測試報告","source":2,"quote":"不存在的引用"}]}
			```""".trimIndent()
		val digest = parseDigest(raw, passages, "重點和待辦")
		assertEquals(listOf("下週二上線新版本"), digest.highlights.points.map { it.text })
		assertEquals(0, digest.highlights.points.single().source)
		assertEquals("重點和待辦", digest.highlights.option)
		// A quote that is not in the passage is not kept as evidence.
		assertNull(digest.todos.points.single().source)
		assertEquals("", digest.todos.option)
	}

	@Test fun missingTodosMeansNone() {
		val digest = parseDigest("""{"highlights":[]}""", passages, "x")
		assertTrue(digest.highlights.points.isEmpty())
		assertTrue(digest.todos.points.isEmpty())
	}

	@Test fun shareTextListsHighlightsThenTodos() {
		assertEquals("週會\n\n重點\n• 下週二上線\n\n待辦\n☐ 寫測試報告",
			digestShareText("週會", "重點", listOf("下週二上線"), "待辦", listOf("寫測試報告")))
		assertEquals("週會\n\n重點\n• 下週二上線", digestShareText("週會", "重點", listOf("下週二上線"), "待辦", emptyList()))
	}

	@Test fun plainSummaryLinesDropMarkersAndBlanks() {
		assertEquals(listOf("標題", "第一點", "第二點"), plainSummaryLines("# 標題\n\n- 第一點\n• 第二點\n"))
	}
}
