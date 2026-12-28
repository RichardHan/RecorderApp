package io.github.richardhan.voicenote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

@Composable
internal fun CategoryManager(library: RecordingLibrary, onRenamed: (String, String) -> Unit) {
	var open by remember { mutableStateOf(false) }
	var selected by remember { mutableStateOf<String?>(null) }
	var name by remember { mutableStateOf("") }
	OutlinedButton(onClick = { open = true }) { Text(stringResource(R.string.manage_categories)) }
	if (!open) return
	val catalog = library.catalog
	val files = library.files + library.trashedFiles
	val labels = (catalog.categoryNames + files.map { catalog.value(it, "category") }).filter(String::isNotBlank).distinct().sorted()
	var symbol by remember(selected) { mutableStateOf(catalog.categoryStyle(selected.orEmpty()).substringBefore('|')) }
	var color by remember(selected) { mutableStateOf(catalog.categoryStyle(selected.orEmpty()).substringAfter('|', "")) }
	fun save(value: String) {
		val old = selected
		if (old != null) {
			files.filter { catalog.value(it, "category") == old }.forEach { catalog.update(it, "category" to value) }
			if (value != old) catalog.decorate(old, "")
			onRenamed(old, value)
		}
		if (value.isNotEmpty()) catalog.decorate(value, "$symbol|$color")
		catalog.setCategories((labels - (old ?: "") + value).filter(String::isNotBlank).toSet())
		selected = null
		name = ""
	}
	AlertDialog(onDismissRequest = { open = false }, title = { Text(stringResource(R.string.manage_categories)) }, text = {
		Column(Modifier.verticalScroll(rememberScrollState())) {
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) { labels.forEach { label -> FilterChip(selected = selected == label, onClick = { selected = label; name = label }, label = { CategoryLabel(catalog, label) }) } }
			OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(stringResource(R.string.category)) })
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) { for (icon in listOf("★", "♫", "◆", "✎", "●", "✉")) FilterChip(selected = icon == symbol, onClick = { symbol = if (icon == symbol) "" else icon }, label = { Text(icon) }) }
			FlowRow(horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) { for (tint in categoryColors.keys) FilterChip(selected = tint == color, onClick = { color = if (tint == color) "" else tint }, label = { Text("●", color = categoryColors.getValue(tint)) }) }
			OutlinedButton(enabled = name.isNotBlank(), onClick = { save(name.trim()) }) { Text(stringResource(R.string.save_category)) }
			if (selected != null) OutlinedButton(onClick = { save("") }) { Text(stringResource(R.string.remove_category)) }
		}
	}, confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.done)) } })
}

private val categoryColors = mapOf("blue" to androidx.compose.ui.graphics.Color(0xff639bd4), "green" to androidx.compose.ui.graphics.Color(0xff579878),
	"orange" to androidx.compose.ui.graphics.Color(0xffd38752), "purple" to androidx.compose.ui.graphics.Color(0xffa382c1), "red" to androidx.compose.ui.graphics.Color(0xffcc7273),
	"yellow" to androidx.compose.ui.graphics.Color(0xffccad35), "amber" to androidx.compose.ui.graphics.Color(0xffc9a260), "lime" to androidx.compose.ui.graphics.Color(0xff91ab53),
	"emerald" to androidx.compose.ui.graphics.Color(0xff48886b), "teal" to androidx.compose.ui.graphics.Color(0xff4a998c), "cyan" to androidx.compose.ui.graphics.Color(0xff479eac),
	"sky" to androidx.compose.ui.graphics.Color(0xff67a9c5), "indigo" to androidx.compose.ui.graphics.Color(0xff7876c2), "violet" to androidx.compose.ui.graphics.Color(0xff9373b7),
	"pink" to androidx.compose.ui.graphics.Color(0xffca83a3), "rose" to androidx.compose.ui.graphics.Color(0xffbd7184))

@Composable
internal fun CategoryLabel(catalog: LibraryCatalog, name: String) {
	val style = catalog.categoryStyle(name)
	val glyph = style.substringBefore('|').ifBlank { "●" }
	val shade = categoryColors[style.substringAfter('|', "")]
	Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
		if (style.isNotBlank() && style != "|") Text("$glyph ", color = shade ?: LocalContentColor.current)
		Text(name)
	}
}
