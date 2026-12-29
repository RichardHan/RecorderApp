package io.github.richardhan.voicenote

import android.net.Uri
import kotlinx.coroutines.*
import android.app.Application
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.*
import java.io.File

internal data class FailedImport(val position: Int, val name: String?)
internal data class BatchImportResult(val total: Int, val failures: List<FailedImport>)

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RecordingLibrary(internal val app: Application) {
	private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
	internal val names = StudioFileNames(app)
	private var captureArtist = ""
	private val settings = app.getSharedPreferences("capture_settings", 0)
	internal var format by mutableStateOf(CaptureFormat.entries.firstOrNull { it.name == settings.getString("format", "") } ?: CaptureFormat.AAC)
		private set
	internal var quality by mutableIntStateOf(settings.getInt("quality", 1).coerceIn(0, 2))
		private set

	private var bluetoothInput: BluetoothInput? = null
	internal var publicAudio by mutableStateOf(settings.getBoolean("publicAudio", false))
		private set
	internal fun publicAudio(enabled: Boolean) { publicAudio = enabled; settings.edit().putBoolean("publicAudio", enabled).apply() }
	internal var bluetooth by mutableStateOf(settings.getBoolean("bluetooth", false))
		private set
	internal fun bluetooth(enabled: Boolean) {
		bluetooth = enabled; settings.edit().putBoolean("bluetooth", enabled).apply()
		if (!enabled && message == R.string.bt_unavailable) message = 0
	}
	internal var stereo by mutableStateOf(settings.getBoolean("stereo", false))
		private set
	internal fun stereo(enabled: Boolean) { stereo = enabled; settings.edit().putBoolean("stereo", enabled).apply() }
	internal var collectContext by mutableStateOf(settings.getBoolean("collectContext", true))
		private set
	internal fun collectContext(enabled: Boolean) { collectContext = enabled; settings.edit().putBoolean("collectContext", enabled).apply() }
	internal var callPause by mutableStateOf(settings.getBoolean("callPause", false))
		private set
	internal var tagLocation by mutableStateOf(settings.getBoolean("location", false))
		private set
	// On-device captions are the default; they only run when an offline model is installed.
	internal var liveEnabled by mutableStateOf(settings.getBoolean("live", true))
		private set
	internal var liveText by mutableStateOf("")
		private set
	internal var transcriptRevision by mutableIntStateOf(0)
		private set
	internal val recognizing = mutableStateListOf<File>()
	private var liveCapture: LiveCapture? = null
	internal var liveReady by mutableStateOf(settings.getBoolean("ready", false))
		private set
	internal fun readyForLive(on: Boolean) { liveReady = on; settings.edit().putBoolean("ready", on).apply() }
	/** One-recording overrides from the recording options sheet; the Settings defaults stay as they are. */
	internal val next = NextRecordingOverrides()
	/** Whether the next recording records 16 kHz WAV so live captions can be switched on during it. */
	internal val liveReadyNext get() = next.liveReady(liveReady)
	/** Whether the next recording starts with on-device captions, before the model check. */
	internal val localNext get() = next.local(liveEnabled)
	internal var localCaptions by mutableStateOf(false)
		private set
	internal var cloudCaptions by mutableStateOf(false)
		private set
	internal var localCaption by mutableStateOf("")
		private set
	/** Every caption line of the recording in progress, so the recording screen can show and scroll the whole run. */
	internal val localLines = mutableStateListOf<String>()
	internal val cloudLines = mutableStateListOf<String>()
	private fun keep(lines: MutableList<String>, line: String) { lines.add(line); if (lines.size > 2000) lines.removeAt(0) }
	/** True while the cloud captions stream word by word; then [cloudTranslations] runs beside [cloudLines]. */
	internal var streaming by mutableStateOf(false)
		private set
	/** The translation of each streamed line, by the same index as [cloudLines]; empty until it arrives. */
	internal val cloudTranslations = mutableStateListOf<String>()
	/** Index in [cloudLines] of the oldest line still waiting for its translation. */
	internal var translationIndex by mutableIntStateOf(0)
		private set
	/** Streamed words not yet part of a line, and the translation being written. */
	internal var streamText by mutableStateOf("")
		private set
	internal var streamTranslation by mutableStateOf("")
		private set
	/** True while streaming captions are off the line; the newest on-device line shows in [fallbackText] then. */
	internal var streamDown by mutableStateOf(false)
		private set
	internal var fallbackText by mutableStateOf("")
		private set
	private var highlightsInChinese = false
	/** Estimated cost of this recording's live captions, translation and key points, in US dollars. */
	internal var liveCostUsd by mutableDoubleStateOf(0.0)
		private set
	private var transcriptionUsd = 0.0
	private var textUsd = 0.0
	private fun addTextCost(usd: Double?) { if (usd != null) scope.launch { textUsd += usd; liveCostUsd = transcriptionUsd + textUsd } }
	private fun resetCost() { transcriptionUsd = 0.0; textUsd = 0.0; liveCostUsd = 0.0 }
	/** The total estimate as saved with the transcript, or null when nothing was spent. */
	private fun savedEstimate(): String? = (transcriptionUsd + textUsd).takeIf { it > 0 }?.let(::estimateText)
	/** Set when streamed key points go to OpenAI instead of the saved summary model. */
	private var highlightText: OpenAiText? = null
	private fun keepStreamed(line: String) {
		cloudLines.add(line); cloudTranslations.add("")
		if (cloudLines.size > 2000) { cloudLines.removeAt(0); cloudTranslations.removeAt(0); translationIndex = maxOf(0, translationIndex - 1) }
	}
	private fun clearStream() {
		cloudTranslations.clear(); translationIndex = 0; streamText = ""; streamTranslation = ""; streamDown = false; fallbackText = ""
	}
	/** Streaming captions for this recording, when the user saved a Soniox key and cloud is allowed. */
	private fun streamConfig(): StreamConfig? = if (localOnly) null else (app as StudioApplication).liveStream.config(SpeechConnection(app))
	/** Whether streamed lines get their translation; switchable during the recording. */
	internal var translateLive by mutableStateOf(true)
		private set
	internal fun setLiveTranslation(on: Boolean) { translateLive = on }
	/** The next recording's translation choice from the options sheet; null follows Settings. */
	internal var translateNext by mutableStateOf<Boolean?>(null)
		private set
	internal fun setTranslateNext(on: Boolean, default: Boolean) { translateNext = on.takeIf { it != default } }
	internal fun clearTranslateNext() { translateNext = null }
	/** Live key points switched on or off from the recording screen. */
	internal fun setStreamHighlights(on: Boolean) { if (on) startStreamHighlights(asked = true) else stopHighlights() }
	private fun startStreamHighlights(asked: Boolean = false) {
		val settings = (app as StudioApplication).liveStream
		highlightsInChinese = settings.translate
		if (!asked && !settings.summarize) return
		val connection = SpeechConnection(app)
		highlightText = settings.openAiText()
		if (highlightText != null && supportsHighlights && !highlightsEnabled) {
			// Key points through OpenAI: the saved connection only sets how often they refresh.
			highlightsConnection = connection
			highlightsEnabled = true
			nextHighlightAt = SystemClock.elapsedRealtime() + connection.firstHighlightSeconds * 1000L
		} else if (connection.hasSavedConnection) startHighlights(connection.savedProfile)
	}
	private val provisional = ProvisionalCaptions()
	/** On-device text for audio the live cloud has not covered yet, shown muted under the cloud caption. */
	internal var provisionalText by mutableStateOf("")
		private set
	private var supplementLocal = false
	internal val supplementing get() = cloudCaptions && localCaptions && supplementLocal
	private fun restartProvisional(at: Double) { provisional.restart(at); provisionalText = "" }
	internal var hideOnLockScreen by mutableStateOf(hideRecordingOnLockScreen(if (settings.contains("hideOnLockScreen")) settings.getBoolean("hideOnLockScreen", false) else null))
		private set
	internal fun lockScreenPrivacy(on: Boolean) { hideOnLockScreen = on; settings.edit().putBoolean("hideOnLockScreen", on).apply() }
	internal val aiCapture get() = liveCapture != null
	internal val allowRemote get() = !localOnly
	internal fun setLocalCaptions(on: Boolean) {
		val live = liveCapture ?: return
		if (on && !(app as StudioApplication).offline.installed) return
		live.switchLocal(on); localCaptions = on
		if (!on) restartProvisional(provisional.coveredUntil)
	}
	internal fun setCloudCaptions(on: Boolean, profile: String) {
		val live = liveCapture ?: return
		val stream = if (on) streamConfig() else null
		val service = if (on && stream == null) SpeechConnection(app).takeIf { !localOnly && it.valid() && it.protocol != SpeechProtocol.Multipart && it.profileId() == profile } ?: return else null
		live.switchCloud(service, stream); cloudCaptions = on
		if (stream != null) { if (!streaming) translateLive = stream.translate; streaming = true; startStreamHighlights() }
		if (!on) { streamText = ""; streamTranslation = "" }
		supplementLocal = service?.offlineSupplement == true
		restartProvisional(live.capturedSeconds)
		if (!on) liveText = ""
	}
	internal fun setSessionSlack(on: Boolean) {
		val file = captureTarget ?: return
		val prefs = app.slackPrefs()
		val generation = prefs.getString("generation", null)
		if (on && (localOnly || generation == null)) return
		liveSlackGeneration = if (on) generation else null
		sessionSlack = on
		prefs.edit().putString("approved/" + file.name, if (on) java.util.UUID.randomUUID().toString() else null).apply()
	}
	internal var sessionSlack by mutableStateOf(false)
		private set
	private var localOnly = false
	private var liveSlackGeneration: String? = null

	internal var agenda by mutableStateOf(settings.getString("agendaDraft", "").orEmpty())
		private set
	internal fun updateAgenda(text: String) {
		agenda = text
		settings.edit().putString("agendaDraft", text).apply()
	}
	internal var highlights by mutableStateOf("")
		private set
	internal var highlightsEnabled by mutableStateOf(false)
		private set
	internal val supportsHighlights get() = liveCapture != null && !localOnly
	private var highlightsJob: Job? = null
	private var highlightsConnection: SpeechConnection? = null
	private val pendingHighlights = StringBuilder()
	private var lastProvisionalHighlights = ""
	private var nextHighlightAt = 0L
	private var nextSlackAt = 0L
	private val sentHighlights = mutableSetOf<String>()

	internal fun startHighlights(profile: String) {
		if (!supportsHighlights || highlightsEnabled) return
		val connection = SpeechConnection(app)
		if (connection.profileId() != profile || !connection.canHighlight()) return
		highlightsConnection = connection
		highlightsEnabled = true
		nextHighlightAt = SystemClock.elapsedRealtime() + connection.firstHighlightSeconds * 1000L
	}

	internal fun stopHighlights() {
		highlightsEnabled = false
		highlightsConnection = null
		highlightsJob?.cancel()
		highlightsJob = null
		pendingHighlights.clear()
		lastProvisionalHighlights = ""
	}

	private fun usingProvisionalHighlights(connection: SpeechConnection) =
		supplementing && connection.provisionalHighlights

	private fun updateHighlights(target: File, line: String, cloud: Boolean) {
		val connection = highlightsConnection ?: return
		if (!highlightsEnabled || captureTarget != target) return
		if (connection.cloudFirst && highlights.isEmpty() && !cloud) return
		if (repeatedSpeech(line)) return
		val useProvisional = usingProvisionalHighlights(connection)
		if (confirmedHighlightLine(cloud, cloudCaptions, useProvisional)) pendingHighlights.appendLine(line)
		val provisionalText = if (useProvisional) provisional.display() else ""
		if (!canRefreshHighlights(connection.cloudFirst, highlights.isNotEmpty(), cloud, SystemClock.elapsedRealtime(),
				nextHighlightAt, highlightsJob?.isActive == true, pendingHighlights.toString(), provisionalText, lastProvisionalHighlights)) return
		val text = highlightMaterial(agenda, highlights, pendingHighlights.toString(), provisionalText)
		pendingHighlights.clear()
		lastProvisionalHighlights = provisionalText
		nextHighlightAt = SystemClock.elapsedRealtime() + connection.highlightSeconds * 1000L
		highlightsJob = scope.launch {
			try {
				val result = withContext(Dispatchers.IO) {
					val instruction = HIGHLIGHT_INSTRUCTION + " " + connection.highlightPrompt + if (highlightsInChinese) " $HIGHLIGHT_IN_TAIWAN_CHINESE" else ""
					highlightText?.let { openAiTextReply(it, instruction, text, ::addTextCost) }
						?: connection.highlightCompletion(text, instruction).also { if (streaming) addTextCost(connection.lastCostUsd) }
				}
				if (captureTarget == target && highlightsEnabled) {
					highlights = acceptedHighlights(result)
					if (SystemClock.elapsedRealtime() >= nextSlackAt && sessionSlack) {
						val fresh = highlights.lines().map { it.trim() }.filter { it.isNotBlank() && it !in sentHighlights }.distinct().take(3)
						if (fresh.isNotEmpty()) {
							postLive(target, fresh.joinToString("\n"), liveSlackGeneration, "highlights")
							sentHighlights.addAll(fresh)
							nextSlackAt = SystemClock.elapsedRealtime() + app.slackPrefs().getInt("minutes", 5) * 60000L
						}
					}
				}
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { stopHighlights(); message = R.string.failed }
		}
	}

	/** Translates streamed lines with the user's text model, when one is set up; null leaves lines in English. */
	private fun captionTranslator(): (suspend (String, String) -> String)? {
		// Lines spoken while translation is switched off stay English and cost nothing.
		(app as StudioApplication).liveStream.openAiText()?.let { text ->
			return { line, previous -> if (!translateLive) "" else withContext(Dispatchers.IO) { openAiTextReply(text, TRANSLATE_CAPTION, captionToTranslate(line, previous), ::addTextCost) } }
		}
		val connection = SpeechConnection(app).takeIf { it.canAnalyze() } ?: return null
		return { line, previous ->
			if (!translateLive) "" else withContext(Dispatchers.IO) {
				connection.textCompletion(captionToTranslate(line, previous), TRANSLATE_CAPTION).also { addTextCost(connection.lastCostUsd) }
			}
		}
	}

	private fun streamListener(live: LiveCapture, target: File) = object : StreamListener {
		override suspend fun lines(lines: List<LiveStreamTokens.Line>) {
			withContext(Dispatchers.Main) {
				if (liveCapture === live) for (line in lines) {
					keepStreamed(line.text)
					liveText = line.text
					updateHighlights(target, line.text, true)
				}
			}
		}
		override suspend fun translations(texts: List<String>) {
			withContext(Dispatchers.Main) {
				if (liveCapture === live) for (text in texts) {
					if (translationIndex < cloudTranslations.size) { cloudTranslations[translationIndex] = text; translationIndex++ }
				}
			}
		}
		override suspend fun revised(text: String) {
			withContext(Dispatchers.Main) {
				if (liveCapture === live && cloudLines.isNotEmpty()) { cloudLines[cloudLines.lastIndex] = text; liveText = text }
			}
		}
		override suspend fun partial(text: String, translation: String) {
			withContext(Dispatchers.Main) {
				if (liveCapture === live) { streamText = text; streamTranslation = translation }
			}
		}
		override suspend fun connection(up: Boolean) {
			withContext(Dispatchers.Main) { if (liveCapture === live) { streamDown = !up; if (up) fallbackText = "" } }
		}
		override suspend fun transcriptionCost(usd: Double) {
			withContext(Dispatchers.Main) { if (liveCapture === live) { transcriptionUsd = usd; liveCostUsd = transcriptionUsd + textUsd } }
		}
		override suspend fun failure() {
			withContext(Dispatchers.Main) { if (liveCapture === live) { message = R.string.stream_reconnecting } }
		}
	}

	internal fun enableLive(value: Boolean) {
		if (started != 0L) return
		settings.edit().putBoolean("live", value).apply()
		liveEnabled = value
	}
	private fun postLive(file: File, text: String, generation: String?, kind: String = "start") {
		val prefs = app.slackPrefs()
		val grant = prefs.getString("approved/" + file.name, null) ?: return
		if (generation != null && prefs.getString("generation", null) == generation && prefs.getBoolean(kind, true)) {
			runCatching { app.enqueueSlack(file, text, grant, kind) }
		}
	}
	private var startContext = ""
	private var startBattery: Int? = null
	private var startCharging = false
	private fun battery() = app.getSystemService(android.os.BatteryManager::class.java)
	private var captureLocation: android.location.Location? = null
	/** The options-sheet quick switch turned cloud AI off for this one recording. */
	private var captureQuickAiOff = false

	internal fun contextOption(key: String, enabled: Boolean) {
		when (key) {
			"callPause" -> callPause = enabled
			"location" -> tagLocation = enabled
			else -> return
		}
		settings.edit().putBoolean(key, enabled).apply()
	}

	internal fun configure(format: CaptureFormat, quality: Int) {
		if (started != 0L) return
		this.format = format
		this.quality = quality
		settings.edit().putString("format", format.name).putInt("quality", quality).apply()
	}

	private val directory = File(app.filesDir, "audio").apply { mkdirs() }
	internal val catalog = LibraryCatalog(app)
	private val captureMarkers = mutableStateListOf<RecordingMarker>()
	internal val bookmarkCount get() = captureMarkers.size
	private var recorder: MediaRecorder? = null
	private var pending: File? = null
	internal var captureTarget by mutableStateOf<File?>(null)
		private set
	internal var photoRevision by mutableIntStateOf(0)
		private set
	internal fun transcriptChanged() { transcriptRevision++ }
	internal fun photosChanged() { photoRevision++ }
	private val audioManager = requireNotNull(app.getSystemService(AudioManager::class.java))
	private val playbackAttributes = AudioAttributes.Builder()
		.setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
	private var player: ExoPlayer? = null
	private var focus: AudioFocusRequest? = null
	internal var playingFile by mutableStateOf<File?>(null)
		private set
	var started by mutableLongStateOf(0L)
		private set
	private var pausedAt by mutableLongStateOf(0L)
	private var totalPausedMs = 0L
	val isPaused: Boolean get() = pausedAt != 0L
	private var allFiles by mutableStateOf(savedFiles())
	val files: List<File> get() = allFiles.filter { catalog.value(it, "trashed").isEmpty() }
	internal val trashedFiles: List<File> get() = allFiles.filter { catalog.value(it, "trashed").isNotEmpty() }
	internal fun trash(file: File) {
		if (playingFile == file) stopPlayback()
		catalog.update(file, "trashed" to System.currentTimeMillis().toString())
		app.refreshWidgets()
	}

	internal fun restore(file: File) {
		if (file !in trashedFiles) return
		catalog.update(file, "trashed" to "")
		refresh()
	}

	internal fun purge(file: File): Boolean {
		if (file !in trashedFiles || file in recognizing) return false
		return try {
			removeRecording(app, file)
			catalog.forget(file)
			refresh()
			true
		} catch (_: Exception) { message = R.string.document_error; false }
	}

	internal fun captureBookmark() {
		if (started != 0L) captureMarkers.add(RecordingMarker(recordedDurationMs(), ""))
	}

	internal var repeatTrack by mutableStateOf(false)
		private set
	internal fun repeatTrack(enabled: Boolean) { repeatTrack = enabled; player?.repeatMode = if (enabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF }
	internal var muted by mutableStateOf(false)
		private set
	internal fun mute(enabled: Boolean) { muted = enabled; val volume = if (enabled) 0f else 1f; player?.volume = volume }
	internal var skipPlaybackSilence by mutableStateOf(settings.getBoolean("skipPlaybackSilence", false))
		private set
	internal fun skipPlaybackSilence(enabled: Boolean) {
		skipPlaybackSilence = enabled
		settings.edit().putBoolean("skipPlaybackSilence", enabled).apply()
		player?.skipSilenceEnabled = enabled
	}
	internal var playbackPaused by mutableStateOf(false)
		private set
	internal var playbackDuration by mutableIntStateOf(0)
		private set
	internal var playbackSpeed by mutableFloatStateOf(settings.getFloat("speed", 1f))
		private set
	internal var seekRevision by mutableIntStateOf(0)
		private set

	internal fun setSpeed(speed: Float) {
		if (speed !in 0.1f..2f) return
		playbackSpeed = speed
		settings.edit().putFloat("speed", speed).apply()
		val session = player ?: return
		session.setPlaybackSpeed(speed)
	}
	internal fun pausePlayback(pause: Boolean) {
		val session = player ?: return
		if (playbackDuration <= 0 || pause == playbackPaused) return
		try {
			if (pause) session.pause() else session.play()
			playbackPaused = pause
		} catch (_: RuntimeException) { playbackFailed() }
	}
	internal fun seekPlayback(ms: Long) {
		if (playbackDuration <= 0) return
		try {
			player?.seekTo(ms.coerceIn(0L, playbackDuration.toLong()))
			seekRevision++
		} catch (_: IllegalStateException) { playbackFailed() }
	}
	internal fun playbackPosition(): Long = try { player?.currentPosition ?: 0L }
	catch (_: IllegalStateException) { 0L }
	var message by mutableIntStateOf(0)
	private fun savedFiles() = directory.listFiles().orEmpty()
		.filter { it.extension in audioTypes || it.extension == "youtube" }.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })

	internal fun refresh() {
		allFiles = savedFiles()
		app.refreshWidgets()
	}

	var importTotal by mutableIntStateOf(0)
		private set
	var importCompleted by mutableIntStateOf(0)
		private set
	val importing: Boolean get() = importTotal > 0
	internal var lastBatch by mutableStateOf<BatchImportResult?>(null)
		private set

	private fun runImport(count: Int, work: suspend () -> Unit) {
		if (importing || count == 0) return
		importTotal = count
		importCompleted = 0
		lastBatch = null
		message = 0
		scope.launch {
			try { work() }
			catch (e: CancellationException) { throw e }
			catch (_: Exception) { message = R.string.import_error }
			finally {
				refresh()
				importTotal = 0
			}
		}
	}

	fun importUrl(url: String) = runImport(1) {
		withContext(Dispatchers.IO) { importLink(directory, url) }
	}

	fun importDocuments(uris: List<Uri>) {
		val documents = uris.distinct()
		runImport(documents.size) {
			val failures = mutableListOf<FailedImport>()
			for ((index, uri) in documents.withIndex()) {
				val failure = withContext(Dispatchers.IO) {
					try {
						val imported = importDocument(app, directory, uri)
						val name = app.sharedFileName(uri)?.takeIf { it.isNotBlank() }
						if (name != null) withContext(Dispatchers.Main.immediate) { catalog.update(imported, "title" to name.substringBeforeLast('.', name), "sourceName" to name) }
						null
					} catch (e: CancellationException) {
						throw e
					} catch (_: Exception) {
						FailedImport(index + 1, app.sharedFileName(uri))
					}
				}
				if (failure != null) failures.add(failure)
				importCompleted = index + 1
			}
			if (documents.size > 1) lastBatch = BatchImportResult(documents.size, failures)
			else if (failures.isNotEmpty()) message = R.string.import_error
		}
	}

	fun start(slackGeneration: String? = null, cloudProfile: String? = null, localOnly: Boolean = false) {
		if (liveCapture != null || recorder != null) return
		stopPlayback()
		try {
			// No Bluetooth microphone connected: record with the phone's own microphone and say so in one line.
			var phoneMic = false
			val input = if (bluetooth) try {
				BluetoothInput(app).also { bluetoothInput = it }.request()
			} catch (_: Exception) {
				runCatching { bluetoothInput?.close() }
				bluetoothInput = null
				phoneMic = true
				null
			} else null
			val file = File.createTempFile("capture-", ".part", directory)
			pending = file
			this.localOnly = localOnly
			captureQuickAiOff = next.cloud == false
			startContext = if (collectContext) app.recordingSnapshot() else ""
			startBattery = battery()?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
			startCharging = battery()?.isCharging == true
			val defaults = names.defaults()
			captureArtist = defaults.artist
			captureTarget = File(directory, names.nextStem(directory, defaults) + "." + format.ext)
			liveSlackGeneration = slackGeneration?.takeIf { !localOnly && it == app.slackPrefs().getString("generation", null) && app.slackPrefs().getBoolean("live", false) }
			val models = (app as StudioApplication).offline
			localCaption = ""; liveText = ""; localLines.clear(); cloudLines.clear(); clearStream(); resetCost()
			restartProvisional(0.0)
			val stream = cloudProfile?.let { streamConfig() }
			val cloud = cloudProfile?.takeUnless { localOnly || stream != null }?.let {
				SpeechConnection(app).takeIf { saved -> saved.valid() && saved.protocol != SpeechProtocol.Multipart && saved.profileId() == it }
			}
			val local = localNext && models.installed
			if (liveReadyNext || cloud != null || stream != null || local) {
				val target = File(directory, requireNotNull(captureTarget).nameWithoutExtension + ".wav")
				captureTarget = target
				val live = LiveCapture(file)
				liveCapture = live
				live.start(input)
				started = SystemClock.elapsedRealtime()
				next.consume()
				message = if (phoneMic) R.string.bt_unavailable else 0
				captureLocation = if (tagLocation) app.lastRecordingLocation() else null
				recognizing.add(target)
				live.switchLocal(local)
				live.standIn = models.installed
				live.switchCloud(cloud, stream)
				localCaptions = local
				cloudCaptions = cloud != null || stream != null
				streaming = stream != null
				translateLive = translateNext ?: stream?.translate ?: true
				translateNext = null
				if (stream != null) startStreamHighlights()
				supplementLocal = cloud?.offlineSupplement == true
				sessionSlack = liveSlackGeneration != null
				if (sessionSlack) setSessionSlack(true)
				postLive(target, app.getString(R.string.active), liveSlackGeneration)
				val readers = listOf(false to live.reader(), true to live.reader())
				scope.launch {
					try {
						supervisorScope {
							val localSaved = CompletableDeferred<Unit>()
							(readers.map { (remote, input) -> launch(Dispatchers.IO) {
								try {
									live.recognize(input, models, remote, target, { line, start, end -> withContext(Dispatchers.Main) {
										if (liveCapture === live) {
											if (remote) { liveText = line; keep(cloudLines, line) } else { localCaption = line; keep(localLines, line) }
											if (!remote && streaming && streamDown) fallbackText = line
											if (!remote && supplementing) { provisional.addLocal(start, end, line); provisionalText = provisional.display() }
											if (remote || !cloudCaptions || liveText.isBlank() || usingProvisionalHighlights(highlightsConnection ?: return@withContext))
												updateHighlights(target, line, remote)
										}
									} }, { withContext(Dispatchers.Main) { if (liveCapture === live) message = if (remote) R.string.failed else R.string.offline_error } }, { if (remote) localSaved.await() },
										onCovered = { end -> withContext(Dispatchers.Main) {
											if (liveCapture === live) { provisional.cover(end); provisionalText = provisional.display() }
										} },
										onRevised = { text -> withContext(Dispatchers.Main) { if (liveCapture === live && cloudCaptions) { liveText = text; if (cloudLines.isNotEmpty()) cloudLines[cloudLines.lastIndex] = text } } })
								} catch (e: CancellationException) { throw e }
								catch (_: Exception) { withContext(Dispatchers.Main) { message = R.string.failed } }
								catch (_: LinkageError) { withContext(Dispatchers.Main) { message = R.string.offline_error } }
								finally { if (!remote) localSaved.complete(Unit) }
							} } + launch(Dispatchers.IO) {
								try {
									live.stream(live.reader(), target, streamListener(live, target), captionTranslator(), ::savedEstimate) { localSaved.await() }
								} catch (e: CancellationException) { throw e }
								catch (_: Exception) { withContext(Dispatchers.Main) { if (liveCapture === live) message = R.string.failed } }
							}).joinAll()
						}
					} finally { recognizing.remove(target); transcriptRevision++ }
				}
				return
			}
			@Suppress("DEPRECATION")
			val session = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else MediaRecorder()
			recorder = session
			session.setAudioSource(MediaRecorder.AudioSource.MIC)
			if (input != null) check(session.setPreferredDevice(input))
			session.setOutputFormat(format.container)
			session.setAudioEncoder(format.encoder)
			session.setAudioChannels(if (stereo && format in setOf(CaptureFormat.AAC, CaptureFormat.OPUS)) 2 else 1)
			session.setAudioSamplingRate(format.rate)
			session.setAudioEncodingBitRate(format.bitrates[quality])
			captureLocation = if (tagLocation) app.lastRecordingLocation() else null
			if (format == CaptureFormat.AAC) captureLocation?.let { session.setLocation(it.latitude.toFloat(), it.longitude.toFloat()) }
			session.setOutputFile(file.absolutePath)
			session.prepare()
			session.start()
			if (liveSlackGeneration != null) setSessionSlack(true)
			postLive(requireNotNull(captureTarget), app.getString(R.string.active), liveSlackGeneration)
			started = SystemClock.elapsedRealtime()
			next.consume()
			message = if (phoneMic) R.string.bt_unavailable else 0
		} catch (_: Exception) {
			release()
			message = R.string.record_error
		}
	}

	internal fun peakAmplitude(): Int = try {
		liveCapture?.peak ?: recorder?.maxAmplitude ?: 0
	} catch (_: IllegalStateException) {
		0
	}

	fun recordedDurationMs(): Long {
		if (started == 0L) return 0L
		val end = if (isPaused) pausedAt else SystemClock.elapsedRealtime()
		return end - started - totalPausedMs
	}

	fun setPaused(pause: Boolean) {
		val session = recorder
		if (session == null && liveCapture == null) return
		if (pause == isPaused) return
		try {
			if (pause) {
				session?.pause() ?: liveCapture?.pause(true)
				pausedAt = SystemClock.elapsedRealtime()
			} else {
				session?.resume() ?: liveCapture?.pause(false)
				totalPausedMs += SystemClock.elapsedRealtime() - pausedAt
				pausedAt = 0L
			}
			message = 0
		} catch (_: RuntimeException) {
			message = if (pause) R.string.pause_error else R.string.resume_error
		}
	}

	internal fun discard() {
		if (started == 0L) return
		runCatching { recorder?.stop() }
		release()
	}

	internal fun registerGenerated(file: File, artist: String) {
		catalog.update(file, "generated" to "1", "artist" to artist)
		if (artist.isNotBlank() && file.extension in artistTagFormats) enqueueArtistTag(app, file)
		if (publicAudio) app.syncPublicAudio(file, add = true)
	}

	fun finish() {
		val session = recorder
		val live = liveCapture
		if (session == null && live == null) return
		try {
			session?.stop() ?: live?.stop()
			val file = requireNotNull(pending)
			val saved = requireNotNull(captureTarget)
			check(file.length() > 0 && file.renameTo(saved))
			live?.published?.complete(true)
			if (sessionSlack) app.slackPrefs().getString("approved/" + saved.name, null)?.let { app.queueSlackRecap(saved, it) }
			val battery = app.getSystemService(android.os.BatteryManager::class.java)?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
			val manager = app.getSystemService(android.net.ConnectivityManager::class.java)
			val network = manager?.getNetworkCapabilities(manager.activeNetwork)
			val transport = when {
				network == null -> "offline"
				network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
				network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
				network.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
				else -> "connected"
			}
			registerGenerated(saved, captureArtist)
			if (collectContext) catalog.update(saved, "startContext" to startContext, "endContext" to app.recordingSnapshot(), "startBattery" to startBattery?.toString().orEmpty(), "charged" to (startCharging || this.battery()?.isCharging == true).toString(), "network" to transport, "device" to listOf(Build.MANUFACTURER, Build.MODEL).joinToString(" "),
				"battery" to battery?.takeIf { it in 0..100 }?.toString().orEmpty(),
				"freeMiB" to (directory.usableSpace / 1048576).toString())
			captureLocation?.let { catalog.update(saved, "location" to "${it.latitude}, ${it.longitude}") }
			if (captureQuickAiOff) catalog.update(saved, "quickAi" to "off")
			if (agenda.isNotBlank()) catalog.update(saved, "notes" to agenda)
			if (highlights.isNotBlank()) catalog.update(saved, "highlights" to highlights)
			updateAgenda("")
			if (captureMarkers.isNotEmpty()) catalog.saveMarkers(saved, captureMarkers)
			refresh()
			if (!localOnly) {
				app.queueDrive(saved, automatic = true)
				app.queueTranscription(saved)
			}
		} catch (_: Exception) {
			message = R.string.record_error
		} finally {
			release()
		}
	}

	internal fun togglePlayback(file: File, seekMs: Long? = null) {
		if (liveCapture != null || recorder != null) return
		val wasPlaying = playingFile == file
		stopPlayback()
		if (wasPlaying && seekMs == null) return
		try {
			val session = ExoPlayer.Builder(app).build()
			player = session
			val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
				.setAudioAttributes(playbackAttributes)
				.setWillPauseWhenDucked(true)
				.setOnAudioFocusChangeListener { change ->
					if (change < 0 && player === session) stopPlayback()
				}.build()
			check(audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
			focus = request
			session.addListener(object : Player.Listener {
				override fun onPlaybackStateChanged(state: Int) {
					if (player !== session) return
					when (state) {
						Player.STATE_READY -> {
							playbackDuration = session.duration.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
							runCatching { app.rememberPlayed(file) }
						}
						Player.STATE_ENDED -> stopPlayback()
					}
				}
				override fun onPlayerError(error: PlaybackException) { if (player === session) playbackFailed() }
			})
			session.volume = if (muted) 0f else 1f
			session.repeatMode = if (repeatTrack) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
			session.skipSilenceEnabled = skipPlaybackSilence
			session.setPlaybackSpeed(playbackSpeed)
			session.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)), seekMs?.coerceAtLeast(0L) ?: 0L)
			playingFile = file
			session.prepare()
			session.play()
			message = 0
		} catch (_: Exception) {
			playbackFailed()
		}
	}

	private fun playbackFailed() {
		stopPlayback()
		message = R.string.playback_error
	}

	internal fun stopPlayback() {
		val previous = player
		player = null
		previous?.release()
		focus?.let { audioManager.abandonAudioFocusRequest(it) }
		focus = null
		playingFile = null
		playbackPaused = false
		playbackDuration = 0
	}

	private fun release() {
		if (captureTarget?.exists() == false) setSessionSlack(false)
		stopHighlights()
		sentHighlights.clear(); nextSlackAt = 0L
		highlights = ""
		liveCapture?.let { if (!it.published.isCompleted) it.abort() }
		liveCapture = null
		liveSlackGeneration = null
		sessionSlack = false; cloudCaptions = false; localCaptions = false; streaming = false; highlightsInChinese = false; highlightText = null
		supplementLocal = false; restartProvisional(0.0)
		captureMarkers.clear()
		captureLocation = null
		runCatching { recorder?.release() }
		runCatching { bluetoothInput?.close() }
		bluetoothInput = null
		recorder = null
		pending?.delete()
		pending = null
		captureTarget?.takeUnless(File::exists)?.let { File(File(app.noBackupFilesDir, "photos"), it.name).deleteRecursively() }
		captureTarget = null
		started = 0L
		pausedAt = 0L
		totalPausedMs = 0L
	}

}
