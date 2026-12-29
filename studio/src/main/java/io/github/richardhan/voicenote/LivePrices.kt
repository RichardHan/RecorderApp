package io.github.richardhan.voicenote

import java.util.Locale

/**
 * Estimated prices in US dollars for live captions, from the services' own price pages as of December 2026
 * (OpenAI, OpenRouter, and Soniox's comparison page for Gemini and Soniox). Change them here when prices move.
 * The app shows every total built from these as an estimate.
 */
internal object LivePrices {
	/** Live transcription, per minute. */
	fun perMinute(provider: StreamProvider): Double = when (provider) {
		StreamProvider.OpenAi -> 0.017
		StreamProvider.OpenRouterScribe -> 0.22 / 60
		StreamProvider.OpenRouterAssembly, StreamProvider.OpenRouterAssemblyAgent -> 0.005
		StreamProvider.Gemini -> 0.54 / 60
		StreamProvider.Soniox -> 0.12 / 60
	}

	/** OpenRouter bills these per minute connected, silence included; the others per minute of audio sent. */
	fun billedByConnection(provider: StreamProvider) = provider.openRouter

	/** OpenAI text models, per million tokens: input and output. */
	private val openAiText = mapOf(
		"gpt-6-luna" to (0.10 to 0.50),
	)

	/** The cost of one OpenAI text reply from its token counts, or null for a model not in the table. */
	fun openAiTextCost(model: String, input: Long, output: Long): Double? =
		openAiText[model.trim().lowercase()]?.let { (inRate, outRate) -> input * inRate / 1e6 + output * outRate / 1e6 }
}

/** A dollar amount as the app shows estimates, with more digits for small amounts. */
internal fun estimateText(usd: Double): String =
	String.format(Locale.ROOT, if (usd < 0.1) "%.3f" else "%.2f", usd)
