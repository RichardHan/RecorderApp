package io.github.richardhan.voicenote

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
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

/**
 * Where streaming captions go. Each one speaks its own socket protocol; [LiveStreamTokens] turns all of them into
 * caption lines. [nativeTranslation] means the service translates in the same stream; the others use the text model.
 */
internal enum class StreamProvider(val label: String, val model: String, val nativeTranslation: Boolean, val sessionMinutes: Int) {
	OpenAi("OpenAI gpt-live-transcribe", "gpt-live-transcribe", false, 55),
	OpenRouterScribe("ElevenLabs Scribe v3", "elevenlabs/scribe-v3-live", false, 28),
	OpenRouterAssembly("AssemblyAI STT-3.7", "assemblyai/assemblyai-stt-3-7-realtime", false, 28),
	OpenRouterAssemblyAgent("AssemblyAI STT-3.7 agent", "assemblyai/assemblyai-stt-3-7-realtime-agent", false, 28),
	Gemini("Gemini Live", "gemini-3.5-transcribe-live", false, 9),
	Soniox("Soniox", "stt-rt-v6", true, 290);
	val openRouter get() = this == OpenRouterScribe || this == OpenRouterAssembly || this == OpenRouterAssemblyAgent
	/** Services that need their own key, typed in the live captions settings. */
	val ownKey get() = !openRouter
}

/** The cloud-profile value that asks a recording to stream its captions. */
internal const val STREAM_PROFILE = "live-stream"

/** What one recording's streaming captions use, fixed when they are switched on. */
internal data class StreamConfig(val provider: StreamProvider, val key: String, val translate: Boolean, val terms: List<String>)

/** A text model reached with the user's OpenAI key, for translation and key points so the OpenAI credit covers them. */
internal data class OpenAiText(val key: String, val model: String)

internal const val DEFAULT_OPENAI_TEXT_MODEL = "gpt-6-luna"

/** How streaming captions behave, and the user's own keys for OpenAI and Soniox. Shared by the whole app. */
internal class LiveStreamSettings(context: Context) {
	private val vault = ConnectionVault(context.applicationContext, "studio-live-stream")
	var enabled by mutableStateOf(true)
	var provider by mutableStateOf(StreamProvider.OpenAi)
	/** The key being typed for [provider]; [save] keeps it. */
	var key by mutableStateOf("")
	var translate by mutableStateOf(true)
	var summarize by mutableStateOf(true)
	var alwaysOn by mutableStateOf(false)
	/** Translation and key points through OpenAI too, when an OpenAI key is saved. */
	var textViaOpenAi by mutableStateOf(true)
	var openAiTextModel by mutableStateOf(DEFAULT_OPENAI_TEXT_MODEL)
	private val savedKeys = mutableStateMapOf<String, String>()

	init {
		try {
			vault.load()?.let {
				enabled = it.optBoolean("enabled", true)
				provider = StreamProvider.entries.firstOrNull { p -> p.name == it.optString("provider") } ?: StreamProvider.OpenAi
				translate = it.optBoolean("translate", true)
				summarize = it.optBoolean("summarize", true)
				alwaysOn = it.optBoolean("alwaysOn", false)
				textViaOpenAi = it.optBoolean("textViaOpenAi", true)
				openAiTextModel = it.optString("openAiTextModel").ifBlank { DEFAULT_OPENAI_TEXT_MODEL }
				it.optJSONObject("keys")?.let { keys -> for (name in keys.keys()) savedKeys[name] = keys.optString(name) }
				// The first version kept one Soniox key.
				it.optString("key").takeIf(String::isNotBlank)?.let { old -> savedKeys.putIfAbsent(StreamProvider.Soniox.name, old) }
			}
		} catch (_: Exception) {}
		key = savedKeys[provider.name].orEmpty()
	}

	fun savedKey(choice: StreamProvider = provider) = savedKeys[choice.name].orEmpty()
	val keyChanged get() = key.trim() != savedKey()

	fun choose(choice: StreamProvider) { provider = choice; key = savedKey(choice); save(keepTyped = false) }

	/** The key the chosen service uses: the saved OpenRouter key, or the user's own saved key for that service. */
	fun keyFor(speech: SpeechConnection): String? =
		if (provider.openRouter) speech.openRouterKey() else savedKey().takeIf(String::isNotBlank)

