package io.github.richardhan.voicenote

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest

private const val maxDocumentBytes = 24 * 1024 * 1024
private const val digestPattern = "[a-f0-9]{64}"
private val meetingKey = Regex("""($digestPattern\.(Summary(\.[0-9]+-[a-f0-9-]{36})?|Actions|Decisions|Chapters|Translation(-$digestPattern)?|Outline|Cleanup|Title|Quiz|Cards)|tasks|draft|legacy-chat)\.meeting""")
private val historyKey = Regex("""history/([0-9]+-[a-f0-9-]{36})/(text\.txt|timing|usage|summary-[0-9]+\.txt)""")
private val chatKey = Regex("""$digestPattern\.chat""")
private val summaryKey = Regex("""$digestPattern\.summary""")

private fun artifact(file: File, key: String): File {
	val parent = requireNotNull(file.parentFile)
	return when {
		key == "transcript" -> transcriptFile(file)
		summaryKey.matches(key) -> File(parent, file.nameWithoutExtension + "-" + key)
		historyKey.matches(key) -> File(parent, file.name + "." + key)
		key in listOf("timing", "usage", "turns") || chatKey.matches(key) || meetingKey.matches(key) -> File(parent, file.name + "." + key)
		else -> error("Unknown recording document")
	}
}

internal fun recordingChats(file: File) = file.parentFile?.listFiles().orEmpty().filter { side ->
	side.isFile && side.name.startsWith(file.name + ".") && chatKey.matches(side.name.removePrefix(file.name + "."))
}.sortedBy { it.name }

private fun documents(file: File): Map<String, File> = buildMap {
	val transcript = transcriptFile(file)
	if (transcript.isFile) put("transcript", transcript)
	for (part in requireNotNull(file.parentFile?.listFiles())) {
		val key = part.name.removePrefix(file.name + ".")
		if (part.isFile && part.name.startsWith(file.name + ".") &&
			(key in listOf("timing", "usage", "turns") || chatKey.matches(key) || meetingKey.matches(key))) put(key, part)
		val summary = part.name.removePrefix(file.nameWithoutExtension + "-")
		if (part.isFile && summaryKey.matches(summary) && part.name.startsWith(file.nameWithoutExtension + "-")) put(summary, part)
	}
	val history = File(file.parentFile, file.name + ".history")
	if (history.isDirectory) for (entry in history.walkTopDown().maxDepth(2).filter(File::isFile)) {
		val key = "history/" + entry.relativeTo(history).invariantSeparatorsPath
		if (historyKey.matches(key)) put(key, entry)
	}
}

internal fun File.digestHex(algorithm: String): String {
	val digest = MessageDigest.getInstance(algorithm)
	inputStream().buffered().use { source ->
		val buffer = ByteArray(65536)
		while (true) {
			val count = source.read(buffer)
			if (count < 0) break
			digest.update(buffer, 0, count)
		}
	}
	return digest.digest().toHexString()
}

internal fun InputStream.boundedBytes(limit: Int): ByteArray {
	val output = java.io.ByteArrayOutputStream()
	val buffer = ByteArray(16384)
	while (true) {
		val count = read(buffer)
		if (count < 0) break
		require(count <= limit - output.size()) { "Backup exceeds size limit" }
		output.write(buffer, 0, count)
	}
	return output.toByteArray()
}

internal val aiCatalogFields = listOf("highlights", "notes", "title")

// The audio itself is transferred by the ordinary Drive worker or Android's audio picker.
internal fun writeAiBackup(file: File, fields: Map<String, String>, out: OutputStream) {
	val parts = JSONObject()
	var remaining = maxDocumentBytes
	for ((key, side) in documents(file).toSortedMap()) {
		val bytes = side.inputStream().use { it.boundedBytes(remaining) }
		remaining -= bytes.size
		parts.put(key, bytes.decodeToString(throwOnInvalidSequence = true))
	}
	val meta = JSONObject()
	for (key in aiCatalogFields) fields[key]?.takeIf(String::isNotEmpty)?.let { meta.put(key, it) }
	val json = JSONObject().put("format", "studio-recording-ai-1").put("audioSha256", file.digestHex("SHA-256"))
		.put("metadata", meta).put("documents", parts).toString().toByteArray()
	require(json.size <= maxDocumentBytes)
	out.write(json)
}

