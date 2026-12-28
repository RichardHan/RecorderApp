package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

internal const val TITLE_MODE_PREF = "titleMode"
internal const val TITLE_APPEND_SEPARATOR = " · "

internal enum class TitleDisplayMode(val storage: String, val label: Int) {
	Off("off", R.string.title_display_off),
	Replace("replace", R.string.title_display_replace),
	Append("append", R.string.title_display_append)
}

internal fun parseTitleDisplayMode(value: String?): TitleDisplayMode =
	TitleDisplayMode.entries.firstOrNull { it.storage == value } ?: TitleDisplayMode.Replace

internal fun displayTitle(original: String, storedTitle: String, mode: TitleDisplayMode): String {
	val title = storedTitle.trim()
	val source = original.trim().ifEmpty { original }
	if (title.isEmpty() || mode == TitleDisplayMode.Off) return source.ifEmpty { title }
	if (mode == TitleDisplayMode.Replace) return title
	if (source.isEmpty() || source == title || source.endsWith(TITLE_APPEND_SEPARATOR + title)) return source.ifEmpty { title }
	return source + TITLE_APPEND_SEPARATOR + title
}

internal fun sanitizeExportName(displayName: String, maxLength: Int = 160): String {
	val cleaned = displayName.replace(Regex("""[/\\:*?"<>|\p{Cntrl}]"""), "_")
		.replace(Regex("_+"), "_")
		.trim().trimStart('.').trim('_', '.', ' ')
	return cleaned.take(maxLength).trimEnd('.', ' ').ifBlank { "Recording" }
}

@Composable
internal fun TitleDisplayModeRow(selected: TitleDisplayMode, onPick: (TitleDisplayMode) -> Unit) {
	Text(stringResource(R.string.title_display))
	FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
		for (mode in TitleDisplayMode.entries) {
			FilterChip(selected = selected == mode, onClick = { onPick(mode) }, label = { Text(stringResource(mode.label)) })
		}
	}
}
