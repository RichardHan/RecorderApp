package io.github.richardhan.voicenote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Quick AI switches in the recording options sheet. A change there applies to the next recording only: it is
 * kept here, never written to the Settings defaults, and dropped as soon as that recording starts.
 * A switch set back to its default stores nothing, so it keeps following the default.
 */
internal class NextRecordingOverrides {
	var cloud by mutableStateOf<Boolean?>(null)
		private set
	var liveReady by mutableStateOf<Boolean?>(null)
		private set
	var local by mutableStateOf<Boolean?>(null)
		private set
	val active get() = cloud != null || liveReady != null || local != null

	fun cloud(default: Boolean) = cloud ?: default
	fun liveReady(default: Boolean) = liveReady ?: default
	fun local(default: Boolean) = local ?: default
	fun setCloud(on: Boolean, default: Boolean) { cloud = on.takeIf { it != default } }
	fun setLiveReady(on: Boolean, default: Boolean) { liveReady = on.takeIf { it != default } }
	fun setLocal(on: Boolean, default: Boolean) { local = on.takeIf { it != default } }

	/** Called once a recording has really started, and by the reset button. */
	fun consume() { cloud = null; liveReady = null; local = null }
}
