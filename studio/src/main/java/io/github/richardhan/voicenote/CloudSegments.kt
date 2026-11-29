package io.github.richardhan.voicenote

import android.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal enum class SpeechProtocol(val label: String) { Multipart("Audio API"), Chat("Chat Completions"), Gemini("Gemini") }

internal val cloudSegmentSeconds = 10..900

internal fun waveHeader(size: Int): ByteArray {
	val data = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
	data.put("RIFF".toByteArray()).putInt(size + 36).put("WAVEfmt ".toByteArray()).putInt(16)
	data.putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
	data.put("data".toByteArray()).putInt(size)
	return data.array()
}

internal fun pcmBytes(samples: FloatArray): ByteArray {
	val data = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
	for (sample in samples) data.putShort((sample * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
	return data.array()
}

internal fun pcmWave(samples: FloatArray): ByteArray = waveHeader(samples.size * 2) + pcmBytes(samples)

internal fun audioPayload(protocol: SpeechProtocol, model: String, samples: FloatArray, vocabulary: String, mp3: Boolean = false): JSONObject {
	val bytes = if (mp3) cloudMp3(samples) else pcmWave(samples)
	return audioEnvelope(protocol, model, Base64.encodeToString(bytes, Base64.NO_WRAP), vocabulary, mp3)
}

internal fun audioEnvelope(protocol: SpeechProtocol, model: String, data: String, vocabulary: String, mp3: Boolean): JSONObject {
	val prompt = "Transcribe this audio in its original language. Return only the spoken words." +
		if (vocabulary.isBlank()) "" else "\nPreferred names and spellings:\n$vocabulary"
	return when (protocol) {
		SpeechProtocol.Chat -> {
			val parts = JSONArray().put(JSONObject().put("type", "text").put("text", prompt))
				.put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject().put("format", if (mp3) "mp3" else "wav").put("data", data)))
			JSONObject().put("model", model).put("stream", false).put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
		}
		SpeechProtocol.Gemini -> {
			val parts = JSONArray().put(JSONObject().put("text", prompt)).put(JSONObject().put("inlineData", JSONObject().put("mimeType", if (mp3) "audio/mpeg" else "audio/wav").put("data", data)))
			JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
		}
		else -> error("Multipart uses a file upload")
	}
}

internal fun generatedText(protocol: SpeechProtocol, body: JSONObject): String {
	val answer = if (protocol == SpeechProtocol.Gemini) {
		val parts = body.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
		(0 until parts.length()).map { parts.getJSONObject(it) }.filterNot { it.optBoolean("thought") }.joinToString("") { it.optString("text") }
	} else body.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
	return answer.trim().also { require(it.isNotBlank()) }
}

internal suspend fun segmentedTranscript(file: File, endpoint: String, model: String, protocol: SpeechProtocol, vocabulary: String,
	seconds: Int, concurrent: Int, skipSilence: Boolean, effort: String?, mp3: Boolean = false, retry: Boolean = false, warn: Boolean = true, request: (JSONObject, CloudAudioUpload) -> JSONObject) = supervisorScope {
	require(seconds in cloudSegmentSeconds && concurrent in 1..6)
	val identity = (listOf(endpoint, model, protocol.name, vocabulary, seconds, skipSilence, file.length(), file.lastModified()) + listOfNotNull(effort, "mp3".takeIf { mp3 })).joinToString("\u0000")
	val checkpoint = File(file.parentFile, file.name + "." + transcriptDigest(identity).toHexString() + ".checkpoint")
	val completed = if (checkpoint.exists()) JSONArray(checkpoint.readText()) else JSONArray()
	// Include queued PCM and MP3 encoder buffers in the parallel request budget.
	val bytesPerRequest = seconds * 16000L * 24
	val heapLimit = (Runtime.getRuntime().maxMemory() / 2 / bytesPerRequest).toInt().coerceAtLeast(1)
	val slots = Semaphore(minOf(concurrent, heapLimit))
	val tasks = mutableListOf<Job>()
	val failure = AtomicReference<Exception?>(null)
	var index = 0
	var offset = 0L
	val began = android.os.SystemClock.elapsedRealtime()
	suspend fun segment(samples: CloudPcm) {
		currentCoroutineContext().ensureActive()
		val part = index++
		val start = offset / 16000.0
		offset += samples.size
		val end = offset / 16000.0
		failure.get()?.let { throw it }
		if (synchronized(completed) { completed.optJSONObject(part) != null }) return
		slots.acquire()
		failure.get()?.let { slots.release(); throw it }
		tasks.add(launch(Dispatchers.IO) {
			try {
				val row = JSONObject().put("start", start).put("end", end)
				if (skipSilence && samples.silent) {
					row.put("text", "[silence]").put("cost", "0").put("tokens", 0).put("requests", 0)
				} else {
					val response = transcribeSegment(samples, start, model, protocol, vocabulary, mp3, retry, request)
					for (key in response.keys()) row.put(key, response.get(key))
				}
				synchronized(completed) {
					completed.put(part, row)
					writeSidecar(checkpoint, completed.toString())
				}
			} catch (e: CancellationException) { throw e }
			catch (e: Exception) { failure.compareAndSet(null, e) }
			finally { slots.release() }
		})
	}
	try {
		var blocks = ArrayList<ByteArray>()
		var silent = true
		suspend fun collect(chunk: FloatArray) {
			blocks.add(pcmBytes(chunk))
			if (silent && skipSilence) silent = chunk.all { kotlin.math.abs(it) < 0.001f }
			if (blocks.size == seconds || chunk.size < 16_000) {
				segment(CloudPcm(blocks, silent))
				blocks = ArrayList()
				silent = true
			}
		}
		collect(decodeForSpeakers(file, ::collect, 1))
		if (blocks.isNotEmpty()) segment(CloudPcm(blocks, silent))
	}
	catch (e: CancellationException) { throw e }
	catch (e: Exception) { failure.compareAndSet(null, e) }
	tasks.joinAll()
	failure.get()?.let { throw it }
	currentCoroutineContext().ensureActive()
	require(index == completed.length())
	val rows = (0 until index).map(completed::getJSONObject)
	val costs = rows.map { reportedCostUsd(it.optString("cost"))?.toBigDecimalOrNull() }
	val tokens = rows.map { it.optLong("tokens", -1) }.takeIf { values -> values.all { it >= 0 } }?.sum()
	val totalCost = if (costs.all { it != null }) costs.filterNotNull().sumOf { it }.toPlainString() else null
	val flattened = JSONArray()
	for (row in rows) {
		val parts = row.optJSONArray("parts")
		if (parts == null) flattened.put(row) else for (i in 0 until parts.length()) flattened.put(parts.getJSONObject(i))
	}
	val lengths = rows.map { it.getString("text").length }.sorted()
	val unusual = if (warn && lengths.size >= 3) rows.indices.filter { rows[it].getString("text").length > 2.5 * lengths[lengths.size / 2] }.map { it + 1 } else emptyList()
	saveTranscription(file, rows.joinToString("\n") { it.getString("text") }, TranscriptionReceipt(model, android.os.SystemClock.elapsedRealtime() - began, totalCost, tokens, rows.sumOf { it.optInt("requests", 1) }, java.net.URI(endpoint).host, unusual.joinToString(", "), "$seconds s × $concurrent · " + (if (mp3) "MP3" else "WAV") + (effort?.let { " · $it" } ?: "")), flattened)
	check(!checkpoint.exists() || checkpoint.delete())
}

