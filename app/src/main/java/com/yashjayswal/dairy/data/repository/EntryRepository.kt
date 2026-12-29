package com.yashjayswal.dairy.data.repository

import com.yashjayswal.dairy.ai.embedding.EmbeddingEngine
import com.yashjayswal.dairy.data.backup.DiaryBackup
import com.yashjayswal.dairy.data.local.dao.EntryDao
import com.yashjayswal.dairy.data.local.entity.EntryEntity
import com.yashjayswal.dairy.data.local.toByteArray
import com.yashjayswal.dairy.data.local.toFloatArray
import com.yashjayswal.dairy.domain.model.DiaryEntry
import com.yashjayswal.dairy.domain.model.Emotion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class EntryRepository(
    private val entryDao: EntryDao,
    private val embeddingEngine: EmbeddingEngine
) {
    // createdAt defaults to now but can be overridden to backdate an entry
    // (e.g. writing today about yesterday) -- see EntryComposeScreen's date
    // picker.
    suspend fun save(
        title: String,
        text: String,
        emotion: Emotion,
        emotionIntensity: Int,
        createdAt: Long = System.currentTimeMillis()
    ): Long {
        val embedding = embeddingEngine.embed(embeddableText(title, text))
        return entryDao.insert(
            EntryEntity(
                title = title,
                text = text,
                emotion = emotion.name,
                emotionIntensity = emotionIntensity,
                createdAt = createdAt,
                embedding = embedding.toByteArray()
            )
        )
    }

    fun observeAll(): Flow<List<DiaryEntry>> =
        entryDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    // Re-embeds the new title+text so the stored embedding always matches
    // what the entry currently says, not what it said when first saved.
    suspend fun update(id: Long, title: String, text: String, emotion: Emotion, emotionIntensity: Int) {
        val embedding = embeddingEngine.embed(embeddableText(title, text))
        // UNKNOWN is only a placeholder: pass null so the original stored mood is kept.
        val storedEmotion = emotion.takeIf { it != Emotion.UNKNOWN }?.name
        entryDao.update(id, title, text, storedEmotion, emotionIntensity, embedding.toByteArray())
    }

    suspend fun delete(id: Long) {
        entryDao.delete(id)
    }

    suspend fun exportBackup(): String =
        DiaryBackup.encode(entryDao.getAllForSearch().map { it.toDomain() })

    data class ImportResult(val added: Int, val skippedDuplicates: Int)

    // Skips entries already present (same date + text), so importing the same
    // file twice is harmless. Every entry is embedded before anything is
    // written, so a missing/broken embedding model fails the import without
    // a half-imported diary.
    suspend fun importBackup(json: String): ImportResult {
        val incoming = DiaryBackup.decode(json)
        val existing = entryDao.getAllForSearch().map { it.createdAt to it.text }.toHashSet()
        val fresh = incoming.filter { existing.add(it.createdAt to it.text) }
        val rows = fresh.map {
            EntryEntity(
                title = it.title,
                text = it.text,
                emotion = it.emotion,
                emotionIntensity = it.emotionIntensity,
                createdAt = it.createdAt,
                embedding = embeddingEngine.embed(embeddableText(it.title, it.text)).toByteArray()
            )
        }
        rows.forEach { entryDao.insert(it) }
        return ImportResult(added = rows.size, skippedDuplicates = incoming.size - rows.size)
    }

    private fun embeddableText(title: String, text: String): String =
        if (title.isBlank()) text else "$title\n$text"

    private fun EntryEntity.toDomain() = DiaryEntry(
        id = id,
        title = title,
        text = text,
        emotion = Emotion.fromStored(emotion),
        storedEmotion = emotion,
        emotionIntensity = emotionIntensity,
        createdAt = createdAt,
        embedding = embedding.toFloatArray()
    )
}
