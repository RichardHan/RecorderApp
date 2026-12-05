package io.github.richardhan.voicenote

import android.util.Log
import com.google.android.gms.common.api.ApiException

internal const val DRIVE_AUTH_LOG_TAG = "StudioDrive"
// android.app.Activity result codes, so mapping tests need no Android runtime.
internal const val DRIVE_AUTH_RESULT_OK = -1
internal const val DRIVE_AUTH_RESULT_CANCELED = 0

// com.google.android.gms.common.api.CommonStatusCodes and GoogleSignInStatusCodes.
internal const val DRIVE_AUTH_SERVICE_MISSING = 1
internal const val DRIVE_AUTH_SERVICE_UPDATE_REQUIRED = 2
internal const val DRIVE_AUTH_SERVICE_DISABLED = 3
internal const val DRIVE_AUTH_SIGN_IN_REQUIRED = 4
internal const val DRIVE_AUTH_INVALID_ACCOUNT = 5
internal const val DRIVE_AUTH_NETWORK_ERROR = 7
internal const val DRIVE_AUTH_SERVICE_INVALID = 9
internal const val DRIVE_AUTH_DEVELOPER_ERROR = 10
internal const val DRIVE_AUTH_CANCELED = 16
internal const val DRIVE_AUTH_API_NOT_CONNECTED = 17
internal const val DRIVE_AUTH_TIMEOUT = 15
internal const val DRIVE_AUTH_SIGN_IN_CANCELLED = 12501

internal data class DriveAuthNotice(val message: Int, val statusLabel: String? = null)

internal fun driveAuthDetail(message: String?): String? {
	if (message.isNullOrBlank()) return null
	return if ("access_denied" in message.lowercase()) "access_denied" else null
}

internal fun driveAuthStatusLabel(statusCode: Int?, detail: String? = null): String? {
	val parts = listOfNotNull(statusCode?.toString(), detail?.takeIf { it.isNotBlank() })
	return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

internal fun driveAuthStatusCode(cause: Throwable?): Int? {
	var current = cause
	while (current != null) {
		if (current is ApiException) return current.statusCode
		current = current.cause
	}
	return null
}

internal fun logDriveAuthFailure(cause: Throwable? = null, statusCode: Int? = null) {
	val code = statusCode ?: driveAuthStatusCode(cause)
	Log.w(DRIVE_AUTH_LOG_TAG, "authorization failed status=${code ?: "unknown"} type=${cause?.javaClass?.simpleName ?: "none"}")
}

internal fun driveAuthNotice(statusCode: Int?, detail: String? = null, cancelled: Boolean = false): DriveAuthNotice {
	val denied = detail == "access_denied"
	val message = when {
		denied -> R.string.drive_auth_denied
		statusCode == DRIVE_AUTH_DEVELOPER_ERROR -> R.string.drive_auth_developer
		statusCode == DRIVE_AUTH_SIGN_IN_REQUIRED -> R.string.drive_auth_sign_in
		statusCode == DRIVE_AUTH_INVALID_ACCOUNT -> R.string.drive_auth_account
		statusCode == DRIVE_AUTH_NETWORK_ERROR -> R.string.drive_auth_network
		statusCode == DRIVE_AUTH_TIMEOUT -> R.string.drive_auth_timeout
		statusCode in setOf(DRIVE_AUTH_SERVICE_MISSING, DRIVE_AUTH_SERVICE_UPDATE_REQUIRED, DRIVE_AUTH_SERVICE_DISABLED, DRIVE_AUTH_SERVICE_INVALID, DRIVE_AUTH_API_NOT_CONNECTED) ->
			R.string.drive_auth_play_services
		cancelled || statusCode == DRIVE_AUTH_CANCELED || statusCode == DRIVE_AUTH_SIGN_IN_CANCELLED -> R.string.drive_check_cancelled
		else -> R.string.drive_check_failed
	}
	val label = if (message == R.string.drive_check_cancelled && statusCode == null) null
	else driveAuthStatusLabel(statusCode, detail)
	return DriveAuthNotice(message, label)
}

internal fun driveAuthNotice(cause: Throwable?, cancelled: Boolean = false) =
	driveAuthNotice(driveAuthStatusCode(cause), driveAuthDetail(cause?.message), cancelled)

private val driveAuthFailureCodes = setOf(
	DRIVE_AUTH_DEVELOPER_ERROR, DRIVE_AUTH_SIGN_IN_REQUIRED, DRIVE_AUTH_INVALID_ACCOUNT,
	DRIVE_AUTH_NETWORK_ERROR, DRIVE_AUTH_TIMEOUT, DRIVE_AUTH_SERVICE_MISSING,
	DRIVE_AUTH_SERVICE_UPDATE_REQUIRED, DRIVE_AUTH_SERVICE_DISABLED, DRIVE_AUTH_SERVICE_INVALID,
	DRIVE_AUTH_API_NOT_CONNECTED,
)
private val driveAuthCancelCodes = setOf(DRIVE_AUTH_CANCELED, DRIVE_AUTH_SIGN_IN_CANCELLED)

internal fun noticeForAuthorizationActivity(
	resultCode: Int,
	statusCode: Int? = null,
	detail: String? = null,
	accessToken: String? = null,
): DriveAuthNotice? {
	val hasError = statusCode != null || !detail.isNullOrBlank()
	if (!accessToken.isNullOrBlank() && !hasError) return null
	val userCancelled = resultCode == DRIVE_AUTH_RESULT_CANCELED &&
		statusCode !in driveAuthFailureCodes &&
		detail != "access_denied" &&
		(statusCode == null || statusCode in driveAuthCancelCodes)
	if (userCancelled && accessToken.isNullOrBlank()) return driveAuthNotice(statusCode, detail, cancelled = true)
	return driveAuthNotice(statusCode, detail, cancelled = false)
}

internal data class DriveAuthorizationRead(val accessToken: String? = null, val statusCode: Int? = null, val detail: String? = null, val cause: Throwable? = null)

internal fun readAuthorizationOutcome(read: () -> String?): DriveAuthorizationRead = try {
	DriveAuthorizationRead(accessToken = read())
} catch (e: Exception) {
	DriveAuthorizationRead(statusCode = driveAuthStatusCode(e), detail = driveAuthDetail(e.message), cause = e)
}
