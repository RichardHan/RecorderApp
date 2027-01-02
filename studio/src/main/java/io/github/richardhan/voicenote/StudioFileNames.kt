package io.github.richardhan.voicenote

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class FileDefaults(val recordingPrefix: String, val clipPrefix: String, val artist: String, val numbered: Boolean)

internal class StudioFileNames(context: Context) {
	private val prefs = context.getSharedPreferences("studio_file_names", Context.MODE_PRIVATE)
	fun defaults() = FileDefaults(prefs.getString("record", "Recording")!!, prefs.getString("clip", "Clip")!!,
		prefs.getString("artist", "")!!, prefs.getBoolean("numbered", false))
	fun save(value: FileDefaults) {
		require(validPrefix(value.recordingPrefix) && validPrefix(value.clipPrefix))
		prefs.edit().putString("record", value.recordingPrefix.trim()).putString("clip", value.clipPrefix.trim())
			.putString("artist", value.artist.trim()).putBoolean("numbered", value.numbered).apply()
	}
	fun nextStem(directory: File, defaults: FileDefaults, clip: Boolean = false): String = synchronized(lock) {
		val key = if (clip) "clipCounter" else "recordCounter"
		val prefix = if (clip) defaults.clipPrefix else defaults.recordingPrefix
		val stamp = LocalDateTime.now().format(dateFormat)
		val occupied = directory.listFiles().orEmpty().mapTo(HashSet()) { it.nameWithoutExtension }
		var number = prefs.getLong(key, 0L)
		var stem: String
		do {
			number++
			val sequence = number.toString().padStart(4, '0')
			stem = if (defaults.numbered) "$prefix-$sequence" else "$prefix-$stamp-$sequence"
		} while (stem in occupied)
		check(prefs.edit().putLong(key, number).commit())
		stem
	}
	companion object {
		private val lock = Any()
		private val dateFormat = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)
		fun validPrefix(text: String): Boolean {
			val name = text.trim()
			return name.isNotEmpty() && name.toByteArray().size <= 64 && !name.startsWith('.') &&
				name.none { it.isISOControl() || it in "/\\:*?\"<>|" }
		}
	}
}

@Composable
internal fun FileDefaultsPanel(names: StudioFileNames) {
	var open by rememberSaveable { mutableStateOf(false) }
	SettingsRow(stringResource(R.string.naming_settings), remember(open) { names.defaults().recordingPrefix }) { open = true }
	if (!open) return
	val saved = remember { names.defaults() }
	var prefix by rememberSaveable { mutableStateOf(saved.recordingPrefix) }
	var clip by rememberSaveable { mutableStateOf(saved.clipPrefix) }
	var artist by rememberSaveable { mutableStateOf(saved.artist) }
	var numbered by rememberSaveable { mutableStateOf(saved.numbered) }
	val valid = StudioFileNames.validPrefix(prefix) && StudioFileNames.validPrefix(clip)
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.naming_settings)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			OutlinedTextField(prefix, { prefix = it }, singleLine = true, label = { Text(stringResource(R.string.naming_record)) })
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
				for ((count, label) in listOf(false to R.string.naming_date, true to R.string.naming_count))
					FilterChip(selected = numbered == count, onClick = { numbered = count }, label = { Text(stringResource(label)) })
			}
			OutlinedTextField(clip, { clip = it }, singleLine = true, label = { Text(stringResource(R.string.naming_clip)) })
			if (!valid) Text(stringResource(R.string.naming_invalid))
			OutlinedTextField(artist, { artist = it }, singleLine = true, label = { Text(stringResource(R.string.naming_artist)) })
		}
	}, confirmButton = { TextButton(enabled = valid, onClick = {
		names.save(FileDefaults(prefix, clip, artist, numbered)); open = false
	}) { Text(stringResource(R.string.done)) } }, dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.cancel)) } })
}
