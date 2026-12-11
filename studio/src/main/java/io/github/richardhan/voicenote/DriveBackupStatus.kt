package io.github.richardhan.voicenote

internal fun driveAudioBackupStatus(
	catalogStatus: String,
	running: Boolean,
	queued: Boolean,
	needsAuth: Boolean,
	failedWork: Boolean,
): Int = when {
	running -> R.string.drive_uploading
	queued -> R.string.drive_pending
	catalogStatus == "done" -> R.string.drive_done
	needsAuth -> R.string.drive_auth_error
	catalogStatus == "folder" -> R.string.drive_folder_error
	catalogStatus == "failed" || failedWork -> R.string.drive_upload_failed
	else -> R.string.drive_not_backed_up
}

internal fun audioDriveConfirmedAtField(audioStatusField: String) = "$audioStatusField/confirmedAt"

internal fun driveAudioConfirmationTime(
	previousStatus: String,
	previousTime: String,
	recovered: Boolean,
	nowMillis: Long,
): String = when {
	!recovered -> nowMillis.toString()
	previousStatus == "done" -> previousTime
	else -> nowMillis.toString()
}

internal enum class DriveLibraryBackup {
	Disconnected, Unconfirmed, Queued, WaitingForUnmetered, Uploading, Confirmed, NeedsAuth, Failed
}

internal fun driveLibraryBackup(
	catalogStatus: String,
	running: Boolean,
	queued: Boolean,
	blockedOnMeteredNetwork: Boolean,
	needsAuth: Boolean,
	failedWork: Boolean,
): DriveLibraryBackup = when {
	catalogStatus == "done" -> DriveLibraryBackup.Confirmed
	running -> DriveLibraryBackup.Uploading
	needsAuth -> DriveLibraryBackup.NeedsAuth
	blockedOnMeteredNetwork && queued -> DriveLibraryBackup.WaitingForUnmetered
	queued -> DriveLibraryBackup.Queued
	failedWork || catalogStatus in setOf("folder", "failed") -> DriveLibraryBackup.Failed
	else -> DriveLibraryBackup.Unconfirmed
}
