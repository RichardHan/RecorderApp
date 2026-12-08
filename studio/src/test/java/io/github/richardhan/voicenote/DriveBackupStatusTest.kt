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
}
