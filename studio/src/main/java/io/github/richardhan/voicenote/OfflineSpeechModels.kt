package io.github.richardhan.voicenote

import android.app.Application
import android.os.SystemClock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

class OfflineSpeechModels(private val app: Application) : AndroidViewModel(app) {
	internal val entries = speechModels(app)
	private val prefs = app.getSharedPreferences("offline_model", 0)
	internal var selected by mutableStateOf(entries.firstOrNull { it.id == prefs.getString("selected", null) } ?: entries.first())
		private set
	internal var taiwanTraditional by mutableStateOf(prefs.getBoolean("taiwanTraditional", true))
		private set
	internal fun convertToTaiwanTraditional(on: Boolean) {
		taiwanTraditional = on
		prefs.edit().putBoolean("taiwanTraditional", on).apply()
	}
	var installed by mutableStateOf(selected.installed(app))
		private set
	internal fun select(entry: ModelEntry) {
		if (busy) return
		selected = entry
		prefs.edit().putString("selected", entry.id).apply()
		installed = entry.installed(app)
		failed = false
	}
	var busy by mutableStateOf(false)
		private set
	var failed by mutableStateOf(false)
		private set
	var progress by mutableLongStateOf(0L)
		private set
	private var job: Job? = null

	fun changeInstallation() {
		if (busy) return
		val remove = installed
		busy = true
		failed = false
		job = viewModelScope.launch {
			try {
				withContext(Dispatchers.IO) {
					if (remove) check(selected.directory(app).deleteRecursively())
					else selected.install(app) { n -> withContext(Dispatchers.Main) { progress = n } }
				}
			} catch (e: CancellationException) { throw e }
			catch (_: Exception) { failed = true }
			finally { installed = selected.installed(app); busy = false }
		}
	}

	fun pause() { job?.cancel() }

	internal fun recognizer() = selected.decoder(app).withTaiwanTraditional { taiwanTraditional }

	internal suspend fun recognize(file: File) {
		val started = SystemClock.elapsedRealtime()
		val recognizer = recognizer()
		try {
			val segments = JSONArray()
			val words = mutableListOf<String>()
			var samplesSeen = 0L
			val task = currentCoroutineContext()
			fun transcribe(samples: FloatArray) {
				task.ensureActive()
				val text = recognizer.words(samples)
				val start = samplesSeen / 16000.0
				samplesSeen += samples.size
				if (text.isNotBlank()) {
					words.add(text)
					segments.put(JSONObject().put("start", start).put("end", samplesSeen / 16000.0).put("text", text))
				}
			}
			transcribe(decodeForSpeakers(file, ::transcribe))
			task.ensureActive()
			saveTranscription(file, words.joinToString("\n"), TranscriptionReceipt(selected.label + " · offline", SystemClock.elapsedRealtime() - started, "0"), segments)
		} finally { recognizer.close() }
	}
}

