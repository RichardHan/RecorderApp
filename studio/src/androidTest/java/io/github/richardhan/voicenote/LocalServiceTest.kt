package io.github.richardhan.voicenote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker.Result
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

@RunWith(AndroidJUnit4::class)
class LocalServiceTest {
	private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as StudioApplication
	private val server = MockWebServer()
	private val certificate = HeldCertificate.Builder().commonName("Studio loopback").addSubjectAlternativeName("127.0.0.1").build()
	private val client = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
	private val open: HttpsOpen = { url ->
		(URL("https", "127.0.0.1", server.port, url.file).openConnection() as HttpsURLConnection).apply { sslSocketFactory = client.sslSocketFactory() }
	}
	private lateinit var audio: File
	private fun nextRequest() = requireNotNull(server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS)) { "No loopback request received" }
	private fun reply(code: Int, body: String = "") = server.enqueue(MockResponse().setResponseCode(code).setBody(body))

	@Before fun start() {
		server.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
		server.start(InetAddress.getByName("127.0.0.1"), 0)
		audio = File.createTempFile("service-", ".m4a", File(app.filesDir, "audio").apply { mkdirs() }).apply { writeText("synthetic audio bytes") }
		app.library.refresh()
	}
	@After fun close() {
		server.shutdown()
		audio.parentFile?.listFiles()?.filter { it.name.startsWith(audio.name + ".") && it.extension == "meeting" }?.forEach { it.delete() }
		audio.delete()
		transcriptFile(audio).delete()
		File(audio.parentFile, audio.name + ".usage").delete()
		chatFile(audio, "Synthetic meeting.").delete()
		app.library.refresh()
	}

	@Test fun driveConnectionIsSavedOnlyAfterDriveConfirmsTheAccount() {
		val prefs = app.drivePrefs()
		val account = "studio-preview@example.invalid"
		val fixture = InstrumentationRegistry.getArguments().getString("previewConnections") == "true"
		try {
			assertTrue(runCatching { verifyDriveConnection(prefs, null, open) }.isFailure)
			reply(401)
			assertTrue(runCatching { verifyDriveConnection(prefs, "expired", open) }.isFailure)
			assertNull(prefs.getString("account", null))
			nextRequest()
			reply(200, JSONObject().put("user", JSONObject().put("emailAddress", account)).toString())
			verifyDriveConnection(prefs, "synthetic", open)
			val request = nextRequest()
			assertEquals("GET", request.method)
			assertTrue(request.path!!.startsWith("/drive/v3/about?"))
			assertEquals(account, prefs.getString("account", null))
			val verified = prefs.getString("verified/$account", null)
			assertNotNull(verified)
			reply(200, """{"user":{"emailAddress":"other@example.invalid"}}""")
			assertTrue(runCatching { verifyDriveConnection(prefs, "other", open) }.isFailure)
			assertEquals(account, prefs.getString("account", null))
			assertEquals(verified, prefs.getString("verified/$account", null))
			if (fixture) {
				// Test the recording entry point with sharing enabled but no webhook or outbound events.
				app.slackPrefs().edit().putString("generation", "preview").putBoolean("live", true)
					.putBoolean("start", false).putBoolean("final", false).putBoolean("highlights", false).commit()
			}
		} finally {
			if (!fixture) prefs.edit().remove("account").remove("verified/$account").apply()
		}
	}

	@Test fun driveRecordsPreviouslyQueuedAudioWhenAuthorizationExpires() = runBlocking {
		val prefs = app.drivePrefs()
		val account = "auth-resume-test@example.invalid"
		prefs.edit().putString("account", account).putBoolean("auto", true).commit()
		try {
			val worker = TestListenableWorkerBuilder<DriveWorker>(app,
				inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "", "auto" to true)).build()
			val field = driveStatusField(account, "")
			assertEquals(Result.failure(), worker.upload(open) { null })
			assertEquals("auth", app.library.catalog.value(audio, field))
			assertEquals("automatic", app.library.catalog.value(audio, "$field/resume"))
			assertTrue(prefs.getBoolean("authNeeded/$account", false))
			assertEquals(0, server.requestCount)
		} finally {
			prefs.edit().remove("account").remove("auto").remove("authNeeded/$account").commit()
			app.library.catalog.forget(audio)
		}
	}

	@Test fun cellularOverrideOnlyAllowsTheSelectedAudioPastTheWorkerGate() = runBlocking {
		val prefs = app.drivePrefs()
		val account = "mobile-override-test@example.invalid"
		prefs.edit().putString("account", account).putBoolean("wifi", true)
			.putBoolean("ai/$account", true).commit()
		try {
			fun worker(allowMobile: Boolean, ai: Boolean = false) = TestListenableWorkerBuilder<DriveWorker>(
				app, inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "",
					"allowMobileAudio" to allowMobile, "ai" to ai)
			).build()
			assertEquals(Result.retry(), worker(false).upload(open, metered = { true }) { error("Unselected audio reached auth") })
			assertEquals(Result.retry(), worker(true, ai = true).upload(open, metered = { true }) { error("AI sidecar reached auth") })
			var authChecks = 0
			assertEquals(Result.failure(), worker(true).upload(open, metered = { true }) {
				assertEquals(account, it)
				authChecks++
				null
			})
			assertEquals(1, authChecks)
			assertEquals("auth", app.library.catalog.value(audio, driveStatusField(account, "")))
			assertTrue(prefs.getBoolean("wifi", false))
			assertEquals(0, server.requestCount)
		} finally {
			prefs.edit().remove("account").remove("wifi").remove("ai/$account")
				.remove("authNeeded/$account").commit()
			app.library.catalog.forget(audio)
		}
	}

	@Test fun driveRetryReusesIdAndChecksCompletedUpload() = runBlocking {
		val prefs = app.drivePrefs()
		val account = "studio-test@example.invalid"
		prefs.edit().putString("account", account).apply()
		try {
			val worker = TestListenableWorkerBuilder<DriveWorker>(app, inputData = workDataOf("account" to account, "file" to audio.name)).build()
			reply(200, """{"ids":["test-id"]}""")
			reply(404)
			server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", "https://www.googleapis.com/upload/test-session"))
			reply(503)
			assertEquals(Result.retry(), worker.upload(open) { "local-test-token" })
			assertTrue(nextRequest().path!!.contains("generateIds"))
			assertTrue(nextRequest().path!!.contains("test-id"))
			assertEquals("test-id", JSONObject(nextRequest().body.readUtf8()).getString("id"))
			val upload = nextRequest()
			assertEquals("PUT", upload.method)
			assertEquals(audio.readText(), upload.body.readUtf8())
			reply(200, """{"id":"test-id","size":"${audio.length()}","trashed":false}""")
			assertEquals(Result.success(), worker.upload(open) { "local-test-token" })
			assertEquals("GET", nextRequest().method)
			assertEquals(5, server.requestCount)
			assertEquals("done", app.library.catalog.value(audio, driveStatusField(account, "root")))
		} finally { prefs.edit().remove("account").remove("id/$account/${audio.name}").apply() }
	}

	@Test fun driveCreatesDedicatedFolderAndReusesItAfterLostUploadResponse() = runBlocking {
		val account = "folder-test@example.invalid"
		val prefs = app.drivePrefs()
		prefs.edit().putString("account", account).apply()
		val info = """{"id":"folder-one","name":"RecorderApp Uploads","mimeType":"application/vnd.google-apps.folder","capabilities":{"canAddChildren":true}}"""
		try {
			val worker = TestListenableWorkerBuilder<DriveWorker>(app, inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "")).build()
			reply(200, """{"files":[]}"""); reply(200, """{"ids":["folder-one"]}"""); reply(200, """{"id":"folder-one"}""")
			reply(200, """{"ids":["audio-id"]}"""); reply(404)
			server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", "https://www.googleapis.com/upload/session")); reply(503)
			assertEquals(Result.retry(), worker.upload(open) { "local" })
			assertTrue(nextRequest().path!!.contains("files?q=")); nextRequest()
			val created = JSONObject(nextRequest().body.readUtf8())
			assertEquals(defaultDriveFolder, created.getString("name"))
			assertEquals("folder-one", created.getString("id"))
			nextRequest(); nextRequest()
			val upload = JSONObject(nextRequest().body.readUtf8())
			assertEquals("folder-one", upload.getJSONArray("parents").getString(0)); nextRequest()
			reply(200, info); reply(200, """{"id":"audio-id","size":"${audio.length()}","parents":["folder-one"]}""")
			assertEquals(Result.success(), worker.upload(open) { "local" })
			assertTrue(nextRequest().path!!.contains("/folder-one?")); assertTrue(nextRequest().path!!.contains("/audio-id?"))
			assertEquals(9, server.requestCount)
		} finally { prefs.edit().remove("account").remove("defaultFolder/$account").remove("fileId/$account/folder-one/${audio.name}").apply() }
	}

	@Test fun driveUsesSelectedFolderOnlyWhileWritableAndSelected() = runBlocking {
		val account = "picker-test@example.invalid"
		val prefs = app.drivePrefs()
		prefs.edit().putString("account", account).putString("folder/$account", "meeting-folder").apply()
		val worker = TestListenableWorkerBuilder<DriveWorker>(app, inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "meeting-folder")).build()
		try {
			val field = driveStatusField(account, "meeting-folder")
		val info = """{"id":"meeting-folder","name":"Meetings","mimeType":"application/vnd.google-apps.folder","capabilities":{"canAddChildren":false}}"""
			reply(200, info)
			assertEquals(Result.failure(), worker.upload(open) { "local" })
			assertTrue(nextRequest().path!!.contains("/meeting-folder?"))
			assertEquals("folder", app.library.catalog.value(audio, driveStatusField(account, "meeting-folder")))
			reply(200, info.replace("false", "true")); reply(200, """{"ids":["picked-audio"]}"""); reply(404)
			server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", "https://www.googleapis.com/upload/picked")); reply(200)
			assertEquals(Result.success(), worker.upload(open) { "local" })
			nextRequest(); nextRequest(); nextRequest()
			assertEquals("meeting-folder", JSONObject(nextRequest().body.readUtf8()).getJSONArray("parents").getString(0))
			assertEquals(audio.readText(), nextRequest().body.readUtf8())
			prefs.edit().remove("folder/$account").apply()
			assertEquals("", app.library.catalog.value(audio, driveStatusField(account, "")))
			assertEquals("done", app.library.catalog.value(audio, field))
			assertTrue((app.library.catalog.value(audio, audioDriveConfirmedAtField(field)).toLongOrNull() ?: 0L) > 0L)
			assertEquals(Result.success(), worker.upload(open) { fail("Folder changed"); null })
			assertEquals(6, server.requestCount)
		} finally { prefs.edit().remove("account").remove("folder/$account").remove("fileId/$account/meeting-folder/${audio.name}").apply() }
	}

	@Test fun incompleteUploadAndRemoteFileMovedElsewhereCannotCreateAudioReceipt() = runBlocking {
		val account = "receipt-test@example.invalid"
		val prefs = app.drivePrefs()
		val field = driveStatusField(account, "meeting-folder")
		prefs.edit().putString("account", account).putString("folder/$account", "meeting-folder").commit()
		val worker = TestListenableWorkerBuilder<DriveWorker>(app,
			inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "meeting-folder")).build()
		val folder = """{"id":"meeting-folder","name":"Meetings","mimeType":"application/vnd.google-apps.folder","capabilities":{"canAddChildren":true}}"""
		try {
			reply(200, folder); reply(200, """{"ids":["receipt-id"]}"""); reply(404)
			server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", "https://www.googleapis.com/upload/receipt"))
			reply(308)
			assertEquals(Result.retry(), worker.upload(open) { "local-test-token" })
			assertEquals("pending", app.library.catalog.value(audio, field))
			assertEquals("", app.library.catalog.value(audio, audioDriveConfirmedAtField(field)))
			repeat(5) { nextRequest() }

			reply(200, folder)
			reply(200, """{"id":"receipt-id","size":"${audio.length()}","parents":["somewhere-else"]}""")
			assertEquals(Result.failure(), worker.upload(open) { "local-test-token" })
			assertEquals("failed", app.library.catalog.value(audio, field))
			assertEquals("", app.library.catalog.value(audio, audioDriveConfirmedAtField(field)))
			assertEquals(7, server.requestCount)
		} finally {
			prefs.edit().remove("account").remove("folder/$account")
				.remove("fileId/$account/meeting-folder/${audio.name}").commit()
			app.library.catalog.forget(audio)
		}
	}

	@Test fun driveAiBackupRequiresOptInAndUpdatesAnExistingBackupAfterEdits() = runBlocking {
		val account = "ai-backup@example.invalid"
		val prefs = app.drivePrefs()
		prefs.edit().putString("account", account).putString("folder/$account", "root").apply()
		val worker = TestListenableWorkerBuilder<DriveWorker>(app, inputData = workDataOf("account" to account, "file" to audio.name, "folder" to "root", "ai" to true)).build()
		try {
			assertEquals(Result.success(), worker.upload(open) { error("Opt-in required") })
			assertEquals(0, server.requestCount)
			prefs.edit().putBoolean("ai/$account", true).apply()
			saveTranscription(audio, "Version A", null)
			reply(200, """{"ids":["snapshot-id"]}"""); reply(404)
			fun uploadReply() = server.enqueue(MockResponse().setResponseCode(200).setHeader("Location", "https://www.googleapis.com/upload/snapshot"))
			uploadReply(); reply(200)
			assertEquals(Result.success(), worker.upload(open) { "local" })
			nextRequest(); nextRequest()
			val create = nextRequest()
			assertEquals("POST", create.method)
			assertTrue(JSONObject(create.body.readUtf8()).getString("name").endsWith(".studio-ai.json"))
			val bytes = nextRequest().body.readByteArray()
			assertEquals("Version A", JSONObject(bytes.decodeToString()).getJSONObject("documents").getString("transcript"))
			val remote = JSONObject().put("id", "snapshot-id").put("size", bytes.size).put("md5Checksum", java.security.MessageDigest.getInstance("MD5").digest(bytes).toHexString()).toString()
			reply(200, remote)
			assertEquals(Result.success(), worker.upload(open) { "local" })
			assertEquals("GET", nextRequest().method)
			transcriptFile(audio).writeText("Version B")
			reply(200, remote); uploadReply(); reply(200)
			assertEquals(Result.success(), worker.upload(open) { "local" })
			nextRequest()
			val update = nextRequest()
			assertEquals("PATCH", update.method)
			assertTrue(update.path!!.contains("/snapshot-id?"))
			assertEquals("Version B", JSONObject(nextRequest().body.readUtf8()).getJSONObject("documents").getString("transcript"))
			assertEquals(8, server.requestCount)
		} finally {
			prefs.edit().remove("account").remove("folder/$account").remove("ai/$account").remove("aiFileId/$account/root/${audio.name}").apply()
		}
	}

	@Test fun slackResumesAfterRateLimitAndShowsUnconfirmedErrors() = runBlocking {
		val generation = UUID.randomUUID().toString()
		val prefs = app.slackPrefs()
		val vault = ConnectionVault(app, "studio-slack")
		prefs.edit().putString("generation", generation).apply()
		vault.save(JSONObject().put("hook", "https://hooks.slack.com/services/T/B/Synthetic").put("generation", generation))
		val id = UUID.randomUUID().toString()
		val payload = File(File(app.noBackupFilesDir, "slack-outbox").apply { mkdirs() }, id)
		try {
			val worker = TestListenableWorkerBuilder<SlackWorker>(app, inputData = workDataOf("file" to audio.name, "id" to id, "generation" to generation)).build()
			payload.writeText("a".repeat(2800) + "tail")
			reply(200, "ok"); reply(429)
			assertEquals(Result.retry(), worker.deliver(open))
			assertEquals(2800, JSONObject(nextRequest().body.readUtf8()).getString("text").length)
			assertEquals("tail", JSONObject(nextRequest().body.readUtf8()).getString("text"))
			reply(200, "ok")
			assertEquals(Result.success(), worker.deliver(open))
			assertEquals("tail", JSONObject(nextRequest().body.readUtf8()).getString("text"))
			assertFalse(payload.exists())
			assertEquals("sent", app.library.catalog.value(audio, "slack"))
			payload.writeText("new message")
			reply(500)
			worker.deliver(open)
			assertEquals("unconfirmed", app.library.catalog.value(audio, "slack"))
			assertEquals(4, server.requestCount)
		} finally { payload.delete(); vault.remove(); prefs.edit().remove("generation").apply() }
	}

	@Test fun transcriptionAndChatStoreOnlySuccessfulReplies() = runBlocking {
		val speech = SpeechConnection(app, open)
		speech.key = "local-test-token"
		speech.chatModel = "test-chat"
		suspend fun complete(action: () -> Unit) {
			withContext(Dispatchers.Main) { action() }
			withTimeout(12000) { while (withContext(Dispatchers.Main) { speech.busy }) delay(25) }
		}
		reply(200, """{"text":"Synthetic meeting."}""")
		complete { speech.transcribe(audio, false) }
		assertEquals("Synthetic meeting.", readTranscript(audio))
		assertTrue(nextRequest().body.readUtf8().contains("synthetic audio bytes"))
		reply(200, """{"choices":[{"message":{"content":"Synthetic [1]"}}]}""")
		complete { speech.ask(audio, readTranscript(audio), "What happened?") }
		val chat = readMessages(chatFile(audio, readTranscript(audio)))
		assertEquals("Synthetic [1]", chat.getJSONObject(0).getString("answer"))
		assertEquals(listOf(1), sourceNumbers(chat.getJSONObject(0).getString("answer"), 1))
		assertTrue(nextRequest().body.readUtf8().contains("[1] Synthetic meeting."))
		reply(401)
		complete { speech.ask(audio, readTranscript(audio), "Try again") }
		assertEquals(401, speech.httpStatus)
		assertEquals(1, readMessages(chatFile(audio, readTranscript(audio))).length())
	}
	@Test fun cancelEndsACloudTranscriptionWaitingOnTheServerAndSavesNothing() = runBlocking {
		val speech = SpeechConnection(app, open)
		speech.key = "local-test-token"
		// The server reads the request and never replies, so only closing the connection ends the wait.
		// It also stops waiting as soon as the app closes the socket, which lets shutdown() finish.
		server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
		withContext(Dispatchers.Main) { speech.transcribe(audio, false) }
		nextRequest()
		val pressed = System.nanoTime()
		withContext(Dispatchers.Main) {
			speech.cancel()
			assertTrue(speech.stopping)
		}
		withTimeout(5000) { while (withContext(Dispatchers.Main) { speech.busy }) delay(25) }
		assertTrue((System.nanoTime() - pressed) / 1_000_000 < 5000)
		withContext(Dispatchers.Main) {
			assertFalse(speech.stopping)
			assertEquals("A stop is not reported as a failure", 0, speech.error)
		}
		assertEquals("", readTranscript(audio))
		assertFalse(File(audio.parentFile, audio.name + ".usage").exists())
	}
	@Test fun meetingToolsSendOnlyTextAndKeepValidatedResultsPerRecording() = runBlocking {
		val text = "Plan agreed.\nSend the draft."
		val segments = org.json.JSONArray("""[{"start":0,"end":2,"text":"Plan agreed."},{"start":5,"end":8,"text":"Send the draft."}]""")
		saveTranscription(audio, text, null, segments)
		val speech = SpeechConnection(app, open)
		speech.key = "synthetic"
		speech.chatModel = "notes-mock"
		val notes = MeetingNotes(audio, text)
		val passages = meetingPassages(audio, text)
		assertEquals(listOf(0L, 5000L), passages.map { it.ms })
		suspend fun complete(action: () -> Unit) {
			withContext(Dispatchers.Main) { action() }
			withTimeout(12000) { while (withContext(Dispatchers.Main) { speech.busy }) delay(25) }
		}
		val rows = """[{"text":"Result one","source":1,"quote":"agreed","group":"Topic"},{"text":"Result two","source":2,"quote":"draft","group":"Topic"}]"""
		fun response(body: String) = JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", JSONObject().put("content", body)))).toString()
		for (tool in MeetingTool.entries) {
			val answer = if (tool == MeetingTool.Title) """[{"text":"Review","source":1,"quote":"Result one"}]""" else if (tool == MeetingTool.Outline) rows.replace("agreed", "Result one").replace("draft", "Result two") else rows
			reply(200, response(answer))
			complete { speech.generateMeetingNotes(audio, text, tool, "English", "English", false) }
			assertEquals(tool.name, 0, speech.error)
			val body = nextRequest().body.readUtf8()
			assertTrue(body.contains("notes-mock"))
			if (tool.usesSavedSummary) {
				assertTrue(body.contains("[2] Result two"))
				assertFalse(body.contains("Send the draft."))
			} else assertTrue(body.contains("[2] Send the draft."))
			assertFalse(body.contains("synthetic audio bytes"))
			val result = requireNotNull(notes.read(tool, "English"))
			assertEquals(0, result.points.first().source)
			assertNull(MeetingNotes(audio, "Different transcript").read(tool, "English"))
		}
		complete { speech.reviseMeetingPoint(audio, text, MeetingTool.Decisions, null, "Manual agreement") }
		reply(200, response(rows))
		complete { speech.generateMeetingNotes(audio, text, MeetingTool.Decisions, "", "English", false) }
		nextRequest()
		assertTrue(notes.read(MeetingTool.Decisions)!!.points.any { it.manual && it.text == "Manual agreement" })
		assertTrue(notes.summaries().isEmpty())
		notes.save(MeetingTool.Summary, notes.read(MeetingTool.Summary)!!)
		assertEquals(1, notes.summaries().size)
		val translation = meetingDocument(MeetingTool.Translation, notes.read(MeetingTool.Translation, "English")!!, passages)
		assertTrue(translation.contains("Plan agreed.\nResult one"))
		assertTrue(translation.contains("Send the draft.\nResult two"))
		assertNull(notes.read(MeetingTool.Translation, "日本語"))
		reply(200, response("""[{"text":"Partial translation","source":5,"quote":"invented"}]"""))
		complete { speech.generateMeetingNotes(audio, text, MeetingTool.Translation, "English", "English", false) }
		assertTrue(speech.error != 0)
		assertEquals(2, notes.read(MeetingTool.Translation, "English")!!.points.size)
		nextRequest()
		val decision = notes.read(MeetingTool.Decisions)!!.points.first()
		complete { speech.reviseMeetingPoint(audio, text, MeetingTool.Decisions, decision, "Reviewed decision") }
		assertEquals("Reviewed decision", notes.read(MeetingTool.Decisions)!!.points.first().text)
		complete { speech.changeMeetingTasks(audio, text) { it + CheckedTask("Send draft", false) } }
		complete { speech.changeMeetingTasks(audio, text) { list -> list.map { it.copy(done = true) } } }
		assertEquals(listOf(CheckedTask("Send draft", true)), MeetingNotes(audio, "edited").tasks())
		reply(200, response("Please send the draft."))
		complete { speech.followUp(audio, text, "Send draft", "Brief") }
		val followUp = nextRequest().body.readUtf8()
		assertTrue(followUp.contains("Send draft"))
		assertFalse(followUp.contains("Plan agreed."))
		assertEquals("Please send the draft.", notes.draft()?.first)
		assertEquals(text, readTranscript(audio))
		val zip = java.io.ByteArrayOutputStream()
		exportTranscripts(zip, listOf(audio))
		val entries = java.util.zip.ZipInputStream(zip.toByteArray().inputStream()).use { input ->
			buildMap { while (true) { val entry = input.nextEntry ?: break; put(entry.name, input.readBytes().decodeToString()) } }
		}
		assertEquals("[x] Send draft", entries[audio.name + ".tasks.txt"])
		assertTrue(entries.getValue(audio.name + ".summary.txt").contains("Result one"))
		assertTrue(parseMeetingOutput(MeetingTool.Summary, """[{"text":"Unknown","source":2,"quote":"absent"}]""", passages, "").points.single().source == null)
		if (InstrumentationRegistry.getArguments().getString("previewFixture") == "true") {
			val fixture = File(audio.parentFile, "Review.wav")
			fixture.writeBytes(pcmWave(FloatArray(9 * 16000)))
			withContext(Dispatchers.Main) { app.library.catalog.update(fixture, "title" to "產品週會") }
			val source = "Plan agreed.\nSend the draft."
			saveTranscription(fixture, source, null, segments)
			val bilingual = """[{"text":"已同意計畫。","source":1,"quote":"Plan agreed."},{"text":"寄出草稿。","source":2,"quote":"Send the draft."}]"""
			reply(200, response(bilingual))
			complete { speech.generateMeetingNotes(fixture, source, MeetingTool.Translation, "繁體中文", "English", false) }
			assertEquals(0, speech.error)
		}
	}

	@Test fun chatMasksHistoryAndBoundsContextAndRespectsModelEffort() {
		val email = "person@example.org"
		val past = org.json.JSONArray().put(JSONObject().put("question", email).put("answer", email))
		val input = chatPayload("sample", email + "x".repeat(33000) + "SECRET_TAIL", past, email, true, email)
		assertFalse(input.toString().contains(email))
		assertFalse(input.toString().contains("SECRET_TAIL"))
		val speech = SpeechConnection(app, open)
		speech.effort = "low"
		speech.protocol = SpeechProtocol.Chat
		assertEquals("low", speech.effectiveEffort("gemini-4-hydrogen", true))
		speech.speakerLabels = true
		assertNull(speech.effectiveEffort("gemini-4-hydrogen", true))
		assertEquals("low", speech.effectiveEffort("gemini-4-hydrogen"))
		assertNull(speech.effectiveEffort("gemini-3.5-transcribe"))
		speech.protocol = SpeechProtocol.Gemini
		assertNull(speech.effectiveEffort("gemini-4-hydrogen"))
	}

	@Test fun monthlyUsageCountsOnlyReportedCostsAndTokens() {
		val usage = MonthlyUsage(app)
		val month = "test-" + UUID.randomUUID()
		try {
			usage.record(JSONObject("""{"usage":{"total_tokens":12,"cost":0.012}}"""), null, month)
			usage.record(JSONObject("""{"usageMetadata":{"totalTokenCount":8}}"""), null, month)
			usage.record(JSONObject(), null, month)
			val row = MonthlyUsage(app).row(month)
			assertEquals(3, row.getInt("requests"))
			assertEquals(20, row.getInt("tokens"))
			assertEquals(2, row.getInt("withTokens"))
			assertEquals(1, row.getInt("withCost"))
			assertEquals("0.012", row.getString("cost"))
		} finally { app.getSharedPreferences("studio_ai_usage", 0).edit().remove(month).apply() }
	}

	@Test fun separateSummaryCredentialStaysOnTheChosenProtocolAndHost() {
		val targets = mutableListOf<URL>()
		val speech = SpeechConnection(app) { url -> targets.add(url); open(url) }
		speech.key = "audio-credential"
		speech.separateText = true
		speech.setTextAddress("https://summary.invalid/v1beta")
		speech.textKey = "text-credential"
		speech.textGemini = true
		speech.chatModel = "summary-model"
		reply(200, """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}""")
		assertEquals("OK", speech.textCompletion("sample", "probe"))
		assertEquals("summary.invalid", targets.single().host)
		val request = nextRequest()
		assertEquals("text-credential", request.getHeader("x-goog-api-key"))
		assertNull(request.getHeader("Authorization"))
		assertFalse(request.body.readUtf8().contains("audio-credential"))
		speech.protocol = SpeechProtocol.Chat
		speech.model = "live-speech"
		speech.followSpeechForHighlights = true
		reply(200, """{"choices":[{"message":{"content":"Highlights"}}]}""")
		assertEquals("Highlights", speech.highlightCompletion("Synthetic words", "Summarize"))
		val live = nextRequest()
		assertEquals("Bearer audio-credential", live.getHeader("Authorization"))
		assertNull(live.getHeader("x-goog-api-key"))
		assertEquals("live-speech", JSONObject(live.body.readUtf8()).getString("model"))
		speech.setTextAddress("https://other.invalid")
		assertFalse(speech.canAnalyze())
	}

	@Test fun cloudSegmentsDefaultTo60SecondsAndPreserveSavedChoices() {
		val vault = ConnectionVault(app, "studio-test-segments-" + UUID.randomUUID())
		try {
			fun configuredSeconds() = SpeechConnection(app, open, vault).segmentSeconds
			assertEquals(60, configuredSeconds())
			val profile = JSONObject().put("custom", true).put("base", "https://example.invalid/v1").put("key", "synthetic").put("model", "test")
			vault.save(profile)
			assertEquals(60, configuredSeconds())
			vault.save(profile.put("seconds", 20))
			assertEquals(20, configuredSeconds())
		} finally { vault.remove() }
	}

	@Test fun mp3SegmentRetriesTransientFailureAndPreservesFilteredTime() = runBlocking {
		val pcm = FloatArray(32000) { kotlin.math.sin(it / 10.0).toFloat() * 0.4f }
		val mp3 = File.createTempFile("encoded-", ".mp3", app.cacheDir)
		val wave = File(audio.parentFile, audio.name + ".wav")
		try {
			wave.writeBytes(pcmWave(pcm))
			val speech = SpeechConnection(app, open).apply {
				protocol = SpeechProtocol.Chat; model = "mock-speech"; key = "synthetic"
				compressAudio = true; retrySegments = true
			}
			reply(503)
			reply(200, """{"choices":[{"finish_reason":"content_filter"}]}""")
			speech.transcribeNow(wave, false)
			val first = nextRequest().body.readUtf8()
			assertEquals(first, nextRequest().body.readUtf8())
			val submitted = JSONObject(first).getJSONArray("messages").getJSONObject(0)
				.getJSONArray("content").getJSONObject(1).getJSONObject("input_audio")
			assertEquals("mp3", submitted.getString("format"))
			mp3.writeBytes(android.util.Base64.decode(submitted.getString("data"), android.util.Base64.DEFAULT))
			assertTrue(mp3.length() in 1000L until pcm.size * 2L)
			val decoder = android.media.MediaExtractor()
			try {
				decoder.setDataSource(mp3.path)
				assertEquals("audio/mpeg", decoder.getTrackFormat(0).getString(android.media.MediaFormat.KEY_MIME))
			} finally { decoder.release() }
			val timing = readTiming(wave).single()
			assertEquals(0.0, timing.start, 0.0)
			assertEquals(2.0, timing.end, 0.001)
			assertTrue(readTranscript(wave).contains("filtered"))
		} finally { mp3.delete(); wave.delete(); transcriptFile(wave).delete(); timingFile(wave).delete() }
	}

	@Test fun liveOverlapAndTimedCorrectionsPreserveAudioReferences() = runBlocking {
		assertEquals("again", trimOverlap("hello world", "world again"))
		val segments = org.json.JSONArray("""[{"start":0,"end":1,"text":"One"},{"start":2,"end":3,"text":"Two"}]""")
		saveTranscription(audio, "One\nTwo", null, segments)
		val speech = SpeechConnection(app, open)
		withContext(Dispatchers.Main) { speech.editTimed(audio, readTiming(audio), 1, "Second") }
		withTimeout(12000) { while (withContext(Dispatchers.Main) { speech.busy }) delay(25) }
		assertEquals(0, speech.error)
		assertEquals("One\nSecond", readTranscript(audio))
		assertEquals(2.0, readTiming(audio)[1].start, 0.0)
	}
	@Test fun liveCloudStartsAtConsentAndRevocationStopsFurtherUploads() = runBlocking {
		val inst = InstrumentationRegistry.getInstrumentation()
		inst.uiAutomation.grantRuntimePermission(app.packageName, android.Manifest.permission.RECORD_AUDIO)
		val activity = inst.startActivitySync(android.content.Intent(app, StudioActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
		val pcm = File.createTempFile("consent-", ".wav", app.cacheDir)
		val live = LiveCapture(pcm)
		try {
			val client = SpeechConnection(app, open).apply { protocol = SpeechProtocol.Chat; key = "synthetic"; model = "speech"; liveSeconds = 15 }
			live.start()
			withTimeout(6000) { while (pcm.length() < 12000) delay(50) }
			live.switchCloud(client)
			val first = pcm.length()
			live.switchCloud(null)
			withTimeout(6000) { while (pcm.length() < first + 12000) delay(50) }
			live.switchCloud(client)
			val granted = pcm.length()
			withTimeout(6000) { while (pcm.length() < granted + 10000) delay(50) }
			live.stop()
			live.published.complete(true)
			reply(200, """{"choices":[{"message":{"content":"Approved audio"}}]}""")
			live.recognize(live.reader(), app.offline, true, audio, { _, _, _ -> }, { fail("Recognition failed") })
			val parts = JSONObject(nextRequest().body.readUtf8()).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
			val bytes = android.util.Base64.decode(parts.getJSONObject(1).getJSONObject("input_audio").getString("data"), android.util.Base64.DEFAULT)
			assertTrue(bytes.size < pcm.length() - first)
			assertEquals("Approved audio", readTranscript(audio))
			live.switchCloud(null)
			live.recognize(live.reader(), app.offline, true, audio, { _, _, _ -> }, { fail("Disabled recognition") })
			assertEquals(1, server.requestCount)
		} finally { live.abort(); pcm.delete(); inst.runOnMainSync { activity.finish() } }
	}

	@Test fun collectionChatSendsTailOfEachSourceBeyondSingleRecordingLimit() = runBlocking {
		val left = "a".repeat(23992) + "LEFT_END"
		val right = "b".repeat(23991) + "RIGHT_END"
		val combined = collectionExcerpt(listOf("Meeting A" to left + "OMITTED_A", "Meeting B" to right + "OMITTED_B"))
		assertTrue(combined.length > collectionTextLimit)
		val speech = SpeechConnection(app, open).apply { key = "synthetic"; chatModel = "mock-chat" }
		reply(200, """{"choices":[{"message":{"content":"Reply [1]"}}]}""")
		try {
			withContext(Dispatchers.Main) { speech.ask(audio, combined, "Question", sourceLimit = combined.length) }
			withTimeout(12000) { while (withContext(Dispatchers.Main) { speech.busy }) delay(25) }
			val sent = nextRequest().body.readUtf8()
			assertTrue(sent.contains("LEFT_END"))
			assertTrue(sent.contains("RIGHT_END"))
			assertFalse(sent.contains("OMITTED"))
			assertEquals(combined.length, readMessages(chatFile(audio, combined)).getJSONObject(0).getInt("sourceLength"))
			assertEquals(32000, chatExcerpt(combined).length)
		} finally { chatFile(audio, combined).delete() }
	}

	@Test fun longWaveSendsOneFull900SecondRequestAndOneSecondTail() = runBlocking {
		val wave = File(audio.parentFile, audio.name + ".wav")
		try {
			val second = pcmBytes(FloatArray(16000) { 0.25f })
			wave.outputStream().buffered().use { out ->
				out.write(waveHeader(901 * second.size))
				repeat(901) { out.write(second) }
			}
			// Keep only the prefix in the mock server while counting the entire HTTP body.
			server.bodyLimit = 4096L
			val speech = SpeechConnection(app, open).apply {
				protocol = SpeechProtocol.Chat; model = "mock-speech"; key = "synthetic"; segmentSeconds = 900
			}
			reply(200, """{"choices":[{"message":{"content":"First"}}]}""")
			reply(200, """{"choices":[{"message":{"content":"Tail"}}]}""")
			speech.transcribeNow(wave, false)
			fun checkRequest(seconds: Int) {
				val request = nextRequest()
				val encodedSize = ((44 + seconds * 32000L + 2) / 3) * 4
				assertEquals(request.bodySize, request.getHeader("Content-Length")!!.toLong())
				assertTrue(request.bodySize in encodedSize until encodedSize + 2000L)
				assertTrue(request.body.readUtf8().contains("UklGR"))
			}
			checkRequest(900)
			checkRequest(1)
			assertEquals("First\nTail", readTranscript(wave))
			assertEquals(listOf(0.0, 900.0), readTiming(wave).map { it.start })
		} finally { wave.delete(); transcriptFile(wave).delete(); timingFile(wave).delete() }
	}

	@Test fun geminiRetrySendsOnlyUnfinishedAudioAndUsesTheConfiguredKey() = runBlocking {
		val wave = File(audio.parentFile, audio.name + ".wav")
		try {
			wave.writeBytes(pcmWave(FloatArray(21 * 16000) { 0.1f }))
			val speech = SpeechConnection(app, open)
			speech.setCustomMode(true)
			speech.changeBase("https://example.invalid/v1beta")
			speech.key = "synthetic-gemini"
			speech.protocol = SpeechProtocol.Gemini
			speech.model = "test-gemini"
			speech.segmentSeconds = 20
			val first = """{"candidates":[{"content":{"parts":[{"text":"First chunk"}]}}]}"""
			val second = first.replace("First chunk", "Final chunk")
			reply(200, first); reply(503)
			assertTrue(runCatching { speech.transcribeNow(wave, false) }.isFailure)
			assertFalse(transcriptFile(wave).exists())
			val req = nextRequest()
			assertEquals("/v1beta/models/test-gemini:generateContent", req.path)
			assertEquals("synthetic-gemini", req.getHeader("x-goog-api-key"))
			val inline = JSONObject(req.body.readUtf8()).getJSONArray("contents").getJSONObject(0)
				.getJSONArray("parts").getJSONObject(1).getJSONObject("inlineData")
			assertEquals("audio/wav", inline.getString("mimeType"))
			val bytes = android.util.Base64.decode(inline.getString("data"), android.util.Base64.DEFAULT)
			assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
			nextRequest()
			reply(200, second)
			speech.transcribeNow(wave, false)
			assertEquals("First chunk\nFinal chunk", readTranscript(wave))
			assertEquals(3, server.requestCount)
			assertEquals(listOf(0.0, 20.0), readTiming(wave).map { it.start })
		} finally {
			wave.delete()
			transcriptFile(wave).delete()
			timingFile(wave).delete()
			File(wave.parentFile, wave.name + ".usage").delete()
		}
	}

}
