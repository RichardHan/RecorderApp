package io.github.richardhan.voicenote

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun AudioFileDetails(file: File) {
	var open by remember { mutableStateOf(false) }
	OutlinedButton(onClick = { open = !open }) { Text(stringResource(R.string.media_info)) }
	if (!open) return
	val context = LocalContext.current
	val facts by produceState("", file) {
		value = withContext(Dispatchers.IO) {
			val extractor = MediaExtractor()
			try {
				extractor.setDataSource(file.path)
				val track = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
				buildList {
					track?.getString(MediaFormat.KEY_MIME)?.let { add(it) }
					if (track != null) for ((key, unit) in listOf(MediaFormat.KEY_CHANNEL_COUNT to "ch", MediaFormat.KEY_SAMPLE_RATE to "Hz", MediaFormat.KEY_BIT_RATE to "bit/s")) {
						if (track.containsKey(key)) add(track.getInteger(key).toString() + " " + unit)
					}
				}.joinToString(" · ")
			} catch (_: Exception) { "" } finally { extractor.release() }
		}
	}
	SelectionContainer { Column {
		Text(android.text.format.Formatter.formatFileSize(context, file.length()))
		if (facts.isNotBlank()) Text(facts)
		Text(file.path)
	} }
}
