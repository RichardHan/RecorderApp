package io.github.richardhan.voicenote

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.work.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

private fun Context.autoPrefs() = getSharedPreferences("auto_transcription", Context.MODE_PRIVATE)
internal fun SpeechConnection.profileId(): String {
	val fields = mutableListOf<Any>(base, model, chatModel, protocol.name, vocabulary, segmentSeconds, concurrentRequests, skipSilence, key)
	// Existing saved consents remain valid when the new options are left at their defaults.
	if (effort.isNotEmpty() || speakerLabels) { fields += effort; fields += speakerLabels }
	if (correctLive || summaryNotes || retrySegments || defaultSummary.isNotBlank()) fields.addAll(listOf(correctLive, summaryNotes, retrySegments, defaultSummary))
	if (people.isNotBlank()) fields.add(people)
	if (followSpeechForHighlights) fields.add("highlights/audio")
	if (separateText) fields.addAll(listOf(textBase, textKey, textGemini))
	return transcriptDigest(fields.joinToString("\u0000")).toHexString()
}

internal fun Context.queueTranscription(file: File) {
	val prefs = autoPrefs()
	val plan = prefs.getString("consent", null) ?: return
	val work = OneTimeWorkRequestBuilder<AutoTranscriptWorker>()
		.setInputData(workDataOf("file" to file.name, "consent" to plan))
		.setConstraints(Constraints.Builder().setRequiredNetworkType(if (prefs.getBoolean("wifi", false)) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
		.addTag("studio-auto-transcript").build()
	WorkManager.getInstance(this).enqueueUniqueWork("auto/${file.name}", ExistingWorkPolicy.KEEP, work)
}

class AutoTranscriptWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
	override suspend fun doWork(): Result = process(::openHttps)

	internal suspend fun process(open: HttpsOpen): Result = withContext(Dispatchers.IO) {
		val app = applicationContext as StudioApplication
		val prefs = app.autoPrefs()
		val name = inputData.getString("file") ?: return@withContext Result.failure()
		val file = File(File(app.filesDir, "audio"), name)
		val plan = inputData.getString("consent") ?: return@withContext Result.failure()
		val speech = SpeechConnection(app, open)
		fun allowed() = prefs.getString("consent", null) == plan && prefs.getString("profile", null) == speech.profileId()
		if (file.name != name || !file.isFile || !allowed() || !speech.valid()) return@withContext Result.success()
		val library = app.library
		if (withContext(Dispatchers.Main) { file !in library.files }) return@withContext Result.success()
		if (withContext(Dispatchers.Main) { file in library.recognizing }) return@withContext Result.retry()
		withContext(Dispatchers.Main) { library.recognizing.add(file) }
		try {
			if (prefs.getString("transcribed/$name", null) != plan) {
				speech.transcribeNow(file, false)
				check(prefs.edit().putString("transcribed/$name", plan).commit())
			}
			val text = readTranscript(file)
			val notes = if (speech.summaryNotes) withContext(Dispatchers.Main) { library.catalog.value(file, "notes") } else ""
			val material = if (notes.isBlank()) text else "Transcript:\n$text\nAgenda (context only):\n$notes"
			val promptText = if (prefs.getBoolean("mask", false)) maskIdentifiers(material) else material
			if (allowed() && prefs.getBoolean("summary", false) && speech.chatModel.isNotBlank()) {
				val target = summaryFile(file, text)
				if (!target.isFile) writeSidecar(target, speech.textCompletion(promptText, "Summarize only the recorded facts in the language of the transcript. Format: " + speech.defaultSummary))
			}
			val savedSummary = summaryFile(file, text).takeIf(File::isFile)?.readText().orEmpty()
			if (savedSummary.isNotBlank() && allowed() && prefs.getBoolean("title", false) && speech.chatModel.isNotBlank() && withContext(Dispatchers.Main) { library.catalog.value(file, "title").isEmpty() }) {
				val title = speech.textCompletion(if (prefs.getBoolean("mask", false)) maskIdentifiers(savedSummary) else savedSummary, "Return one short descriptive title in the language of this recording.").lineSequence().first().take(120)
				withContext(Dispatchers.Main) { if (library.catalog.value(file, "title").isEmpty()) library.catalog.update(file, "title" to title) }
			}
			// Highlights and to-dos, unless the quick switch turned AI off for this one recording.
			if (allowed() && prefs.getBoolean("digest", false) && speech.canAnalyze() &&
				withContext(Dispatchers.Main) { library.catalog.value(file, "quickAi") != "off" } && !hasDigest(file, text)) {
				try {
					writeDigest(file, text, speech::textCompletion, app.resources.configuration.locales[0].toLanguageTag(),
						prefs.getBoolean("mask", false), app.getString(R.string.digest_title))
				} catch (e: CancellationException) { throw e }
				// The transcript is done either way; the AI page offers to generate them by hand.
				catch (_: Exception) {}
			}
			// Title, category and tags for the list, only where still empty, unless the quick switch turned AI off.
			if (allowed() && prefs.getBoolean("labels", false) && speech.canAnalyze() && text.isNotBlank() &&
				withContext(Dispatchers.Main) { library.catalog.value(file, "quickAi") != "off" && library.catalog.needsLabels(file) }) {
				try {
					val categories = withContext(Dispatchers.Main) {
						library.catalog.categoryNames + library.files.map { library.catalog.value(it, "category") }
					}
					val labels = parseLabels(speech.textCompletion(labelInput(text, prefs.getBoolean("mask", false)), labelInstruction(categories.toSet())))
					withContext(Dispatchers.Main) { if (file in library.files) library.catalog.applyLabels(file, labels) }
				} catch (e: CancellationException) { throw e }
				// Labels are a convenience; the transcript is done either way.
				catch (_: Exception) {}
			}
			withContext(Dispatchers.Main) { library.catalog.update(file, "auto" to "done") }
			if (prefs.getBoolean("notify", true) && (Build.VERSION.SDK_INT < 33 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)) {
				val manager = app.getSystemService(NotificationManager::class.java)
				manager.createNotificationChannel(NotificationChannel("transcripts", app.getString(R.string.transcript), NotificationManager.IMPORTANCE_DEFAULT))
				val openStudio = PendingIntent.getActivity(app, 0, Intent(app, StudioActivity::class.java).setAction(OPEN_LIBRARY), PendingIntent.FLAG_IMMUTABLE)
				manager.notify(name.hashCode(), Notification.Builder(app, "transcripts").setSmallIcon(R.drawable.voice_mark)
					.setContentTitle(app.getString(R.string.transcript_ready)).setContentIntent(openStudio).setAutoCancel(true).build())
			}
			Result.success()
		} catch (e: CancellationException) { throw e }
		catch (_: Exception) {
			withContext(Dispatchers.Main) { library.catalog.update(file, "auto" to "failed") }
			Result.failure()
		} finally { withContext(NonCancellable + Dispatchers.Main) { library.recognizing.remove(file); library.transcriptChanged() } }
	}
}

@Composable
internal fun AutoPanel(speech: SpeechConnection) {
	val context = LocalContext.current
	val catalog = (context.applicationContext as StudioApplication).library.catalog
	val prefs = context.autoPrefs()
	var enabled by remember { mutableStateOf(prefs.contains("consent")) }
	var confirm by remember { mutableStateOf(false) }
	var wifi by remember { mutableStateOf(prefs.getBoolean("wifi", false)) }
	var summary by remember { mutableStateOf(prefs.getBoolean("summary", false)) }
	var notify by remember { mutableStateOf(prefs.getBoolean("notify", true)) }
	var mask by remember { mutableStateOf(prefs.getBoolean("mask", false)) }
	var title by remember { mutableStateOf(prefs.getBoolean("title", false)) }
	var digest by remember { mutableStateOf(prefs.getBoolean("digest", false)) }
	var labels by remember { mutableStateOf(prefs.getBoolean("labels", false)) }
	var displayMode by remember { mutableStateOf(TitleDisplayMode.Append) }
	StudioToggle(label = stringResource(R.string.auto_transcribe_switch), checked = enabled,
		enabled = enabled || (speech.valid() && speech.hasSavedConnection && speech.savedProfile == speech.profileId()), onCheckedChange = { requested ->
		if (!requested) {
			prefs.edit().remove("consent").apply()
			WorkManager.getInstance(context).cancelAllWorkByTag("studio-auto-transcript")
			enabled = false
		} else {
			displayMode = TitleDisplayMode.Append
			confirm = true
		}
	})
	// Already-on automatic transcription can add highlights and to-dos without being set up again.
	if (enabled && speech.canAnalyze()) StudioToggle(label = stringResource(R.string.auto_digest, speech.chatModel), checked = digest,
		detail = speech.textDestination, onCheckedChange = { digest = it; prefs.edit().putBoolean("digest", it).apply() })
	if (enabled && speech.canAnalyze()) StudioToggle(label = stringResource(R.string.auto_labels, speech.chatModel), checked = labels,
		detail = speech.textDestination, onCheckedChange = { labels = it; prefs.edit().putBoolean("labels", it).apply() })
	if (confirm) AlertDialog(onDismissRequest = { confirm = false }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			Text(stringResource(R.string.auto_disclosure, speech.base, speech.model))
			Text(stringResource(R.string.auto_no_recipient_sharing))
			StudioToggle(label = stringResource(R.string.ai_notify), checked = notify, onCheckedChange = { notify = it })
			StudioToggle(label = stringResource(R.string.wifi_only), checked = wifi, onCheckedChange = { wifi = it })
			if (speech.canAnalyze()) {
				Text(speech.textDestination)
				StudioToggle(label = stringResource(R.string.auto_summary, speech.chatModel), checked = summary, onCheckedChange = { summary = it; if (!summary) title = false })
				StudioToggle(label = stringResource(R.string.auto_digest, speech.chatModel), checked = digest, onCheckedChange = { digest = it })
				StudioToggle(label = stringResource(R.string.auto_labels, speech.chatModel), checked = labels, onCheckedChange = { labels = it })
				StudioToggle(label = stringResource(R.string.mask_contacts), checked = mask, onCheckedChange = { mask = it })
				StudioToggle(label = stringResource(R.string.auto_title, speech.chatModel), checked = title && summary, enabled = summary, onCheckedChange = {
					title = it
					if (title) displayMode = TitleDisplayMode.Append
				})
				if (title && summary) TitleDisplayModeRow(displayMode) { displayMode = it }
			}
		}
	}, confirmButton = { TextButton(onClick = {
		val nameTitles = summary && title && speech.chatModel.isNotBlank()
		prefs.edit().putString("consent", UUID.randomUUID().toString()).putString("profile", speech.profileId())
			.putBoolean("notify", notify).putBoolean("mask", mask).putBoolean("wifi", wifi).putBoolean("summary", summary && speech.chatModel.isNotBlank()).putBoolean("title", nameTitles)
			.putBoolean("digest", digest && speech.chatModel.isNotBlank()).putBoolean("labels", labels && speech.chatModel.isNotBlank()).apply()
		if (nameTitles) catalog.updateTitleMode(displayMode)
		enabled = true; confirm = false
	}) { Text(stringResource(R.string.auto_on)) } }, dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } })
}