@Composable
internal fun OfflineModelPanel(models: OfflineSpeechModels, transcribing: Boolean) {
	val context = androidx.compose.ui.platform.LocalContext.current
	var menu by remember { mutableStateOf(false) }
	// Free memory changes constantly, so read it again whenever the list opens.
	var memory by remember { mutableStateOf(readMemory(context)) }
	LaunchedEffect(menu) { memory = readMemory(context) }
	val installedIds = remember(menu, models.installed, models.busy) { models.entries.filter { it.installed(context) }.map { it.id }.toSet() }
	val choices = remember(memory, installedIds, models.entries) { modelChoices(models.entries, memory, installedIds) }
	val current = choices.first { it.entry.id == models.selected.id }
	StudioToggle(label = stringResource(R.string.asr_taiwan_traditional), checked = models.taiwanTraditional,
		onCheckedChange = { models.convertToTaiwanTraditional(it) })
	androidx.compose.foundation.layout.Box {
		SettingsRow(stringResource(R.string.asr_model_row), current.entry.label + if (current.recommended) " · " + stringResource(R.string.asr_recommended) else "",
			enabled = !models.busy && !transcribing) { menu = true }
		DropdownMenu(menu, { menu = false }) {
			for (choice in choices) DropdownMenuItem(text = { ModelOption(choice) }, onClick = { models.select(choice.entry); menu = false })
		}
	}
	ModelDetails(current)
	Text(stringResource(R.string.ai_device_ram, memory.available / 1048576, memory.total / 1048576))
	Text(stringResource(R.string.ai_storage, context.filesDir.usableSpace / 1048576, context.filesDir.totalSpace / 1048576))
	var metered by remember { mutableStateOf(false) }
	fun change() {
		if (!models.installed && context.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered) metered = true
		else models.changeInstallation()
	}
	if (metered) AlertDialog(onDismissRequest = { metered = false }, text = { Text(stringResource(R.string.metered_model, models.selected.bytes / 1048576)) },
		confirmButton = { TextButton(onClick = { metered = false; models.changeInstallation() }) { Text(stringResource(R.string.download_anyway)) } },
		dismissButton = { TextButton(onClick = { metered = false }) { Text(stringResource(R.string.cancel)) } })
	if (models.busy) {
		Text(stringResource(R.string.download_percent, models.progress.toInt()))
		OutlinedButton(onClick = models::pause) { Text(stringResource(R.string.pause_model)) }
	} else if (models.installed) DangerButton(stringResource(R.string.remove_asr), enabled = !transcribing, onClick = ::change)
	else OutlinedButton(enabled = !transcribing, onClick = ::change) {
		Text(stringResource(R.string.download_named_model, models.selected.label, models.selected.bytes / 1048576))
	}
	if (models.failed) Text(stringResource(R.string.offline_error))
}

@Composable
private fun ModelTitle(choice: ModelChoice) {
	androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
		horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
		Text(choice.entry.label)
		if (choice.recommended) Text(stringResource(R.string.asr_recommended), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
	}
}

@Composable
private fun ModelOption(choice: ModelChoice) {
	androidx.compose.foundation.layout.Column {
		ModelTitle(choice)
		ModelDetails(choice)
	}
}

/** Languages and notes on one line, then size, memory and install state, with a warning when memory is short. */
@Composable
private fun ModelDetails(choice: ModelChoice) {
	val info = choice.entry.info
	val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
	val languages = buildList {
		val names = info.languages.map { Locale.forLanguageTag(it).getDisplayLanguage(locale).replaceFirstChar { c -> c.titlecase(locale) } }
		if (names.isNotEmpty()) add(android.icu.text.ListFormatter.getInstance(locale).format(names) +
			(if (info.moreLanguages > 0) " " + stringResource(R.string.asr_more_languages, info.moreLanguages) else ""))
		if (info.script == "hans") add(stringResource(R.string.asr_script_simplified))
		modelHint(info.hint)?.let { add(stringResource(it)) }
	}
	val facts = buildList {
		add(stringResource(R.string.asr_download, formatModelSize(choice.entry.bytes)))
		if (!choice.entry.vosk) add(stringResource(R.string.asr_ram_need, formatModelRam(choice.entry.ramNeeded)))
		add(stringResource(if (choice.installed) R.string.asr_installed else R.string.asr_not_installed))
	}
	val muted = MaterialTheme.colorScheme.onSurfaceVariant
	androidx.compose.foundation.layout.Column {
		if (languages.isNotEmpty()) Text(languages.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
		Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted)
		if (!choice.fits) Text(stringResource(R.string.asr_ram_low), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
	}
}

private fun modelHint(hint: String?) = when (hint) {
	"fast" -> R.string.asr_hint_fast
	"accurate" -> R.string.asr_hint_accurate
	"experimental" -> R.string.asr_hint_experimental
	"aed" -> R.string.asr_hint_aed
	"light" -> R.string.asr_hint_light
	else -> null
}
