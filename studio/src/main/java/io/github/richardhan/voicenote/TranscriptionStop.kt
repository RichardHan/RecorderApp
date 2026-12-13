package io.github.richardhan.voicenote

import kotlinx.coroutines.CancellationException

/**
 * Lets Cancel reach work that coroutine cancellation alone cannot interrupt, such as an HTTPS upload or a read
 * blocked on the server. Each blocking call registers how to abort itself; [stop] runs every registered abort once.
 */
internal class StopSignal {
	private val aborts = LinkedHashMap<Any, () -> Unit>()
	@Volatile var stopped = false
		private set

	/** Registers [abort] until the returned handle is closed. Throws at once if the work was already stopped. */
	fun onStop(abort: () -> Unit): AutoCloseable {
		val token = Any()
		synchronized(this) {
			if (stopped) throw CancellationException("Stopped by the user")
			aborts[token] = abort
		}
		return AutoCloseable { synchronized(this) { aborts.remove(token) } }
	}

	/** Throws when the user asked to stop; for loops that run outside a coroutine. */
	fun check() { if (stopped) throw CancellationException("Stopped by the user") }

	fun stop() {
		val pending = synchronized(this) {
			if (stopped) return
			stopped = true
			aborts.values.toList().also { aborts.clear() }
		}
		for (abort in pending) runCatching(abort)
	}
}

/** The stop signal of the request running on this thread, carried into child coroutines by [SpeechConnection]. */
internal val currentStop = ThreadLocal<StopSignal?>()

internal enum class TranscriptOrigin { Device, Cloud, LiveDevice, LiveCloud, Unknown }
internal data class TranscriptSource(val origin: TranscriptOrigin, val model: String, val host: String? = null)

/** Where a saved transcript came from, read from its receipt. No receipt means it was imported or edited. */
internal fun transcriptSource(receipt: TranscriptionReceipt?): TranscriptSource {
	if (receipt == null) return TranscriptSource(TranscriptOrigin.Unknown, "")
	val model = receipt.model.trim()
	return when {
		model.endsWith(" · offline") -> TranscriptSource(TranscriptOrigin.Device, model.removeSuffix(" · offline").trim())
		// Live receipts record "0" for on-device captions and no fee for cloud captions.
		model.endsWith(" · live") -> TranscriptSource(if (receipt.costUsd == "0") TranscriptOrigin.LiveDevice else TranscriptOrigin.LiveCloud, model.removeSuffix(" · live").trim())
		else -> TranscriptSource(TranscriptOrigin.Cloud, model, receipt.provider?.takeIf(String::isNotBlank))
	}
}

internal enum class TranscriptionOutcome { Done, Failed, Stopped }
