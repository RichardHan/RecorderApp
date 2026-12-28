package io.github.richardhan.voicenote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextRecordingOverridesTest {
	@Test fun followsTheDefaultsUntilSwitched() {
		val next = NextRecordingOverrides()
		assertFalse(next.cloud(false))
		assertTrue(next.cloud(true))
		assertTrue(next.liveReady(true))
		assertFalse(next.active)
	}

	@Test fun aSwitchAppliesOnceThenTheDefaultsReturn() {
		val next = NextRecordingOverrides()
		next.setCloud(true, default = false)
		next.setLiveReady(false, default = true)
		assertTrue(next.active)
		assertTrue(next.cloud(false))
		assertFalse(next.liveReady(true))
		next.consume()
		assertFalse(next.active)
		assertFalse(next.cloud(false))
		assertTrue(next.liveReady(true))
	}

	@Test fun switchingBackToTheDefaultStoresNothing() {
		val next = NextRecordingOverrides()
		next.setCloud(true, default = false)
		next.setCloud(false, default = false)
		assertNull(next.cloud)
		assertFalse(next.active)
		// A later change in Settings is then followed, as nothing overrides it.
		assertEquals(true, next.cloud(true))
	}

	@Test fun localCaptionsSwitchAppliesOnce() {
		val next = NextRecordingOverrides()
		assertTrue(next.local(true))
		next.setLocal(false, default = true)
		assertTrue(next.active)
		assertFalse(next.local(true))
		next.consume()
		assertNull(next.local)
		assertTrue(next.local(true))
	}
}
