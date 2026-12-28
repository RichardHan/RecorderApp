package io.github.richardhan.voicenote

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

private val transferLock = Mutex()
private const val documentLimit = 24 * 1024 * 1024

private fun ZipFile.textEntry(name: String): String? = getEntry(name)?.let {
	require(it.size in 0..documentLimit.toLong())
	getInputStream(it).use { input -> input.boundedBytes(documentLimit).decodeToString(throwOnInvalidSequence = true) }
}

private suspend fun ZipFile.extractEntry(entry: ZipEntry, target: File) {
	require(entry.size >= 0 && entry.size < target.parentFile!!.usableSpace)
	getInputStream(entry).use { input -> target.outputStream().buffered().use { output ->
		var count = 0L
		val buffer = ByteArray(65536)
		while (true) {
			currentCoroutineContext().ensureActive()
			val n = input.read(buffer)
			if (n < 0) break
			count += n
			require(count <= entry.size)
			output.write(buffer, 0, n)
		}
		check(count == entry.size)
	} }
}

private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

private fun LibraryCatalog.importCategory(info: JSONObject) {
	val name = info.optString("category")
	if (name.isBlank() || categoryStyle(name).isNotEmpty()) return
	val glyph = when (info.optString("categoryType")) {
		"ICON_IMPORTANT" -> "★"
		"WORK" -> "◆"
		"MUSIC", "SONG" -> "♫"
		"STUDY" -> "✎"
		"MESSAGE" -> "✉"
		"GROUP" -> "♟"
		else -> "●"
	}
	decorate(name, glyph + "|" + info.optString("categoryColor"))
}

private fun transferExtension(name: String): String = when (val ext = name.substringAfterLast('.').lowercase()) {
	"3gpp" -> "3gp"
	"opus" -> "ogg"
	"mp4" -> "m4a"
	else -> ext.also { require(it in audioTypes) }
}

internal suspend fun importStudioTransfer(context: Context, library: RecordingLibrary, archive: File, progress: suspend (Int, Int) -> Unit) =
	transferLock.withLock {
		withContext(Dispatchers.IO) {
			ZipFile(archive).use { zip ->
				val manifest = JSONObject(requireNotNull(zip.textEntry("studio-transfer.json")))
				require(manifest.getInt("version") == 1)
				val records = manifest.getJSONArray("recordings")
				val ids = List(records.length()) { records.getLong(it) }
				require(ids.size == ids.distinct().size && ids.all { it >= 0 })
				val entries = zip.entries().asSequence().toList()
				require(entries.size == entries.distinctBy { it.name }.size)
				val grouped = entries.groupBy { it.name.substringBefore('/') }
				val labels = manifest.optJSONArray("categories")?.objects().orEmpty()
				withContext(Dispatchers.Main) {
					labels.forEach(library.catalog::importCategory)
					library.catalog.setCategories(library.catalog.categoryNames + labels.map { it.getString("category") }.filter(String::isNotBlank))
				}
				progress(0, ids.size)
				for ((index, id) in ids.withIndex()) {
					importTransferredFile(context, library, zip, id, grouped[id.toString()].orEmpty())
					progress(index + 1, ids.size)
				}
			}
		}
	}

