package io.github.richardhan.voicenote

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.work.*
import java.io.File
import kotlinx.coroutines.*

private fun Context.publicAudioPrefs() = getSharedPreferences("public_audio", 0)
internal fun Context.syncPublicAudio(file: File, add: Boolean = false) {
	val prefs = publicAudioPrefs()
	if (add) prefs.edit().putBoolean("enabled/" + file.name, true).apply()
	if (!prefs.getBoolean("enabled/" + file.name, false)) return
	val work = OneTimeWorkRequestBuilder<PublicAudioWorker>().setInputData(workDataOf("file" to file.name)).build()
	WorkManager.getInstance(this).enqueueUniqueWork("audio-library/" + file.name, ExistingWorkPolicy.APPEND_OR_REPLACE, work)
}

class PublicAudioWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
		val app = applicationContext as StudioApplication
		val name = inputData.getString("file") ?: return@withContext Result.failure()
		if (name != File(name).name || name.substringAfterLast('.') !in audioTypes) return@withContext Result.failure()
		val file = File(File(app.filesDir, "audio"), name)
		val prefs = app.publicAudioPrefs()
		val resolver = app.contentResolver
		var uri = prefs.getString("uri/$name", null)?.let(Uri::parse)
		try {
			val (title, trashed) = withContext(Dispatchers.Main) {
				app.library.catalog.title(file) to app.library.catalog.value(file, "trashed").isNotEmpty()
			}
			if (!file.isFile || trashed) {
				uri?.let { resolver.delete(it, null, null) }
				val edit = prefs.edit().remove("uri/$name").remove("complete/$name")
				if (!file.isFile) edit.remove("enabled/$name")
				check(edit.commit())
				return@withContext Result.success()
			}
			val displayName = title.replace(Regex("""[/\\\p{Cntrl}]"""), "_").take(160).ifBlank { file.nameWithoutExtension } + "." + file.extension
			val values = ContentValues().apply { put(MediaStore.Audio.Media.DISPLAY_NAME, displayName) }
			val existing = uri?.let { resolver.query(it, arrayOf(MediaStore.Audio.Media._ID), null, null, null)?.use { rows -> rows.moveToFirst() } } == true
			if (!existing) {
				val folder = if (Build.VERSION.SDK_INT >= 31) Environment.DIRECTORY_RECORDINGS else Environment.DIRECTORY_MUSIC
				values.put(MediaStore.Audio.Media.RELATIVE_PATH, "$folder/Studio/")
				values.put(MediaStore.Audio.Media.MIME_TYPE, audioTypes.getValue(file.extension))
				values.put(MediaStore.Audio.Media.IS_PENDING, 1)
				uri = requireNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
				check(prefs.edit().putString("uri/$name", uri.toString()).remove("complete/$name").commit())
			}
			val item = requireNotNull(uri)
			if (!prefs.getBoolean("complete/$name", false)) {
				requireNotNull(resolver.openOutputStream(item, "wt")).use { out -> file.inputStream().use { it.copyTo(out) } }
			}
			values.clear()
			values.put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
			values.put(MediaStore.Audio.Media.IS_PENDING, 0)
			check(resolver.update(item, values, null, null) == 1)
			check(prefs.edit().putBoolean("complete/$name", true).commit())
			Result.success()
		} catch (e: CancellationException) { throw e }
		catch (_: Exception) {
			if (runAttemptCount < 3) Result.retry() else {
				withContext(Dispatchers.Main) { app.library.message = R.string.document_error }
				Result.failure()
			}
		}
	}
}
