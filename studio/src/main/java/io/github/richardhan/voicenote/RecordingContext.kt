package io.github.richardhan.voicenote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.util.concurrent.TimeUnit

internal fun Context.lastRecordingLocation(): Location? {
	val manager = getSystemService(LocationManager::class.java) ?: return null
	return try {
		manager.getProviders(true).mapNotNull { provider ->
			try { manager.getLastKnownLocation(provider) } catch (_: SecurityException) { null }
		}.filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos in 0..TimeUnit.MINUTES.toNanos(10) }
			.maxByOrNull { it.elapsedRealtimeNanos }
	} catch (_: SecurityException) { null }
}

@Suppress("DEPRECATION")
internal class CallPause(context: Context, onCall: () -> Unit) {
	private val phone = context.getSystemService(TelephonyManager::class.java)
	private val listener = object : PhoneStateListener() {
		override fun onCallStateChanged(state: Int, number: String?) {
			if (state == TelephonyManager.CALL_STATE_RINGING || state == TelephonyManager.CALL_STATE_OFFHOOK) onCall()
		}
	}

	fun listen() {
		try { phone?.listen(listener, PhoneStateListener.LISTEN_CALL_STATE) }
		catch (_: SecurityException) { }
	}
	fun close() { phone?.listen(listener, PhoneStateListener.LISTEN_NONE) }
}

@Composable
internal fun RecordingContextOptions(library: RecordingLibrary) {
	val context = LocalContext.current
	val phone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
		library.contextOption("callPause", it)
	}
	val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
		library.contextOption("location", it)
	}
	androidx.compose.foundation.layout.Column {
		StudioToggle(label = stringResource(R.string.call_pause), checked = library.callPause, onCheckedChange = { requested ->
			if (!requested || context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED)
				library.contextOption("callPause", requested)
			else phone.launch(Manifest.permission.READ_PHONE_STATE)
		})
		StudioToggle(label = stringResource(R.string.tag_location), checked = library.tagLocation, onCheckedChange = { requested ->
			if (!requested || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED)
				library.contextOption("location", requested)
			else location.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
		})
	}
}
