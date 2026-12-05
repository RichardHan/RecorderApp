package io.github.richardhan.voicenote

import android.media.MediaRecorder.AudioEncoder
import android.media.MediaRecorder.OutputFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource

internal enum class CaptureFormat(val label: String, val ext: String, val container: Int, val encoder: Int, val rate: Int, val bitrates: List<Int>) {
	AAC("AAC", "m4a", OutputFormat.MPEG_4, AudioEncoder.AAC, 44100, listOf(64000, 128000, 192000)),
	OPUS("Opus", "ogg", OutputFormat.OGG, AudioEncoder.OPUS, 48000, listOf(24000, 48000, 96000)),
	NB("AMR-NB", "amr", OutputFormat.AMR_NB, AudioEncoder.AMR_NB, 8000, listOf(4750, 7950, 12200)),
	WB("AMR-WB", "awb", OutputFormat.AMR_WB, AudioEncoder.AMR_WB, 16000, listOf(6600, 15850, 23850))
}

internal fun supportedCaptureFormats(): Set<CaptureFormat> {
	val mimes = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
		.filter { it.isEncoder }.flatMap { it.supportedTypes.asList() }.toSet()
	return CaptureFormat.entries.filterTo(mutableSetOf()) {
		when (it) {
			CaptureFormat.AAC -> android.media.MediaFormat.MIMETYPE_AUDIO_AAC
			CaptureFormat.OPUS -> android.media.MediaFormat.MIMETYPE_AUDIO_OPUS
			CaptureFormat.NB -> android.media.MediaFormat.MIMETYPE_AUDIO_AMR_NB
			CaptureFormat.WB -> android.media.MediaFormat.MIMETYPE_AUDIO_AMR_WB
		} in mimes
	}
}

@Composable
internal fun CaptureSettings(library: RecordingLibrary, modelInstalled: Boolean) {
	val supported = remember { supportedCaptureFormats() }
	var formatMenu by remember { mutableStateOf(false) }
	var rateMenu by remember { mutableStateOf(false) }
	FilterChip(selected = library.hideOnLockScreen, onClick = { library.lockScreenPrivacy(!library.hideOnLockScreen) }, label = { Text(stringResource(R.string.ai_hide_locked)) })
	if (modelInstalled) FilterChip(selected = library.cloudReplacesCaption, onClick = { library.replaceLocalCaption(!library.cloudReplacesCaption) }, label = { Text(stringResource(R.string.ai_replace_captions)) })
	if (modelInstalled) FilterChip(selected = library.liveEnabled, onClick = { library.enableLive(!library.liveEnabled) }, label = { Text(stringResource(R.string.live_asr)) })
	if (!library.liveReady && (!modelInstalled || !library.liveEnabled)) FlowRow {
		Box {
			FilledTonalButton(onClick = { formatMenu = true }) { Text(library.format.label) }
			DropdownMenu(formatMenu, { formatMenu = false }) {
				CaptureFormat.entries.forEach { format ->
					DropdownMenuItem(enabled = format in supported, text = { Text(format.label) }, onClick = { library.configure(format, library.quality); formatMenu = false })
				}
			}
		}
		Box {
			FilledTonalButton(onClick = { rateMenu = true }) { Text(stringResource(R.string.bitrate, library.format.bitrates[library.quality] / 1000.0)) }
			DropdownMenu(rateMenu, { rateMenu = false }) {
				library.format.bitrates.forEachIndexed { index, bitrate ->
					DropdownMenuItem(text = { Text(stringResource(R.string.bitrate, bitrate / 1000.0)) }, onClick = { library.configure(library.format, index); rateMenu = false })
				}
			}
		}
	}
	if (!library.liveReady && !library.liveEnabled && library.format in setOf(CaptureFormat.AAC, CaptureFormat.OPUS))
		FilterChip(selected = library.stereo, onClick = { library.stereo(!library.stereo) }, label = { Text(stringResource(R.string.stereo_capture)) })
	FilterChip(selected = library.collectContext, onClick = { library.collectContext(!library.collectContext) }, label = { Text(stringResource(R.string.collect_context)) })
	val context = androidx.compose.ui.platform.LocalContext.current
	val bluetoothPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
		library.bluetooth(it)
		if (!it) library.message = R.string.permission
	}
	FilterChip(selected = library.bluetooth, onClick = {
		if (!library.bluetooth && android.os.Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED)
			bluetoothPermission.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
		else library.bluetooth(!library.bluetooth)
	}, label = { Text(stringResource(R.string.bt_capture)) })
	FilterChip(selected = library.publicAudio, onClick = { library.publicAudio(!library.publicAudio) }, label = { Text(stringResource(R.string.android_library)) })
	RecordingContextOptions(library)
	FileDefaultsPanel(library.names)
	TitleDisplayModeRow(library.catalog.titleMode) { library.catalog.updateTitleMode(it) }
	AndroidRecordingSettings()
}
