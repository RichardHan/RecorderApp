package io.github.richardhan.voicenote

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

internal const val STREAM_PROFILE = "soniox-stream"
internal const val STREAM_MODEL = "stt-rt-v6"
private const val STREAM_URL = "wss://stt-rt.soniox.com/transcribe-websocket"

/** What one recording's streaming captions use, fixed when they are switched on. */
internal data class StreamConfig(val key: String, val translate: Boolean, val terms: List<String>)

/** The user's own Soniox key and how streaming captions behave. Shared by the whole app so every screen sees changes. */
internal class LiveStreamSettings(context: Context) {
	private val vault = ConnectionVault(context.applicationContext, "studio-live-stream")
	var key by mutableStateOf("")
	var translate by mutableStateOf(true)
	var summarize by mutableStateOf(true)
	var alwaysOn by mutableStateOf(true)
	var saved by mutableStateOf(false)
		private set
	private var savedKey = ""

	init {
		try {
			vault.load()?.let {
				key = it.optString("key")
				translate = it.optBoolean("translate", true)
				summarize = it.optBoolean("summarize", true)
				alwaysOn = it.optBoolean("alwaysOn", true)
				savedKey = key
				saved = key.isNotBlank()
			}
		} catch (_: Exception) {}
	}

	/** Streaming is usable once a key is saved; an edited but unsaved key does not count. */
	val ready get() = saved && savedKey.isNotBlank()
	val changed get() = key.trim() != savedKey

	fun save() {
		val trimmed = key.trim()
		require(trimmed.isNotEmpty())
		vault.save(JSONObject().put("key", trimmed).put("translate", translate).put("summarize", summarize).put("alwaysOn", alwaysOn))
		key = trimmed; savedKey = trimmed; saved = true
	}

	fun forget() {
		vault.remove()
		key = ""; savedKey = ""; saved = false
	}

	fun config(speech: SpeechConnection? = null): StreamConfig? {
		if (!ready) return null
		val terms = listOfNotNull(speech?.vocabulary, speech?.people).flatMap { it.split('\n', ',', '，', '、') }
			.map(String::trim).filter { it.isNotEmpty() && it.length <= 60 }.distinct().take(100)
		return StreamConfig(savedKey, translate, terms)
	}
}

/** The first message on the socket: model, raw 16 kHz mono PCM, English first, optional translation into Chinese. */
internal fun streamStartRequest(config: StreamConfig): JSONObject {
	val context = JSONObject().put("text", "A work meeting held in English. Speakers may have Indian or other accents.")
	if (config.terms.isNotEmpty()) context.put("terms", JSONArray(config.terms))
	val start = JSONObject().put("model", STREAM_MODEL).put("audio_format", "pcm_s16le").put("sample_rate", 16000).put("num_channels", 1)
		.put("language_hints", JSONArray(listOf("en", "zh"))).put("enable_endpoint_detection", true).put("context", context)
	if (config.translate) start.put("translation", JSONObject().put("type", "one_way").put("target_language", "zh"))
	return start
}

private val streamClient by lazy {
	OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
}

/** One Soniox socket. Replies arrive on [events]; a failure or the end of the stream closes the channel. */
private class StreamSocket(config: StreamConfig) {
	val events = Channel<JSONObject>(Channel.UNLIMITED)
	@Volatile var failed = false
		private set
	/** True once the service has ended the stream, cleanly or not. */
	@Volatile var closed = false
		private set
	private val socket: WebSocket = streamClient.newWebSocket(
		Request.Builder().url(STREAM_URL).header("Authorization", "Bearer ${config.key}").build(),
		object : WebSocketListener() {
			override fun onMessage(webSocket: WebSocket, text: String) {
				val reply = try { JSONObject(text) } catch (_: Exception) { return }
				if (reply.has("error_code")) { failed = true; closed = true; events.close(); webSocket.cancel(); return }
				events.trySend(reply)
				if (reply.optBoolean("finished")) { closed = true; events.close() }
			}
			override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { failed = true; closed = true; events.close() }
			override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed = true; events.close() }
			override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
		})

	init { socket.send(streamStartRequest(config).toString()) }

	fun audio(bytes: ByteArray, count: Int) = socket.send(bytes.toByteString(0, count))
	fun keepAlive() = socket.send("{\"type\":\"keepalive\"}")
	/** An empty text frame asks the service to finish the remaining audio and end the stream. */
	fun end() = socket.send("")
	fun cancel() = socket.cancel()
}

