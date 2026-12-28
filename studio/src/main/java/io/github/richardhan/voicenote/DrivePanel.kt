package io.github.richardhan.voicenote

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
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
private fun booleanPreference(prefs: SharedPreferences, key: String): Boolean {
	var enabled by remember(prefs, key) { mutableStateOf(prefs.getBoolean(key, false)) }
	DisposableEffect(prefs, key) {
		val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed -> if (changed == key) enabled = prefs.getBoolean(key, false) }
		prefs.registerOnSharedPreferenceChangeListener(listener)
		onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
	}
	return enabled
}

internal class DriveConnection(app: Application) : AndroidViewModel(app) {
	private val prefs = app.drivePrefs()
	private val client = Identity.getAuthorizationClient(app)
	var busy by mutableStateOf(false)
		private set
	var notice by mutableStateOf<DriveAuthNotice?>(null)
		private set
	var pending by mutableStateOf<PendingIntent?>(null)
		private set

	fun authorize() {
		if (busy) return
		busy = true
		notice = null
		client.authorize(driveRequest(prefs.getString("account", null))).addOnSuccessListener { result ->
			if (result.hasResolution() && result.pendingIntent != null) pending = result.pendingIntent
			else verify(result.accessToken)
		}.addOnFailureListener { e ->
			logDriveAuthFailure(e)
			finish(driveAuthNotice(e))
		}
	}

	fun launched() { pending = null }

	fun verify(token: String?) {
		busy = true
		viewModelScope.launch {
			try {
				withContext(Dispatchers.IO) { verifyDriveConnection(prefs, token) }
				getApplication<Application>().resumeDriveAfterVerification()
				finish(0)
			} catch (e: CancellationException) { throw e }
			catch (e: Exception) {
				logDriveAuthFailure(e)
				finish(driveAuthNotice(e))
			}
		}
	}

	fun finish(message: Int) = finish(if (message == 0) null else DriveAuthNotice(message))
	fun finish(notice: DriveAuthNotice?) { pending = null; busy = false; this.notice = notice }
}

internal fun verifyDriveConnection(prefs: SharedPreferences, token: String?, open: HttpsOpen = ::openHttps) {
	require(!token.isNullOrBlank())
	val email = driveEmail(token, open)
	val account = prefs.getString("account", null)
	require(account == null || account.equals(email, ignoreCase = true))
	val confirmed = account ?: email
	prefs.edit().putString("account", confirmed).remove("authNeeded/$confirmed")
		.putString("verified/$confirmed", System.currentTimeMillis().toString()).apply()
}

@Composable
internal fun DriveAuthorizationResult(drive: DriveConnection) {
	val context = LocalContext.current
	val client = remember(context) { Identity.getAuthorizationClient(context) }
	val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
		val outcome = readAuthorizationOutcome { client.getAuthorizationResultFromIntent(result.data).accessToken }
		val notice = noticeForAuthorizationActivity(result.resultCode, outcome.statusCode, outcome.detail, outcome.accessToken)
		if (notice == null) drive.verify(outcome.accessToken)
		else {
			if (notice.message != R.string.drive_check_cancelled || outcome.cause != null || outcome.statusCode != null) {
				logDriveAuthFailure(outcome.cause, outcome.statusCode)
			}
			drive.finish(notice)
		}
	}
	LaunchedEffect(drive.pending) {
		val request = drive.pending ?: return@LaunchedEffect
		try { consent.launch(IntentSenderRequest.Builder(request).build()); drive.launched() }
		catch (e: Exception) {
			logDriveAuthFailure(e)
			drive.finish(driveAuthNotice(e))
		}
	}
}

