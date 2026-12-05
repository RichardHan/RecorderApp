package io.github.richardhan.voicenote

import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Status
import org.junit.Assert.*
import org.junit.Test

class DriveAuthNoticeTest {
	@Test fun userCancelHasNoStatusLine() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED)
		assertEquals(R.string.drive_check_cancelled, notice?.message)
		assertNull(notice?.statusLabel)
	}

	@Test fun canceledStatusIsStillACancellation() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED, DRIVE_AUTH_CANCELED)
		assertEquals(R.string.drive_check_cancelled, notice?.message)
		assertEquals("16", notice?.statusLabel)
	}

	@Test fun signInCancelledStatusIsACancellation() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED, DRIVE_AUTH_SIGN_IN_CANCELLED)
		assertEquals(R.string.drive_check_cancelled, notice?.message)
		assertEquals("12501", notice?.statusLabel)
	}

	@Test fun developerErrorIsNotReportedAsCancelled() {
		for (result in listOf(DRIVE_AUTH_RESULT_CANCELED, DRIVE_AUTH_RESULT_OK, 1)) {
			val notice = noticeForAuthorizationActivity(result, DRIVE_AUTH_DEVELOPER_ERROR)
			assertEquals("result $result", R.string.drive_auth_developer, notice?.message)
			assertEquals("10", notice?.statusLabel)
		}
	}

	@Test fun signInRequiredAndInvalidAccountAndNetworkAndTimeout() {
		assertEquals(R.string.drive_auth_sign_in, driveAuthNotice(DRIVE_AUTH_SIGN_IN_REQUIRED).message)
		assertEquals("4", driveAuthNotice(DRIVE_AUTH_SIGN_IN_REQUIRED).statusLabel)
		assertEquals(R.string.drive_auth_account, driveAuthNotice(DRIVE_AUTH_INVALID_ACCOUNT).message)
		assertEquals("5", driveAuthNotice(DRIVE_AUTH_INVALID_ACCOUNT).statusLabel)
		assertEquals(R.string.drive_auth_network, driveAuthNotice(DRIVE_AUTH_NETWORK_ERROR).message)
		assertEquals("7", driveAuthNotice(DRIVE_AUTH_NETWORK_ERROR).statusLabel)
		assertEquals(R.string.drive_auth_timeout, driveAuthNotice(DRIVE_AUTH_TIMEOUT).message)
		assertEquals("15", driveAuthNotice(DRIVE_AUTH_TIMEOUT).statusLabel)
	}

	@Test fun playServicesProblemsShareOneMessage() {
		for (code in listOf(DRIVE_AUTH_SERVICE_MISSING, DRIVE_AUTH_SERVICE_UPDATE_REQUIRED, DRIVE_AUTH_SERVICE_DISABLED, DRIVE_AUTH_SERVICE_INVALID, DRIVE_AUTH_API_NOT_CONNECTED)) {
			val notice = driveAuthNotice(code)
			assertEquals("status $code", R.string.drive_auth_play_services, notice.message)
			assertEquals(code.toString(), notice.statusLabel)
		}
	}

	@Test fun accessDeniedIsNotReportedAsCancelled() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED, 12500, "access_denied")
		assertEquals(R.string.drive_auth_denied, notice?.message)
		assertEquals("12500 · access_denied", notice?.statusLabel)
	}

	@Test fun accessDeniedIsDetectedWithoutLeakingEmails() {
		val hidden = "403 access_denied for qwweee7467@gmail.com"
		assertEquals("access_denied", driveAuthDetail(hidden))
		val notice = driveAuthNotice(13, driveAuthDetail(hidden))
		assertEquals(R.string.drive_auth_denied, notice.message)
		assertEquals("13 · access_denied", notice.statusLabel)
		assertFalse(notice.statusLabel!!.contains("@"))
		assertNull(driveAuthDetail("Access was refused for a tester"))
		assertNull(driveAuthDetail(null))
	}

	@Test fun successfulResultWithATokenHasNoNotice() {
		assertNull(noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_OK, accessToken = "token"))
		assertNull(noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED, accessToken = "token"))
	}

	@Test fun okWithoutTokenIsAGenericFailure() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_OK)
		assertEquals(R.string.drive_check_failed, notice?.message)
		assertNull(notice?.statusLabel)
	}

	@Test fun unknownStatusKeepsTheCode() {
		val notice = noticeForAuthorizationActivity(DRIVE_AUTH_RESULT_CANCELED, 13)
		assertEquals(R.string.drive_check_failed, notice?.message)
		assertEquals("13", notice?.statusLabel)
	}

	@Test fun readsApiExceptionStatusFromCauseChain() {
		val exception = ApiException(Status(DRIVE_AUTH_DEVELOPER_ERROR))
		assertEquals(10, driveAuthStatusCode(exception))
		assertEquals(10, driveAuthStatusCode(RuntimeException("wrap", exception)))
		assertNull(driveAuthStatusCode(IllegalArgumentException("blank token")))
		val notice = driveAuthNotice(exception)
		assertEquals(R.string.drive_auth_developer, notice.message)
		assertEquals("10", notice.statusLabel)
	}

	@Test fun readAuthorizationOutcomeMapsThrownStatus() {
		val failed = readAuthorizationOutcome { throw ApiException(Status(DRIVE_AUTH_NETWORK_ERROR, "network")) }
		assertNull(failed.accessToken)
		assertEquals(7, failed.statusCode)
		assertNotNull(failed.cause)
		val ok = readAuthorizationOutcome { "token" }
		assertEquals("token", ok.accessToken)
		assertNull(ok.statusCode)
		assertNull(ok.cause)
	}
}