/** What the streaming reader reports to the screen; called on the reader's coroutine. */
internal interface StreamListener {
	suspend fun lines(lines: List<LiveStreamTokens.Line>)
	suspend fun translations(texts: List<String>)
	suspend fun partial(text: String, translation: String, waiting: Int)
	suspend fun failure()
}

/**
 * Streams the capture to Soniox while streaming captions are on, in 100 ms slices as the audio arrives, and saves
 * the English lines as the recording's transcript at the end. A dropped connection reconnects from where it stopped.
 */
internal suspend fun LiveCapture.stream(input: RandomAccessFile, target: File, listener: StreamListener,
	beforeSave: suspend () -> Unit) = coroutineScope {
	input.use {
		val saved = mutableListOf<LiveStreamTokens.Line>()
		var active: LiveCapture.Input? = null
		var socket: StreamSocket? = null
		var tokens = LiveStreamTokens()
		var offset = 0L
		var lastSent = 0L
		var failures = 0
		var retryAt = 0L
		val startedAt = SystemClock.elapsedRealtime()
		val buffer = ByteArray(3200)

		suspend fun deliver(update: LiveStreamTokens.Update, current: LiveStreamTokens) {
			if (update.lines.isNotEmpty()) { saved += update.lines; listener.lines(update.lines) }
			if (update.translations.isNotEmpty()) listener.translations(update.translations.map(TaiwanTraditional::convert))
			listener.partial(current.partial, TaiwanTraditional.convert(current.partialTranslation), current.waiting)
		}
		suspend fun drain(open: StreamSocket) {
			while (true) {
				val reply = open.events.tryReceive().getOrNull() ?: break
				reply.optJSONArray("tokens")?.let { deliver(tokens.accept(it), tokens) }
			}
		}
		/** Lets the service finish what it has, then turns whatever is left into lines. */
		suspend fun finishSocket(open: StreamSocket) {
			open.end()
			withTimeoutOrNull(8000) {
				for (reply in open.events) reply.optJSONArray("tokens")?.let { deliver(tokens.accept(it), tokens) }
			}
			open.cancel()
			deliver(tokens.finish(), tokens)
		}
		fun connect(config: StreamConfig, from: Long) {
			offset = from
			tokens = LiveStreamTokens(from / 32000.0)
			socket = StreamSocket(config)
			lastSent = SystemClock.elapsedRealtime()
		}

		try {
			while (true) {
				currentCoroutineContext().ensureActive()
				val finished = captureFinished
				val enabled = streamInput
				if (enabled !== active) {
					socket?.let { finishSocket(it) }
					socket = null
					active = enabled
					failures = 0
					if (enabled != null) connect(requireNotNull(enabled.stream), enabled.startByte)
				}
				val open = socket
				if (open == null) {
					if (enabled != null && SystemClock.elapsedRealtime() >= retryAt) connect(requireNotNull(enabled.stream), offset)
					else if (finished) break
					else delay(160)
					continue
				}
				drain(open)
				if (open.closed) {
					open.cancel()
					deliver(tokens.finish(), tokens)
					socket = null
					listener.failure()
					// Wait longer after each failure so a wrong key or an outage does not hammer the service.
					retryAt = SystemClock.elapsedRealtime() + minOf(30_000L, 2_000L shl minOf(failures, 4))
					failures++
					if (finished) break
					continue
				}
				val remaining = capturedBytes - offset
				if (remaining <= 0) {
					if (finished) { finishSocket(open); socket = null; break }
					if (SystemClock.elapsedRealtime() - lastSent > 8000) { open.keepAlive(); lastSent = SystemClock.elapsedRealtime() }
					delay(80)
					continue
				}
				val count = minOf(remaining, buffer.size.toLong()).toInt()
				input.seek(44 + offset)
				input.readFully(buffer, 0, count)
				if (!open.audio(buffer, count)) continue
				offset += count
				lastSent = SystemClock.elapsedRealtime()
				if (count == buffer.size) failures = 0
				if (remaining <= buffer.size) delay(80)
			}
			if (published.await() && saved.isNotEmpty()) {
				beforeSave()
				val segments = JSONArray()
				for (line in saved) segments.put(JSONObject().put("start", line.start).put("end", line.end).put("text", line.text))
				saveTranscription(target, saved.joinToString("\n") { it.text },
					TranscriptionReceipt("Soniox $STREAM_MODEL · live", SystemClock.elapsedRealtime() - startedAt, null, provider = "soniox.com"), segments)
			}
		} finally { socket?.cancel() }
	}
}
