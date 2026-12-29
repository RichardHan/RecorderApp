package io.github.richardhan.voicenote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LivePricesTest {
	@Test fun everyLiveServiceHasAPrice() {
		for (provider in StreamProvider.entries) assertTrue(LivePrices.perMinute(provider) > 0)
		assertEquals(0.017, LivePrices.perMinute(StreamProvider.OpenAi), 1e-9)
	}

	@Test fun openAiTextCostUsesTokenCounts() {
		assertEquals(0.0006, LivePrices.openAiTextCost("gpt-6-luna", 1000, 1000)!!, 1e-12)
		assertNull(LivePrices.openAiTextCost("some-other-model", 1000, 1000))
	}

	@Test fun replyCostPrefersTheReportedCharge() {
		val reported = JSONObject("""{"usage":{"cost":0.0012,"prompt_tokens":1000,"completion_tokens":10}}""")
		assertEquals(0.0012, replyCostUsd(reported, null, "", "")!!, 1e-12)
		val tokensOnly = JSONObject("""{"usage":{"prompt_tokens":1000000,"completion_tokens":1000000}}""")
		assertEquals(3.0, replyCostUsd(tokensOnly, null, "1", "2")!!, 1e-9)
		assertNull(replyCostUsd(tokensOnly, null, "", ""))
	}

	@Test fun smallAmountsKeepMoreDigits() {
		assertEquals("0.012", estimateText(0.0123))
		assertEquals("1.25", estimateText(1.249))
	}
}