	fun ready(speech: SpeechConnection) = enabled && keyFor(speech) != null

	/** OpenAI for translation and key points, when chosen and an OpenAI key is saved. */
	fun openAiText(): OpenAiText? {
		val secret = savedKey(StreamProvider.OpenAi).takeIf(String::isNotBlank) ?: return null
		return if (textViaOpenAi) OpenAiText(secret, openAiTextModel.trim().ifBlank { DEFAULT_OPENAI_TEXT_MODEL }) else null
	}

	fun save(keepTyped: Boolean = true) {
		if (keepTyped && provider.ownKey) {
			val typed = key.trim()
			key = typed
			if (typed.isEmpty()) savedKeys.remove(provider.name) else savedKeys[provider.name] = typed
		}
		val keys = JSONObject()
		for ((name, value) in savedKeys) keys.put(name, value)
		vault.save(JSONObject().put("enabled", enabled).put("provider", provider.name).put("keys", keys).put("translate", translate)
			.put("summarize", summarize).put("alwaysOn", alwaysOn).put("textViaOpenAi", textViaOpenAi).put("openAiTextModel", openAiTextModel.trim()))
	}

	fun forgetKey() { key = ""; save() }

	fun config(speech: SpeechConnection): StreamConfig? {
		if (!enabled) return null
		val secret = keyFor(speech) ?: return null
		val terms = listOf(speech.vocabulary, speech.people).flatMap { it.split('\n', ',', '，', '、') }
			.map(String::trim).filter { it.isNotEmpty() && it.length <= 50 && '<' !in it && '>' !in it }.distinct().take(100)
		return StreamConfig(provider, secret, translate, terms)
	}
}

/** The first message on a Soniox socket: model, raw 16 kHz mono PCM, English first, optional translation into Chinese. */
internal fun streamStartRequest(config: StreamConfig): JSONObject {
	val context = JSONObject().put("text", "A work meeting held in English. Speakers may have Indian or other accents.")
	if (config.terms.isNotEmpty()) context.put("terms", JSONArray(config.terms))
	val start = JSONObject().put("model", config.provider.model).put("audio_format", "pcm_s16le").put("sample_rate", 16000).put("num_channels", 1)
		.put("language_hints", JSONArray(listOf("en", "zh"))).put("enable_endpoint_detection", true).put("context", context)
	if (config.translate) start.put("translation", JSONObject().put("type", "one_way").put("target_language", "zh"))
	return start
}

/** The OpenRouter realtime address for a model; each provider takes its options in the query, audio is 16 kHz PCM. */
internal fun openRouterStreamUrl(provider: StreamProvider): String {
	val url = "https://openrouter.ai/api/alpha/realtime".toHttpUrl().newBuilder().addQueryParameter("model", provider.model)
	if (provider == StreamProvider.OpenRouterScribe) url.addQueryParameter("audio_format", "pcm_16000").addQueryParameter("commit_strategy", "vad")
	else url.addQueryParameter("sample_rate", "16000").addQueryParameter("encoding", "pcm_s16le")
	return url.build().toString().replaceFirst("https://", "wss://")
}

internal const val TRANSLATE_CAPTION = "You translate live meeting captions from English into Traditional Chinese as used in Taiwan. " +
	"Translate only the line after \"Caption:\"; earlier lines are context. Keep names, products and technical terms in English. " +
	"If the caption is already Chinese, return it unchanged. Reply with the translation only."

/** The text sent with [TRANSLATE_CAPTION]: the previous line for context, then the caption. */
internal fun captionToTranslate(line: String, previous: String) =
	(if (previous.isBlank()) "" else "Previous: $previous\n") + "Caption: $line"

private val streamClient by lazy {
	OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
}

/** A streaming reply in one shape for every service. */
internal sealed interface StreamEvent {
	/** Soniox tokens, final and not. */
	class Tokens(val tokens: JSONArray) : StreamEvent
	/** The current text of one turn; [final] once the service has ended it. */
	class Turn(val order: Int, val text: String, val final: Boolean, val startMs: Long, val endMs: Long) : StreamEvent
}

