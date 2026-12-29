package io.github.richardhan.voicenote

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** OpenAI realtime transcription wants 24 kHz PCM; the capture is 16 kHz. Linear steps of 2/3, carried across slices. */
internal class Resample16To24 {
	private var previous: Short? = null
	private var position = 0.0

	fun convert(samples: ShortArray): ShortArray {
		if (samples.isEmpty()) return samples
		// The previous slice's last sample stands at index -1 so the steps continue smoothly.
		val source = previous?.let { shortArrayOf(it) + samples } ?: samples
		val out = ArrayList<Short>(samples.size * 3 / 2 + 2)
		while (position <= source.size - 1) {
			val i = position.toInt()
			val fraction = position - i
			val a = source[i].toInt()
			val b = source[minOf(i + 1, source.size - 1)].toInt()
			out += (a + (b - a) * fraction).roundToInt().toShort()
			position += 2.0 / 3.0
		}
		// Keep the remainder relative to the last sample, which becomes index 0 of the next slice.
		position -= source.size - 1
		previous = source.last()
		return out.toShortArray()
	}
}

/**
 * Decides when to close a turn for services that leave that to the client: after speech and then a pause, or
 * after a long stretch so lines stay short. Works on 16 kHz slices of any size.
 */
internal class TurnDetector(private val pauseMs: Int = 600, private val maxMs: Int = 15_000, private val minSpeechMs: Int = 300) {
	private var noise = 200.0
	private var bufferedMs = 0.0
	private var speechMs = 0.0
	private var silenceMs = 0.0
	/** Milliseconds of audio sent since the last commit. */
	val buffered get() = bufferedMs
	val hasSpeech get() = speechMs >= minSpeechMs

	/** Adds one slice; true when the turn should be committed now. */
	fun add(samples: ShortArray): Boolean {
		if (samples.isEmpty()) return false
		var sum = 0.0
		for (sample in samples) sum += sample.toDouble() * sample
		val level = sqrt(sum / samples.size)
		val ms = samples.size / 16.0
		bufferedMs += ms
		val speaking = level > maxOf(noise * 2.5, 350.0)
		if (speaking) { speechMs += ms; silenceMs = 0.0 } else {
			silenceMs += ms
			// The noise floor follows quiet stretches slowly and drops at once to a quieter room.
			noise = if (level < noise) level else noise * 0.95 + level * 0.05
		}
		return hasSpeech && (silenceMs >= pauseMs || bufferedMs >= maxMs)
	}

	/** True when a long stretch held no speech, so the buffered silence can be dropped instead of transcribed. */
	fun idle() = !hasSpeech && bufferedMs >= 10_000

	fun reset() { bufferedMs = 0.0; speechMs = 0.0; silenceMs = 0.0 }
}

/**
 * OpenAI realtime sends text per item, and items can finish out of order. This keeps them in the order they
 * started: finished items at the front become lines in turn, the rest show as the text in progress.
 */
internal class ItemOrder {
	private class Item(val id: String, val order: Int, val startMs: Long) { var text = ""; var endMs = startMs; var done = false }
	private val items = ArrayList<Item>()
	private var next = 0

	private fun item(id: String, atMs: Long) = items.firstOrNull { it.id == id } ?: Item(id, next++, atMs).also { items += it }

	fun delta(id: String, text: String, atMs: Long): List<StreamEvent.Turn> { item(id, atMs).text += text; return flush() }
	fun committed(id: String, atMs: Long): List<StreamEvent.Turn> { item(id, atMs).endMs = atMs; return emptyList() }
	fun completed(id: String, text: String, atMs: Long): List<StreamEvent.Turn> {
		val found = item(id, atMs)
		found.text = text; found.done = true
		if (found.endMs <= found.startMs) found.endMs = atMs
		return flush()
	}
	/** Ends every item that is still open, at the end of the stream. */
	fun close(): List<StreamEvent.Turn> { items.forEach { it.done = true }; return flush() }
	val pending get() = items.isNotEmpty()

	private fun flush(): List<StreamEvent.Turn> {
		val out = mutableListOf<StreamEvent.Turn>()
		while (items.firstOrNull()?.done == true) {
			val head = items.removeAt(0)
			out += StreamEvent.Turn(head.order, head.text, true, head.startMs, head.endMs)
		}
		if (items.isNotEmpty()) {
			val head = items.first()
			out += StreamEvent.Turn(head.order, items.joinToString(" ") { it.text.trim() }.trim(), false, head.startMs, head.startMs)
		}
		return out
	}
}

/** The session.update that sets up a transcription-only OpenAI realtime session. */
internal fun openAiSessionUpdate(config: StreamConfig): JSONObject {
	val transcription = JSONObject().put("model", config.provider.model).put("delay", "medium")
		.put("prompt", "A work meeting held in English. Speakers may have Indian or other accents.")
	if (config.terms.isNotEmpty()) transcription.put("keywords", JSONArray(config.terms))
	val input = JSONObject().put("format", JSONObject().put("type", "audio/pcm").put("rate", 24000))
		.put("transcription", transcription).put("turn_detection", JSONObject.NULL)
	return JSONObject().put("type", "session.update")
		.put("session", JSONObject().put("type", "transcription").put("audio", JSONObject().put("input", input)))
}