private fun filtered(body: JSONObject): Boolean {
	val reason = body.optJSONArray("choices")?.optJSONObject(0)?.optString("finish_reason")
		?: body.optJSONArray("candidates")?.optJSONObject(0)?.optString("finishReason")
	return reason in setOf("content_filter", "SAFETY", "BLOCKLIST", "PROHIBITED_CONTENT") ||
		body.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty().isNotEmpty()
}

internal suspend fun transcribeSegment(samples: CloudPcm, start: Double, model: String, mode: SpeechProtocol, vocabulary: String, mp3: Boolean,
	retry: Boolean, send: (JSONObject, CloudAudioUpload) -> JSONObject): JSONObject {
	var requests = 0
	var tokens: Long? = 0L
	var cost: java.math.BigDecimal? = java.math.BigDecimal.ZERO
	suspend fun attempt(from: Int, to: Int, max: Int): JSONObject {
		val upload = samples.upload(from, to, mp3)
		val body = audioEnvelope(mode, model, upload.marker, vocabulary, mp3)
		for (n in 1..max) {
			currentCoroutineContext().ensureActive()
			requests++
			try {
				val reply = send(body, upload)
				val usage = reply.optJSONObject("usage") ?: reply.optJSONObject("usageMetadata")
				val count = usage?.optLong("total_tokens", usage.optLong("totalTokenCount", -1)) ?: -1
				val amount = reportedCostUsd(usage?.optString("cost"))?.toBigDecimalOrNull()
				tokens = tokens?.takeIf { count >= 0 }?.plus(count)
				cost = cost?.let { if (amount != null) it + amount else null }
				return reply
			} catch (e: Exception) {
				val transient = e is java.io.IOException || (e is HttpFailure && (e.code == 429 || e.code in 500..599))
				if (n == max || !transient) throw e
				tokens = null; cost = null
				delay(500L shl (n - 1))
			}
		}
		error("Empty attempt budget")
	}
	val response = attempt(0, samples.size, if (retry) 4 else 1)
	val result = JSONObject()
	val text = if (!filtered(response)) generatedText(mode, response) else {
		val parts = JSONArray()
		val count = (samples.size / (60 * 16000)).coerceIn(1, 3)
		for (i in 0 until count) {
			val from = samples.size * i / count
			val to = samples.size * (i + 1) / count
			val reply = if (count == 1) response else attempt(from, to, 1)
			val words = if (filtered(reply)) "[${formatClipTime(((start + from / 16000.0) * 1000).toInt())}–${formatClipTime(((start + to / 16000.0) * 1000).toInt())} · filtered]" else generatedText(mode, reply)
			parts.put(JSONObject().put("start", start + from / 16000.0).put("end", start + to / 16000.0).put("text", words))
		}
		result.put("parts", parts)
		(0 until parts.length()).joinToString("\n") { parts.getJSONObject(it).getString("text") }
	}
	return result.put("text", text).put("requests", requests).put("tokens", tokens ?: -1).put("cost", cost?.toPlainString() ?: JSONObject.NULL)
}
