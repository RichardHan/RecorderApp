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
