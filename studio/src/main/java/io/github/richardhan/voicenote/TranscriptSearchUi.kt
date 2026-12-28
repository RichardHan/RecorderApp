package io.github.richardhan.voicenote

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun transcriptHits(files: List<File>, query: String, revision: Int): List<TranscriptHit>? {
	return key(files, query, revision) {
		val results by produceState<List<TranscriptHit>?>(null) {
			if (query.isEmpty()) return@produceState
			delay(180)
			value = withContext(Dispatchers.IO) {
				files.mapNotNull { recording ->
					currentCoroutineContext().ensureActive()
					val text = readTranscript(recording)
					val excerpt = findExcerpt(text, query) ?: return@mapNotNull null
					val timing = runCatching { readTiming(recording) }.getOrDefault(emptyList())
					TranscriptHit(recording, excerpt, transcriptMatches(text, timing, query, SHOWN_MATCHES), transcriptMatchOffsets(text, query).size)
				}
			}
		}
		results
	}
}

/** How many places in one recording a search result lists before "Show all". */
internal const val SHOWN_MATCHES = 3

/**
 * One recording that contains the query: its title and date, how many times the query occurs, and the first few
 * places with their time in the audio. Tapping a place plays the recording from there on its player screen; a place
 * without a time, or "Show all", opens every occurrence in the transcript.
 */
@Composable
internal fun SearchResult(hit: TranscriptHit, title: String, canPlay: Boolean, play: (Long) -> Unit, showAll: () -> Unit) {
	val playable = canPlay && hit.recording.extension in audioTypes
	Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
		colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f))) {
		Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
			Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
				Column(Modifier.weight(1f)) {
					Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
					Text(DateFormat.getDateTimeInstance().format(Date(hit.recording.lastModified())), style = MaterialTheme.typography.bodySmall,
						color = MaterialTheme.colorScheme.onSurfaceVariant)
				}
				PlayerPill(pluralStringResource(R.plurals.search_match_count, hit.total, hit.total))
			}
			if (hit.matches.isEmpty()) Text(hit.excerpt, Modifier.fillMaxWidth().clickable(onClick = showAll).padding(horizontal = 16.dp, vertical = 8.dp))
			for (match in hit.matches) {
				val time = match.timeMs?.takeIf { playable }
				val label = time?.let { stringResource(R.string.search_play_from, formatClipTime(it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())) }
				Row(Modifier.fillMaxWidth().clickable(onClickLabel = label) { if (time != null) play(time) else showAll() }
					.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp),
					verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
					if (time != null) PlayerPill(formatClipTime(time.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())) {
						Icon(painterResource(R.drawable.ic_play), null, Modifier.size(16.dp))
					}
					val highlight = SpanStyle(fontWeight = FontWeight.Bold, background = MaterialTheme.colorScheme.primaryContainer,
						color = MaterialTheme.colorScheme.onPrimaryContainer)
					Text(buildAnnotatedString {
						append(match.excerpt)
						val start = match.highlightStart.coerceIn(0, match.excerpt.length)
						addStyle(highlight, start, (start + match.highlightLength).coerceAtMost(match.excerpt.length))
					}, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
				}
			}
			if (hit.total > hit.matches.size || (hit.matches.isNotEmpty() && hit.matches.all { it.timeMs == null || !playable })) {
				OutlinedButton(onClick = showAll, modifier = Modifier.padding(horizontal = 4.dp)) {
					Text(stringResource(R.string.search_show_all, hit.total))
				}
			}
		}
	}
}

private data class MatchedText(val text: String, val offsets: List<Int>, val timed: List<TimedText>)

private fun MatchedText.timeAt(offset: Int): Long? = segmentTimeAt(text, timed, offset)

@Composable
internal fun MatchedTranscript(file: File, query: String, revision: Int, close: () -> Unit) {
	key(file, query, revision) {
		val result by produceState<MatchedText?>(null) {
			value = withContext(Dispatchers.IO) {
				val text = readTranscript(file)
				MatchedText(text, transcriptMatchOffsets(text, query), runCatching { readTiming(file) }.getOrDefault(emptyList()))
			}
		}
		var position by rememberSaveable { mutableIntStateOf(0) }
		AlertDialog(
			onDismissRequest = close,
			title = { Text(stringResource(R.string.transcript)) },
			text = {
				val matches = result
				val context = androidx.compose.ui.platform.LocalContext.current
				when {
					matches == null -> LinearProgressIndicator()
					matches.offsets.isEmpty() -> Text(stringResource(R.string.no_matches))
					else -> {
						val last = matches.offsets.lastIndex
						val current = position.coerceIn(0, last)
						Column {
							Text(stringResource(R.string.match_position, current + 1, last + 1),
								modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
								style = MaterialTheme.typography.labelLarge)
							if (last > 0) {
								Row {
									OutlinedButton(onClick = { position = current - 1 }, enabled = current > 0) {
										Text(stringResource(R.string.previous_match))
									}
									OutlinedButton(onClick = { position = current + 1 }, enabled = current < last) {
										Text(stringResource(R.string.next_match))
									}
								}
							}
							val playbackTime = remember(matches, current) { matches.timeAt(matches.offsets[current]) }
							if (playbackTime != null && file.extension in audioTypes) OutlinedButton(onClick = { context.playRecording(file, playbackTime) },
								enabled = (context.applicationContext as StudioApplication).library.started == 0L) {
								Text(stringResource(R.string.play) + " · " + formatClipTime(playbackTime.toInt()))
							}
							key(current) { MatchedPassage(matches.text, matches.offsets[current], query.length) }
						}
					}
				}
			},
			confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.done)) } }
		)
	}
}

private const val PAGE_SIZE = 512

// Keep emoji and other supplementary characters intact across text blocks.
private fun String.pageBoundary(index: Int): Int =
	if (index in 1 until length && this[index].isLowSurrogate() && this[index - 1].isHighSurrogate()) index + 1 else index

@Composable
private fun MatchedPassage(text: String, offset: Int, queryLength: Int) {
	// A short prefix on the same line keeps the selected occurrence in view even after many blank lines.
	val prefix = text.substring((offset - 50).coerceAtLeast(0), offset).substringAfterLast('\n')
	val start = text.pageBoundary(offset - prefix.length)
	val end = text.pageBoundary((offset + queryLength + 350).coerceAtMost(text.length))
	val before = start / PAGE_SIZE + if (start % PAGE_SIZE == 0) 0 else 1
	val remaining = text.length - end
	val after = remaining / PAGE_SIZE + if (remaining % PAGE_SIZE == 0) 0 else 1
	val state = rememberLazyListState(initialFirstVisibleItemIndex = before)
	val highlight = SpanStyle(fontWeight = FontWeight.Bold, background = MaterialTheme.colorScheme.primaryContainer,
		color = MaterialTheme.colorScheme.onPrimaryContainer)
	LazyColumn(Modifier.heightIn(max = 400.dp), state = state) {
		items(before) { page ->
			Text(text.substring(text.pageBoundary(page * PAGE_SIZE), text.pageBoundary(minOf((page + 1) * PAGE_SIZE, start))))
		}
		item {
			Text(buildAnnotatedString {
				append(text.substring(start, end))
				addStyle(highlight, offset - start, offset - start + queryLength)
			})
		}
		items(after) { page ->
			val from = end + page * PAGE_SIZE
			Text(text.substring(text.pageBoundary(from), text.pageBoundary(minOf(from + PAGE_SIZE, text.length))))
		}
	}
}
