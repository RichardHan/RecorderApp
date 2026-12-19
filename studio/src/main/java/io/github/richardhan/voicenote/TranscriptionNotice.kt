package io.github.richardhan.voicenote

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import java.io.File

/** What a transcription started from the recording screen is, so its end can be announced. */
internal data class TranscriptionNotice(val file: File, val source: TranscriptSource)

@StringRes
internal fun TranscriptionOutcome.titleRes() = when (this) {
	TranscriptionOutcome.Done -> R.string.transcript_ready
	TranscriptionOutcome.Failed -> R.string.transcription_failed
	TranscriptionOutcome.Stopped -> R.string.transcription_stopped
}

/** One line such as "On device · SenseVoice Small" or "Cloud · whisper · openrouter.ai". */
internal fun Context.sourceLine(source: TranscriptSource): String {
	val origin = getString(when (source.origin) {
		TranscriptOrigin.Device -> R.string.transcript_source_device
		TranscriptOrigin.Cloud -> R.string.transcript_source_cloud
		TranscriptOrigin.LiveDevice -> R.string.transcript_source_live_device
		TranscriptOrigin.LiveCloud -> R.string.transcript_source_live_cloud
		TranscriptOrigin.Unknown -> R.string.transcript_source_unknown
	})
	return listOf(origin, source.model, source.host.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
}

/**
 * Posts one system notification when a transcription the user started ends: done, failed or stopped.
 * It only informs; tapping it opens the library. It never starts summaries, mail or any other action.
 */
internal fun notifyTranscription(app: Application, notice: TranscriptionNotice, outcome: TranscriptionOutcome) {
	if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
	val manager = app.getSystemService(NotificationManager::class.java) ?: return
	manager.createNotificationChannel(NotificationChannel("transcripts", app.getString(R.string.transcript), NotificationManager.IMPORTANCE_DEFAULT))
	val name = (app as? StudioApplication)?.library?.catalog?.title(notice.file) ?: notice.file.nameWithoutExtension
	val open = PendingIntent.getActivity(app, 0, Intent(app, StudioActivity::class.java).setAction(OPEN_LIBRARY), PendingIntent.FLAG_IMMUTABLE)
	manager.notify("manual/${notice.file.name}".hashCode(), Notification.Builder(app, "transcripts").setSmallIcon(R.drawable.voice_mark)
		.setContentTitle(app.getString(outcome.titleRes()))
		.setContentText(name)
		.setStyle(Notification.BigTextStyle().bigText(name + "\n" + app.sourceLine(notice.source)))
		.setContentIntent(open).setAutoCancel(true).build())
}
