package io.github.richardhan.voicenote

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import java.util.Locale

internal const val RAM_RESERVE = 512L * 1024 * 1024
internal const val LARGE_MODEL_BYTES = 1_500_000_000L

/** Display facts for one offline model, read from the "info" object in asr-models.json. */
internal data class ModelInfo(
	/** BCP-47 language codes, named in the UI language by the platform. */
	val languages: List<String> = emptyList(),
	/** Further languages the model supports beyond [languages]. */
	val moreLanguages: Int = 0,
	/** "hans" when the model writes Simplified Chinese; null when script is not a concern. */
	val script: String? = null,
	/** One of fast, accurate, experimental, aed, light; selects a short localized note. */
	val hint: String? = null,
	/** Position in the recommendation order; the first model that fits in memory wins. Null is never recommended. */
	val preference: Int? = null
)

internal data class MemorySnapshot(val available: Long, val total: Long, val low: Boolean, val is64Bit: Boolean = true)

internal data class ModelChoice(val entry: ModelEntry, val fits: Boolean, val recommended: Boolean, val installed: Boolean)

internal fun readMemory(context: Context): MemorySnapshot {
	val info = ActivityManager.MemoryInfo()
	context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
	return MemorySnapshot(info.availMem, info.totalMem, info.lowMemory, Process.is64Bit())
}

/**
 * Pairs every model with whether it can load in the given memory and whether it carries the recommendation:
 * the most preferred model that fits right now, so the mark moves when free memory changes.
 */
internal fun modelChoices(entries: List<ModelEntry>, memory: MemorySnapshot, installed: Set<String>): List<ModelChoice> {
	val pick = entries.filter { it.info.preference != null && it.canLoad(memory) }.minByOrNull { it.info.preference!! }
	return entries.map { ModelChoice(it, it.canLoad(memory), it === pick, it.id in installed) }
}

/** Sizes the way the picker prints them: whole MiB below 1 GiB, one decimal in GiB above. */
internal fun formatModelSize(bytes: Long): String {
	val mib = bytes / 1048576.0
	return if (mib < 1024) String.format(Locale.ROOT, "%d MiB", mib.toLong()) else String.format(Locale.ROOT, "%.1f GiB", mib / 1024)
}

internal fun formatModelRam(bytes: Long): String = String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