private suspend fun importTransferredFile(context: Context, library: RecordingLibrary, zip: ZipFile, id: Long, entries: List<ZipEntry>) {
	val info = JSONObject(requireNotNull(zip.textEntry("$id/library.json")))
	require(info.getLong("id") == id)
	val hash = info.getString("sha256")
	require(hash.matches(Regex("[0-9a-f]{64}")))
	val extension = transferExtension(info.getString("name"))
	val parent = File(context.filesDir, "audio")
	val file = File(parent, "legacy-$id-$hash.$extension")
	if (file.isFile) { check(file.digestHex("SHA-256") == hash); return }

	val stage = Files.createTempDirectory(parent.toPath(), ".transfer-").toFile()
	try {
		val audio = File(stage, file.name)
		zip.extractEntry(requireNotNull(zip.getEntry("$id/audio")), audio)
		require(audio.digestHex("SHA-256") == hash && recordingDurationMs(audio) != null)
		legacyRecordingTime(info.optString("recordedAt"))?.let { check(audio.setLastModified(it)) }
		val markers = info.getJSONArray("bookmarks").objects().map { RecordingMarker(it.getLong("ms").also { time -> require(time >= 0) }, it.getString("label")) }
		val text = zip.textEntry("$id/transcript.txt").orEmpty()
		if (text.isNotBlank()) {
			writeSidecar(transcriptFile(audio), text)
			legacyTiming(text)?.let { writeSidecar(timingFile(audio), it) }
		}
		zip.textEntry("$id/summary.md")?.let { writeSidecar(summaryFile(audio, text), it) }
		zip.textEntry("$id/chat.json")?.let {
			require(validateLegacyChat(it).getLong("recordingId") == id)
			writeSidecar(File(stage, audio.name + ".legacy-chat.meeting"), it)
		}
		val tasks = info.getJSONArray("tasks").objects().map { CheckedTask(it.getString("text"), it.getBoolean("done")) }
		val meeting = MeetingNotes(audio, text)
		if (tasks.isNotEmpty()) meeting.updateTasks { tasks }
		info.optString("draft").takeIf(String::isNotBlank)?.let { meeting.saveDraft(it, info.optString("draftRevision")) }
		val passages = meetingPassages(audio, text)
		for ((key, tool) in listOf("chapters" to MeetingTool.Chapters, "decisions" to MeetingTool.Decisions)) {
			val points = info.optJSONArray(key)?.objects().orEmpty().map { row ->
				val time = row.optLong("ms", -1)
				val source = passages.indexOfLast { it.ms?.let { start -> start <= time } == true }.takeIf { it >= 0 }
				MeetingPoint(row.getString("text"), source)
			}
			if (points.isNotEmpty()) meeting.save(tool, MeetingOutput(points))
		}
		val legacy = File(stage, audio.name + ".legacy").apply { mkdir() }
		writeSidecar(File(legacy, "library.json"), info.toString())
		for (entry in entries.filter { it.name.startsWith("$id/history/") }) {
			val path = entry.name.removePrefix("$id/history/")
			require(path.endsWith(".json") && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it } && entry.size in 0..documentLimit.toLong())
			val target = File(legacy, "history/$path")
			target.parentFile!!.mkdirs()
			zip.extractEntry(entry, target)
			if (path.startsWith("transcripts/")) {
				val version = JSONObject(target.readText())
				val previous = version.optString("text")
				if (previous.isNotBlank() && previous != text) {
					val history = File(stage, audio.name + ".history/" + version.optLong("createdAtMillis") + "-" + java.util.UUID.nameUUIDFromBytes(previous.toByteArray()).toString())
					history.mkdirs()
					writeSidecar(File(history, "text.txt"), previous)
				}
			}
		}
		val photoStage = File(stage, "pictures").apply { mkdir() }
		val pictures = info.getJSONArray("photos").objects()
		require(pictures.size <= 30)
		val captions = pictures.mapIndexed { i, photo ->
			val ms = photo.getLong("ms").also { require(it >= 0) }
			val name = ms.toString().padStart(12, '0') + "-legacy-$i.jpg"
			val entry = requireNotNull(zip.getEntry("$id/photos/$i.jpg"))
			require(entry.size in 1..(16L * 1024 * 1024))
			val jpg = File(photoStage, name)
			zip.extractEntry(entry, jpg)
			val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
			android.graphics.BitmapFactory.decodeFile(jpg.path, bounds)
			require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
			"photo.$name" to photo.getString("caption")
		}
		val clip = if (info.has("parentId")) {
			val parentId = info.getLong("parentId").also { require(it >= 0) }
			val parentHash = info.getString("parentHash").also { require(it.matches(Regex("[0-9a-f]{64}"))) }
			val parentExt = transferExtension(info.getString("parentName"))
			listOf("clipSource" to "legacy-$parentId-$parentHash.$parentExt", "clipStart" to info.getLong("clipStart").toString())
		} else emptyList()
		val fields = clip + listOf("title" to info.getString("title"), "sourceName" to info.getString("name"),
			"category" to info.optString("category"), "notes" to info.optString("notes"),
			"favorite" to if (info.optBoolean("favorite")) "1" else "", "recordedAt" to info.optString("recordedAt")) + captions
		// The audio is published last. Until then sidecars are unreachable; retrying the same item is safe.
		for (side in stage.listFiles().orEmpty().filter { it != audio && it != photoStage }) {
			val dest = File(parent, side.name)
			if (dest.exists()) check(dest.deleteRecursively())
			check(side.renameTo(dest))
		}
		val photoDir = File(File(context.noBackupFilesDir, "photos"), file.name)
		photoDir.parentFile!!.mkdirs()
		if (photoDir.exists()) check(photoDir.deleteRecursively())
		check(photoStage.renameTo(photoDir))
		withContext(Dispatchers.Main) {
			library.catalog.update(file, *fields.toTypedArray())
			library.catalog.saveMarkers(file, markers)
			library.catalog.importCategory(info)
			check(audio.renameTo(file))
			library.refresh(); library.photosChanged(); library.transcriptChanged()
		}
	} finally { stage.deleteRecursively() }
}

