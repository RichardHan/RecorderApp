package io.github.richardhan.voicenote

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.Locale

class StudioActivity : ComponentActivity() {
	private val library get() = (application as StudioApplication).library
	private val speakers: SpeakerAnalysis by viewModels()
	private val local: LocalSummary by viewModels()
	private val offline get() = (application as StudioApplication).offline
	private val speech: SpeechConnection by viewModels()
	private var destination by mutableStateOf<String?>(null)
	private var sharedSources by mutableStateOf(emptyList<Uri>())

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (savedInstanceState != null) {
			sharedSources = savedInstanceState.getStringArrayList("pendingImports")?.map(Uri::parse)
				?: listOfNotNull(savedInstanceState.getString("pendingImport")?.let(Uri::parse))
		} else if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) receiveShare(intent)
		setContent {
			StudioTheme { appearance, dark, choose ->
				var approveSharing by rememberSaveable { mutableStateOf(false) }
				var liveCloud by rememberSaveable(speech.defaultCloud) { mutableStateOf(speech.defaultCloud) }
				var localOnly by rememberSaveable { mutableStateOf(false) }
				var approvedCloud by rememberSaveable { mutableStateOf<String?>(null) }
				val canLiveCloud = speech.protocol != SpeechProtocol.Multipart && speech.hasSavedConnection && speech.savedProfile == speech.profileId()
				val useCloud = liveCloud && canLiveCloud
				var slackSession by rememberSaveable { mutableStateOf<String?>(null) }
				val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
					if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) controlCapture(CaptureAction.START, slackSession, approvedCloud, localOnly)
					else library.message = R.string.permission
					slackSession = null
				}
				fun begin(generation: String?, cloud: String? = null, onlyOnDevice: Boolean = false) {
					localOnly = onlyOnDevice
					approvedCloud = cloud
					slackSession = generation
					val needed = buildList {
						if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.RECORD_AUDIO)
						if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
							!getPreferences(MODE_PRIVATE).getBoolean("askedNotification", false)) {
							add(Manifest.permission.POST_NOTIFICATIONS)
							getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotification", true).apply()
						}
					}
					if (needed.isEmpty()) { controlCapture(CaptureAction.START, generation, cloud, onlyOnDevice); slackSession = null }
					else permission.launch(needed.toTypedArray())
				}
				if (approveSharing) AlertDialog(onDismissRequest = { approveSharing = false }, text = {
					Column {
						if (useCloud) Text(stringResource(R.string.live_cloud_confirm, speech.base, speech.model))
						if (useCloud && speech.correctLive) Text(stringResource(R.string.ai_correction_destination, speech.textDestination))
						if (slackPrefs().getBoolean("live", false)) {
							Text(stringResource(R.string.slack_session))
							slackPrefs().getString("channelLabel", null)?.takeIf(String::isNotBlank)?.let { Text(it) }
						}
					}
				},
					confirmButton = { TextButton(onClick = { approveSharing = false; begin(slackPrefs().getString("generation", null).takeIf { slackPrefs().getBoolean("live", false) }, speech.savedProfile.takeIf { useCloud }) }) { Text(stringResource(R.string.slack_allow)) } },
					dismissButton = { TextButton(onClick = { approveSharing = false; begin(null, onlyOnDevice = true) }) { Text(stringResource(R.string.record_local)) } })
				fun startSession() {
					if (useCloud || (slackPrefs().getBoolean("live", false) && slackPrefs().contains("generation"))) approveSharing = true
					else begin(null)
				}
				val app = application as StudioApplication
				LaunchedEffect(app.requestWidgetCapture) {
					if (app.requestWidgetCapture) {
						app.requestWidgetCapture = false
						if (library.started == 0L) startSession()
					}
				}
				if (sharedSources.isNotEmpty()) key(sharedSources) { SharedImportDialog(sharedSources, library) { sharedSources = emptyList() } }
				Studio(library, speech, local, speakers, offline, dark, if (canLiveCloud) ({
					FilterChip(selected = liveCloud, onClick = { liveCloud = !liveCloud }, label = { Text(stringResource(R.string.live_cloud)) })
				}) else null, destination, { destination = null }, heading = { StudioHeading(appearance, choose) }) {
					if (library.started != 0L) controlCapture(CaptureAction.FINISH) else startSession()
				}
			}
		}
	}
	override fun onNewIntent(intent: Intent) {
		super.onNewIntent(intent)
		receiveShare(intent)
	}

	private fun receiveShare(intent: Intent) {
		if (intent.action == OPEN_RECORDER || intent.action == OPEN_LIBRARY) {
			destination = intent.action
			return
		}
		if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "content") {
			sharedSources = listOfNotNull(intent.data)
			return
		}
		if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
		sharedSources = try { intent.sharedImportSources() } catch (_: BadParcelableException) { emptyList() }
		if (sharedSources.isEmpty()) library.message = R.string.import_error
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		outState.putStringArrayList("pendingImports", ArrayList(sharedSources.map(Uri::toString)))
	}

}

