package io.github.richardhan.voicenote

import android.content.Context
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jaudiotagger.kt.AudioTagger
import org.jaudiotagger.kt.tag.FieldKey
import kotlinx.io.files.Path
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal val artistTagFormats = setOf("m4a", "wav", "ogg")
private val artistWrites = Mutex()

internal fun enqueueArtistTag(context: Context, file: File) {
	val job = OneTimeWorkRequestBuilder<ArtistTagWorker>().setInputData(workDataOf("file" to file.name)).build()
	WorkManager.getInstance(context).enqueueUniqueWork("artist/${file.name}", ExistingWorkPolicy.KEEP, job)
}

internal suspend fun applyArtistTag(context: Context, file: File) = withContext(Dispatchers.IO) {
	if (file.extension !in artistTagFormats) return@withContext
	val library = (context.applicationContext as StudioApplication).library
	artistWrites.withLock {
		val artist = withContext(Dispatchers.Main.immediate) {
			library.catalog.value(file, "artist").takeIf { it.isNotBlank() && library.catalog.value(file, "artistTag") != "done" }
		} ?: return@withLock
		if (!file.isFile) return@withLock
		val copy = File.createTempFile("studio-artist-", "." + file.extension, context.cacheDir)
		try {
			val stamp = file.lastModified()
			file.copyTo(copy, overwrite = true)
			val path = Path(copy.path)
			val tag = AudioTagger.read(path).tag
			tag.set(FieldKey.ARTIST, artist)
			AudioTagger.write(path, tag)
			check(AudioTagger.read(path).tag.first(FieldKey.ARTIST) == artist)
			copy.setLastModified(stamp)
			withContext(Dispatchers.Main.immediate) {
				if (file.isFile && library.catalog.value(file, "artist") == artist) {
					Files.move(copy.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
					library.catalog.update(file, "artistTag" to "done")
				}
			}
		} catch (e: CancellationException) { throw e }
		catch (_: Exception) {
			withContext(Dispatchers.Main.immediate) { if (file.isFile) library.catalog.update(file, "artistTag" to "failed") }
		} finally { copy.delete() }
	}
}

class ArtistTagWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result {
		val name = inputData.getString("file") ?: return Result.failure()
		val file = File(File(applicationContext.filesDir, "audio"), name)
		if (file.name != name) return Result.failure()
		applyArtistTag(applicationContext, file)
		return Result.success()
	}
}
