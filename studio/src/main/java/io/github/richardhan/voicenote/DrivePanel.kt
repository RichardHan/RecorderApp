package io.github.richardhan.voicenote

import android.app.Activity
import android.content.SharedPreferences
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.*
import java.io.File

@Composable
internal fun driveAccount(prefs: SharedPreferences): String? = drivePreference(prefs, "account")

@Composable
private fun drivePreference(prefs: SharedPreferences, key: String): String? {
	var value by remember(prefs, key) { mutableStateOf(prefs.getString(key, null)) }
	DisposableEffect(prefs, key) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == key) value = prefs.getString(key, null) }
		prefs.registerOnSharedPreferenceChangeListener(listener)
		onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
	}
	return value
}

@Composable
private fun includeAiPreference(prefs: SharedPreferences, account: String): Boolean {
	val key = "ai/$account"
	var enabled by remember(account) { mutableStateOf(prefs.getBoolean(key, false)) }
	DisposableEffect(prefs, key) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == key) enabled = prefs.getBoolean(key, false) }
		prefs.registerOnSharedPreferenceChangeListener(listener)
		onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
	}
	return enabled
}

@Composable
internal fun DrivePanel() {
	val context = LocalContext.current
	val prefs = context.drivePrefs()
	val account = driveAccount(prefs)
	val scope = rememberCoroutineScope()
	var failed by remember { mutableStateOf(false) }
	var busy by remember { mutableStateOf(false) }
	val client = remember(context) { Identity.getAuthorizationClient(context) }
	fun finish(token: String?) {
		scope.launch {
			try {
				val email = withContext(Dispatchers.IO) { driveEmail(requireNotNull(token)) }
				prefs.edit().putString("account", email).apply()
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { failed = true }
			finally { busy = false }
		}
	}
	val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
		if (result.resultCode == Activity.RESULT_OK) try { finish(client.getAuthorizationResultFromIntent(result.data).accessToken) }
		catch (_: Exception) { failed = true; busy = false } else busy = false
	}
	if (account == null) TextButton(enabled = !busy, onClick = {
		busy = true
		failed = false
		client.authorize(driveRequest()).addOnSuccessListener { result ->
			val pending = result.pendingIntent
			if (result.hasResolution() && pending != null) consent.launch(IntentSenderRequest.Builder(pending).build()) else finish(result.accessToken)
		}.addOnFailureListener { failed = true; busy = false }
	}) { Text(stringResource(R.string.connect_drive)) }
	else {
		Text("Google Drive · $account")
		key(account) { DriveFolderPanel(account) }
		var auto by remember(account) { mutableStateOf(prefs.getBoolean("auto", false)) }
		val ai = includeAiPreference(prefs, account)
		var wifi by remember(account) { mutableStateOf(prefs.getBoolean("wifi", false)) }
		FlowRow {
			FilterChip(selected = auto, onClick = { auto = !auto; prefs.edit().putBoolean("auto", auto).apply() }, label = { Text(stringResource(R.string.drive_auto)) })
			FilterChip(selected = ai, onClick = {
				val enable = !ai
				prefs.edit().putBoolean("ai/$account", enable).apply()
				if (enable) context.includeSavedAiBackups(account) else WorkManager.getInstance(context).cancelAllWorkByTag("ai/$account")
			}, label = { Text(stringResource(R.string.ai_drive_include)) })
			FilterChip(selected = wifi, onClick = { wifi = !wifi; prefs.edit().putBoolean("wifi", wifi).apply() }, label = { Text(stringResource(R.string.wifi_only)) })
			TextButton(onClick = {
				prefs.edit().remove("account").remove("auto").remove("ai/$account").apply()
				WorkManager.getInstance(context).cancelAllWorkByTag("drive-backup")
			}) { Text(stringResource(R.string.disconnect_drive)) }
		}
	}
	if (failed) Text(stringResource(R.string.drive_auth_error))
}

