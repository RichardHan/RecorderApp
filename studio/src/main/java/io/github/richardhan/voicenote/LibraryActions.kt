package io.github.richardhan.voicenote

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

internal fun LibraryCatalog.originalName(file: File) =
	if (value(file, "generated") == "1") file.nameWithoutExtension else DateFormat.getDateTimeInstance().format(Date(file.lastModified()))

internal fun LibraryCatalog.title(file: File) = displayTitle(originalName(file), value(file, "title"), titleMode)

internal fun LibraryCatalog.exportFileName(file: File, extension: String = file.extension): String {
	val stem = sanitizeExportName(title(file))
	return if (extension.isBlank()) stem else "$stem.$extension"
}

@Composable
internal fun LibraryFilters(library: RecordingLibrary, category: String, select: (String) -> Unit, favorites: Boolean, changeFavorites: () -> Unit) {
	var menu by remember { mutableStateOf(false) }
	FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
		FilterChip(selected = favorites, onClick = changeFavorites, label = { Text(stringResource(R.string.favorites)) })
		Box {
			OutlinedButton(onClick = { menu = true }) { Text(category.ifEmpty { stringResource(R.string.all_categories) }) }
			DropdownMenu(menu, { menu = false }) {
				for (label in listOf("") + (library.catalog.categoryNames + library.files.map { library.catalog.value(it, "category") }).filter(String::isNotBlank).distinct().sorted()) {
					DropdownMenuItem(text = { if (label.isEmpty()) Text(stringResource(R.string.all_categories)) else CategoryLabel(library.catalog, label) }, onClick = { select(label); menu = false })
				}
			}
		}
		CategoryManager(library) { old, new -> if (category == old) select(new) }
	}
}

@Composable
internal fun LibraryTrashButton(library: RecordingLibrary) {
	val context = LocalContext.current
	var purge by remember { mutableStateOf<File?>(null) }
	var automatic by remember { mutableStateOf(context.getSharedPreferences("trash_settings", 0).getBoolean("enabled", false)) }
	var trash by rememberSaveable { mutableStateOf(false) }
	OutlinedButton(onClick = { trash = true }) { Text(stringResource(R.string.trash)) }
	if (trash) AlertDialog(onDismissRequest = { trash = false }, title = { Text(stringResource(R.string.trash)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			StudioToggle(label = stringResource(R.string.auto_trash), checked = automatic, onCheckedChange = { automatic = it; context.automaticTrash(automatic) })
			if (library.trashedFiles.isEmpty()) Text(stringResource(R.string.empty))
			for (file in library.trashedFiles) {
				Text(library.catalog.title(file))
				OutlinedButton(onClick = { purge = file }) { Text(stringResource(R.string.purge)) }
				OutlinedButton(onClick = { library.restore(file) }) { Text(stringResource(R.string.restore)) }
			}
		}
	}, confirmButton = { TextButton(onClick = { trash = false }) { Text(stringResource(R.string.done)) } })
	purge?.let { file ->
		AlertDialog(onDismissRequest = { purge = null }, text = { Text(stringResource(R.string.confirm_purge, library.catalog.title(file))) },
			confirmButton = { TextButton(onClick = { library.purge(file); purge = null }) { Text(stringResource(R.string.purge)) } },
			dismissButton = { TextButton(onClick = { purge = null }) { Text(stringResource(R.string.cancel)) } })
	}

}

