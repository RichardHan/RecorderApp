package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneOffset

class ReplacementControlsTest {
	@Test fun previousMonthSpansNewYearAndWeeksStartOnMonday() {
		val today = LocalDate.of(2026, 1, 1)
		assertTrue(DateFilter.LastMonth.accepts(today.minusDays(1), today))
		assertFalse(DateFilter.Month.accepts(today.minusDays(1), today))
		assertTrue(DateFilter.Week.accepts(today.minusDays(3), today))
		assertFalse(DateFilter.Week.accepts(today.minusDays(4), today))
	}
	@Test fun libraryOrderUsesDisplayNameAndNumericSizeAndDuration() {
		val a = LibraryEntry(File("1"), "Bravo", 1000L, 10, 90L)
		val b = LibraryEntry(File("2"), "alpha", 2000L, 100, 12L)
		fun sorted(key: LibraryOrder, asc: Boolean) = arrangeRecordings(listOf(a,b), key, asc, DateFilter.All)
		assertEquals(listOf(b.file,a.file), sorted(LibraryOrder.Name,true))
		assertEquals(listOf(a.file,b.file), sorted(LibraryOrder.Duration,false))
		assertEquals(listOf(b.file,a.file), sorted(LibraryOrder.Size,false))
		assertEquals(listOf(b.file,a.file), sorted(LibraryOrder.Date,false))
	}
	@Test fun slackRemovesIdentifiersWithoutMovingRetryBoundaries() {
		val body = "x".repeat(2790) + " alice@example.org +886 912 345 678"
		val masked = maskSlackText(body)
		assertEquals(body.length, masked.length)
		assertFalse(masked.contains("example"))
		assertFalse(masked.contains("912"))
	}
	@Test fun chatChecksTextAndRangeForEachReference() {
		val sources = listOf("Approve the budget on Friday", "工程師週二上線")
		assertEquals(listOf(1,2) to false, checkedChatSources("Approve Friday [1]。週二上線 [2]", sources))
		assertEquals(emptyList<Int>() to true, checkedChatSources("January costs [1] [99]", sources))
	}
}