/** One socket. Replies arrive on [events]; a failure or the end of the stream sets [closed]. */
internal abstract class StreamSocket(request: Request) : WebSocketListener() {
	constructor(url: String, key: String) : this(Request.Builder().url(url).header("Authorization", "Bearer $key").build())
	val events = Channel<StreamEvent>(Channel.UNLIMITED)
	@Volatile var failed = false
		private set
	@Volatile var closed = false
		private set
	/** True once the socket has connected. */
	@Volatile var opened = false
		private set
	/** False until the service is ready for audio. */
	@Volatile protected var accepting = true
	protected val socket: WebSocket = streamClient.newWebSocket(request, this)

	protected abstract fun read(reply: JSONObject)
	abstract fun end()
	open fun keepAlive() {}
	fun audio(bytes: ByteArray, count: Int) = accepting && send(bytes, count)
	/** Sends one slice of 16 kHz PCM; services with another format convert it here. */
	protected open fun send(bytes: ByteArray, count: Int): Boolean = socket.send(bytes.toByteString(0, count))
	/** The stream stopped waiting for this socket: hand over any text still held back. */
	open fun drop() {}
	fun cancel() = socket.cancel()
	protected fun fail() { failed = true; closed = true; events.close(); socket.cancel() }
	protected fun finished() { closed = true; events.close() }

	override fun onOpen(webSocket: WebSocket, response: Response) { opened = true }
	override fun onMessage(webSocket: WebSocket, text: String) {
		val reply = try { JSONObject(text) } catch (_: Exception) { return }
		try { read(reply) } catch (_: Exception) { fail() }
	}
	override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { failed = true; closed = true; events.close() }
	override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
	override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { closed = true; events.close() }
}

private class SonioxSocket(config: StreamConfig) : StreamSocket("wss://stt-rt.soniox.com/transcribe-websocket", config.key) {
	init { socket.send(streamStartRequest(config).toString()) }
	override fun read(reply: JSONObject) {
		if (reply.has("error_code")) { fail(); return }
		reply.optJSONArray("tokens")?.let { events.trySend(StreamEvent.Tokens(it)) }
		if (reply.optBoolean("finished")) finished()
	}
	override fun keepAlive() { socket.send("{\"type\":\"keepalive\"}") }
	/** An empty text frame asks Soniox to finish the remaining audio and end the stream. */
	override fun end() { socket.send("") }
}

/** AssemblyAI Streaming v3 through OpenRouter: wait for Begin, send raw audio, read Turn messages, end with Terminate. */
private class AssemblySocket(config: StreamConfig) : StreamSocket(openRouterStreamUrl(config.provider), config.key) {
	init { accepting = false }
	override fun read(reply: JSONObject) {
		when (reply.optString("type")) {
			"Begin" -> accepting = true
			"Turn" -> {
				val words = reply.optJSONArray("words")
				val first = words?.optJSONObject(0)
				val last = words?.optJSONObject(words.length() - 1)
				events.trySend(StreamEvent.Turn(reply.optInt("turn_order"), reply.optString("transcript"), reply.optBoolean("end_of_turn"),
					first?.optLong("start") ?: 0L, last?.optLong("end") ?: 0L))
			}
			"Termination" -> finished()
			"Error", "error" -> fail()
			else -> if (reply.has("error")) fail()
		}
	}
	override fun end() { socket.send("{\"type\":\"Terminate\"}") }
}

/**
 * ElevenLabs Scribe through OpenRouter: base64 audio in input_audio_chunk messages, the service closes segments on
 * pauses (commit_strategy=vad); partial_transcript shows while people speak, committed_transcript ends a line.
 */
private class ScribeSocket(config: StreamConfig) : StreamSocket(openRouterStreamUrl(config.provider), config.key) {
	private var segment = 0
	private var partial = ""
	@Volatile private var sentMs = 0L
	private var startMs = -1L
	@Volatile private var ending = false
	init { accepting = false }

