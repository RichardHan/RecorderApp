package io.github.richardhan.voicenote

import android.accounts.Account
import android.content.Context
import androidx.work.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

internal const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
internal fun driveRequest(email: String? = null, pickFolder: Boolean = false) = AuthorizationRequest.builder().apply {
	setRequestedScopes(listOf(Scope(DRIVE_SCOPE)))
	if (pickFolder) {
		setOptOutIncludingGrantedScopes(true)
		setPrompt(AuthorizationRequest.Prompt.CONSENT)
		addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_OAUTH_TRIGGER, "true")
		addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_ALLOW_FOLDER_SELECTION, "true")
		addResourceParameter(AuthorizationRequest.ResourceParameter.PICKER_MIMETYPES, folderMime)
	}
	if (email != null) setAccount(Account(email, "com.google"))
}.build()

private class DriveFailure(val status: Int) : IOException()
internal typealias HttpsOpen = (URL) -> HttpsURLConnection
internal fun openHttps(url: URL) = url.openConnection() as HttpsURLConnection

private fun driveCall(url: String, token: String, method: String = "GET", open: HttpsOpen = ::openHttps, accepted: IntRange = 200..299, write: ((HttpsURLConnection) -> Unit)? = null): Pair<String, String?> {
	val address = URL(url)
	require(address.protocol == "https" && (address.host == "www.googleapis.com" || address.host.endsWith(".googleapis.com")))
	val connection = open(address)
	try {
		connection.instanceFollowRedirects = false
		connection.requestMethod = method
		connection.connectTimeout = 15000
		connection.readTimeout = 90000
		connection.setRequestProperty("Authorization", "Bearer $token")
		write?.invoke(connection)
		val status = connection.responseCode
		if (status !in accepted) throw DriveFailure(status)
		return connection.inputStream.bufferedReader().use { it.readText() } to connection.getHeaderField("Location")
	} finally { connection.disconnect() }
}

internal fun driveEmail(token: String, open: HttpsOpen = ::openHttps): String = JSONObject(driveCall("https://www.googleapis.com/drive/v3/about?fields=user(emailAddress)", token, open = open).first)
	.getJSONObject("user").getString("emailAddress").also { require(it.isNotBlank()) }

internal fun Context.drivePrefs() = getSharedPreferences("drive_backup", Context.MODE_PRIVATE)

internal const val defaultDriveFolder = "RecorderApp Uploads"
private const val folderMime = "application/vnd.google-apps.folder"
private const val driveApi = "https://www.googleapis.com/drive/v3"
private val folderLock = Mutex()
internal class DriveFolderUnavailable : Exception()

internal fun driveFolderInfo(id: String, token: String, open: HttpsOpen = ::openHttps): JSONObject {
	require(id.matches(Regex("[A-Za-z0-9_-]+")))
	val data = JSONObject(driveCall("$driveApi/files/$id?fields=id,name,mimeType,trashed,capabilities(canAddChildren)&supportsAllDrives=true", token, open = open).first)
	if (data.getString("mimeType") != folderMime || data.optBoolean("trashed") ||
		data.optJSONObject("capabilities")?.optBoolean("canAddChildren") != true) throw DriveFolderUnavailable()
	return data
}

private suspend fun defaultFolderId(context: Context, account: String, token: String, open: HttpsOpen): String = folderLock.withLock {
	val prefs = context.drivePrefs()
	val key = "defaultFolder/$account"
	val saved = prefs.getString(key, null)
	if (saved != null) {
		try {
			driveFolderInfo(saved, token, open)
			return@withLock saved
		} catch (e: DriveFailure) { if (e.status != 404) throw e }
		catch (_: DriveFolderUnavailable) { /* Look for a writable replacement. */ }
	}
	val query = android.net.Uri.encode("trashed = false and 'root' in parents and mimeType = '$folderMime' and name = '$defaultDriveFolder'")
	val result = JSONObject(driveCall("$driveApi/files?q=$query&pageSize=2&fields=files(id),nextPageToken", token, open = open).first)
	val matches = result.getJSONArray("files")
	if (matches.length() > 1 || result.optString("nextPageToken").isNotEmpty()) throw DriveFolderUnavailable()
	val pendingKey = "newFolder/$account"
	val id = if (matches.length() == 1) {
		val found = matches.getJSONObject(0).getString("id")
		driveFolderInfo(found, token, open)
		found
	} else {
		val reserved = prefs.getString(pendingKey, null) ?: JSONObject(driveCall("$driveApi/files/generateIds?count=1", token, open = open).first)
			.getJSONArray("ids").getString(0).also { check(prefs.edit().putString(pendingKey, it).commit()) }
		val data = JSONObject().put("id", reserved).put("name", defaultDriveFolder).put("mimeType", folderMime)
		try {
			driveCall("$driveApi/files?fields=id", token, "POST", open) {
				it.doOutput = true
				it.setRequestProperty("Content-Type", "application/json")
				it.outputStream.use { out -> out.write(data.toString().toByteArray()) }
			}
		} catch (e: DriveFailure) {
			if (e.status != 409) throw e
			driveFolderInfo(reserved, token, open)
		}
		reserved
	}
	check(prefs.edit().putString(key, id).remove(pendingKey).commit())
	id
}