private enum class StudioTab(val label: Int) {
	Recorder(R.string.nav_record), Library(R.string.library), Settings(R.string.nav_settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Studio(
	library: RecordingLibrary,
	speech: SpeechConnection,
	local: LocalSummary,
	speakers: SpeakerAnalysis,
	offline: OfflineSpeechModels,
	dark: Boolean,
	liveCloudOption: (@Composable () -> Unit)?,
	destination: String?,
	onNavigated: () -> Unit,
	heading: @Composable () -> Unit,
	toggle: () -> Unit
) {
	var aiOpen by rememberSaveable { mutableStateOf(false) }
	var aiRecording by rememberSaveable { mutableStateOf<String?>(null) }
	var tab by rememberSaveable { mutableStateOf(StudioTab.Recorder) }
	val context = androidx.compose.ui.platform.LocalContext.current
	val addPhoto = rememberPhotoIntake(library)
	val guides = remember(context) { context.getSharedPreferences("studio_guide", 0) }
	var guide by rememberSaveable { mutableStateOf(!guides.getBoolean("seen", false)) }
	fun closeGuide() { guides.edit().putBoolean("seen", true).apply(); guide = false }
	if (guide) AlertDialog(onDismissRequest = ::closeGuide, title = { Text(stringResource(R.string.studio)) },
		text = { Text(stringResource(R.string.get_started)) },
		confirmButton = { TextButton(onClick = ::closeGuide) { Text(stringResource(R.string.done)) } })
	val recorderList = rememberLazyListState()
	val filesList = rememberLazyListState()
	val settingsList = rememberLazyListState()
	val pageState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
	LaunchedEffect(destination) {
		when (destination) {
			OPEN_RECORDER -> { tab = StudioTab.Recorder; recorderList.scrollToItem(0) }
			OPEN_LIBRARY -> { tab = StudioTab.Library; filesList.scrollToItem(0) }
			else -> return@LaunchedEffect
		}
		aiOpen = false
		onNavigated()
	}
	if (aiOpen && destination == null) {
		MeetingWorkspace(library, speech, offline, local, aiRecording) { aiOpen = false }
		return
	}
	BackHandler(enabled = tab != StudioTab.Recorder) { tab = StudioTab.Recorder }
	fun meeting(name: String?) { aiRecording = name; aiOpen = true }
	Surface(Modifier.fillMaxSize()) {
		Column(Modifier.safeDrawingPadding()) {
			Box(Modifier.padding(horizontal = 20.dp)) { heading() }
			PrimaryTabRow(selectedTabIndex = tab.ordinal) {
				for (page in StudioTab.entries) Tab(selected = tab == page, onClick = { tab = page },
					text = { Text(stringResource(page.label)) })
			}
			if (library.message != 0) Text(stringResource(library.message), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
			if (speech.busy) Row(verticalAlignment = Alignment.CenterVertically) {
				LinearProgressIndicator(Modifier.weight(1f))
				TextButton(onClick = speech::cancel) { Text(stringResource(R.string.cancel)) }
			}
			pageState.SaveableStateProvider(tab.name) {
				when (tab) {
					StudioTab.Recorder -> LazyColumn(state = recorderList, contentPadding = PaddingValues(20.dp),
						verticalArrangement = Arrangement.spacedBy(16.dp)) {
						item { RecordingCard(library, speech, dark, liveCloudOption, addPhoto, toggle) }
						item { FilledTonalButton(onClick = { meeting(null) }) { Text(stringResource(R.string.meeting_workspace)) } }
					}
					StudioTab.Library -> StudioLibrary(library, speech, speakers, filesList, ::meeting, addPhoto)
					StudioTab.Settings -> LazyColumn(state = settingsList, contentPadding = PaddingValues(20.dp),
						verticalArrangement = Arrangement.spacedBy(16.dp)) {
						item { StudioSection(R.string.nav_connections) { ConnectionPanel(speech); DrivePanel(); SlackPanel() } }
						item { StudioSection(R.string.nav_offline_models) {
							OfflineModelPanel(offline, speech.busy || library.recognizing.isNotEmpty())
							SummaryModelPanel(local)
						} }
						item { StudioSection(R.string.nav_capture_settings) {
							if (library.started == 0L) CaptureSettings(library, offline.installed)
							else Text(stringResource(R.string.nav_settings_after_recording))
						} }
					}
				}
			}
		}
	}
}

@Composable
internal fun StudioSection(label: Int, content: @Composable ColumnScope.() -> Unit) {
	Card(Modifier.fillMaxWidth()) {
		Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
			Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
			content()
		}
	}
}

@Composable
private fun RecordingCard(library: RecordingLibrary, speech: SpeechConnection, dark: Boolean,
	liveCloudOption: (@Composable () -> Unit)?, addPhoto: AddPhoto, toggle: () -> Unit) {
	val context = androidx.compose.ui.platform.LocalContext.current
	val active = library.started != 0L
	var discard by remember { mutableStateOf(false) }
	if (discard && active) AlertDialog(onDismissRequest = { discard = false }, text = { Text(stringResource(R.string.discard_session)) },
		confirmButton = { TextButton(onClick = { discard = false; context.controlCapture(CaptureAction.DISCARD) }) { Text(stringResource(R.string.discard_capture)) } },
		dismissButton = { TextButton(onClick = { discard = false }) { Text(stringResource(R.string.cancel)) } })
	val paused = library.isPaused
	val elapsed by produceState(0L, library.started, paused) {
		value = library.recordedDurationMs() / 1000
		while (active && !paused) {
			delay(250)
			value = library.recordedDurationMs() / 1000
		}
	}
	val panel = if (dark) MaterialTheme.colorScheme.surfaceContainer else Color(0xFF30213F)
	val accent = if (dark) MaterialTheme.colorScheme.primary else Color(0xFFD1F4A1)
	// The recording card has a dark surface in both appearance modes.
	MaterialTheme(colorScheme = studioDarkColors) {
		Surface(color = panel, contentColor = Color.White, shape = RoundedCornerShape(24.dp)) {
			Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
				Text(stringResource(when {
					paused -> R.string.recording_paused
					active -> R.string.active
					else -> R.string.ready
				}))
				Text(String.format(Locale.ROOT, "%02d:%02d:%02d", elapsed / 3600, elapsed / 60 % 60, elapsed % 60),
					style = MaterialTheme.typography.displayMedium, fontFamily = FontFamily.Monospace)
				LiveWaveform(library, accent)
				FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
					Button(onClick = toggle, colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color(0xFF201917))) {
						Text(stringResource(if (active) R.string.stop else R.string.record))
					}
					if (active) {
						TextButton(onClick = { discard = true }, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
							Text(stringResource(R.string.discard_capture))
						}
						TextButton(onClick = library::captureBookmark, colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
							Text(stringResource(R.string.bookmark) + " (" + library.bookmarkCount + ")")
						}
						TextButton(onClick = { context.controlCapture(if (paused) CaptureAction.RESUME else CaptureAction.PAUSE) },
							colors = ButtonDefaults.textButtonColors(contentColor = Color.White)) {
							Text(stringResource(if (paused) R.string.resume_recording else R.string.pause_recording))
						}
					}
				}
				if (active && library.liveText.isNotBlank()) Text(library.liveText)
				if (!active) liveCloudOption?.invoke()
				LiveMeeting(library, speech)
				library.captureTarget?.let { PhotoActions(library, it, addPhoto) }
				Text(stringResource(R.string.foreground), style = MaterialTheme.typography.bodySmall)
			}
		}
	}
}

