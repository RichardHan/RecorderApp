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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

/** Lines to show while recording: cloud captions when they lead, otherwise the phone's. */
internal fun captionLines(library: RecordingLibrary): List<String> =
	if (library.cloudCaptions && library.cloudLines.isNotEmpty() && (library.cloudReplacesCaption || !library.localCaptions)) library.cloudLines
	else library.localLines

/**
 * The running transcript of the recording in progress. It follows the newest line until the user scrolls up, and
 * offers a button back to the newest line; the full-screen button shows the same list on the whole screen.
 */
@Composable
internal fun LiveCaptionPanel(library: RecordingLibrary, modifier: Modifier = Modifier) {
	var full by rememberSaveable { mutableStateOf(false) }
	Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
		Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
			CaptionList(library, Modifier.fillMaxWidth().weight(1f))
			OutlinedButton(onClick = { full = true }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.captions_expand)) }
		}
	}
	if (full) Dialog(onDismissRequest = { full = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
		Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
			Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
				CaptionList(library, Modifier.fillMaxWidth().weight(1f), large = true)
				Button(onClick = { full = false }, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.done)) }
			}
		}
	}
}

@Composable
private fun CaptionList(library: RecordingLibrary, modifier: Modifier, large: Boolean = false) {
	val lines = captionLines(library)
	val pending = if (library.supplementing) library.provisionalText else ""
	val list = rememberLazyListState()
	val count = lines.size + if (pending.isNotBlank()) 1 else 0
	// Following the newest line while the last item is (nearly) in view; scrolling up stops it.
	val follow by remember { derivedStateOf {
		val info = list.layoutInfo
		(info.visibleItemsInfo.lastOrNull()?.index ?: -1) >= info.totalItemsCount - 2
	} }
	LaunchedEffect(count, lines.lastOrNull(), pending) { if (follow && count > 0) list.animateScrollToItem(count - 1) }
	val style = if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.bodyLarge
	Box(modifier) {
		if (count == 0) Text(stringResource(R.string.captions_waiting), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
		LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
			itemsIndexed(lines) { _, line -> Text(line, style = style) }
			if (pending.isNotBlank()) item { Text(pending, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant) }
		}
		val scope = rememberCoroutineScope()
		if (!follow && count > 0) FilledTonalButton(onClick = { scope.launch { list.animateScrollToItem(count - 1) } }, modifier = Modifier.align(Alignment.BottomCenter)) {
			Text(stringResource(R.string.captions_latest))
		}
	}
}