	override fun read(reply: JSONObject) {
		when (reply.optString("message_type")) {
			"session_started" -> accepting = true
			"partial_transcript" -> {
				partial = reply.optString("text")
				if (startMs < 0 && partial.isNotBlank()) startMs = sentMs
				events.trySend(StreamEvent.Turn(segment, partial, false, maxOf(startMs, 0L), sentMs))
			}
			"committed_transcript" -> {
				events.trySend(StreamEvent.Turn(segment, reply.optString("text"), true, maxOf(startMs, 0L), sentMs))
				segment++; partial = ""; startMs = -1L
				if (ending) finished()
			}
			// A refused commit or too little speech is harmless; other errors end this connection.
			"commit_throttled", "insufficient_audio_activity" -> {}
			"auth_error", "quota_exceeded", "transcriber_error", "input_error", "invalid_request", "error", "unaccepted_terms",
			"rate_limited", "queue_overflow", "resource_exhausted", "session_time_limit_exceeded", "chunk_size_exceeded" -> fail()
		}
	}

	override fun send(bytes: ByteArray, count: Int): Boolean {
		val chunk = JSONObject().put("message_type", "input_audio_chunk").put("commit", false).put("sample_rate", 16000)
			.put("audio_base_64", android.util.Base64.encodeToString(bytes, 0, count, android.util.Base64.NO_WRAP))
		if (!socket.send(chunk.toString())) return false
		sentMs += count / 32
		return true
	}

	/** Commits the open segment; the stream waits for it, and [drop] keeps the partial text if it never comes. */
	override fun end() {
		ending = true
		if (partial.isBlank()) { finished(); return }
		socket.send(JSONObject().put("message_type", "input_audio_chunk").put("commit", true).put("sample_rate", 16000).put("audio_base_64", "").toString())
	}

	override fun drop() {
		if (partial.isNotBlank()) events.trySend(StreamEvent.Turn(segment, partial, true, maxOf(startMs, 0L), sentMs))
		partial = ""
	}
}

/** The setup message for a Gemini Live transcription-only session: text out, transcripts of the input, the user's terms. */
internal fun geminiSetup(config: StreamConfig): JSONObject {
	val transcription = JSONObject().put("languageCodes", JSONArray())
	if (config.terms.isNotEmpty()) transcription.put("customVocabulary", JSONArray(config.terms))
	return JSONObject().put("setup", JSONObject().put("model", "models/${config.provider.model}")
		.put("generationConfig", JSONObject().put("responseModalities", JSONArray(listOf("TEXT"))))
		.put("inputAudioTranscription", transcription))
}

/**
 * Gemini Live transcription: base64 16 kHz PCM in realtimeInput messages; interim text while people speak, and
 * the final text of each utterance when they pause. The key goes in the address, as Google documents for sockets.
 */