private fun validateDocument(key: String, body: String) {
	when {
		chatKey.matches(key) -> {
			val list = JSONArray(body)
			for (i in 0 until list.length()) { val row = list.getJSONObject(i); row.getString("question"); row.getString("answer") }
		}
		key == "tasks.meeting" -> {
			val list = JSONArray(body)
			for (i in 0 until list.length()) { val row = list.getJSONObject(i); row.getString("text"); row.getBoolean("done") }
		}
		key == "legacy-chat.meeting" -> validateLegacyChat(body)
		key == "draft.meeting" -> JSONObject(body).apply { getString("body"); getString("sources") }
		meetingKey.matches(key) -> {
			val result = JSONObject(body)
			result.getString("option")
			val rows = result.getJSONArray("points")
			for (i in 0 until rows.length()) rows.getJSONObject(i).getString("text")
		}
		key == "timing" || key.endsWith("/timing") -> JSONObject(body).apply { getString("digest"); getJSONArray("segments") }
		key == "turns" -> {
			val data = JSONObject(body)
			val rows = data.getJSONArray("turns")
			for (i in 0 until rows.length()) rows.getJSONArray(i).apply { getDouble(0); getDouble(1); getInt(2) }
			data.optJSONObject("names")?.let { names -> for (name in names.keys()) { name.toInt(); names.getString(name) } }
		}
	}
}

internal class BackupConflict : Exception()
internal class DifferentRecording : Exception()

// Validate every document before publishing any. Existing, identical results make retries harmless.
@Synchronized
internal fun restoreAiBackup(file: File, fields: Map<String, String>, input: InputStream): Map<String, String> {
	val json = JSONObject(input.boundedBytes(maxDocumentBytes).decodeToString(throwOnInvalidSequence = true))
	require(json.getString("format") == "studio-recording-ai-1")
	if (json.getString("audioSha256") != file.digestHex("SHA-256")) throw DifferentRecording()
	val meta = json.getJSONObject("metadata")
	val additions = mutableMapOf<String, String>()
	for (key in meta.keys()) {
		require(key in aiCatalogFields)
		val value = meta.getString(key)
		if (!fields[key].isNullOrBlank() && fields[key] != value) throw BackupConflict()
		if (value.isNotEmpty()) additions[key] = value
	}
	restoreDocuments(file, json.getJSONObject("documents"), false)
	return additions
}

internal fun writeCollectionChats(collection: File, out: OutputStream) {
	val parts = JSONObject()
	var remaining = maxDocumentBytes
	for (chat in recordingChats(collection)) {
		val bytes = chat.inputStream().use { it.boundedBytes(remaining) }
		remaining -= bytes.size
		parts.put(chat.name.removePrefix(collection.name + "."), bytes.decodeToString(throwOnInvalidSequence = true))
	}
	val bytes = JSONObject().put("format", "studio-collection-chats-1").put("documents", parts).toString().toByteArray()
	require(bytes.size <= maxDocumentBytes)
	out.write(bytes)
}

@Synchronized
internal fun restoreCollectionChats(collection: File, input: InputStream) {
	val json = JSONObject(input.boundedBytes(maxDocumentBytes).decodeToString(throwOnInvalidSequence = true))
	require(json.getString("format") == "studio-collection-chats-1")
	val dir = requireNotNull(collection.parentFile)
	check(dir.isDirectory || dir.mkdirs())
	restoreDocuments(collection, json.getJSONObject("documents"), true)
}

@Synchronized
internal fun restoreDocuments(file: File, parts: JSONObject, chatsOnly: Boolean) {
	require(parts.length() <= 8192)
	val staged = Files.createTempDirectory(file.parentFile!!.toPath(), ".restore-").toFile()
	val destinations = linkedMapOf<File, File>()
	val installed = mutableListOf<Pair<File, android.system.StructStat>>()
	try {
		for (key in parts.keys()) {
			if (chatsOnly) require(chatKey.matches(key))
			val target = artifact(file, key)
			val body = parts.getString(key)
			validateDocument(key, body)
			if (target.exists()) {
				if (target.length() != body.toByteArray().size.toLong() || target.readText() != body) throw BackupConflict()
			} else destinations[target] = File(staged, destinations.size.toString()).apply { writeText(body) }
		}
		for ((target, temp) in destinations) {
			val parent = requireNotNull(target.parentFile)
			check(parent.isDirectory || parent.mkdirs())
			val stat = android.system.Os.stat(temp.path)
			Files.move(temp.toPath(), target.toPath())
			installed.add(target to stat)
		}
	} catch (e: Exception) {
		for ((target, created) in installed.asReversed()) {
			val current = runCatching { android.system.Os.stat(target.path) }.getOrNull()
			if (current != null && current.st_dev == created.st_dev && current.st_ino == created.st_ino) target.delete()
		}
		throw e
	} finally { staged.deleteRecursively() }
}
