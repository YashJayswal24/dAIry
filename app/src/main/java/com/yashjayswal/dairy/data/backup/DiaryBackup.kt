package com.yashjayswal.dairy.data.backup

import com.yashjayswal.dairy.domain.model.DiaryEntry
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Backup file format ("dairy-backup"), plain JSON so it stays readable by
 * people and other tools.
 *
 * Compatibility contract (so old backups never become unusable):
 * - Fields are only ever ADDED in later versions; existing ones are never
 *   renamed, removed or given a new meaning. Bump [VERSION] when adding.
 * - The reader needs only the v1 fields and ignores everything else, so any
 *   app version can read any backup version, older or newer.
 * - `createdAtMillis` is the source of truth; `createdAt` (ISO-8601 with the
 *   device's offset) is only there for humans.
 * - Values this version doesn't understand (an unknown mood, an intensity
 *   outside 1-5) are stored and re-exported unchanged, never guessed.
 * - Embeddings are not exported: they depend on the embedding model and are
 *   recomputed on import.
 */
object DiaryBackup {
    const val FORMAT = "dairy-backup"
    const val VERSION = 1

    data class Entry(
        val title: String,
        val text: String,
        // Raw stored mood: an Emotion name, or anything a newer app wrote
        // (shown as UNKNOWN, kept as-is). "" when missing.
        val emotion: String,
        // Raw intensity, not clamped (the UI clamps for display). 0 = missing.
        val emotionIntensity: Int,
        val createdAt: Long
    )

    class InvalidBackupException(message: String) : Exception(message)

    fun encode(
        entries: List<DiaryEntry>,
        exportedAt: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        val array = JSONArray()
        entries.sortedBy { it.createdAt }.forEach { entry ->
            array.put(
                JSONObject()
                    .put("title", entry.title)
                    .put("text", entry.text)
                    .put("emotion", entry.storedEmotion)
                    .put("intensity", entry.emotionIntensity)
                    .put("createdAtMillis", entry.createdAt)
                    .put("createdAt", iso(entry.createdAt, zone))
            )
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", iso(exportedAt, zone))
            .put("entryCount", entries.size)
            .put("entries", array)
            .toString(2)
    }

    fun decode(json: String): List<Entry> {
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            throw InvalidBackupException("Not a dAIry backup (not valid JSON)")
        }
        if (root.optString("format") != FORMAT) {
            throw InvalidBackupException("Not a dAIry backup (format is not \"$FORMAT\")")
        }
        val array = root.optJSONArray("entries")
            ?: throw InvalidBackupException("Backup has no \"entries\" list")

        return (0 until array.length()).map { i ->
            val item = array.optJSONObject(i)
                ?: throw InvalidBackupException("Entry ${i + 1} is not an object")
            val text = item.optString("text")
            val createdAt = item.optLong("createdAtMillis", -1)
            if (text.isBlank() || createdAt < 0) {
                throw InvalidBackupException("Entry ${i + 1} is missing its text or date")
            }
            Entry(
                title = item.optString("title"),
                text = text,
                // Unknown moods and out-of-range intensities are kept as
                // given rather than guessed, so nothing is lost on a round trip.
                emotion = item.optString("emotion"),
                emotionIntensity = item.optInt("intensity", 0),
                createdAt = createdAt
            )
        }
    }

    private fun iso(millis: Long, zone: ZoneId): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(millis).atZone(zone))
}