private class GeminiSocket(config: StreamConfig) : StreamSocket(Request.Builder().url(
	"https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent".toHttpUrl()
		.newBuilder().addQueryParameter("key", config.key).build()).build()) {
	private var segment = 0
	private var partial = ""
	@Volatile private var sentMs = 0L
	private var startMs = -1L
	init { accepting = false; socket.send(geminiSetup(config).toString()) }

	override fun read(reply: JSONObject) {
		if (reply.has("setupComplete")) { accepting = true; return }
		if (reply.has("error")) { fail(); return }
		val content = reply.optJSONObject("serverContent") ?: return
		content.optJSONObject("interimInputTranscription")?.optString("text")?.takeIf(String::isNotBlank)?.let {
			partial = it
			if (startMs < 0) startMs = sentMs
			events.trySend(StreamEvent.Turn(segment, partial, false, startMs, sentMs))
		}
		content.optJSONObject("inputTranscription")?.optString("text")?.takeIf(String::isNotBlank)?.let {
			events.trySend(StreamEvent.Turn(segment, it, true, maxOf(startMs, 0L), sentMs))
			segment++; partial = ""; startMs = -1L
		}
	}

	override fun send(bytes: ByteArray, count: Int): Boolean {
		val audio = JSONObject().put("data", android.util.Base64.encodeToString(bytes, 0, count, android.util.Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=16000")
		if (!socket.send(JSONObject().put("realtimeInput", JSONObject().put("audio", audio)).toString())) return false
		sentMs += count / 32
		return true
	}

	override fun end() {
		socket.send("{\"realtimeInput\":{\"audioStreamEnd\":true}}")
		if (partial.isBlank()) finished()
	}

	override fun drop() {
		if (partial.isNotBlank()) events.trySend(StreamEvent.Turn(segment, partial, true, maxOf(startMs, 0L), sentMs))
		partial = ""
	}
}

private fun openSocket(config: StreamConfig): StreamSocket = when (config.provider) {
	StreamProvider.Soniox -> SonioxSocket(config)
	StreamProvider.OpenAi -> OpenAiSocket(config)
	StreamProvider.OpenRouterScribe -> ScribeSocket(config)
	StreamProvider.Gemini -> GeminiSocket(config)
	else -> AssemblySocket(config)
}

/** What the streaming reader reports to the screen; called on the reader's coroutine. */
internal interface StreamListener {
	suspend fun lines(lines: List<LiveStreamTokens.Line>)
	suspend fun revised(text: String)
	suspend fun translations(texts: List<String>)
	suspend fun partial(text: String, translation: String)
	suspend fun failure()
	/** Whether the stream is connected; on-device captions fill in while it is not. */
	suspend fun connection(up: Boolean)
	/** The estimated transcription cost of this recording so far, in US dollars. */
	suspend fun transcriptionCost(usd: Double)
}

/**
 * Streams the capture in 100 ms slices as the audio arrives while streaming captions are on, and saves the English
 * lines as the recording's transcript at the end. A dropped connection reconnects from where it stopped, and long
 * recordings move to a fresh connection before the service's session limit. Without native translation, each new
 * line goes to [translate] in order, with the line before it for context.
 */
internal suspend fun LiveCapture.stream(input: RandomAccessFile, target: File, listener: StreamListener,
	translate: (suspend (String, String) -> String)?, estimate: () -> String?, beforeSave: suspend () -> Unit) = coroutineScope {
	input.use {
		val saved = mutableListOf<LiveStreamTokens.Line>()
		var active: LiveCapture.Input? = null
		var socket: StreamSocket? = null
		var tokens = LiveStreamTokens()
		var offset = 0L
		var lastSent = 0L
		var connectedAt = 0L
		var failures = 0
		var retryAt = 0L
		var label = ""
		var textTranslation = false
		// Estimated transcription cost: closed connections, plus the open one by time connected or audio sent.
		var billedUsd = 0.0
		var billing: StreamProvider? = null
		var connectionBytes = 0L
		var lastReport = 0L
		var connected = false
		suspend fun markConnected(up: Boolean) {
			if (up == connected) return
			connected = up
			streamConnected = up
			listener.connection(up)
		}
		fun openUsd(): Double {
			val provider = billing ?: return 0.0
			val minutes = if (LivePrices.billedByConnection(provider)) (SystemClock.elapsedRealtime() - connectedAt) / 60_000.0 else connectionBytes / 32000.0 / 60.0
			return minutes * LivePrices.perMinute(provider)
		}
		fun closeBilling() { billedUsd += openUsd(); billing = null; connectionBytes = 0L }
		val startedAt = SystemClock.elapsedRealtime()
		val buffer = ByteArray(3200)
		val toTranslate = Channel<String>(Channel.UNLIMITED)
		val translator = translate?.let { send ->
			launch(Dispatchers.IO) {
				var previous = ""
				for (line in toTranslate) {
					val text = try {
						TaiwanTraditional.convert(send(line, previous).trim())
					} catch (e: CancellationException) { throw e } catch (_: Exception) { "" }
					previous = line
					listener.translations(listOf(text))
				}
			}
		}

		suspend fun deliver(update: LiveStreamTokens.Update, current: LiveStreamTokens, native: Boolean) {
			if (update.lines.isNotEmpty()) {
				saved += update.lines
				listener.lines(update.lines)
				if (textTranslation && translator != null) for (line in update.lines) toTranslate.trySend(line.text)
			}
			update.revised?.let { text ->
				if (saved.isNotEmpty()) saved[saved.lastIndex] = saved.last().copy(text = text)
				listener.revised(text)
			}
			if (native && update.translations.isNotEmpty()) listener.translations(update.translations.map(TaiwanTraditional::convert))
			listener.partial(current.partial, if (native) TaiwanTraditional.convert(current.partialTranslation) else "")
		}
		suspend fun handle(event: StreamEvent, native: Boolean) {
			when (event) {
				is StreamEvent.Tokens -> deliver(tokens.accept(event.tokens), tokens, native)
				is StreamEvent.Turn -> deliver(tokens.turn(event.order, event.text, event.final, event.startMs, event.endMs), tokens, native)
			}
		}
		suspend fun drain(open: StreamSocket, native: Boolean) {
			while (true) handle(open.events.tryReceive().getOrNull() ?: break, native)
		}
		/** Lets the service finish what it has, then turns whatever is left into lines. */
		suspend fun finishSocket(open: StreamSocket, native: Boolean) {
			open.end()
			withTimeoutOrNull(8000) { for (event in open.events) handle(event, native) }
			open.drop()
			drain(open, native)
			open.cancel()
			closeBilling()
			deliver(tokens.finish(), tokens, native)
		}
		fun connect(config: StreamConfig, from: Long) {
			offset = from
			tokens = LiveStreamTokens(from / 32000.0)
			socket = openSocket(config)
			billing = config.provider
			connectionBytes = 0L
			label = "${config.provider.label} · live"
			lastSent = SystemClock.elapsedRealtime()
			connectedAt = lastSent
		}
		fun nativeFor(config: StreamConfig?) = config != null && config.provider.nativeTranslation && config.translate

		try {
			while (true) {
				currentCoroutineContext().ensureActive()
				val finished = captureFinished
				val enabled = streamInput
				val config = enabled?.stream
				val native = nativeFor(config)
				textTranslation = config != null && config.translate && !config.provider.nativeTranslation
				if (enabled !== active) {
					val previous = active?.stream
					socket?.let { finishSocket(it, nativeFor(previous)) }
					socket = null
					active = enabled
					failures = 0
					if (enabled != null && config != null) connect(config, enabled.startByte)
				}
				val open = socket
				markConnected(open != null && open.opened && !open.closed && enabled != null)
				if (open == null) {
					if (config != null && SystemClock.elapsedRealtime() >= retryAt) connect(config, offset)
					else if (finished) break
					else delay(160)
					continue
				}
				drain(open, native)
				if (open.closed) {
					open.cancel()
					closeBilling()
					deliver(tokens.finish(), tokens, native)
					socket = null
					listener.failure()
					// Wait longer after each failure so a wrong key or an outage does not hammer the service.
					retryAt = SystemClock.elapsedRealtime() + minOf(30_000L, 2_000L shl minOf(failures, 4))
					failures++
					if (finished) break
					continue
				}
				val age = SystemClock.elapsedRealtime() - connectedAt
				val limit = config?.provider?.sessionMinutes?.times(60_000L) ?: Long.MAX_VALUE
				// Switch between sentences when possible, and anyway shortly before the service would cut the session.
				if (config != null && (age > limit && tokens.partial.isEmpty() || age > limit + 40_000L)) {
					// Before the service's session limit: finish this connection and carry on in a new one.
					finishSocket(open, native)
					connect(config, offset)
					continue
				}
				val remaining = capturedBytes - offset
				if (remaining <= 0) {
					if (finished) { finishSocket(open, native); socket = null; break }
					if (SystemClock.elapsedRealtime() - lastSent > 8000) { open.keepAlive(); lastSent = SystemClock.elapsedRealtime() }
					delay(80)
					continue
				}
				val count = minOf(remaining, buffer.size.toLong()).toInt()
				input.seek(44 + offset)
				input.readFully(buffer, 0, count)
				if (!open.audio(buffer, count)) { delay(50); continue }
				offset += count
				connectionBytes += count
				if (SystemClock.elapsedRealtime() - lastReport > 3000) { lastReport = SystemClock.elapsedRealtime(); listener.transcriptionCost(billedUsd + openUsd()) }
				lastSent = SystemClock.elapsedRealtime()
				if (count == buffer.size) failures = 0
				if (remaining <= buffer.size) delay(80)
			}
			markConnected(false)
			toTranslate.close()
			withTimeoutOrNull(30_000) { translator?.join() }
			translator?.cancel()
			listener.transcriptionCost(billedUsd)
			if (published.await() && saved.isNotEmpty()) {
				beforeSave()
				val segments = JSONArray()
				for (line in saved) segments.put(JSONObject().put("start", line.start).put("end", line.end).put("text", line.text))
				withContext(Dispatchers.IO) {
					saveTranscription(target, saved.joinToString("\n") { it.text },
						TranscriptionReceipt(label, SystemClock.elapsedRealtime() - startedAt, null, estimateUsd = estimate()), segments)
				}
			}
		} finally { streamConnected = false; socket?.cancel(); translator?.cancel() }
	}
}
