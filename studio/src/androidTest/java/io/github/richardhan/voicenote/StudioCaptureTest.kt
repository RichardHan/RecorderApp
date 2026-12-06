package io.github.richardhan.voicenote

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StudioCaptureTest {
	private val instrumentation = InstrumentationRegistry.getInstrumentation()
	private val app = instrumentation.targetContext.applicationContext as StudioApplication
	private val library get() = app.library

	private fun waitFor(description: String = "recording state", condition: () -> Boolean) {
		val end = SystemClock.elapsedRealtime() + 10000
		while (SystemClock.elapsedRealtime() < end) {
			var met = false
			instrumentation.runOnMainSync { met = condition() }
			if (met) return
			SystemClock.sleep(100)
		}
		fail("Timed out waiting for $description")
	}

	@Test fun notificationSavesRecordingAfterActivityCloses() {
		val automation = instrumentation.uiAutomation
		automation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
		if (Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
		val activity = instrumentation.startActivitySync(Intent(app, StudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
		val notifications = app.getSystemService(NotificationManager::class.java)
		val before = library.files.toSet()
		var result: File? = null
		try {
			instrumentation.runOnMainSync {
				library.updateAgenda("Review release dates")
				library.configure(CaptureFormat.AAC, 1)
				activity.controlCapture(CaptureAction.START)
			}
			waitFor { library.started != 0L }
			SystemClock.sleep(650)
			instrumentation.runOnMainSync { library.captureBookmark(); activity.finish() }
			waitFor { activity.isDestroyed }
			fun press(label: Int) {
				val title = app.getString(label)
				var action: android.app.PendingIntent? = null
				waitFor("notification action '$title'") {
					val notification = notifications.activeNotifications.firstOrNull { it.id == 10 }?.notification
					action = notification?.actions?.firstOrNull { it.title.toString() == title }?.actionIntent
					action != null
				}
				requireNotNull(action).send()
			}
			press(R.string.pause_recording)
			waitFor { library.isPaused }
			press(R.string.resume_recording)
			waitFor { !library.isPaused }
			SystemClock.sleep(400)
			press(R.string.stop)
			waitFor { library.started == 0L && (library.files - before).size == 1 }
			val file = (library.files - before).single()
			result = file
			val extractor = MediaExtractor()
			try {
				extractor.setDataSource(file.path)
				assertEquals(MediaFormat.MIMETYPE_AUDIO_AAC, extractor.getTrackFormat(0).getString(MediaFormat.KEY_MIME))
			} finally { extractor.release() }
			assertTrue(LibraryCatalog(app).markers(file).single().ms > 0)
			assertEquals("Review release dates", LibraryCatalog(app).value(file, "notes"))
			assertEquals("", library.agenda)
		} finally {
			instrumentation.runOnMainSync { activity.finish(); app.stopService(Intent(app, CaptureService::class.java)) }
			result?.delete()
			instrumentation.runOnMainSync { library.refresh() }
		}
	}

	@Test fun recordsEveryCodecAdvertisedByTheDevice() {
		instrumentation.uiAutomation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
		val activity = instrumentation.startActivitySync(Intent(app, StudioActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
		val previous = library.format
		val quality = library.quality
		val beforeNames = library.names.defaults()
		library.names.save(FileDefaults("Session", "Excerpt", "Studio artist", true))
		try {
			val formats = supportedCaptureFormats()
			assertTrue(CaptureFormat.AAC in formats)
			for (format in formats) {
				val before = library.files.toSet()
				instrumentation.runOnMainSync { library.configure(format, 1); activity.controlCapture(CaptureAction.START) }
				waitFor { library.started != 0L }
				SystemClock.sleep(750)
				instrumentation.runOnMainSync { activity.controlCapture(CaptureAction.FINISH) }
				waitFor { library.started == 0L }
				val saved = (library.files - before).single()
				try {
					assertEquals(format.ext, saved.extension)
					assertTrue(saved.nameWithoutExtension.matches(Regex("Session-[0-9]{4,}")))
					assertEquals(saved.nameWithoutExtension, library.catalog.title(saved))
					assertEquals("Studio artist", library.catalog.value(saved, "artist"))
					if (format == CaptureFormat.AAC || format == CaptureFormat.OPUS) {
						kotlinx.coroutines.runBlocking { applyArtistTag(app, saved) }
						assertEquals(format.name, "done", library.catalog.value(saved, "artistTag"))
					}
					val media = android.media.MediaMetadataRetriever()
					try {
						media.setDataSource(saved.path)
						assertTrue(requireNotNull(media.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong() > 0)
					} finally { media.release() }
				} finally {
					saved.delete()
					instrumentation.runOnMainSync { library.refresh() }
				}
			}
		} finally {
			library.names.save(beforeNames)
			instrumentation.runOnMainSync { library.configure(previous, quality); activity.finish(); app.stopService(Intent(app, CaptureService::class.java)) }
		}
	}

	@Test fun catalogRestoresOriginalRecordingAndMetadata() {
		val file = File.createTempFile("catalog-", ".m4a", File(app.filesDir, "audio").apply { mkdirs() })
		try {
			val catalog = library.catalog
			catalog.update(file, "title" to "Meet", "category" to "Work")
			val marks = listOf(RecordingMarker(15, "a,\"b\""))
			catalog.saveMarkers(file, marks)
			library.refresh()
			library.trash(file)
			assertFalse(file in library.files)
			assertTrue(file in library.trashedFiles)
			val reopened = LibraryCatalog(app)
			assertEquals("Work", reopened.value(file, "category"))
			assertEquals(marks, reopened.markers(file))
			assertEquals("milliseconds,label\r\n15,\"a,\"\"b\"\"\"\r\n", markerCsv(marks))
			catalog.update(file, "trashed" to "")
			assertEquals("Meet", catalog.title(file))
			assertTrue(file in library.files)
		} finally { file.delete(); library.refresh() }
	}
}