internal fun driveStatusField(account: String, destination: String) = "drive/$account/$destination"

internal fun driveWorkKey(account: String, destination: String, fileName: String) = "drive:$account:$destination:$fileName"

internal const val DRIVE_AUDIO_MOBILE_TAG = "drive-audio-mobile"

internal fun driveWaitsForUnmetered(wifiOnly: Boolean, isAi: Boolean, allowMobileAudio: Boolean): Boolean =
	wifiOnly && (isAi || !allowMobileAudio)

// Keep the original WorkManager ID so a tap racing the scheduler cannot create a second uploader.
internal suspend fun Context.allowMobileForQueuedAudio(file: File, account: String, destination: String) =
	withContext(Dispatchers.IO) {
		val prefs = drivePrefs()
		if (prefs.getString("account", null) != account ||
			prefs.getString("folder/$account", "").orEmpty() != destination ||
			prefs.getBoolean("authNeeded/$account", false)) return@withContext
		val manager = WorkManager.getInstance(this@allowMobileForQueuedAudio)
		val pending = manager.getWorkInfosForUniqueWork(driveWorkKey(account, destination, file.name))
			.get(15, TimeUnit.SECONDS).singleOrNull { !it.state.isFinished } ?: return@withContext
		if (pending.state == WorkInfo.State.RUNNING || DRIVE_AUDIO_MOBILE_TAG in pending.tags) return@withContext
		val request = OneTimeWorkRequestBuilder<DriveWorker>()
			.setId(pending.id)
			.setInputData(workDataOf("file" to file.name, "account" to account, "folder" to destination,
				"auto" to false, "allowMobileAudio" to true))
			.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
			.addTag(DRIVE_AUDIO_MOBILE_TAG)
		for (tag in pending.tags) request.addTag(tag)
		manager.updateWork(request.build()).get(15, TimeUnit.SECONDS)
		Unit
	}

