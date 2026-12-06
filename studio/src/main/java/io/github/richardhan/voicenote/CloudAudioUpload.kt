package io.github.richardhan.voicenote

import android.util.Base64
import android.util.Base64OutputStream
import java.io.OutputStream
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** One second per PCM block except for the final block of a recording. */
internal class CloudPcm(private val blocks: List<ByteArray>, val silent: Boolean) {
	val size = blocks.sumOf { it.size / 2 }

	fun upload(from: Int, to: Int, mp3: Boolean): CloudAudioUpload {
		require(from in 0 until to && to <= size)
		val samples = to - from
		if (mp3) {
			val compressed = encodeCloudMp3(samples) { offset, target, count ->
				for (i in 0 until count) {
					val sample = from + offset + i
					val block = blocks[sample / 16_000]
					val pos = sample % 16_000 * 2
					val low = block[pos].toInt() and 255
					target[i] = ((block[pos + 1].toInt() shl 8) or low) shl 16
				}
			}
			return CloudAudioUpload(compressed.size) { it.write(compressed) }
		}
		return CloudAudioUpload(44 + samples * 2) { output ->
			output.write(waveHeader(samples * 2))
			var offset = from * 2
			while (offset < to * 2) {
				val block = blocks[offset / 32_000]
				val start = offset % 32_000
				val count = minOf(to * 2 - offset, block.size - start)
				output.write(block, start, count)
				offset += count
			}
		}
	}
}

/** Stream base64 inside the JSON string so even a 15-minute WAV never becomes a JSON-sized heap allocation. */
internal class CloudAudioUpload(private val byteCount: Int, private val writeAudio: (OutputStream) -> Unit) {
	val marker = UUID.randomUUID().toString()

	fun send(connection: HttpsURLConnection, body: JSONObject) {
		val envelope = body.toString()
		val index = envelope.indexOf(marker)
		check(index >= 0 && index == envelope.lastIndexOf(marker))
		val prefix = envelope.substring(0, index).toByteArray()
		val suffix = envelope.substring(index + marker.length).toByteArray()
		connection.setFixedLengthStreamingMode(prefix.size + ((byteCount + 2L) / 3) * 4 + suffix.size)
		connection.outputStream.use { out ->
			out.write(prefix)
			Base64OutputStream(out, Base64.NO_WRAP or Base64.NO_CLOSE).use(writeAudio)
			out.write(suffix)
		}
	}
}