@Composable
internal fun StudioTransferImport(library: RecordingLibrary) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	var busy by remember { mutableStateOf(false) }
	var count by remember { mutableStateOf("") }
	var status by remember { mutableIntStateOf(0) }
	val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
		if (uri != null) scope.launch {
			busy = true; status = 0; count = ""
			try {
				withContext(Dispatchers.IO) {
					val tmp = File.createTempFile("studio-transfer-", ".zip", context.cacheDir)
					try {
						requireNotNull(context.contentResolver.openInputStream(uri)).use { input -> tmp.outputStream().use { input.copyTo(it) } }
						importStudioTransfer(context, library, tmp) { done, total -> withContext(Dispatchers.Main) { count = "$done / $total" } }
					} finally { tmp.delete() }
				}
				status = R.string.transfer_done
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { status = R.string.import_error }
			finally { busy = false }
		}
	}
	OutlinedButton(enabled = !busy && library.started == 0L, onClick = { pick.launch(arrayOf("application/zip", "application/octet-stream")) }) {
		Text(stringResource(R.string.transfer_library))
	}
	if (busy) LinearProgressIndicator()
	if (count.isNotEmpty()) Text(count)
	if (status != 0) Text(stringResource(status))
}

@Composable
internal fun LegacyDocuments(file: File) {
	val dir = File(file.parentFile, file.name + ".legacy")
	if (!dir.isDirectory) return
	val context = LocalContext.current
	var open by remember { mutableStateOf(false) }
	var picked by remember { mutableStateOf<File?>(null) }
	OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.transfer_records)) }
	if (!open) return
	val entries by produceState(emptyList<File>(), dir) { value = withContext(Dispatchers.IO) { dir.walkTopDown().filter { it.isFile }.sortedBy { it.path }.toList() } }
	val body by produceState("", picked) { value = withContext(Dispatchers.IO) { picked?.bufferedReader()?.use { it.readText().take(48000) }.orEmpty() } }
	val info by produceState(JSONObject(), dir) { value = withContext(Dispatchers.IO) { JSONObject(File(dir,"library.json").readText()) } }
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.transfer_records)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			for ((name, label) in listOf("chapters" to R.string.meeting_chapters, "decisions" to R.string.meeting_decisions)) {
				val rows = info.optJSONArray(name)?.objects().orEmpty()
				if (rows.isNotEmpty()) Text(stringResource(label))
				for (row in rows) {
					val ms = row.optLong("ms", -1)
					if (ms >= 0) OutlinedButton(onClick = { context.playRecording(file, ms) }) { Text(formatClipTime(ms.toInt()) + " " + row.getString("text")) }
					else Text(row.getString("text"))
				}
			}
			for (entry in entries) OutlinedButton(onClick = { picked = entry }) { Text(entry.relativeTo(dir).path) }
			if (body.isNotEmpty()) SelectionContainer { Text(body) }
		}
	}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}
