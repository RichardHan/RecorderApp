package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class RecordingLabelsTest {
	@Test fun parsesFencedJsonAndCleansValues() {
		val raw = """```json
			{"title": "「週會：新版上線」\n第二行", "category": "會議", "tags": ["#小明", "上線, 時程", "小明", "", "測試", "多的"]}
			```""".trimIndent()
		val labels = parseLabels(raw)
		assertEquals("週會：新版上線", labels.title)
		assertEquals("會議", labels.category)
		// Duplicates, blanks and separators are removed, and at most three tags are kept.
		assertEquals(listOf("小明", "上線 時程", "測試"), labels.tags)
	}

	@Test fun toleratesTextAroundTheJson() {
		val labels = parseLabels("Here you go: {\"title\":\"Lunch plan\",\"category\":\"\",\"tags\":[]} Thanks")
		assertEquals("Lunch plan", labels.title)
		assertEquals("", labels.category)
		assertTrue(labels.tags.isEmpty())
	}

	@Test(expected = IllegalArgumentException::class) fun rejectsNonJson() {
		parseLabels("no json here")
	}

	@Test fun onlyFillsEmptyFields() {
		val labels = RecordingLabels("AI 標題", "會議", listOf("專案A", "預算"))
		assertEquals(listOf("category" to "會議", "tags" to "專案A,預算"), labelUpdates("我取的名字", "", "", labels))
		assertTrue(labelUpdates("名字", "分類", "已有", labels).isEmpty())
		assertEquals(listOf("title" to "AI 標題"), labelUpdates("", "分類", "已有", labels.copy(category = "", tags = emptyList())))
	}

	@Test fun tagsRoundTrip() {
		assertEquals(listOf("專案A", "預算"), splitTags("專案A, #預算，專案A,"))
		assertEquals("專案A,預算", joinTags(listOf("專案A", " 預算 ", "專案A")))
		assertTrue(splitTags("").isEmpty())
	}

	@Test fun instructionOffersKnownCategories() {
		val text = labelInstruction(listOf("工作", "", "家庭"))
		assertTrue(text.contains("家庭 | 工作") || text.contains("工作 | 家庭"))
		assertTrue(labelInstruction(emptyList()).contains("Make up one short category"))
	}

	@Test fun inputIsCappedAndMasked() {
		assertEquals(8000, labelInput("字".repeat(9000), false).length)
		assertFalse(labelInput("call me at someone@example.com", true).contains("someone@example.com"))
	}
}
