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
