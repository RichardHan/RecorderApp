package io.github.richardhan.voicenote

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal enum class LibraryOrder(val label: Int) {
	Date(R.string.order_date), Duration(R.string.order_duration), Name(R.string.recording_name), Size(R.string.order_size)
}
internal enum class DateFilter(val label: Int) {
	All(R.string.ai_all_dates), Today(R.string.day_today), Yesterday(R.string.day_yesterday), Week(R.string.day_week),
	Month(R.string.day_month), LastMonth(R.string.day_last_month), Year(R.string.day_year);

	fun accepts(date: LocalDate, today: LocalDate): Boolean = when (this) {
		All -> true
		Today -> date == today
		Yesterday -> date == today.minusDays(1)
		Week -> date in today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))..today
		Month -> date.year == today.year && date.month == today.month
		LastMonth -> date.withDayOfMonth(1) == today.withDayOfMonth(1).minusMonths(1)
		Year -> date.year == today.year
	}
}

internal data class LibraryEntry(val file: File, val title: String, val created: Long, val bytes: Long, val duration: Long?)
internal fun arrangeRecordings(rows: List<LibraryEntry>, order: LibraryOrder, ascending: Boolean, period: DateFilter,
	today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): List<File> {
	val byField = when (order) {
		LibraryOrder.Date -> compareBy<LibraryEntry> { it.created }
		LibraryOrder.Duration -> compareBy { it.duration ?: -1L }
		LibraryOrder.Size -> compareBy { it.bytes }
		LibraryOrder.Name -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
	}
	val comparator = if (ascending) byField else byField.reversed()
	return rows.filter { period.accepts(Instant.ofEpochMilli(it.created).atZone(zone).toLocalDate(), today) }
		.sortedWith(comparator.thenBy { it.file.name }).map { it.file }
}

internal fun legacyRecordingTime(date: String): Long? = if (date.isBlank()) null else runCatching {
	java.time.LocalDateTime.parse(date).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
}.getOrNull()

internal fun createdAt(file: File): Long = runCatching {
	Files.readAttributes(file.toPath(), BasicFileAttributes::class.java).creationTime().toMillis()
}.getOrNull()?.takeIf { it > 0 } ?: file.lastModified()

@Composable
internal fun LibraryOptions(order: LibraryOrder, ascending: Boolean, period: DateFilter,
	setOrder: (LibraryOrder) -> Unit, direction: () -> Unit, setPeriod: (DateFilter) -> Unit) {
	var sortMenu by remember { mutableStateOf(false) }
	var dateMenu by remember { mutableStateOf(false) }
	FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
		androidx.compose.foundation.layout.Box {
			OutlinedButton(onClick = { sortMenu = true }) { Text(stringResource(order.label)) }
			DropdownMenu(sortMenu, { sortMenu = false }) { LibraryOrder.entries.forEach {
				DropdownMenuItem(text = { Text(stringResource(it.label)) }, onClick = { setOrder(it); sortMenu = false })
			} }
		}
		OutlinedButton(onClick = direction) { Text(stringResource(if (ascending) R.string.order_up else R.string.order_down)) }
		androidx.compose.foundation.layout.Box {
			OutlinedButton(onClick = { dateMenu = true }) { Text(stringResource(period.label)) }
			DropdownMenu(dateMenu, { dateMenu = false }) { DateFilter.entries.forEach {
				DropdownMenuItem(text = { Text(stringResource(it.label)) }, onClick = { setPeriod(it); dateMenu = false })
			} }
		}
	}
}

internal fun shareAudio(context: Context, files: List<File>, library: RecordingLibrary) {
	if (files.isEmpty()) return
	val uris = ArrayList(files.map { file ->
		FileProvider.getUriForFile(context, context.packageName + ".files", file, library.catalog.exportFileName(file))
	})
	val multiple = uris.size > 1
	val send = Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).setType("audio/*")
	if (multiple) send.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris) else send.putExtra(Intent.EXTRA_STREAM, uris.first())
	send.clipData = ClipData.newRawUri("audio", uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
	send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
	context.startActivity(Intent.createChooser(send, null))
}

@Composable
internal fun SelectedActions(files: List<File>, library: RecordingLibrary, clear: () -> Unit) {
	val context = LocalContext.current
	var category by remember { mutableStateOf<String?>(null) }
	var trash by remember { mutableStateOf(false) }
	FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
		OutlinedButton(enabled = files.isNotEmpty() && files.all { it.extension in audioTypes }, onClick = {
			runCatching { shareAudio(context, files, library) }.onFailure { library.message = R.string.document_error }
		}) { Text(stringResource(R.string.share_recording)) }
		OutlinedButton(enabled = files.isNotEmpty(), onClick = { category = "" }) { Text(stringResource(R.string.category)) }
		OutlinedButton(enabled = files.isNotEmpty(), onClick = {
			val mark = files.any { library.catalog.value(it, "favorite") != "1" }
			files.forEach { library.catalog.update(it, "favorite" to if (mark) "1" else "") }
			library.refresh(); clear()
		}) { Text(stringResource(R.string.favorites)) }
		OutlinedButton(enabled = files.isNotEmpty(), onClick = { trash = true }) { Text(stringResource(R.string.move_trash)) }
	}
	if (trash) AlertDialog(onDismissRequest = { trash = false }, text = { Text(stringResource(R.string.batch_trash, files.size)) },
		confirmButton = { TextButton(onClick = { files.forEach(library::trash); trash = false; clear() }) { Text(stringResource(R.string.move_trash)) } },
		dismissButton = { TextButton(onClick = { trash = false }) { Text(stringResource(R.string.cancel)) } })
	if (category != null) AlertDialog(onDismissRequest = { category = null }, text = {
		OutlinedTextField(category.orEmpty(), { category = it }, label = { Text(stringResource(R.string.category)) })
	}, confirmButton = { TextButton(onClick = {
		val name = category.orEmpty().trim()
		files.forEach { library.catalog.update(it, "category" to name) }
		if (name.isNotEmpty()) library.catalog.setCategories(library.catalog.categoryNames + name)
		category = null; clear()
	}) { Text(stringResource(R.string.done)) } })
}
