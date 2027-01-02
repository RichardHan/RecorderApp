package io.github.richardhan.voicenote

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun AndroidRecordingSettings() {
	val context = LocalContext.current
	val manager = context.getSystemService(PowerManager::class.java)
	var exempt by remember { mutableStateOf(manager.isIgnoringBatteryOptimizations(context.packageName)) }
	var failed by remember { mutableStateOf(false) }
	val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
		exempt = manager.isIgnoringBatteryOptimizations(context.packageName)
	}
	SettingsRow(stringResource(R.string.battery_title), stringResource(if (exempt) R.string.battery_free else R.string.battery_limited)) {
		failed = false
		try {
			val intent = if (exempt) Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
				else Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.fromParts("package", context.packageName, null))
			settings.launch(intent)
		} catch (_: ActivityNotFoundException) {
			try { settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
			catch (_: ActivityNotFoundException) { failed = true }
		}
	}
	val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
	SettingsRow(stringResource(R.string.app_language), locale.getDisplayName(locale)) {
		val system = Intent(Settings.ACTION_LOCALE_SETTINGS)
		val intent = if (android.os.Build.VERSION.SDK_INT >= 33) Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)) else system
		try { context.startActivity(intent) } catch (_: ActivityNotFoundException) {
			try { context.startActivity(system) } catch (_: ActivityNotFoundException) { failed = true }
		}
	}
	if (failed) Text(stringResource(R.string.android_settings_failed))
}

@Composable
internal fun AiBackupActions(library: RecordingLibrary, file: File) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	var busy by remember(file) { mutableStateOf(false) }
	var result by remember(file) { mutableIntStateOf(0) }
	fun transfer(uri: Uri?, restore: Boolean) {
		if (uri == null) return
		busy = true
		result = 0
		val fields = aiCatalogFields.associateWith { library.catalog.value(file, it) }
		scope.launch {
			try {
				applyArtistTag(context, file)
				if (restore) {
					val restored = withContext(Dispatchers.IO) {
						requireNotNull(context.contentResolver.openInputStream(uri)).use { restoreAiBackup(file, fields, it) }
					}
					library.catalog.update(file, *restored.filterKeys { library.catalog.value(file, it).isEmpty() }.toList().toTypedArray())
					library.transcriptChanged()
				} else withContext(Dispatchers.IO) {
					requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).buffered().use { writeAiBackup(file, fields, it) }
				}
				result = if (restore) R.string.ai_restore_done else R.string.ai_export_done
			} catch (e: CancellationException) { throw e }
			catch (_: DifferentRecording) { result = R.string.ai_restore_wrong }
			catch (_: BackupConflict) { result = R.string.ai_restore_conflict }
			catch (_: Exception) { result = R.string.document_error }
			finally { busy = false }
		}
	}
	val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { transfer(it, false) }
	val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { transfer(it, true) }
	OutlinedButton(enabled = !busy, onClick = { save.launch(file.nameWithoutExtension + ".studio-ai.json") }) { Text(stringResource(R.string.ai_export_backup)) }
	OutlinedButton(enabled = !busy, onClick = { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text(stringResource(R.string.ai_restore_backup)) }
	if (busy) LinearProgressIndicator()
	if (result != 0) Text(stringResource(result))
}

@Composable
internal fun CollectionChatsPanel(collection: File) {
	val context = LocalContext.current
	val scope = rememberCoroutineScope()
	var result by remember { mutableIntStateOf(0) }
	var busy by remember { mutableStateOf(false) }
	var revision by remember { mutableIntStateOf(0) }
	var browse by remember { mutableStateOf(false) }
	val logs by produceState(emptyList<File>(), revision, browse) {
		value = withContext(Dispatchers.IO) { recordingChats(collection) }
	}
	fun transfer(uri: Uri?, restore: Boolean) {
		if (uri == null) return
		busy = true
		scope.launch {
			try {
				withContext(Dispatchers.IO) {
					if (restore) requireNotNull(context.contentResolver.openInputStream(uri)).use { restoreCollectionChats(collection, it) }
					else requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { writeCollectionChats(collection, it) }
				}
				revision++
				result = if (restore) R.string.ai_restore_done else R.string.ai_export_done
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { result = R.string.document_error }
			finally { busy = false }
		}
	}
	val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { transfer(it, false) }
	val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { transfer(it, true) }
	OutlinedButton(enabled = !busy && logs.isNotEmpty(), onClick = { save.launch("studio-collection-chats.json") }) { Text(stringResource(R.string.collection_backup)) }
	OutlinedButton(enabled = !busy, onClick = { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) { Text(stringResource(R.string.collection_restore)) }
	if (result != 0) Text(stringResource(result))
	if (logs.isNotEmpty()) OutlinedButton(onClick = { browse = !browse }) { Text(stringResource(R.string.ai_previous_chat)) }
	if (browse) for (log in logs) key(log, revision) {
		val history by produceState("", log) {
			value = withContext(Dispatchers.IO) {
				val rows = readMessages(log)
				(0 until rows.length()).joinToString("\n\n") { i ->
					val row = rows.getJSONObject(i)
					row.getString("question") + "\n" + row.getString("answer")
				}
			}
		}
		Text(history)
	}
}