/**
 * OpenAI realtime transcription (gpt-live-transcribe). The model has no turn detection of its own, so this socket
 * commits a turn after a pause in speech; deltas show while people speak and each completed item becomes a line.
 */
internal class OpenAiSocket(config: StreamConfig) : StreamSocket("wss://api.openai.com/v1/realtime?intent=transcription", config.key) {
	private val resample = Resample16To24()
	private val turns = TurnDetector()
	private val order = ItemOrder()
	@Volatile private var sentMs = 0L
	@Volatile private var ending = false
	/** A last commit was sent at the end and its item has not been announced yet. */
	@Volatile private var awaitingCommit = false
	private val lock = Any()

	init { socket.send(openAiSessionUpdate(config).toString()) }

	override fun read(reply: JSONObject) {
		val at = sentMs
		val events = synchronized(lock) {
			when (reply.optString("type")) {
				"conversation.item.input_audio_transcription.delta" -> order.delta(reply.optString("item_id"), reply.optString("delta"), at)
				"conversation.item.input_audio_transcription.completed" -> order.completed(reply.optString("item_id"), reply.optString("transcript"), at)
				"input_audio_buffer.committed" -> { awaitingCommit = false; order.committed(reply.optString("item_id"), at) }
				"conversation.item.input_audio_transcription.failed" -> emptyList()
				"error" -> {
					// A commit with too little audio is harmless; anything else ends this connection.
					if (reply.optJSONObject("error")?.optString("code") == "input_audio_buffer_commit_empty") { awaitingCommit = false; emptyList() }
					else { fail(); return }
				}
				else -> emptyList()
			}
		}
		for (event in events) this.events.trySend(event)
		if (ending && !awaitingCommit && synchronized(lock) { !order.pending }) finished()
	}

	override fun send(bytes: ByteArray, count: Int): Boolean {
		val shorts = ShortArray(count / 2)
		ByteBuffer.wrap(bytes, 0, count).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
		val converted = resample.convert(shorts)
		val out = ByteBuffer.allocate(converted.size * 2).order(ByteOrder.LITTLE_ENDIAN)
		for (sample in converted) out.putShort(sample)
		val payload = JSONObject().put("type", "input_audio_buffer.append").put("audio", Base64.encodeToString(out.array(), Base64.NO_WRAP))
		if (!socket.send(payload.toString())) return false
		sentMs += shorts.size / 16
		if (turns.add(shorts)) commit()
		else if (turns.idle()) { socket.send("{\"type\":\"input_audio_buffer.clear\"}"); turns.reset() }
		return true
	}

	private fun commit() {
		socket.send("{\"type\":\"input_audio_buffer.commit\"}")
		turns.reset()
	}

	/** Commits what speech is left, then ends once every item has its final text, or soon if none comes. */
	override fun end() {
		if (turns.hasSpeech) { awaitingCommit = true; commit() }
		ending = true
		if (!awaitingCommit && synchronized(lock) { !order.pending }) finished()
	}

	/** Called when the stream gives up waiting: whatever text is left becomes lines. */
	override fun drop() {
		val events = synchronized(lock) { order.close() }
		for (event in events) this.events.trySend(event)
	}
}

/** One reply from an OpenAI text model through the Responses API, with the user's OpenAI key. */
internal fun openAiTextReply(text: OpenAiText, instruction: String, input: String, cost: (Double?) -> Unit = {}): String {
	val connection = URI("https://api.openai.com/v1/responses").toURL().openConnection() as HttpsURLConnection
	try {
		connection.connectTimeout = 15000
		connection.readTimeout = 60000
		connection.requestMethod = "POST"
		connection.doOutput = true
		connection.setRequestProperty("Authorization", "Bearer ${text.key}")
		connection.setRequestProperty("Content-Type", "application/json")
		val body = JSONObject().put("model", text.model).put("instructions", instruction).put("input", input)
		connection.outputStream.use { it.write(body.toString().toByteArray()) }
		if (connection.responseCode !in 200..299) throw HttpFailure(connection.responseCode)
		val reply = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
		val usage = reply.optJSONObject("usage")
		cost(usage?.let { LivePrices.openAiTextCost(text.model, it.optLong("input_tokens"), it.optLong("output_tokens")) })
		return responseText(reply)
	} finally { connection.disconnect() }
}

/** The output text of a Responses API reply. */
internal fun responseText(response: JSONObject): String {
	val output = response.optJSONArray("output") ?: return ""
	return buildString {
		for (i in 0 until output.length()) {
			val parts = output.optJSONObject(i)?.optJSONArray("content") ?: continue
			for (j in 0 until parts.length()) {
				val part = parts.optJSONObject(j) ?: continue
				if (part.optString("type") == "output_text") append(part.optString("text"))
			}
		}
	}.trim()
}