@Composable
internal fun RecordingActions(file: File, library: RecordingLibrary) {
	val context = LocalContext.current
	val catalog = library.catalog
	val scope = rememberCoroutineScope()
	var open by rememberSaveable { mutableStateOf(false) }
	val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
		if (uri != null) {
			val markers = catalog.markers(file)
			scope.launch {
				try {
					withContext(Dispatchers.IO) {
						requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(markerCsv(markers)) }
					}
				} catch (e: CancellationException) { throw e }
				catch (_: Exception) { library.message = R.string.document_error }
			}
		}
	}
	OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.details)) }
	if (!open) return
	var title by rememberSaveable { mutableStateOf(catalog.value(file, "title")) }
	var category by rememberSaveable { mutableStateOf(catalog.value(file, "category")) }
	var notes by rememberSaveable { mutableStateOf(catalog.value(file, "notes")) }
	var tags by rememberSaveable { mutableStateOf(catalog.tags(file).joinToString(", ")) }
	var label by rememberSaveable { mutableStateOf("") }
	val markers = catalog.markers(file)
	AlertDialog(onDismissRequest = { open = false }, title = { Text(catalog.title(file)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			val original = library.files.firstOrNull { it.name == catalog.value(file, "clipSource") }
			if (original != null) OutlinedButton(onClick = { context.playRecording(original, catalog.value(file, "clipStart").toLongOrNull() ?: 0L) }) { Text(stringResource(R.string.source_audio)) }
			for (clip in library.files.filter { catalog.value(it, "clipSource") == file.name }) {
				OutlinedButton(onClick = { context.playRecording(clip) }) { Text("▶ " + catalog.title(clip)) }
			}
			if (file.extension in audioTypes) OutlinedButton(onClick = { context.syncPublicAudio(file, add = true) }) { Text(stringResource(R.string.android_library)) }
			AudioFileDetails(file)
			catalog.value(file, "artist").takeIf(String::isNotBlank)?.let { Text(stringResource(R.string.naming_artist_value, it)) }
			if (catalog.value(file, "artistTag") == "failed") Text(stringResource(R.string.naming_tag_failed))
			val free = catalog.value(file, "freeMiB").toLongOrNull()
			catalog.value(file, "network").takeIf(String::isNotBlank)?.let { Text(it) }
			val battery = catalog.value(file, "battery").toIntOrNull()
			if (free != null && battery != null) Text(stringResource(R.string.device_stats, free, battery))
			catalog.value(file, "location").takeIf { it.isNotBlank() }?.let { Text(it) }
			for (field in listOf("startContext", "endContext")) catalog.value(file, field).takeIf(String::isNotBlank)?.let { Text((if (field == "startContext") "▶ " else "■ ") + it) }
			catalog.value(file, "device").takeIf { it.isNotBlank() }?.let { Text(it) }
			OutlinedTextField(title, { title = it }, singleLine = true, label = { Text(stringResource(R.string.recording_name)) })
			OutlinedTextField(category, { category = it }, singleLine = true, label = { Text(stringResource(R.string.category)) })
			if (catalog.categoryNames.isNotEmpty()) {
				var choose by remember { mutableStateOf(false) }
				Box {
					OutlinedButton(onClick = { choose = true }) { Text(stringResource(R.string.all_categories)) }
					DropdownMenu(choose, { choose = false }) {
						for (item in catalog.categoryNames.sorted()) DropdownMenuItem(text = { Text(item) }, onClick = { category = item; choose = false })
					}
				}
			}
			OutlinedTextField(tags, { tags = it }, singleLine = true, label = { Text(stringResource(R.string.recording_tags)) },
				supportingText = { Text(stringResource(R.string.recording_tags_hint)) })
			OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.notes)) })
			val favorite = catalog.value(file, "favorite").isNotEmpty()
			FilterChip(selected = favorite, onClick = { catalog.update(file, "favorite" to if (favorite) "" else "1"); context.refreshWidgets() }, label = { Text(stringResource(R.string.favorites)) })
			if (file.extension in audioTypes) {
				OutlinedTextField(label, { label = it }, singleLine = true, label = { Text(stringResource(R.string.bookmark_name)) })
				OutlinedButton(enabled = library.playingFile == file, onClick = {
					catalog.saveMarkers(file, markers + RecordingMarker(library.playbackPosition(), label.trim()))
					label = ""
				}) { Text(stringResource(R.string.bookmark)) }
				for ((index, marker) in markers.withIndex()) Row {
					OutlinedButton(modifier = Modifier.weight(1f), enabled = library.started == 0L, onClick = { context.playRecording(file, marker.ms) }) {
						Text(formatClipTime(marker.ms.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) + " " + marker.label)
					}
					OutlinedButton(onClick = { catalog.saveMarkers(file, markers.filterIndexed { i, _ -> i != index }) }) { Text(stringResource(R.string.remove_marker)) }
				}
				if (markers.isNotEmpty()) OutlinedButton(onClick = { csv.launch(file.nameWithoutExtension + "-bookmarks.csv") }) { Text(stringResource(R.string.export_markers)) }
			}
			OutlinedButton(onClick = {
				scope.launch {
					try {
						val send = Intent(Intent.ACTION_SEND)
						if (file.extension == "youtube") send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, file.readText())
						else {
							applyArtistTag(context, file)
							val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file, catalog.exportFileName(file))
							send.setType(audioTypes.getValue(file.extension)).putExtra(Intent.EXTRA_STREAM, uri)
							send.clipData = ClipData.newRawUri(file.name, uri)
							send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
						}
						context.startActivity(Intent.createChooser(send, null))
					} catch (e: kotlinx.coroutines.CancellationException) { throw e }
					catch (_: Exception) { library.message = R.string.document_error }
				}
			}) { Text(stringResource(R.string.share_recording)) }
			if (catalog.value(file, "auto") == "failed") OutlinedButton(onClick = { context.queueTranscription(file) }) { Text(stringResource(R.string.auto_retry)) }
			AiBackupActions(library, file)
			LegacyAiImport(file, library)
			LegacyDocuments(file)
			DriveAction(library, file)
		}
	}, confirmButton = {
		TextButton(onClick = { catalog.update(file, "title" to title.trim(), "category" to category.trim(), "tags" to joinTags(splitTags(tags)), "notes" to notes); library.refresh(); open = false }) {
			Text(stringResource(R.string.done))
		}
	})
}
