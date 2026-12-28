package io.github.richardhan.voicenote

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile

private val legacyEntry = Regex("""([0-9]+(?:_[^/\\]{1,60})?)/(transcript\.txt|summary\.md|chat\.json)""")

internal fun legacyRecordings(zip: ZipFile): List<String> {
	require(zip.getEntry("index.csv") != null && zip.size() <= 50000)
	return zip.entries().asSequence().mapNotNull { legacyEntry.matchEntire(it.name)?.groupValues?.get(1) }
		.distinct().sorted().toList().also { require(it.isNotEmpty()) }
}

internal fun validateLegacyChat(body: String): JSONObject {
	val history = JSONObject(body)
	history.getLong("recordingId")
	val messages = history.getJSONArray("messages")
	for (i in 0 until messages.length()) messages.getJSONObject(i).apply {
		require(getString("role") in listOf("USER", "ASSISTANT"))
		getString("text")
	}
	return history
}

private val legacyCue = Regex("""(?m)^\[(\d{2,}):(\d{2}):(\d{2})\.(\d{3})[–-](\d{2,}):(\d{2}):(\d{2})\.(\d{3})]$""")

internal fun legacyTiming(text: String): String? {
	val normalized = text.replace("\r\n", "\n")
	val rows = JSONArray()
	for (block in normalized.split(Regex("\n[\t ]*\n"))) {
		val cue = legacyCue.find(block) ?: continue
		fun seconds(index: Int): Double {
			val groups = cue.groupValues
			return groups[index].toDouble() * 3600 + groups[index + 1].toInt() * 60 + groups[index + 2].toInt() + groups[index + 3].toInt() / 1000.0
		}
		val words = block.substring(cue.range.last + 1).trim()
		val start = seconds(1)
		val end = seconds(5)
		if (end > start && words.isNotBlank()) rows.put(JSONObject().put("start", start).put("end", end).put("text", words))
	}
	return if (rows.length() == 0) null else JSONObject().put("digest", transcriptDigest(text).toHexString()).put("segments", rows).toString()
}

// The legacy ZIP has no audio fingerprint. The user explicitly pairs one listed recording with the open audio.
internal fun restoreLegacyRecording(file: File, zip: ZipFile, selected: String) {
	require(selected in legacyRecordings(zip))
	fun read(name: String): String? = zip.getEntry("$selected/$name")?.let { entry ->
		require(entry.size in 0..(8L * 1024 * 1024))
		zip.getInputStream(entry).use { it.boundedBytes(8 * 1024 * 1024).decodeToString(throwOnInvalidSequence = true) }
	}
	val parts = JSONObject()
	val text = read("transcript.txt")?.takeIf(String::isNotBlank)
	if (text != null) {
		parts.put("transcript", text)
		legacyTiming(text)?.let { parts.put("timing", it) }
	}
	read("summary.md")?.let { summary ->
		val digest = transcriptDigest(text ?: readTranscript(file)).toHexString()
		parts.put("$digest.summary", summary)
	}
	read("chat.json")?.let { body ->
		require(validateLegacyChat(body).getLong("recordingId").toString() == selected.substringBefore('_'))
		parts.put("legacy-chat.meeting", body)
	}
	require(parts.length() > 0)
	restoreDocuments(file, parts, false)
}

