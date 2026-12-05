package io.github.richardhan.voicenote

import org.junit.Assert.*
import org.junit.Test

class TitleDisplayTest {
	private val original = "Recording-1205-1430"
	private val ai = "週會討論"

	@Test fun missingTitleKeepsTheOriginalNameInEveryMode() {
		for (mode in TitleDisplayMode.entries) {
			assertEquals(original, displayTitle(original, "", mode))
			assertEquals(original, displayTitle(original, "   ", mode))
		}
	}

	@Test fun replaceShowsOnlyTheStoredTitle() {
		assertEquals(ai, displayTitle(original, "  $ai  ", TitleDisplayMode.Replace))
	}

	@Test fun offIgnoresAStoredTitle() {
		assertEquals(original, displayTitle(original, ai, TitleDisplayMode.Off))
	}

	@Test fun appendJoinsTheOriginalNameAndTitle() {
		assertEquals("Recording-1205-1430 · 週會討論", displayTitle(original, ai, TitleDisplayMode.Append))
	}

	@Test fun appendDoesNotDuplicateAnExistingSuffix() {
		val combined = "Recording-1205-1430 · 週會討論"
		assertEquals(combined, displayTitle(combined, ai, TitleDisplayMode.Append))
		assertEquals(original, displayTitle(original, original, TitleDisplayMode.Append))
	}

	@Test fun unknownModePrefPreservesReplace() {
		assertEquals(TitleDisplayMode.Replace, parseTitleDisplayMode(null))
		assertEquals(TitleDisplayMode.Replace, parseTitleDisplayMode(""))
		assertEquals(TitleDisplayMode.Replace, parseTitleDisplayMode("unknown"))
		assertEquals(TitleDisplayMode.Off, parseTitleDisplayMode("off"))
		assertEquals(TitleDisplayMode.Append, parseTitleDisplayMode("append"))
		assertEquals(TitleDisplayMode.Replace, parseTitleDisplayMode("replace"))
	}

	@Test fun exportNamesKeepTheAppendSeparatorAndStripReservedCharacters() {
		assertEquals("Recording-1205-1430 · 週會討論", sanitizeExportName("Recording-1205-1430 · 週會討論"))
		assertEquals("Weekly_plan · 討論", sanitizeExportName("Weekly/plan · 討論"))
		assertEquals("a_b_c_d", sanitizeExportName("a\\b:c*d"))
		assertEquals("safe_name", sanitizeExportName("safe?name<>|\""))
		assertEquals("Recording", sanitizeExportName("///"))
		assertEquals("Recording", sanitizeExportName("..."))
		assertEquals("hidden", sanitizeExportName(".hidden"))
		assertEquals("a".repeat(160), sanitizeExportName("a".repeat(200)))
	}
}