@Composable
internal fun DriveAction(library: RecordingLibrary, file: File) {
	val context = LocalContext.current
	if (file.extension !in audioTypes) return
	val prefs = context.drivePrefs()
	val account = driveAccount(prefs) ?: return
	val destination = drivePreference(prefs, "folder/$account").orEmpty()
	val field = driveStatusField(account, destination)
	val status = library.catalog.value(file, field)
	val aiStatus = library.catalog.value(file, "$field/ai")
	TextButton(onClick = { library.catalog.update(file, field to "pending"); context.queueDrive(file, false) }) {
		Text(stringResource(when (status) {
			"pending" -> R.string.drive_pending
			"done" -> R.string.drive_done
			"failed" -> R.string.drive_retry
			"auth" -> R.string.drive_auth_error
			"folder" -> R.string.drive_folder_error
			else -> R.string.drive_upload
		}))
	}
	if (includeAiPreference(prefs, account) && aiStatus.isNotEmpty()) Text(stringResource(
		when (aiStatus) { "done" -> R.string.ai_drive_done; "pending" -> R.string.drive_pending; else -> R.string.ai_drive_failed }
	))
}

@Composable
private fun DriveFolderPanel(account: String) {
	val context = LocalContext.current
	val prefs = context.drivePrefs()
	val scope = rememberCoroutineScope()
	val client = remember(context) { Identity.getAuthorizationClient(context) }
	var dest by remember { mutableStateOf(prefs.getString("folder/$account", "").orEmpty()) }
	var name by remember { mutableStateOf(prefs.getString("folderName/$account", "").orEmpty()) }
	var busy by remember { mutableStateOf(false) }
	var error by remember { mutableStateOf(false) }
	var open by remember { mutableStateOf(false) }
	fun save(id: String, label: String) {
		if (prefs.getString("account", null) != account) return
		prefs.edit().putString("folder/$account", id).putString("folderName/$account", label).apply()
		dest = id; name = label; open = false; error = false
		context.includeSavedAiBackups(account)
	}
	fun picked(result: com.google.android.gms.auth.api.identity.AuthorizationResult) {
		val id = result.tokenResponseParams?.getString("picked_file_ids")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) }
		val token = result.accessToken
		if (id == null || token == null) { busy = false; error = true; return }
		scope.launch {
			try {
				val label = withContext(Dispatchers.IO) {
					require(driveEmail(token).equals(account, ignoreCase = true))
					driveFolderInfo(id, token).getString("name")
				}
				save(id, label)
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { error = true }
			finally { busy = false }
		}
	}
	val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { answer ->
		if (answer.resultCode == Activity.RESULT_OK) try { picked(client.getAuthorizationResultFromIntent(answer.data)) }
		catch (_: Exception) { error = true; busy = false } else busy = false
	}
	val label = when (dest) { "" -> defaultDriveFolder; "root" -> stringResource(R.string.drive_root); else -> name }
	TextButton(onClick = { open = true }) { Text(stringResource(R.string.drive_folder_current, label)) }
	if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.drive_folder_title)) }, text = {
		Column {
			TextButton(enabled = !busy, onClick = { save("", "") }) { Text(defaultDriveFolder) }
			TextButton(enabled = !busy, onClick = { save("root", "") }) { Text(stringResource(R.string.drive_root)) }
			TextButton(enabled = !busy, onClick = {
				busy = true; error = false
				client.authorize(driveRequest(account, pickFolder = true)).addOnSuccessListener { result ->
					val pending = result.pendingIntent
					if (result.hasResolution() && pending != null) picker.launch(IntentSenderRequest.Builder(pending).build())
					else picked(result)
				}.addOnFailureListener { busy = false; error = true }
			}) { Text(stringResource(R.string.drive_pick_folder)) }
			if (busy) LinearProgressIndicator()
			if (error) Text(stringResource(R.string.drive_picker_error))
		}
	}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}
