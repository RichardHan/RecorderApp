package io.github.richardhan.voicenote

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

internal class BluetoothInput(context: Context) : AutoCloseable {
	private val audio = context.getSystemService(AudioManager::class.java)
	private val previousMode = audio.mode
	private var changed = false
	@Suppress("DEPRECATION")
	private val previousSco = audio.isBluetoothScoOn
	private val previous = if (Build.VERSION.SDK_INT >= 31) audio.communicationDevice else null
	@Suppress("DEPRECATION")
	fun request(): AudioDeviceInfo {
		fun headset(device: AudioDeviceInfo) = device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
			(Build.VERSION.SDK_INT >= 31 && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
		val input = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull(::headset)
			?: throw IllegalStateException("Bluetooth input unavailable")
		changed = true
		audio.mode = AudioManager.MODE_IN_COMMUNICATION
		if (Build.VERSION.SDK_INT >= 31) {
			val output = audio.availableCommunicationDevices.firstOrNull { headset(it) && it.address == input.address }
				?: audio.availableCommunicationDevices.firstOrNull(::headset)
			check(output != null && audio.setCommunicationDevice(output))
		} else {
			if (!previousSco) { audio.startBluetoothSco(); audio.isBluetoothScoOn = true }
		}
		return input
	}

	@Suppress("DEPRECATION")
	override fun close() {
		if (!changed) return
		changed = false
		try {
			if (Build.VERSION.SDK_INT >= 31) {
				if (previous == null || !audio.setCommunicationDevice(previous)) audio.clearCommunicationDevice()
			} else {
				if (!previousSco) { audio.isBluetoothScoOn = false; audio.stopBluetoothSco() }
			}
		} finally { audio.mode = previousMode }
	}
}