@Composable
internal fun LegacyAiImport(file: File, library: RecordingLibrary) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	var uri by rememberSaveable(file.name) { mutableStateOf<String?>(null) }
	var archive by remember(file) { mutableStateOf<File?>(null) }
	var options by remember(file) { mutableStateOf(emptyList<String>()) }
	var working by remember(file) { mutableStateOf(false) }
	var result by remember(file) { mutableIntStateOf(0) }
	val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri = it?.toString() }
	OutlinedButton(enabled = !working && uri == null, onClick = { select.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }) { Text(stringResource(R.string.legacy_import)) }
	LaunchedEffect(uri) {
		val current = uri ?: return@LaunchedEffect
		val temp = File.createTempFile("legacy-ai-", ".zip", context.cacheDir)
		try {
			result = 0
			options = withContext(Dispatchers.IO) {
				requireNotNull(context.contentResolver.openInputStream(Uri.parse(current))).use { input ->
					temp.outputStream().buffered().use { out ->
						val buffer = ByteArray(65536)
						var total = 0L
						while (true) {
							ensureActive()
							val size = input.read(buffer)
							if (size < 0) break
							total += size
							require(total <= 256L * 1024 * 1024)
							out.write(buffer, 0, size)
						}
					}
				}
				ZipFile(temp).use(::legacyRecordings)
			}
			archive = temp
			awaitCancellation()
		} catch (e: CancellationException) { throw e }
		catch (_: Exception) { result = R.string.document_error; uri = null }
		finally { archive = null; options = emptyList(); temp.delete() }
	}
	if (uri != null && archive == null) LinearProgressIndicator()
	val source = archive
	if (source != null) AlertDialog(onDismissRequest = { if (!working) uri = null }, title = { Text(stringResource(R.string.legacy_pair, library.catalog.title(file))) }, text = {
		LazyColumn { items(options) { name -> OutlinedButton(enabled = !working, onClick = {
			working = true
			scope.launch {
				try {
					withContext(Dispatchers.IO) { ZipFile(source).use { restoreLegacyRecording(file, it, name) } }
					library.transcriptChanged()
					result = R.string.ai_restore_done
				} catch (e: CancellationException) { throw e }
				catch (_: BackupConflict) { result = R.string.ai_restore_conflict }
				catch (_: Exception) { result = R.string.document_error }
				finally { working = false; uri = null }
			}
		}) { Text(name) } } }
	}, confirmButton = { TextButton(enabled = !working, onClick = { uri = null }) { Text(stringResource(R.string.cancel)) } })
	if (result != 0) Text(stringResource(result))
	val unattachedSummary by produceState("", file, library.transcriptRevision) {
		value = withContext(Dispatchers.IO) { summaryFile(file, "").takeIf(File::isFile)?.readText().orEmpty() }
	}
	if (unattachedSummary.isNotBlank()) {
		var expanded by remember { mutableStateOf(false) }
		OutlinedButton(onClick = { expanded = !expanded }) { Text(stringResource(R.string.meeting_summary)) }
		if (expanded) androidx.compose.foundation.text.selection.SelectionContainer { Text(unattachedSummary) }
	}
	var show by remember { mutableStateOf(false) }
	val log = File(file.parentFile, file.name + ".legacy-chat.meeting")
	if (remember(file, library.transcriptRevision) { log.isFile }) OutlinedButton(onClick = { show = true }) { Text(stringResource(R.string.legacy_chat)) }
	if (show) {
		val messages by produceState(JSONArray(), log, library.transcriptRevision) {
			value = withContext(Dispatchers.IO) { validateLegacyChat(log.readText()).getJSONArray("messages") }
		}
		AlertDialog(onDismissRequest = { show = false }, title = { Text(stringResource(R.string.legacy_chat)) }, text = {
			Column(Modifier.verticalScroll(rememberScrollState())) {
				for (i in 0 until messages.length()) {
					val row = messages.getJSONObject(i)
					Text(row.getString("text"), style = if (row.getString("role") == "USER") MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium)
					val refs = row.optJSONArray("citations") ?: continue
					for (j in 0 until refs.length()) {
						val ms = refs.optJSONObject(j)?.optLong("startMs", -1) ?: -1
						if (ms >= 0 && file.extension in audioTypes) OutlinedButton(enabled = library.started == 0L, onClick = { context.playRecording(file, ms) }) {
							Text(formatClipTime(ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()))
						}
					}
				}
			}
		}, confirmButton = { TextButton(onClick = { show = false }) { Text(stringResource(R.string.done)) } })
	}
}
