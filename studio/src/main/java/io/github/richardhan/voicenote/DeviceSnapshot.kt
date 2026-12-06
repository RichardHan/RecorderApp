package io.github.richardhan.voicenote

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.provider.Settings

internal fun Context.recordingSnapshot(): String = buildList {
	val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
	val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
	val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
	if (level >= 0 && scale > 0) add("${100 * level / scale}%")
	val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
	if (temperature != null && temperature != Int.MIN_VALUE) add("${temperature / 10.0} °C")
	when (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
		BatteryManager.BATTERY_PLUGGED_USB -> add("USB")
		BatteryManager.BATTERY_PLUGGED_AC -> add("AC")
		BatteryManager.BATTERY_PLUGGED_WIRELESS -> add("Qi")
	}
	if (getSystemService(PowerManager::class.java).isPowerSaveMode) add(getString(R.string.power_saving))
	if (Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1) add("✈")
	val manager = getSystemService(ConnectivityManager::class.java)
	val network = manager.getNetworkCapabilities(manager.activeNetwork)
	if (network != null) {
		if (network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("Wi-Fi")
		if (network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(getString(R.string.mobile_data))
		if (network.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("Ethernet")
		if (network.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("VPN")
		if (manager.isActiveNetworkMetered) add(getString(R.string.metered_connection))
	}
	add(android.text.format.Formatter.formatShortFileSize(this@recordingSnapshot, filesDir.usableSpace) + " / " +
		android.text.format.Formatter.formatShortFileSize(this@recordingSnapshot, filesDir.totalSpace))
}.joinToString(" · ")
