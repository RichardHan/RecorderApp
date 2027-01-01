package io.github.richardhan.voicenote

import android.content.Context

/**
 * Settings that only matter while recording (key point timing, the chunked cloud caption pace). They are edited in
 * the live captions settings and kept here, apart from the saved transcription connection, so a change takes effect
 * without saving that connection. Until the first change here, the values saved with the connection stay in use.
 */
private fun Context.liveTuning() = getSharedPreferences("live_tuning", Context.MODE_PRIVATE)

internal fun SpeechConnection.applyLiveTuning(context: Context) {
	val prefs = context.liveTuning()
	if (!prefs.getBoolean("saved", false)) return
	highlightSeconds = prefs.getInt("highlights", highlightSeconds).coerceIn(15, 600)
	firstHighlightSeconds = prefs.getInt("first", firstHighlightSeconds).coerceIn(0, 1800)
	highlightPrompt = prefs.getString("highlightPrompt", highlightPrompt).orEmpty()
	cloudFirst = prefs.getBoolean("cloudFirst", cloudFirst)
	provisionalHighlights = prefs.getBoolean("provisionalHighlights", provisionalHighlights)
	liveSeconds = prefs.getInt("liveSeconds", liveSeconds).coerceIn(15, 600)
	overlapSeconds = prefs.getInt("overlap", overlapSeconds).coerceIn(0, 5)
	offlineSupplement = prefs.getBoolean("offlineSupplement", offlineSupplement)
	refineBoundaries = prefs.getBoolean("refineBoundaries", refineBoundaries)
	defaultCloud = prefs.getBoolean("defaultCloud", defaultCloud)
}

internal fun SpeechConnection.saveLiveTuning(context: Context) {
	context.liveTuning().edit().putBoolean("saved", true)
		.putInt("highlights", highlightSeconds).putInt("first", firstHighlightSeconds).putString("highlightPrompt", highlightPrompt)
		.putBoolean("cloudFirst", cloudFirst).putBoolean("provisionalHighlights", provisionalHighlights)
		.putInt("liveSeconds", liveSeconds).putInt("overlap", overlapSeconds).putBoolean("offlineSupplement", offlineSupplement)
		.putBoolean("refineBoundaries", refineBoundaries).putBoolean("defaultCloud", defaultCloud).apply()
}