@Composable
internal fun DrivePanel(drive: DriveConnection) {
	val context = LocalContext.current
	val prefs = context.drivePrefs()
	val account = driveAccount(prefs)
	val needsAuth = account != null && booleanPreference(prefs, "authNeeded/$account")
	val status = when {
		drive.busy -> R.string.drive_checking
		needsAuth -> R.string.drive_auth_error
		account == null -> R.string.drive_disconnected
		else -> R.string.drive_connected
	}
	Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
	if (account != null) {
		Text(account)
		drivePreference(prefs, "verified/$account")?.toLongOrNull()?.let {
			Text(stringResource(R.string.drive_last_verified, java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it))),
				style = MaterialTheme.typography.bodySmall)
		}
	}
	if (drive.busy) LinearProgressIndicator()
	val notice = drive.notice
	if (!drive.busy && notice != null) {
		Text(stringResource(notice.message))
		notice.statusLabel?.let {
			Text(stringResource(R.string.drive_auth_status, it), style = MaterialTheme.typography.bodySmall)
		}
	}
	OutlinedButton(enabled = !drive.busy, onClick = drive::authorize) {
		Text(stringResource(if (account == null || needsAuth) R.string.connect_drive else R.string.drive_check))
	}
	if (account != null) {
		key(account) { DriveFolderPanel(account) }
		var auto by remember(account) { mutableStateOf(prefs.getBoolean("auto", false)) }
		val ai = booleanPreference(prefs, "ai/$account")
		var wifi by remember(account) { mutableStateOf(prefs.getBoolean("wifi", false)) }
		Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
			StudioToggle(label = stringResource(R.string.drive_auto), checked = auto, detail = stringResource(R.string.drive_auto_scope), onCheckedChange = { auto = it; prefs.edit().putBoolean("auto", auto).apply() })
			StudioToggle(label = stringResource(R.string.drive_ai_switch), checked = ai, detail = stringResource(R.string.drive_ai_interval_hint), onCheckedChange = { enable ->
				prefs.edit().putBoolean("ai/$account", enable).apply()
				if (enable) context.includeSavedAiBackups(account) else WorkManager.getInstance(context).cancelAllWorkByTag("ai/$account")
			})
			StudioToggle(label = stringResource(R.string.drive_network_switch), checked = wifi, detail = stringResource(R.string.drive_network_hint), onCheckedChange = { wifi = it; prefs.edit().putBoolean("wifi", wifi).apply() })
			OutlinedButton(enabled = !drive.busy, onClick = {
				drive.finish(0)
				prefs.edit().remove("verified/$account").remove("authNeeded/$account").remove("account").remove("auto").remove("ai/$account").apply()
				WorkManager.getInstance(context).cancelAllWorkByTag("drive-backup")
			}) { Text(stringResource(R.string.disconnect_drive)) }
		}
	}
}

internal data class LibraryDriveTarget(val account: String, val destination: String, val needsAuth: Boolean, val metered: Boolean)

@Composable
internal fun rememberLibraryDriveTarget(): LibraryDriveTarget? {
	val context = LocalContext.current
	val prefs = remember(context) { context.drivePrefs() }
	val account = driveAccount(prefs) ?: return null
	val destination = drivePreference(prefs, "folder/$account").orEmpty()
	val auth = booleanPreference(prefs, "authNeeded/$account")
	val network = remember(context) {
		callbackFlow {
			val manager = context.getSystemService(ConnectivityManager::class.java)
			val callback = object : ConnectivityManager.NetworkCallback() {
				override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
					trySend(!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
				}
				override fun onLost(network: Network) { trySend(false) }
			}
			trySend(manager.activeNetwork != null && manager.isActiveNetworkMetered)
			val registered = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
			awaitClose { if (registered) manager.unregisterNetworkCallback(callback) }
		}
	}
	val metered by network.collectAsState(initial = false)
	return LibraryDriveTarget(account, destination, auth, metered)
}