@Composable
private fun StudioLibrary(library: RecordingLibrary, speech: SpeechConnection, speakers: SpeakerAnalysis,
	list: LazyListState, meeting: (String) -> Unit, addPhoto: AddPhoto) {
	val context = androidx.compose.ui.platform.LocalContext.current
	var input by rememberSaveable { mutableStateOf("") }
	var imports by rememberSaveable { mutableStateOf(false) }
	var filters by rememberSaveable { mutableStateOf(false) }
	var expanded by rememberSaveable { mutableStateOf<String?>(null) }
	val revision = speech.revision + library.transcriptRevision
	val query = input.trim()
	var category by rememberSaveable { mutableStateOf("") }
	var favorites by rememberSaveable { mutableStateOf(false) }
	val visibleFiles = library.files.filter {
		(category.isEmpty() || library.catalog.value(it, "category") == category) &&
			(!favorites || library.catalog.value(it, "favorite").isNotEmpty())
	}
	val hits = transcriptHits(visibleFiles, query, revision)
	var selectedName by rememberSaveable(query) { mutableStateOf<String?>(null) }
	selectedName?.let { name ->
		library.files.firstOrNull { it.name == name }?.let { file ->
			MatchedTranscript(file, query, revision) { selectedName = null }
		}
	}
	LazyColumn(state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
		item {
			FlowRow {
				OutlinedButton(onClick = { imports = !imports }) { Text(stringResource(R.string.meeting_import)) }
				TextButton(onClick = { filters = !filters }) { Text(stringResource(R.string.nav_filter_manage)) }
			}
			if (imports || library.importing) { ImportActions(library); DeviceRecordings(library) }
			if (filters) {
				LibraryFilters(library, category, { category = it }, favorites) { favorites = !favorites }
				LibraryReview(library, speech, revision)
			}
		}
		item {
			OutlinedTextField(
				value = input,
				onValueChange = {
					if (library.playingFile != null && it.isNotBlank()) library.stopPlayback()
					input = it
				},
				modifier = Modifier.fillMaxWidth(), singleLine = true,
				label = { Text(stringResource(R.string.search_transcripts)) },
				trailingIcon = if (input.isEmpty()) null else ({
					TextButton(onClick = { input = "" }) { Text(stringResource(R.string.clear_query)) }
				})
			)
		}
		when {
			query.isEmpty() -> {
				if (visibleFiles.isEmpty()) item { Text(stringResource(R.string.empty)) }
				items(visibleFiles, key = { it.name }) { file ->
					val recordedAt = library.catalog.title(file)
					Card(Modifier.fillMaxWidth()) {
						Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
							Text(recordedAt, style = MaterialTheme.typography.titleMedium)
							AiRecordingStatus(file, revision)
							FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
								if (file.extension in audioTypes) FilledTonalButton(onClick = { context.playRecording(file) }, enabled = library.started == 0L) {
									Text(stringResource(if (library.playingFile == file) R.string.stop_playback else R.string.play))
								}
								OutlinedButton(onClick = { meeting(file.name) }) { Text(stringResource(R.string.meeting_workspace)) }
								TextButton(onClick = { expanded = if (expanded == file.name) null else file.name }) {
									Text(stringResource(if (expanded == file.name) R.string.nav_less else R.string.nav_more))
								}
							}
							if (library.playingFile == file) PlaybackControls(library)
							if (file in library.recognizing) LinearProgressIndicator()
							if (expanded == file.name) {
								HorizontalDivider()
								RecordingActions(file, library)
								if (file.extension in audioTypes) PhotoActions(library, file, addPhoto)
								TrimAction(file, library)
								SpeakerAction(file, speakers, revision, library)
							}
						}
					}
				}
			}
			hits == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
			hits.isEmpty() -> item { Text(stringResource(R.string.no_matches)) }
			else -> {
				item { LibraryReview(library, speech, revision, hits.map { it.recording }) }
				items(hits, key = { it.recording.name }) { hit -> SearchResult(hit) { selectedName = hit.recording.name } }
			}
		}
	}
}