internal fun Context.queueDrive(file: File, automatic: Boolean) {
	val prefs = drivePrefs()
	val account = prefs.getString("account", null) ?: return
	if (automatic && !prefs.getBoolean("auto", false)) return
	val constraints = Constraints.Builder().setRequiredNetworkType(if (prefs.getBoolean("wifi", false)) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
	val destination = prefs.getString("folder/$account", "").orEmpty()
	val work = OneTimeWorkRequestBuilder<DriveWorker>().setInputData(workDataOf("file" to file.name, "account" to account, "auto" to automatic, "folder" to destination))
		.setConstraints(constraints).addTag("drive-backup").build()
	WorkManager.getInstance(this).enqueueUniqueWork(driveWorkKey(account, destination, file.name), ExistingWorkPolicy.KEEP, work)
}

// Only failed jobs which were already authorized to upload can be resumed.
internal fun Context.resumeDriveAfterVerification() {
	val prefs = drivePrefs()
	val account = prefs.getString("account", null) ?: return
	if (prefs.getBoolean("authNeeded/$account", false) || !prefs.getBoolean("auto", false)) return
	val folder = prefs.getString("folder/$account", "").orEmpty()
	val library = (applicationContext as StudioApplication).library
	val field = driveStatusField(account, folder)
	for (file in library.files) {
		if (library.catalog.value(file, field) != "auth") continue
		if (library.catalog.value(file, "$field/resume") == "automatic") queueDrive(file, automatic = true)
	}
}

internal fun Context.includeSavedAiBackups(account: String) {
	val prefs = drivePrefs()
	if (!prefs.getBoolean("ai/$account", false)) return
	val folder = prefs.getString("folder/$account", "").orEmpty()
	val library = (applicationContext as StudioApplication).library
	val status = driveStatusField(account, folder)
	for (file in library.files) if (library.catalog.value(file, status) == "done") scheduleAiBackup(file, account, folder, false)
}

internal fun Context.scheduleAiBackup(file: File, account: String, folder: String, automatic: Boolean) {
	val prefs = drivePrefs()
	if (!prefs.getBoolean("ai/$account", false)) return
	val data = workDataOf("file" to file.name, "account" to account, "folder" to folder, "auto" to automatic, "ai" to true)
	val constraints = Constraints.Builder().setRequiredNetworkType(if (prefs.getBoolean("wifi", false)) NetworkType.UNMETERED else NetworkType.CONNECTED).build()
	val key = "drive-ai:$account:$folder:${file.name}"
	val manager = WorkManager.getInstance(this)
	manager.enqueueUniqueWork(key, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<DriveWorker>()
		.setInputData(data).setConstraints(constraints).addTag("drive-backup").addTag("ai/$account").build())
	manager.enqueueUniquePeriodicWork("$key/refresh", ExistingPeriodicWorkPolicy.UPDATE,
		PeriodicWorkRequestBuilder<DriveWorker>(6, TimeUnit.HOURS).setInitialDelay(6, TimeUnit.HOURS)
			.setInputData(data).setConstraints(constraints).addTag("drive-backup").addTag("ai/$account").build())
}

private val aiUploadLock = Mutex()

class DriveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = upload(::openHttps) { account ->
		val auth = Tasks.await(Identity.getAuthorizationClient(applicationContext).authorize(driveRequest(account)), 60, TimeUnit.SECONDS)
		if (auth.hasResolution()) null else auth.accessToken
	}

	internal suspend fun upload(
		open: HttpsOpen,
		metered: () -> Boolean = { applicationContext.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered },
		tokenFor: (String) -> String?,
	): Result = if (inputData.getBoolean("ai", false)) {
		aiUploadLock.withLock { uploadFile(open, metered, tokenFor) }
	} else uploadFile(open, metered, tokenFor)

	private suspend fun uploadFile(open: HttpsOpen, metered: () -> Boolean, tokenFor: (String) -> String?): Result = withContext(Dispatchers.IO) {
		val context = applicationContext
		val prefs = context.drivePrefs()
		val account = inputData.getString("account") ?: return@withContext Result.failure()
		val name = inputData.getString("file") ?: return@withContext Result.failure()
		val file = File(File(context.filesDir, "audio"), name)
		if (file.name != name || !file.isFile || file.extension !in audioTypes) return@withContext Result.failure()
		val library = (context as StudioApplication).library
		// Queued work from 0.3.1 retains its original root destination and idempotency key.
		val selected = inputData.getString("folder")
		val ai = inputData.getBoolean("ai", false)
		fun enabled() = (!ai || prefs.getBoolean("ai/$account", false)) && (selected == null || selected == prefs.getString("folder/$account", "").orEmpty()) && prefs.getString("account", null) == account && (!inputData.getBoolean("auto", false) || prefs.getBoolean("auto", false))
		val field = driveStatusField(account, selected ?: "root") + if (ai) "/ai" else ""
		suspend fun status(value: String, confirmationTime: String = "") = withContext(Dispatchers.Main) {
			val resume = if (!ai && selected != null && value == "auth" && inputData.getBoolean("auto", false)) "automatic" else ""
			if (ai) library.catalog.update(file, field to value, "$field/resume" to resume)
			else library.catalog.update(file, field to value, "$field/resume" to resume,
				audioDriveConfirmedAtField(field) to confirmationTime)
		}
		if (!enabled() || withContext(Dispatchers.Main) { file !in library.files }) return@withContext Result.success()
		val allowMobileAudio = !ai && inputData.getBoolean("allowMobileAudio", false)
		if (driveWaitsForUnmetered(prefs.getBoolean("wifi", false), ai, allowMobileAudio) &&
			metered()) return@withContext Result.retry()
		suspend fun completed(recovered: Boolean = false): Result {
			val confirmationTime = if (ai) "" else withContext(Dispatchers.Main) {
				driveAudioConfirmationTime(library.catalog.value(file, field),
					library.catalog.value(file, audioDriveConfirmedAtField(field)), recovered, System.currentTimeMillis())
			}
			status("done", confirmationTime)
			if (!ai && selected != null && enabled() && (!allowMobileAudio || prefs.getBoolean("auto", false))) {
				// The mobile permission is for audio only. AI follows normal automatic backup policy.
				context.scheduleAiBackup(file, account, selected, allowMobileAudio || inputData.getBoolean("auto", false))
			}
			return Result.success()
		}
		var temporary: File? = null
		try {
			val token = tokenFor(account)
			if (token.isNullOrEmpty()) { prefs.edit().putBoolean("authNeeded/$account", true).apply(); status("auth"); return@withContext Result.failure() }
			val root = "https://www.googleapis.com/drive/v3"
			if (!ai) applyArtistTag(context, file)
			if (!enabled()) return@withContext Result.success()
			val parent = when (selected) {
				null, "root" -> "root"
				"" -> defaultFolderId(context, account, token, open)
				else -> driveFolderInfo(selected, token, open).getString("id")
			}
			val content = if (ai) {
				val fields = withContext(Dispatchers.Main) { aiCatalogFields.associateWith { library.catalog.value(file, it) } }
				File.createTempFile("ai-backup-", ".json", context.cacheDir).also { snapshot ->
					temporary = snapshot
					snapshot.outputStream().buffered().use { writeAiBackup(file, fields, it) }
				}
			} else file
			val checksum = if (ai) content.digestHex("MD5") else null
			val key = if (ai) "aiFileId/$account/$parent/$name" else if (parent == "root") "id/$account/$name" else "fileId/$account/$parent/$name"
			val id = prefs.getString(key, null) ?: JSONObject(driveCall("$root/files/generateIds?count=1", token, open = open).first)
				.getJSONArray("ids").getString(0).also { check(prefs.edit().putString(key, it).commit()) }
			// A previous upload can have succeeded even if its final response was lost.
			val existing = try { JSONObject(driveCall("$root/files/$id?fields=id,size,trashed,md5Checksum,parents&supportsAllDrives=true", token, open = open).first) }
				catch (e: DriveFailure) { if (e.status == 404) null else throw e }
			val parents = existing?.optJSONArray("parents")
			val inDestination = parent == "root" || (parents != null && (0 until parents.length()).any { parents.optString(it) == parent })
			if (existing != null && existing.optString("id") == id && !existing.optBoolean("trashed") &&
				existing.optLong("size") == content.length() && inDestination && (!ai || existing.optString("md5Checksum") == checksum)) {
				return@withContext completed(recovered = true)
			}
			if (existing != null && (!ai || existing.optBoolean("trashed") || !inDestination || existing.optString("id") != id)) { status("failed"); return@withContext Result.failure() }
			val mime = if (ai) "application/json" else audioTypes.getValue(file.extension)
			val title = withContext(Dispatchers.Main) { sanitizeExportName(library.catalog.title(file)) }
			val data = JSONObject().put("name", if (ai) "$title.studio-ai.json" else "$title.${file.extension}").put("mimeType", mime)
			if (existing == null) {
				data.put("id", id)
				if (parent != "root") data.put("parents", JSONArray().put(parent))
			}
			val updatePath = if (existing == null) "" else "/$id"
			if (!enabled()) return@withContext Result.success()
			val (_, upload) = driveCall("https://www.googleapis.com/upload/drive/v3/files$updatePath?uploadType=resumable&supportsAllDrives=true", token, if (existing == null) "POST" else "PATCH", open) {
				it.doOutput = true
				it.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
				it.setRequestProperty("X-Upload-Content-Type", mime)
				it.setRequestProperty("X-Upload-Content-Length", content.length().toString())
				it.outputStream.use { stream -> stream.write(data.toString().toByteArray()) }
			}
			if (!enabled()) return@withContext Result.success()
			val job = currentCoroutineContext()
			driveCall(requireNotNull(upload), token, "PUT", open, accepted = 200..201) { connection ->
				connection.doOutput = true
				connection.setRequestProperty("Content-Type", mime)
				connection.setFixedLengthStreamingMode(content.length())
				connection.outputStream.use { out -> content.inputStream().use { input ->
					val buffer = ByteArray(65536)
					while (true) {
						job.ensureActive()
						check(enabled())
						val n = input.read(buffer)
						if (n < 0) break
						out.write(buffer, 0, n)
					}
				} }
			}
			completed()
		} catch (e: CancellationException) { throw e }
		catch (_: DriveFolderUnavailable) { status("folder"); Result.failure() }
		catch (e: Exception) {
			if (e is DriveFailure && e.status == 401) prefs.edit().putBoolean("authNeeded/$account", true).apply()
			if (!selected.isNullOrEmpty() && e is DriveFailure && e.status in listOf(403, 404)) {
				status("folder"); return@withContext Result.failure()
			}
			val retry = runAttemptCount < 4 && (e !is DriveFailure || e.status in listOf(308, 408, 409, 429) || e.status >= 500)
			status(if (e is DriveFailure && e.status == 401) "auth" else if (retry) "pending" else "failed")
			if (retry) Result.retry() else Result.failure()
		} finally { temporary?.delete() }
	}
}