@Composable
internal fun DriveLibraryStatus(library: RecordingLibrary, file: File, target: LibraryDriveTarget?) {
	val context = LocalContext.current
	val field = target?.let { driveStatusField(it.account, it.destination) }
	val state = if (target == null || field == null) DriveLibraryBackup.Disconnected else {
		val key = driveWorkKey(target.account, target.destination, file.name)
		val work = remember(context, key) { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(key) }
		val infos by work.collectAsState(initial = emptyList())
		val running = infos.any { it.state == WorkInfo.State.RUNNING }
		val queued = infos.filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
		driveLibraryBackup(library.catalog.value(file, field), running, queued.isNotEmpty(),
			target.metered && queued.any { it.constraints.requiredNetworkType == NetworkType.UNMETERED },
			target.needsAuth, infos.any { it.state == WorkInfo.State.FAILED })
	}
	val timestamp = field?.let { library.catalog.value(file, audioDriveConfirmedAtField(it)).toLongOrNull() }?.takeIf { it > 0 }
	val label = when (state) {
		DriveLibraryBackup.Disconnected -> stringResource(R.string.drive_row_disconnected)
		DriveLibraryBackup.Unconfirmed -> stringResource(R.string.drive_row_unconfirmed)
		DriveLibraryBackup.Queued -> stringResource(R.string.drive_row_queued)
		DriveLibraryBackup.WaitingForUnmetered -> stringResource(R.string.drive_row_waiting)
		DriveLibraryBackup.Uploading -> stringResource(R.string.drive_row_uploading)
		DriveLibraryBackup.NeedsAuth -> stringResource(R.string.drive_row_auth)
		DriveLibraryBackup.Failed -> stringResource(R.string.drive_row_failed)
		DriveLibraryBackup.Confirmed -> if (timestamp == null) stringResource(R.string.drive_row_confirmed_without_time) else {
			val date = java.util.Date(timestamp)
			val whenConfirmed = android.text.format.DateFormat.getMediumDateFormat(context).format(date) + " " +
				android.text.format.DateFormat.getTimeFormat(context).format(date)
			stringResource(R.string.drive_row_confirmed, whenConfirmed)
		}
	}
	Text(label, style = MaterialTheme.typography.bodySmall,
		color = when (state) {
			DriveLibraryBackup.Failed, DriveLibraryBackup.NeedsAuth -> MaterialTheme.colorScheme.error
			DriveLibraryBackup.Confirmed -> MaterialTheme.colorScheme.primary
			else -> MaterialTheme.colorScheme.onSurfaceVariant
		})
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
	val workKey = driveWorkKey(account, destination, file.name)
	val work = remember(context, workKey) { WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(workKey) }
	val workInfos by work.collectAsState(initial = emptyList())
	val running = workInfos.any { it.state == WorkInfo.State.RUNNING }
	val queued = workInfos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }
	val needsAuth = booleanPreference(prefs, "authNeeded/$account")
	val restricted = booleanPreference(prefs, "wifi")
	val statusLabel = driveAudioBackupStatus(status, running, queued, needsAuth, workInfos.any { it.state == WorkInfo.State.FAILED })
	Text(stringResource(statusLabel), style = MaterialTheme.typography.bodyMedium)
	val pendingMobile = workInfos.any { !it.state.isFinished && DRIVE_AUDIO_MOBILE_TAG in it.tags }
	val mobileScope = rememberCoroutineScope()
	var acceptingMobile by remember(workKey) { mutableStateOf(false) }
	var mobileError by remember(workKey) { mutableStateOf(false) }
	if (queued && pendingMobile) Text(stringResource(R.string.drive_audio_mobile_pending), style = MaterialTheme.typography.bodySmall)
	if (queued && !pendingMobile && restricted) Text(stringResource(R.string.drive_waiting_network), style = MaterialTheme.typography.bodySmall)
	if (queued && !running && !needsAuth && !pendingMobile && statusLabel != R.string.drive_done) {
		OutlinedButton(enabled = !acceptingMobile, onClick = {
			acceptingMobile = true
			mobileError = false
			mobileScope.launch {
				try {
					context.allowMobileForQueuedAudio(file, account, destination)
				} catch (e: CancellationException) {
					throw e
				} catch (_: Exception) {
					mobileError = true
				} finally {
					acceptingMobile = false
				}
			}
		}) { Text(stringResource(R.string.drive_audio_mobile_upload)) }
		if (mobileError) Text(stringResource(R.string.drive_audio_mobile_error), style = MaterialTheme.typography.bodySmall)
	}
	if (!running && !queued && statusLabel != R.string.drive_done && !needsAuth) OutlinedButton(onClick = { context.queueDrive(file, false) }) {
		Text(stringResource(if (statusLabel == R.string.drive_upload_failed || status == "folder" || status == "auth") R.string.drive_retry else R.string.drive_upload))
	}
	if (booleanPreference(prefs, "ai/$account") && aiStatus.isNotEmpty()) Text(stringResource(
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
	OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.drive_folder_current, label)) }
	if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.drive_folder_title)) }, text = {
		Column {
			OutlinedButton(enabled = !busy, onClick = { save("", "") }) { Text(defaultDriveFolder) }
			OutlinedButton(enabled = !busy, onClick = { save("root", "") }) { Text(stringResource(R.string.drive_root)) }
			OutlinedButton(enabled = !busy, onClick = {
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
