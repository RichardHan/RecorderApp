package com.eva.feature_settings.composables.files

import android.content.Context
import android.net.Uri
import com.eva.bookmarks.domain.provider.RecordingBookmarksProvider
import com.eva.categories.domain.provider.RecordingCategoryProvider
import com.eva.cloudtranscribe.model.BulkTextExport
import com.eva.cloudtranscribe.store.TranscriptStore
import com.eva.recordings.domain.provider.*
import com.eva.utils.Resource
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal class StudioTransferWriter @Inject constructor(
	@ApplicationContext private val context: Context,
	private val recordings: VoiceRecordingsProvider,
	private val metadata: RecordingsSecondaryDataProvider,
	private val bookmarks: RecordingBookmarksProvider,
	private val categories: RecordingCategoryProvider,
	private val photos: RecordingPhotos,
	private val tasks: RecordingActionItemsProvider,
	private val chapters: RecordingChaptersProvider,
	private val decisions: RecordingDecisionsProvider,
	private val store: TranscriptStore,
) {
	suspend fun write(target: Uri): Int {
		val all = recordings.getVoiceRecordings()
		val items = JSONArray()
		ZipOutputStream(requireNotNull(context.contentResolver.openOutputStream(target, "wt")).buffered()).use { zip ->
			fun bytes(path: String, input: InputStream) {
				input.use { zip.putNextEntry(ZipEntry(path)); it.copyTo(zip); zip.closeEntry() }
			}
			fun text(path: String, value: String) = bytes(path, value.byteInputStream())
			for (r in all) {
				val id = r.id
				val root = "$id/"
				val extra = metadata.getRecordingFromIdAsFlow(id).first()
				val info = JSONObject().put("id", id).put("title", r.title.ifBlank { r.displayName })
					.put("name", r.displayName).put("recordedAt", r.recordedAt.toString())
					.put("favorite", extra?.isFavourite ?: r.isFavorite)
					.put("notes", store.notes(id)?.text.orEmpty())
				val category = extra?.categoryId ?: r.categoryId
				if (category != null) {
					val row = categories.getCategoryFromId(category)
					if (row is Resource.Success) info.put("category", row.data.name)
						.put("categoryColor", row.data.categoryColor.name.removePrefix("COLOR_").lowercase())
						.put("categoryType", row.data.categoryType.name.removePrefix("CATEGORY_"))
				}
				val digest = MessageDigest.getInstance("SHA-256")
				val source = requireNotNull(context.contentResolver.openInputStream(Uri.parse(r.fileUri)))
				bytes(root + "audio", java.security.DigestInputStream(source, digest))
				info.put("sha256", digest.digest().joinToString("") { "%02x".format(it) })
				info.put("bookmarks", JSONArray(bookmarks.getRecordingBookmarksFromIdAsList(id).map {
					JSONObject().put("ms", it.timeStamp.toMillisecondOfDay()).put("label", it.text)
				}))
				info.put("tasks", JSONArray(tasks.actionItems(id).map { JSONObject().put("text", it.text).put("done", it.isDone) }))
				info.put("chapters", JSONArray(chapters.chapters(id).map { JSONObject().put("text", it.title).put("ms", it.startMs) }))
				info.put("decisions", JSONArray(decisions.decisions(id).map { JSONObject().put("text", it.text).put("ms", it.startMs) }))
				val images = JSONArray()
				for ((index, photo) in photos.observe("recording:$id").first().withIndex()) {
					bytes(root + "photos/$index.jpg", File(photo.path).inputStream())
					images.put(JSONObject().put("ms", photo.startMs).put("caption", photo.caption))
				}
				info.put("photos", images)
				val transcripts = store.transcriptsWithEdits(id)
				BulkTextExport.transcriptText(transcripts)?.let { text(root + "transcript.txt", it) }
				BulkTextExport.summaryText(store.summaries(id))?.let { text(root + "summary.md", it) }
				val privateFolder = File(context.filesDir, "ai_transcripts/v1/$id")
				val chat = File(privateFolder, "chat.json")
				if (chat.isFile) bytes(root + "chat.json", chat.inputStream())
				// Keep earlier versions and other meeting documents as an exportable per-recording archive.
				for (f in privateFolder.walkTopDown().filter { it.isFile && it.extension == "json" }) {
					val rel = f.relativeTo(privateFolder).invariantSeparatorsPath
					if (!rel.startsWith("checkpoints/")) bytes(root + "history/" + rel, f.inputStream())
				}
				text(root + "library.json", info.toString())
				items.put(id)
			}
			text("studio-transfer.json", JSONObject().put("version", 1).put("recordings", items).toString())
		}
		return all.size
	}
}
