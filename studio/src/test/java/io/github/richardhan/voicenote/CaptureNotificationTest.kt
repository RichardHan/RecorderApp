package io.github.richardhan.voicenote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureNotificationTest {
	@Test fun newRecordingsShowOnTheLockScreen() {
		assertFalse(HIDE_RECORDING_ON_LOCK_SCREEN_DEFAULT)
	}

	@Test fun publicVisibilityKeepsActionsOnASecureLockScreen() {
		assertEquals(1, recordingNotificationVisibility(false))
	}

	@Test fun hiddenRecordingsUseSecretVisibility() {
		assertEquals(-1, recordingNotificationVisibility(true))
	}

	@Test fun aSavedLockScreenChoiceIsKept() {
		assertEquals(HIDE_RECORDING_ON_LOCK_SCREEN_DEFAULT, hideRecordingOnLockScreen(null))
		assertTrue(hideRecordingOnLockScreen(true))
		assertFalse(hideRecordingOnLockScreen(false))
	}
}
