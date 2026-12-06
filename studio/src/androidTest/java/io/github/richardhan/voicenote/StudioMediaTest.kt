package io.github.richardhan.voicenote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class StudioMediaTest {
	private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as StudioApplication
	@get:Rule val folder = TemporaryFolder(app.cacheDir)

	@Test fun cutRemovesOnlySelectedSamplesAndLeavesSourceIntact() = runBlocking {
		val samples = FloatArray(3 * 16000) { if (it < 16000) 0.25f else if (it < 32000) 0.75f else -0.25f }
		val file = folder.newFile("original.wav")
		val original = pcmWave(samples)
		file.writeBytes(original)
		val spans = selectClip(listOf(ClipSpan(0, 3000)), ClipSpan(1000, 2000), true)
		assertEquals(listOf(ClipSpan(0, 1000), ClipSpan(2000, 3000)), spans)
		val edited = saveClip(app, file, spans, "Trim-0001")
		assertEquals("wav", edited.extension)
		assertEquals(44L + 64000L, edited.length())
		val result = decodeForSpeakers(edited)
		assertEquals(0.25f, result[8000], 0.001f)
		assertEquals(-0.25f, result[24000], 0.001f)
		val compressed = saveClip(app, file, spans, "Trim-AAC", compress = true)
		assertEquals("m4a", compressed.extension)
		assertTrue(requireNotNull(aacTrackDurationUs(compressed)) in 1_850_000..2_250_000)
		assertArrayEquals(original, file.readBytes())
	}

	@Test fun publicCopyFollowsTitleAndTrashWithoutRemovingPrivateAudio() = runBlocking {
		val file = File.createTempFile("public-audio-", ".wav", File(app.filesDir, "audio").apply { mkdirs() })
		val prefs = app.getSharedPreferences("public_audio", 0)
		fun worker() = androidx.work.testing.TestListenableWorkerBuilder<PublicAudioWorker>(app,
			inputData = androidx.work.workDataOf("file" to file.name)).build()
		val expected = androidx.work.ListenableWorker.Result.success()
		val bytes = pcmWave(FloatArray(16000) { 0.2f })
		try {
			file.writeBytes(bytes)
			app.library.catalog.update(file, "title" to "First " + file.nameWithoutExtension)
			assertEquals(expected, worker().doWork())
			val uri = Uri.parse(requireNotNull(prefs.getString("uri/" + file.name, null)))
			assertArrayEquals(bytes, app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
			val title = "Second " + file.nameWithoutExtension
			app.library.catalog.update(file, "title" to title)
			assertEquals(expected, worker().doWork())
			app.contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
				assertTrue(it.moveToFirst())
				assertEquals("$title.wav", it.getString(0))
			}
			app.library.catalog.update(file, "trashed" to "1")
			assertEquals(expected, worker().doWork())
			assertNull(prefs.getString("uri/" + file.name, null))
			assertTrue(file.isFile)
		} finally {
			file.delete()
			worker().doWork()
			app.library.catalog.forget(file)
		}
		Unit
	}

	@Test fun trashAndRestoreKeepRecordingAndItsMetadata() {
		val library = app.library
		val file = File.createTempFile("trash-roundtrip-", ".wav", File(app.filesDir, "audio").apply { mkdirs() })
		val bytes = pcmWave(FloatArray(1600) { 0.2f })
		try {
			file.writeBytes(bytes)
			library.catalog.update(file, "title" to "Trash test", "notes" to "Keep me")
			library.refresh()
			assertTrue(file in library.files)

			library.trash(file)
			assertFalse(file in library.files)
			assertTrue(file in library.trashedFiles)
			assertArrayEquals(bytes, file.readBytes())

			library.restore(file)
			assertTrue(file in library.files)
			assertFalse(file in library.trashedFiles)
			assertEquals("Trash test", library.catalog.title(file))
			assertEquals("Keep me", library.catalog.value(file, "notes"))
			assertArrayEquals(bytes, file.readBytes())
		} finally {
			file.delete()
			library.catalog.forget(file)
			library.refresh()
		}
	}

	@Test fun editUsesSavedPrefixAndEmbedsSourceArtist() = runBlocking {
		val before = app.library.names.defaults()
		val file = File.createTempFile("source-", ".wav", File(app.filesDir, "audio").apply { mkdirs() })
		var edited: File? = null
		try {
			val settings = FileDefaults("Notes", "Excerpt", "Default artist", false)
			app.library.names.save(settings)
			assertEquals(settings, StudioFileNames(app).defaults())
			file.writeBytes(pcmWave(FloatArray(32000) { 0.2f }))
			app.library.catalog.update(file, "artist" to "Original artist")
			val result = app.library.saveEditedClip(file, listOf(ClipSpan(0, 1000)))
			edited = result
			assertTrue(result.name.matches(Regex("Excerpt-[0-9]{8}-[0-9]{6}-[0-9]{4,}\\.wav")))
			applyArtistTag(app, result)
			assertEquals("done", app.library.catalog.value(result, "artistTag"))
			assertEquals("Original artist", org.jaudiotagger.kt.AudioTagger.read(kotlinx.io.files.Path(result.path)).tag.first(org.jaudiotagger.kt.tag.FieldKey.ARTIST))
			assertFalse(StudioFileNames.validPrefix("../clip"))
			assertEquals(16000, decodeForSpeakers(result).size)
		} finally {
			app.library.names.save(before); edited?.delete(); file.delete(); app.library.refresh()
		}
	}

	@Test fun importedSubtitlesRetainTheirTimesAndHaveNoProviderReceipt() {
		val file = folder.newFile("recording.m4a")
		val vtt = "WEBVTT\n\n1\n00:00:01.250 --> 00:00:02.500\nA &amp; B\n"
		val (text, segments) = importedTranscript(vtt)
		saveTranscription(file, text, null, segments)
		assertEquals("A & B", text)
		assertNull(loadSavedTranscript(file).receipt)
		assertEquals(listOf(TimedText(1.25, 2.5, text)), readTiming(file))
	}

	@Test fun photosAreResizedAndPrivateHistorySurvivesUntilPermanentDeletion() {
		val directory = File(app.filesDir, "audio").apply { mkdirs() }
		val audio = File.createTempFile("photo-", ".wav", directory)
		val source = folder.newFile("original.png")
		val bitmap = Bitmap.createBitmap(3200, 2400, Bitmap.Config.ARGB_8888)
		source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
		bitmap.recycle()
		try {
			val picture = copyPhoto(app, Uri.fromFile(source), audio, 1234)
			val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
			BitmapFactory.decodeFile(picture.path, options)
			assertEquals(1600, options.outWidth)
			assertEquals(1200, options.outHeight)
			assertTrue(picture.name.startsWith("000000001234-"))
			val receipt = TranscriptionReceipt("test", 100, "0")
			saveTranscription(audio, "first version", receipt)
			saveTranscription(audio, "second version", receipt)
			val history = File(directory, audio.name + ".history").listFiles()!!.single()
			assertEquals("first version", File(history, "text.txt").readText())
			val zip = ByteArrayOutputStream().also { exportTranscripts(it, listOf(audio)) }
			ZipInputStream(zip.toByteArray().inputStream()).use {
				assertEquals(audio.name + ".txt", it.nextEntry.name)
				assertEquals("second version", it.readBytes().decodeToString())
			}
			app.library.refresh()
			app.library.trash(audio)
			assertTrue(picture.exists())
			assertTrue(app.library.purge(audio))
			assertFalse(picture.exists())
			assertFalse(history.exists())
			assertFalse(transcriptFile(audio).exists())
			assertTrue(source.exists())
		} finally {
			removeRecording(app, audio)
			app.library.refresh()
		}
	}
}
