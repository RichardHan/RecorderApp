package io.github.richardhan.voicenote

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.transformer.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun writeAacClip(context: Context, source: File, target: File, spans: List<ClipSpan>) =
	withContext(Dispatchers.Main.immediate) {
		val audio = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
		for (span in spans) {
			val range = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(span.start.toLong())
				.setEndPositionMs(span.end.toLong()).build()
			val media = MediaItem.Builder().setUri(Uri.fromFile(source)).setClippingConfiguration(range).build()
			audio.addItem(EditedMediaItem.Builder(media).setRemoveVideo(true).build())
		}
		suspendCancellableCoroutine<Unit> { wait ->
			val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC)
				.addListener(object : Transformer.Listener {
					override fun onCompleted(composition: Composition, exportResult: ExportResult) { wait.resume(Unit) }
					override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
						wait.resumeWithException(exportException)
					}
				}).build()
			wait.invokeOnCancellation { Handler(Looper.getMainLooper()).post { transformer.cancel() } }
			transformer.start(Composition.Builder(audio.build()).build(), target.absolutePath)
		}
	}
