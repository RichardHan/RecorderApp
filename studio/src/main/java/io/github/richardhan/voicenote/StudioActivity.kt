package io.github.richardhan.voicenote

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

class StudioActivity : ComponentActivity() {
	private val library get() = (application as StudioApplication).library
	private val drive: DriveConnection by viewModels()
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
			StudioTheme { appearance, choose ->
				var approveCloud by rememberSaveable { mutableStateOf(false) }
				// The options-sheet switch only changes the next recording; Settings keeps the default.
				val stream = (application as StudioApplication).liveStream
				val cloudDefault = speech.defaultCloud || stream.ready(speech) && stream.alwaysOn
				val liveCloud = library.next.cloud(cloudDefault)
				var localOnly by rememberSaveable { mutableStateOf(false) }
				var approvedCloud by rememberSaveable { mutableStateOf<String?>(null) }
				val canLiveCloud = stream.ready(speech) || speech.protocol != SpeechProtocol.Multipart && speech.hasSavedConnection && speech.savedProfile == speech.profileId()
				val useCloud = liveCloud && canLiveCloud
				var slackSession by rememberSaveable { mutableStateOf<String?>(null) }
				val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
					if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) controlCapture(CaptureAction.START, slackSession, approvedCloud, localOnly)
					else library.message = R.string.permission
					slackSession = null
				}
				fun begin(cloud: String? = null, onlyOnDevice: Boolean = false) {
					val prefs = slackPrefs()
					val generation = if (!onlyOnDevice && prefs.getBoolean("live", false)) prefs.getString("generation", null) else null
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
				if (approveCloud) AlertDialog(onDismissRequest = { approveCloud = false }, text = {
					Column {
						if (useCloud && stream.ready(speech)) StreamConsent(stream, speech)
						if (useCloud && !stream.ready(speech)) Text(stringResource(R.string.live_cloud_confirm, speech.base, speech.model))
						if (useCloud && !stream.ready(speech)) Text(stringResource(R.string.captions_cloud_hint))
						Text(stringResource(R.string.record_local_backup_hint))
						if (useCloud && !stream.ready(speech) && speech.correctLive) Text(stringResource(R.string.ai_correction_destination, speech.textDestination))
						if (useCloud && !stream.ready(speech) && speech.refineBoundaries && speech.canAnalyze()) Text(stringResource(R.string.live_refine_confirm, speech.textDestination, speech.chatModel))
					}
				},
					confirmButton = { TextButton(onClick = { approveCloud = false; begin(cloud = (if (stream.ready(speech)) STREAM_PROFILE else speech.savedProfile).takeIf { useCloud }) }) { Text(stringResource(R.string.slack_allow)) } },
					dismissButton = { TextButton(onClick = { approveCloud = false; begin(onlyOnDevice = true) }) { Text(stringResource(R.string.record_local)) } })
				fun startSession() {
					if (useCloud) approveCloud = true else begin()
				}
				val app = application as StudioApplication
				LaunchedEffect(app.requestWidgetCapture) {
					if (app.requestWidgetCapture) {
						app.requestWidgetCapture = false
						if (library.started == 0L) startSession()
					}
				}
				if (sharedSources.isNotEmpty()) key(sharedSources) { SharedImportDialog(sharedSources, library) { sharedSources = emptyList() } }
				Studio(library, speech, local, speakers, offline, drive, {
					StudioToggle(label = stringResource(if (stream.ready(speech)) R.string.captions_stream else R.string.captions_cloud), checked = useCloud, enabled = canLiveCloud,
						detail = stringResource(if (stream.ready(speech)) R.string.stream_hint else if (canLiveCloud) R.string.captions_cloud_hint else R.string.captions_cloud_missing),
						onCheckedChange = { library.next.setCloud(it, cloudDefault) })
					// Translation is a choice of its own: off shows English only.
					if (stream.ready(speech) && useCloud) StudioToggle(label = stringResource(R.string.stream_translate),
						checked = library.translateNext ?: stream.translate, onCheckedChange = { library.setTranslateNext(it, stream.translate) })
					// Which service and model these use; tapping opens their settings.
					if (stream.ready(speech) && useCloud) {
						var models by rememberSaveable { mutableStateOf(false) }
						OutlinedButton(onClick = { models = true }) {
							Text(liveModelsLine(stream, speech, library.translateNext ?: stream.translate))
						}
						if (models) LiveStreamDialog(speech) { models = false }
					}
				}, destination, { destination = null }, appearanceButton = { StudioAppearanceButton(appearance, choose) }) {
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
		if (intent.action == OPEN_LAST_PLAYED) {
			destination = OPEN_LIBRARY
			val last = getSharedPreferences("playback_shortcut", MODE_PRIVATE).getString("file", null)
			library.files.firstOrNull { it.name == last }?.let { playRecording(it, 0L) }
			return
		}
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

private enum class StudioTab(val label: Int, val icon: Int) {
	Recorder(R.string.nav_record, R.drawable.ic_wave), Library(R.string.library, R.drawable.ic_library), Settings(R.string.nav_settings, R.drawable.ic_sliders)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Studio(
	library: RecordingLibrary,
	speech: SpeechConnection,
	local: LocalSummary,
	speakers: SpeakerAnalysis,
	offline: OfflineSpeechModels,
	drive: DriveConnection,
	liveCloudOption: (@Composable () -> Unit)?,
	destination: String?,
	onNavigated: () -> Unit,
	appearanceButton: @Composable () -> Unit,
	toggle: () -> Unit
) {
	var aiOpen by rememberSaveable { mutableStateOf(false) }
	var detailPage by rememberSaveable { mutableStateOf(RecordingPage.Ai) }
	var aiRecording by rememberSaveable { mutableStateOf<String?>(null) }
	var tab by rememberSaveable { mutableStateOf(StudioTab.Recorder) }
	val addPhoto = rememberPhotoIntake(library)
	DriveAuthorizationResult(drive)
	val recorderList = androidx.compose.foundation.rememberScrollState()
	val filesList = rememberLazyListState()
	val settingsList = rememberLazyListState()
	val pageState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
	LaunchedEffect(destination) {
		when (destination) {
			OPEN_RECORDER -> { tab = StudioTab.Recorder; recorderList.scrollTo(0) }
			OPEN_LIBRARY -> { tab = StudioTab.Library; filesList.scrollToItem(0) }
			else -> return@LaunchedEffect
		}
		aiOpen = false
		onNavigated()
	}
	if (aiOpen && destination == null) {
		MeetingWorkspace(library, speech, offline, local, aiRecording, detailPage) { aiOpen = false }
		return
	}
	BackHandler(enabled = tab != StudioTab.Recorder) { tab = StudioTab.Recorder }
	fun openRecording(name: String?, page: RecordingPage) { aiRecording = name; detailPage = page; aiOpen = true }
	val swipeThreshold = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.toPx() }
	Surface(Modifier.fillMaxSize()) {
		Column(Modifier.playerScreen(playerBackdrop()).safeDrawingPadding()) {
			Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
				Spacer(Modifier.width(48.dp))
				CenteredTextTabs(StudioTab.entries, tab, { stringResource(it.label) }, Modifier.weight(1f), compact = true) { tab = it }
				appearanceButton()
			}
			if (library.message != 0) Text(stringResource(library.message), Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.error)
			if (speech.busy) Row(verticalAlignment = Alignment.CenterVertically) {
				LinearProgressIndicator(Modifier.weight(1f))
				CancelRunning(speech)
			}
			Box(Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) {
				var dragged = 0f
				detectHorizontalDragGestures(onDragStart = { dragged = 0f },
					onDragEnd = { tab = swipedEntry(StudioTab.entries, tab, dragged, swipeThreshold) }) { change, amount ->
					change.consume()
					dragged += amount
				}
			}) {
				pageState.SaveableStateProvider(tab.name) {
					when (tab) {
						StudioTab.Recorder -> RecorderHome(library, speech, recorderList, liveCloudOption, addPhoto, toggle)
						StudioTab.Library -> StudioLibrary(library, speech, speakers, filesList, { openRecording(it, RecordingPage.Audio) }, addPhoto)
						StudioTab.Settings -> LazyColumn(state = settingsList, contentPadding = PaddingValues(20.dp),
							verticalArrangement = Arrangement.spacedBy(16.dp)) {
							item { StudioSection(R.string.nav_connections) { ConnectionPanel(speech); LiveStreamPanel(speech); DrivePanel(drive); SlackPanel() } }
							item { StudioSection(R.string.nav_offline_models, collapsible = true) {
								OfflineModelPanel(offline, speech.busy || library.recognizing.isNotEmpty())
								SummaryModelPanel(local)
							} }
							item { StudioSection(R.string.nav_capture_settings, collapsible = true) {
								if (library.started == 0L) CaptureSettings(library, offline.installed)
								else Text(stringResource(R.string.nav_settings_after_recording))
							} }
							item { StudioSection(R.string.studio_help, collapsible = true) { Text(stringResource(R.string.get_started)); RecordingGuide() } }
						}
					}
				}
			}
		}
	}
}

