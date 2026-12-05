package io.github.richardhan.voicenote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class AiBackupTest {
	@get:Rule val folder = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
	private val chat = """[{"question":"When?","answer":"Friday","model":"synthetic"}]"""

	@Test fun restoreRenamedAudioWithEditedHistoryAndChatWithoutOverwriting() {
		val original = folder.newFile("Original.wav").apply { writeBytes(pcmWave(FloatArray(16000))) }
		val copy = original.copyTo(File(folder.newFolder(), "Imported.wav"))
		val source = "Meeting on Friday."
		saveTranscription(original, "Previous", null)
		saveTranscription(original, source, null)
		val notes = MeetingNotes(original, source)
		notes.updateTasks { listOf(CheckedTask("Send notes", true)) }
		notes.save(MeetingTool.Translation, MeetingOutput(listOf(MeetingPoint("週五開會", 0)), "繁體中文"))
		notes.saveDraft("Follow up", "Summary")
		chatFile(original, source).writeText(chat)
		summaryFile(original, source).writeText("Friday")
		File(original.parentFile, original.name + ".secret").writeText("test-secret-marker")
		val bytes = ByteArrayOutputStream().also { writeAiBackup(original, mapOf("highlights" to "Friday"), it) }.toByteArray()
		assertFalse(bytes.decodeToString().contains("test-secret-marker"))
		repeat(2) { assertEquals("Friday", restoreAiBackup(copy, emptyMap(), bytes.inputStream())["highlights"]) }
		assertEquals(source, readTranscript(copy))
		assertEquals("Previous", File(File(copy.parentFile, copy.name + ".history").listFiles()!!.single(), "text.txt").readText())
		assertEquals(chat, chatFile(copy, source).readText())
		assertEquals("Friday", summaryFile(copy, source).readText())
		assertEquals("週五開會", MeetingNotes(copy, source).read(MeetingTool.Translation, "繁體中文")!!.points.single().text)
		assertTrue(MeetingNotes(copy, source).tasks().single().done)
		assertEquals("Follow up", MeetingNotes(copy, source).draft()!!.first)

		transcriptFile(copy).writeText("Keep my edit")
		assertThrows(BackupConflict::class.java) { restoreAiBackup(copy, emptyMap(), bytes.inputStream()) }
		assertEquals("Keep my edit", readTranscript(copy))
		copy.appendText("changed")
		assertThrows(DifferentRecording::class.java) { restoreAiBackup(copy, emptyMap(), bytes.inputStream()) }
	}

	@Test fun invalidArchivePublishesNoDocumentsAndCollectionChatsRoundTrip() {
		val file = folder.newFile("source.wav")
		val manifest = JSONObject().put("format", "studio-recording-ai-1").put("audioSha256", file.digestHex("SHA-256"))
			.put("metadata", JSONObject()).put("documents", JSONObject().put("transcript", "valid").put("../outside", "invalid"))
		assertThrows(IllegalStateException::class.java) { restoreAiBackup(file, emptyMap(), manifest.toString().byteInputStream()) }
		assertFalse(transcriptFile(file).exists())
		val original = File(folder.newFolder(), "collection")
		val other = File(folder.newFolder(), "collection")
		chatFile(original, "combined").writeText(chat)
		val bytes = ByteArrayOutputStream().also { writeCollectionChats(original, it) }.toByteArray()
		repeat(2) { restoreCollectionChats(other, bytes.inputStream()) }
		assertEquals(chat, chatFile(other, "combined").readText())
	}

	@Test fun legacyZipPairsOnlyTheSelectedRecordingAndRetainsOriginalCitations() {
		val file = folder.newFile("imported.wav")
		val archive = folder.newFile("legacy.zip")
		val text = "[00:00:01.500–00:00:03.000]\nLegacy words"
		val chat = """{"recordingId":12,"messages":[{"role":"ASSISTANT","text":"Friday","citations":[{"segmentId":2,"startMs":1500}]}]}"""
		java.util.zip.ZipOutputStream(archive.outputStream()).use { out ->
			for ((name, text) in mapOf("index.csv" to "recording_id,title", "12_Weekly/transcript.txt" to text, "12_Weekly/summary.md" to "Legacy summary",
				"12_Weekly/chat.json" to chat, "13_Other/transcript.txt" to "Other words")) {
				out.putNextEntry(java.util.zip.ZipEntry(name)); out.write(text.toByteArray()); out.closeEntry()
			}
		}
		java.util.zip.ZipFile(archive).use { zip ->
			assertEquals(listOf("12_Weekly", "13_Other"), legacyRecordings(zip))
			restoreLegacyRecording(file, zip, "12_Weekly")
			assertThrows(BackupConflict::class.java) { restoreLegacyRecording(file, zip, "13_Other") }
		}
		assertEquals(text, readTranscript(file))
		assertEquals(listOf(TimedText(1.5, 3.0, "Legacy words")), readTiming(file))
		assertEquals("Legacy summary", summaryFile(file, text).readText())
		assertEquals(chat, File(file.parentFile, file.name + ".legacy-chat.meeting").readText())
		val bytes = ByteArrayOutputStream().also { writeAiBackup(file, emptyMap(), it) }.toByteArray()
		val copy = file.copyTo(File(folder.newFolder(), "copy.wav"))
		restoreAiBackup(copy, emptyMap(), bytes.inputStream())
		assertEquals(chat, File(copy.parentFile, copy.name + ".legacy-chat.meeting").readText())
	}

	@Test fun installedAppProvidesBothWidgetsAndLegacyRecordingLanguages() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val widgets = android.appwidget.AppWidgetManager.getInstance(context).installedProviders
			.filter { it.provider.packageName == context.packageName }.map { it.provider.className }
		assertTrue(StudioWidget::class.java.name in widgets)
		assertTrue(RecentRecordingsWidget::class.java.name in widgets)
		for ((lang, record) in mapOf("de" to "Aufnahme starten", "es" to "Iniciar grabación", "tr" to "Kaydı başlat",
			"hi" to "रिकॉर्डिंग शुरू करें", "bn" to "রেকর্ডিং শুরু করুন")) {
			val config = android.content.res.Configuration(context.resources.configuration)
			config.setLocale(java.util.Locale.forLanguageTag(lang))
			assertEquals(record, context.createConfigurationContext(config).getString(R.string.record))
		}
	}

	@Test fun csvIncludesAllRecordingsAndQuotesTheirTitles() {
		val a = folder.newFile("a.wav").apply { writeBytes(pcmWave(FloatArray(16000))) }
		val b = folder.newFile("b.wav")
		saveTranscription(a, "text", null)
		summaryFile(a, "text").writeText("summary")
		chatFile(a, "text").writeText(chat)
		val bytes = ByteArrayOutputStream().also { exportTranscripts(it, listOf(a, b), mapOf(a to "週五, \"會議\"")) }.toByteArray()
		val entries = ZipInputStream(bytes.inputStream()).use { zip ->
			buildMap { while (true) { val entry = zip.nextEntry ?: break; put(entry.name, zip.readBytes().decodeToString()) } }
		}
		val csv = entries.getValue("index.csv")
		assertTrue(csv.startsWith("\uFEFFrecording_id,title,recorded_at,duration_seconds,has_transcript,has_summary"))
		assertTrue(csv.contains("\"週五, \"\"會議\"\"\""))
		assertTrue(csv.contains("\"1\",\"true\",\"true\""))
		assertTrue(csv.contains("\"b.wav\"") && csv.contains("\"false\",\"false\""))
		assertTrue(entries.values.any { it == "When?\nFriday" })
	}
}
