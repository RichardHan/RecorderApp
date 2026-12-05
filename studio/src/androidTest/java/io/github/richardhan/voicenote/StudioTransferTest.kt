package io.github.richardhan.voicenote

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StudioTransferTest {
	@Test fun importsAndRetriesWithoutOverwritingEdits() = runBlocking {
		val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as StudioApplication
		val source = File.createTempFile("migration", ".wav", app.cacheDir)
		val zip = File.createTempFile("transfer", ".zip", app.cacheDir)
		val id = System.currentTimeMillis()
		source.writeBytes(pcmWave(FloatArray(16000) { 0.2f }))
		val hash = source.digestHex("SHA-256")
		val saved = File(File(app.filesDir, "audio"), "legacy-$id-$hash.wav")
		fun archive(digest: String) = ZipOutputStream(zip.outputStream()).use { output ->
			fun entry(name: String, data: ByteArray) { output.putNextEntry(ZipEntry(name)); output.write(data); output.closeEntry() }
			val info = JSONObject().put("id",id).put("title","Meeting").put("name","Meeting.wav").put("sha256",digest)
				.put("recordedAt","2021-05-03T13:47:00").put("notes","Agenda").put("favorite",true).put("category","Work")
				.put("bookmarks",JSONArray().put(JSONObject().put("ms",400).put("label","Decision")))
				.put("tasks",JSONArray().put(JSONObject().put("text","Call supplier").put("done",true)))
				.put("draft","Approved for release").put("decisions",JSONArray().put(JSONObject().put("text","Ship").put("ms",0)))
				.put("photos",JSONArray())
			entry("studio-transfer.json", JSONObject().put("version",1).put("recordings",JSONArray().put(id)).toString().toByteArray())
			entry("$id/audio",source.readBytes())
			entry("$id/library.json",info.toString().toByteArray())
			entry("$id/transcript.txt","Hello team".toByteArray())
			entry("$id/summary.md","Approved".toByteArray())
		}
		try {
			archive("0".repeat(64))
			assertTrue(runCatching { importStudioTransfer(app,app.library,zip) { _,_ -> } }.isFailure)
			assertFalse(saved.exists())
			archive(hash)
			importStudioTransfer(app, app.library, zip) { _,_ -> }
			assertArrayEquals(source.readBytes(),saved.readBytes())
			assertEquals(legacyRecordingTime("2021-05-03T13:47:00"), saved.lastModified())
			assertEquals("Hello team",readTranscript(saved))
			val meeting = MeetingNotes(saved, readTranscript(saved))
			assertEquals("Approved for release", meeting.draft()?.first)
			assertEquals("Ship", meeting.read(MeetingTool.Decisions)?.points?.single()?.text)
			assertEquals(listOf(CheckedTask("Call supplier",true)),MeetingNotes(saved,readTranscript(saved)).tasks())
			assertEquals(listOf(RecordingMarker(400,"Decision")),app.library.catalog.markers(saved))
			assertEquals("Work",app.library.catalog.value(saved,"category"))
			assertEquals("Approved",summaryFile(saved,readTranscript(saved)).readText())
			withContext(Dispatchers.Main) { app.library.catalog.update(saved,"notes" to "Edited after import") }
			importStudioTransfer(app, app.library, zip) { _,_ -> }
			assertEquals("Edited after import",app.library.catalog.value(saved,"notes"))
		} finally {
			if (saved.isFile) removeRecording(app,saved)
			withContext(Dispatchers.Main) { app.library.catalog.forget(saved); app.library.refresh() }
			source.delete(); zip.delete()
		}
		Unit
	}
}
