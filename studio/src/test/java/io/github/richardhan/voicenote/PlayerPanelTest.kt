package io.github.richardhan.voicenote

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerPanelTest {
	@Test fun skipStaysInsideTheRecording() {
		assertEquals(15_000L, skipTarget(5_000L, PLAYER_SKIP_MS, 60_000))
		assertEquals(0L, skipTarget(4_000L, -PLAYER_SKIP_MS, 60_000))
		assertEquals(60_000L, skipTarget(55_000L, PLAYER_SKIP_MS, 60_000))
		assertEquals(0L, skipTarget(3_000L, PLAYER_SKIP_MS, 0))
	}

	@Test fun swipeMovesOnePageAndStopsAtTheEnds() {
		assertEquals(RecordingPage.Transcript, swipedPage(RecordingPage.Audio, -200f, 100f))
		assertEquals(RecordingPage.Audio, swipedPage(RecordingPage.Transcript, 200f, 100f))
		assertEquals(RecordingPage.Audio, swipedPage(RecordingPage.Audio, 200f, 100f))
		assertEquals(RecordingPage.Ai, swipedPage(RecordingPage.Ai, -200f, 100f))
		assertEquals(RecordingPage.Transcript, swipedPage(RecordingPage.Transcript, -50f, 100f))
	}

	@Test fun mainTabsSwipeTheSameWay() {
		val tabs = listOf("record", "recordings", "settings")
		assertEquals("recordings", swipedEntry(tabs, "record", -200f, 100f))
		assertEquals("record", swipedEntry(tabs, "recordings", 200f, 100f))
		assertEquals("settings", swipedEntry(tabs, "settings", -200f, 100f))
		assertEquals("missing", swipedEntry(tabs, "missing", -200f, 100f))
	}
}
