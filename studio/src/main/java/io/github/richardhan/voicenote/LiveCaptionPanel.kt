package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/** Lines to show while recording: cloud captions when they lead, otherwise the phone's. */
internal fun captionLines(library: RecordingLibrary): List<String> =
	if (library.cloudCaptions && (library.cloudLines.isNotEmpty() || library.streaming) && (library.cloudReplacesCaption || !library.localCaptions)) library.cloudLines
	else library.localLines

/**
 * The running transcript of the recording in progress. It follows the newest line until the user scrolls up, and
 * offers a button back to the newest line; the full-screen button shows the same list on the whole screen.
 */
@Composable
internal fun LiveCaptionPanel(library: RecordingLibrary, modifier: Modifier = Modifier) {
	var full by rememberSaveable { mutableStateOf(false) }
	if (library.streaming) KeepScreenOn()
	Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
		Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			CaptionList(library, Modifier.fillMaxWidth().weight(1f))
			OutlinedButton(onClick = { full = true }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.captions_expand)) }
		}
	}
	if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
		Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
			Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
				if (library.streaming) KeepScreenOn()
				CaptionList(library, Modifier.fillMaxWidth().weight(1f), large = true)
				LiveHighlights(library)
				Button(onClick = { full = false }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.done)) }
			}
		}
	}
}

@Composable
private fun CaptionList(library: RecordingLibrary, modifier: Modifier, large: Boolean = false) {
	val lines = captionLines(library)
	val streamed = library.streaming && lines === library.cloudLines
	// While the stream reconnects, the phone's own newest line stands in for the words in progress.
	val pending = if (streamed) library.streamText.ifBlank { if (library.streamDown) library.fallbackText else "" }
		else if (library.supplementing) library.provisionalText else ""
	// The translation in progress belongs to the oldest line without one, or to the words not yet in a line.
	val translating = if (streamed && library.translateLive) library.streamTranslation else ""
	val translatingIndex = if (streamed && library.translationIndex < lines.size) library.translationIndex else -1
	val list = rememberLazyListState()
	val showPending = pending.isNotBlank() || (translatingIndex < 0 && translating.isNotBlank())
	val count = lines.size + if (showPending) 1 else 0
	// Following the newest line while the last item is (nearly) in view; scrolling up stops it.
	val follow by remember { derivedStateOf {
		val info = list.layoutInfo
		(info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 2
	} }
	LaunchedEffect(count, lines.lastOrNull(), pending, translating) { if (follow && count > 0) list.animateScrollToItem(count - 1) }
	// Streamed captions are read at a glance during a meeting, so both languages get large text.
	val style = when {
		large -> MaterialTheme.typography.headlineSmall
		streamed -> MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp, lineHeight = 26.sp)
		else -> MaterialTheme.typography.bodyLarge
	}
	val translationStyle = if (streamed) style else MaterialTheme.typography.bodyMedium
	val muted = MaterialTheme.colorScheme.onSurfaceVariant
	val accent = MaterialTheme.colorScheme.primary
	Box(modifier) {
		if (count == 0) Text(stringResource(R.string.captions_waiting), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
		LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(if (streamed) 14.dp else 6.dp)) {
			if (streamed) {
				itemsIndexed(lines) { index, line ->
					Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
						Text(line, style = style)
						val translation = if (!library.translateLive) "" else
							library.cloudTranslations.getOrNull(index).orEmpty().ifBlank { if (index == translatingIndex) translating else "" }
						if (translation.isNotBlank()) Text(translation, style = translationStyle, color = if (index == translatingIndex) muted else accent)
					}
				}
				if (showPending) item {
					Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
						if (pending.isNotBlank()) Text(pending, style = style, color = muted)
						if (translatingIndex < 0 && translating.isNotBlank()) Text(translating, style = translationStyle, color = muted)
					}
				}
			} else {
				itemsIndexed(lines) { _, line -> Text(line, style = style) }
				if (pending.isNotBlank()) item { Text(pending, style = style, color = muted) }
			}
		}
		val scope = rememberCoroutineScope()
		if (!follow && count > 0) FilledTonalButton(onClick = { scope.launch { list.animateScrollToItem(count - 1) } }, modifier = Modifier.align(Alignment.BottomCenter)) {
			Text(stringResource(R.string.captions_latest))
		}
	}
}

/** Keeps the screen on while this is shown, so captions stay readable through a meeting. */
@Composable
internal fun KeepScreenOn() {
	val view = LocalView.current
	DisposableEffect(view) {
		view.keepScreenOn = true
		onDispose { view.keepScreenOn = false }
	}
}

/** Live key points in a panel that stays one line until opened, so the captions keep their room. */
@Composable
internal fun LiveHighlights(library: RecordingLibrary) {
	if (!library.highlightsEnabled) return
	var open by rememberSaveable { mutableStateOf(false) }
	val colors = MaterialTheme.colorScheme
	Surface(onClick = { open = !open }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = colors.secondaryContainer) {
		Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
			Row(verticalAlignment = Alignment.CenterVertically) {
				Text(stringResource(R.string.meeting_live_highlights), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
				Text(stringResource(if (open) R.string.highlights_hide else R.string.highlights_show), style = MaterialTheme.typography.labelLarge, color = colors.primary)
			}
			if (open) Text(library.highlights.ifBlank { stringResource(R.string.meeting_no_highlights) },
				modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()),
				color = if (library.highlights.isNotBlank()) colors.onSecondaryContainer else colors.onSurfaceVariant)
			else if (library.highlights.isNotBlank()) Text(library.highlights.lineSequence().first { it.isNotBlank() }, maxLines = 1,
				overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
		}
	}
}
