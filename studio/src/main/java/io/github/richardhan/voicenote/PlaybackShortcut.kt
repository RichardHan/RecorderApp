package io.github.richardhan.voicenote

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import java.io.File

internal const val OPEN_LAST_PLAYED = "io.github.richardhan.voicenote.LAST_PLAYED"
internal fun Context.rememberPlayed(file: File) {
	val prefs = getSharedPreferences("playback_shortcut", 0)
	val manager = getSystemService(ShortcutManager::class.java)
	if (prefs.getString("file", null) == file.name && manager.dynamicShortcuts.any { it.id == "last_played" }) return
	prefs.edit().putString("file", file.name).apply()
	val shortcut = ShortcutInfo.Builder(this, "last_played").setShortLabel(getString(R.string.last_played))
		.setIcon(Icon.createWithResource(this, R.drawable.voice_mark))
		.setIntent(Intent(this, StudioActivity::class.java).setAction(OPEN_LAST_PLAYED)).build()
	manager.addDynamicShortcuts(listOf(shortcut))
}
