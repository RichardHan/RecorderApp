package io.github.richardhan.voicenote

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import org.json.JSONObject
import java.io.File

/**
 * A title, one category and a few tags for a recording, suggested in one request once the transcript exists.
 * They only fill fields that are still empty, so a name, category or tags the user set by hand are kept.
 */
internal data class RecordingLabels(val title: String, val category: String, val tags: List<String>)

internal const val maxRecordingTags = 3
private const val maxLabelInput = 8000

/** Leading part of the transcript; a title and a category do not need the whole recording. */
internal fun labelInput(transcript: String, mask: Boolean): String {
	val text = transcript.trim().take(maxLabelInput)
	return if (mask) maskIdentifiers(text) else text
}

internal fun labelInstruction(categories: Collection<String>): String {
	val known = categories.filter(String::isNotBlank).sorted()
	val choice = if (known.isEmpty()) "Make up one short category (one to three words)."
	else "Pick the category from this list when one fits: ${known.joinToString(" | ")}. Only when none fits, make up one short new category (one to three words)."
	return """Name this recording from its transcript.
		Write a short descriptive title, at most 40 characters, in the language of the recording.
		$choice
		Add one to $maxRecordingTags short keyword tags (people, projects, places or topics that are actually mentioned), in the language of the recording.
		Return only a JSON object: {"title": "...", "category": "...", "tags": ["..."]}. Do not invent anything that is not in the transcript.""".trimIndent()
}

/** One line, no quotes or list markers, no separators that the stored tag list uses. */
private fun cleanLabel(text: String, limit: Int) = text.lineSequence().firstOrNull().orEmpty()
	.trim().trim('"', '\'', '「', '」', '“', '”', '#', '*', '-', ' ').replace(',', ' ').replace('，', ' ')
	.replace(Regex("\\s+"), " ").take(limit).trim()

internal fun parseLabels(raw: String): RecordingLabels {
	val body = raw.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
	val start = body.indexOf('{')
	val end = body.lastIndexOf('}')
	require(start >= 0 && end > start)
	val doc = JSONObject(body.substring(start, end + 1))
	val tags = doc.optJSONArray("tags")?.let { list -> List(list.length()) { list.optString(it) } }.orEmpty()
		.map { cleanLabel(it, 24) }.filter(String::isNotBlank).distinctBy { it.lowercase() }.take(maxRecordingTags)
	return RecordingLabels(cleanLabel(doc.optString("title"), 80), cleanLabel(doc.optString("category"), 30), tags)
}

/** Stored as one catalog field, comma separated. */
internal fun splitTags(stored: String) = stored.split(',', '，').map { it.trim().trimStart('#').trim() }.filter(String::isNotBlank).distinct()
internal fun joinTags(tags: List<String>) = tags.map { it.replace(',', ' ').trim() }.filter(String::isNotBlank).distinct().joinToString(",")

/** The catalog fields to write: only those still empty, and only with a nonblank suggestion. */
internal fun labelUpdates(title: String, category: String, tags: String, labels: RecordingLabels): List<Pair<String, String>> = buildList {
	if (title.isBlank() && labels.title.isNotBlank()) add("title" to labels.title)
	if (category.isBlank() && labels.category.isNotBlank()) add("category" to labels.category)
	if (splitTags(tags).isEmpty() && labels.tags.isNotEmpty()) add("tags" to joinTags(labels.tags))
}

internal fun LibraryCatalog.needsLabels(file: File) =
	value(file, "title").isBlank() || value(file, "category").isBlank() || splitTags(value(file, "tags")).isEmpty()

/** Call on the main thread. A new category joins the category list, so filters and the picker show it. */
internal fun LibraryCatalog.applyLabels(file: File, labels: RecordingLabels) {
	val updates = labelUpdates(value(file, "title"), value(file, "category"), value(file, "tags"), labels)
	if (updates.isEmpty()) return
	update(file, *updates.toTypedArray())
	updates.firstOrNull { it.first == "category" }?.second?.let { if (it !in categoryNames) setCategories(categoryNames + it) }
}

internal fun LibraryCatalog.tags(file: File) = splitTags(value(file, "tags"))

@Composable
internal fun RecordingTags(tags: List<String>) {
	if (tags.isEmpty()) return
	Text(tags.joinToString("  ") { "#$it" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
		overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
}
