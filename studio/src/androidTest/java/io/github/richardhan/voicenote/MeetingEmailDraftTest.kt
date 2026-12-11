package io.github.richardhan.voicenote

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MeetingEmailDraftTest {
	@Test fun noExplicitValidRecipientsMeansNoDraftHandoff() {
		for (input in listOf("", " ", "alice@example.org,", "bad address", "alice@example.org\r\nBcc: someone@example.org",
			"alice@example.org?bcc=someone@example.org", "alice@example.org;someone@example.org")) {
			assertNull(meetingEmailDraftIntent(input, "Summary", "Fictional text"))
		}
	}

	@Test fun onlyReviewedRecipientsAndContentAreHandedToAnEmailComposer() {
		val body = "虛構會議：同意 A & B。\n?bcc=not-a-recipient@example.org"
		val intent = requireNotNull(meetingEmailDraftIntent(
			"alice+work@example.org, bob@example.org, alice+work@example.org", "Summary", body
		))
		assertEquals(Intent.ACTION_SENDTO, intent.action)
		assertEquals("mailto", intent.data?.scheme)
		assertNull(intent.component)
		assertNull(intent.clipData)
		val encoded = requireNotNull(intent.data?.encodedSchemeSpecificPart)
		assertEquals("alice+work@example.org,bob@example.org", Uri.decode(encoded.substringBefore('?')))
		val query = encoded.substringAfter('?').split('&').associate { it.substringBefore('=') to Uri.decode(it.substringAfter('=')) }
		assertEquals(mapOf("subject" to "Summary", "body" to body), query)
		assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
	}

	@Test fun blankOrOversizedContentNeverOpensAnEmptyOrTruncatedDraft() {
		assertNull(meetingEmailDraftIntent("alice@example.org", "Summary", "  "))
		assertNull(meetingEmailDraftIntent("alice@example.org", "Summary", "轉".repeat(16000)))
	}
}