@Composable
internal fun StudioSection(label: Int, collapsible: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
	var expanded by rememberSaveable { mutableStateOf(false) }
	Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
		colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f))) {
		if (collapsible) StudioActionRow(label, null, if (expanded) R.drawable.ic_up else R.drawable.ic_down) { expanded = !expanded }
		if (!collapsible || expanded) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
			if (!collapsible) Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
			content()
		}
	}
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StudioLibrary(library: RecordingLibrary, speech: SpeechConnection, speakers: SpeakerAnalysis,
	list: LazyListState, meeting: (String) -> Unit, addPhoto: AddPhoto) {
	val context = androidx.compose.ui.platform.LocalContext.current
	val driveTarget = rememberLibraryDriveTarget()
	var input by rememberSaveable { mutableStateOf("") }
	var imports by rememberSaveable { mutableStateOf(false) }
	var filters by rememberSaveable { mutableStateOf(false) }
	var expanded by rememberSaveable { mutableStateOf<String?>(null) }
	var pendingTrash by rememberSaveable { mutableStateOf<String?>(null) }
	val revision = speech.revision + library.transcriptRevision
	val query = input.trim()
	var category by rememberSaveable { mutableStateOf("") }
	var favorites by rememberSaveable { mutableStateOf(false) }
	val prefs = remember { context.getSharedPreferences("library_order", 0) }
	var order by remember { mutableStateOf(LibraryOrder.entries.firstOrNull { it.name == prefs.getString("order", null) } ?: LibraryOrder.Date) }
	var ascending by remember { mutableStateOf(prefs.getBoolean("ascending", false)) }
	var period by rememberSaveable { mutableStateOf(DateFilter.All) }
	var selecting by rememberSaveable { mutableStateOf(false) }
	var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
	val candidates = library.files.filter {
		(category.isEmpty() || library.catalog.value(it, "category") == category) &&
			(!favorites || library.catalog.value(it, "favorite").isNotEmpty())
	}
	val names = candidates.associateWith(library.catalog::title)
	val recordedDate = candidates.associateWith { legacyRecordingTime(library.catalog.value(it, "recordedAt")) }
	val visibleFiles by produceState(candidates, names, recordedDate, order, ascending, period) {
		value = withContext(Dispatchers.IO) {
			val rows = names.map { (file, title) -> LibraryEntry(file, title, recordedDate[file] ?: createdAt(file), file.length(),
				if (order == LibraryOrder.Duration) recordingDurationMs(file) else null) }
			arrangeRecordings(rows, order, ascending, period)
		}
	}
	val hits = transcriptHits(visibleFiles, query, revision)
	val named = if (query.isEmpty()) visibleFiles else visibleFiles.filter { file ->
		names[file].orEmpty().contains(query, true) || file.name.contains(query, true) || library.catalog.value(file, "sourceName").contains(query, true) ||
			query.trimStart('#').let { tag -> tag.isNotEmpty() && library.catalog.value(file, "tags").contains(tag, true) }
	}
	library.files.firstOrNull { it.name == expanded }?.let { file ->
		ModalBottomSheet(onDismissRequest = { expanded = null }) {
			Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState())
				.padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
				Text(library.catalog.title(file), style = MaterialTheme.typography.titleLarge, maxLines = 2,
					overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
				OutlinedButton(onClick = { expanded = null; pendingTrash = file.name }) {
					Text(stringResource(R.string.move_trash), color = MaterialTheme.colorScheme.error)
				}
				RecordingActions(file, library)
				if (file.extension in audioTypes) PhotoActions(library, file, addPhoto)
				TrimAction(file, library)
				SpeakerAction(file, speakers, revision, library)
			}
		}
	}
	library.files.firstOrNull { it.name == pendingTrash }?.let { file ->
		AlertDialog(
			onDismissRequest = { pendingTrash = null },
			title = { Text(stringResource(R.string.move_trash)) },
			text = { Text(library.catalog.title(file)) },
			confirmButton = {
				TextButton(onClick = { pendingTrash = null; library.trash(file) }) {
					Text(stringResource(R.string.move_trash), color = MaterialTheme.colorScheme.error)
				}
			},
			dismissButton = { TextButton(onClick = { pendingTrash = null }) { Text(stringResource(R.string.cancel)) } }
		)
	}
	var selectedName by rememberSaveable(query) { mutableStateOf<String?>(null) }
	selectedName?.let { name ->
		library.files.firstOrNull { it.name == name }?.let { file ->
			MatchedTranscript(file, query, revision) { selectedName = null }
		}
	}
	LazyColumn(state = list, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
		item {
			OutlinedTextField(
				value = input,
				onValueChange = {
					if (library.playingFile != null && it.isNotBlank()) library.stopPlayback()
					input = it
				},
				modifier = Modifier.fillMaxWidth(), singleLine = true,
				shape = RoundedCornerShape(28.dp),
				leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
				label = { Text(stringResource(R.string.search_recordings_all)) },
				trailingIcon = if (input.isEmpty()) null else ({
					OutlinedButton(onClick = { input = "" }) { Text(stringResource(R.string.clear_query)) }
				})
			)
		}
		item {
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
				OutlinedButton(onClick = { imports = !imports }) { Text(stringResource(R.string.meeting_import)) }
				OutlinedButton(onClick = { filters = !filters }) { Text(stringResource(R.string.nav_filter_manage)) }
				LibraryTrashButton(library)
			}
			if (imports || library.importing) { ImportActions(library); DeviceRecordings(library); StudioTransferImport(library) }
			if (filters) {
				LibraryFilters(library, category, { category = it }, favorites) { favorites = !favorites }
				LibraryOptions(order, ascending, period, { order = it; prefs.edit().putString("order", it.name).apply() },
					{ ascending = !ascending; prefs.edit().putBoolean("ascending", ascending).apply() }, { period = it })
				OutlinedButton(onClick = { selecting = !selecting; selected = arrayListOf() }) { Text(stringResource(if (selecting) R.string.done else R.string.select_audio)) }
				LibraryReview(library, speech, revision)
			}
			if (selecting) SelectedActions(library.files.filter { it.name in selected }, library) { selected = arrayListOf(); selecting = false }
		}
		if (query.isEmpty() || named.isNotEmpty()) {
				if (named.isEmpty()) item { Text(stringResource(R.string.empty)) }
				items(named, key = { "audio/" + it.name }) { file ->
					val playing = library.playingFile == file
					Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
						if (selecting) Checkbox(file.name in selected, onCheckedChange = {
							selected = ArrayList(if (it) selected + file.name else selected - file.name)
						})
						if (file.extension in audioTypes) CoverPlayButton(file.name, playing, enabled = library.started == 0L) { context.playRecording(file) }
						Column(Modifier.weight(1f).clickable { meeting(file.name) }
							.heightIn(min = 64.dp).padding(horizontal = 10.dp, vertical = 6.dp),
							verticalArrangement = Arrangement.Center) {
							Text(library.catalog.title(file), style = MaterialTheme.typography.titleMedium, maxLines = 2,
								overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
							RecordingMetadata(file)
							if (file.extension in audioTypes) DriveLibraryStatus(library, file, driveTarget)
							library.catalog.value(file, "category").takeIf(String::isNotBlank)?.let { CategoryLabel(library.catalog, it) }
							RecordingTags(library.catalog.tags(file))
							AiRecordingStatus(file, revision)
						}
						IconButton(onClick = { expanded = file.name }) {
							Icon(painterResource(R.drawable.ic_more), stringResource(R.string.nav_more))
						}
					}
					if (playing) PlaybackControls(library)
					if (file in library.recognizing) LinearProgressIndicator()
					HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
				}
			}
		if (query.isNotEmpty()) when {
			hits == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
			hits.isEmpty() -> if (named.isEmpty()) item { Text(stringResource(R.string.no_matches)) }
			else -> {
				item { LibraryReview(library, speech, revision, hits.map { it.recording }) }
				items(hits, key = { it.recording.name }) { hit ->
					SearchResult(hit, library.catalog.title(hit.recording), canPlay = library.started == 0L, play = { ms ->
						context.playRecording(hit.recording, ms)
						meeting(hit.recording.name)
					}) { selectedName = hit.recording.name }
				}
			}
		}
	}
}
