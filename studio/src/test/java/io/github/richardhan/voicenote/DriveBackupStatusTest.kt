package io.github.richardhan.voicenote

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveBackupStatusTest {
	@Test fun cellularPermissionAppliesOnlyToTheSelectedAudioRequest() {
		assertEquals(true, driveWaitsForUnmetered(true, false, false))
		assertEquals(false, driveWaitsForUnmetered(true, false, true))
		assertEquals(true, driveWaitsForUnmetered(true, true, true))
		assertEquals(false, driveWaitsForUnmetered(false, true, false))
	}

	@Test fun onlyActiveWorkLooksQueuedOrUploading() {
		assertEquals(R.string.drive_not_backed_up, driveAudioBackupStatus("pending", false, false, false, false))
		assertEquals(R.string.drive_pending, driveAudioBackupStatus("", false, true, false, false))
		assertEquals(R.string.drive_uploading, driveAudioBackupStatus("", true, false, false, false))
	}

	@Test fun connectionDoesNotImplyBackup() {
		assertEquals(R.string.drive_not_backed_up, driveAudioBackupStatus("", false, false, false, false))
		assertEquals(R.string.drive_done, driveAudioBackupStatus("done", false, false, true, false))
		assertEquals(R.string.drive_auth_error, driveAudioBackupStatus("auth", false, false, true, false))
	}

	@Test fun reportsFolderOrWorkerFailureWithoutClaimingUpload() {
		assertEquals(R.string.drive_folder_error, driveAudioBackupStatus("folder", false, false, false, true))
		assertEquals(R.string.drive_upload_failed, driveAudioBackupStatus("", false, false, false, true))
		assertEquals(R.string.drive_upload_failed, driveAudioBackupStatus("failed", false, false, false, false))
	}

	@Test fun libraryBadgesRequireAnActualWorkStateAndAudioReceipt() {
		fun state(status: String = "", running: Boolean = false, queued: Boolean = false,
			meteredBlock: Boolean = false, needsAuth: Boolean = false, failed: Boolean = false) =
			driveLibraryBackup(status, running, queued, meteredBlock, needsAuth, failed)

		assertEquals(DriveLibraryBackup.Unconfirmed, state(status = "pending", meteredBlock = true))
		assertEquals(DriveLibraryBackup.Queued, state(queued = true))
		assertEquals(DriveLibraryBackup.WaitingForUnmetered, state(queued = true, meteredBlock = true))
		assertEquals(DriveLibraryBackup.Uploading, state(running = true))
		assertEquals(DriveLibraryBackup.NeedsAuth, state(queued = true, needsAuth = true))
		assertEquals(DriveLibraryBackup.Failed, state(status = "folder"))
		assertEquals(DriveLibraryBackup.Failed, state(failed = true))
		assertEquals(DriveLibraryBackup.Confirmed, state(status = "done", needsAuth = true))
	}

	@Test fun timestampIsConfirmationTimeNotRecordingDateAndLegacyHasNoInventedTime() {
		assertEquals("90", driveAudioConfirmationTime("", "", recovered = false, nowMillis = 90))
		assertEquals("90", driveAudioConfirmationTime("pending", "", recovered = true, nowMillis = 90))
		assertEquals("90", driveAudioConfirmationTime("done", "90", recovered = true, nowMillis = 200))
		assertEquals("", driveAudioConfirmationTime("done", "", recovered = true, nowMillis = 200))
	}
}
