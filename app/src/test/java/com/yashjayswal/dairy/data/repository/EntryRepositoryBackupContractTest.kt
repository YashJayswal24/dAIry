package com.yashjayswal.dairy.data.repository

import com.yashjayswal.dairy.ai.embedding.EmbeddingEngine
import com.yashjayswal.dairy.data.backup.DiaryBackup
import com.yashjayswal.dairy.data.local.dao.EntryDao
import com.yashjayswal.dairy.data.local.entity.EntryEntity
import com.yashjayswal.dairy.domain.model.DiaryEntry
import com.yashjayswal.dairy.domain.model.Emotion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class EntryRepositoryBackupContractTest {

    private class MemoryDao : EntryDao {
        val rows = MutableStateFlow<List<EntryEntity>>(emptyList())
        private var nextId = 1L
        var inserts = 0

        override suspend fun insert(entry: EntryEntity): Long {
            val id = nextId++
            inserts++
            rows.value = rows.value + entry.copy(id = id)
            return id
        }

        override fun observeAll(): Flow<List<EntryEntity>> =
            MutableStateFlow(rows.value.sortedByDescending { it.createdAt })

        override suspend fun getAllForSearch(): List<EntryEntity> = rows.value

        override suspend fun update(
            id: Long,
            title: String,
            text: String,
            emotion: String?,
            emotionIntensity: Int,
            embedding: ByteArray
        ) {
            rows.value = rows.value.map {
                if (it.id == id) it.copy(
                    title = title, text = text, emotion = emotion ?: it.emotion,
                    emotionIntensity = emotionIntensity, embedding = embedding
                ) else it
            }
        }

        override suspend fun delete(id: Long) {
            rows.value = rows.value.filterNot { it.id == id }
        }
    }

    private class FakeEngine(private val failOn: String? = null) : EmbeddingEngine {
        var calls = 0
        override suspend fun embed(text: String): FloatArray {
            calls++
            if (failOn != null && text.contains(failOn)) throw IllegalStateException("model failed")
            return floatArrayOf(text.length.toFloat(), 1f)
        }
    }

    private fun repo(dao: MemoryDao = MemoryDao(), engine: EmbeddingEngine = FakeEngine()) = EntryRepository(dao, engine)

    private fun file(vararg entries: String) =
        """{"format":"dairy-backup","version":1,"entries":[${entries.joinToString(",")}]}"""

    private fun e(text: String, at: Long, title: String = "", emotion: String = "JOY", intensity: Int = 3) =
        JSONObject().put("title", title).put("text", text).put("emotion", emotion)
            .put("intensity", intensity).put("createdAtMillis", at).toString()

    private data class Key(val title: String, val text: String, val stored: String, val intensity: Int, val createdAt: Long)

    private fun DiaryEntry.key() = Key(title, text, storedEmotion, emotionIntensity, createdAt)

    // ---- 1. Export has no embeddings ----

    @Test
    fun `exportBackup never writes embeddings`() = runTest {
        val r = repo()
        r.save("t", "some text", Emotion.CALM, 2, createdAt = 100L)
        val json = r.exportBackup()
        assertFalse(json.contains("embedding", ignoreCase = true))
        val entry = JSONObject(json).getJSONArray("entries").getJSONObject(0)
        assertEquals("CALM", entry.getString("emotion"))
        assertEquals(2, entry.getInt("intensity"))
        assertEquals(100L, entry.getLong("createdAtMillis"))
    }

    @Test
    fun `exportBackup of empty repo is a valid empty backup`() = runTest {
        val json = repo().exportBackup()
        assertEquals(0, JSONObject(json).getInt("entryCount"))
        assertTrue(DiaryBackup.decode(json).isEmpty())
    }

    @Test
    fun `exportBackup is sorted ascending`() = runTest {
        val r = repo()
        r.save("", "late", Emotion.JOY, 1, createdAt = 3000L)
        r.save("", "early", Emotion.JOY, 1, createdAt = 1000L)
        r.save("", "mid", Emotion.JOY, 1, createdAt = 2000L)
        assertEquals(listOf("early", "mid", "late"), DiaryBackup.decode(r.exportBackup()).map { it.text })
    }

    // ---- 4. Unknown emotion / raw intensity through the repository ----

    @Test
    fun `imported unknown emotion shows as UNKNOWN and re-exports verbatim`() = runTest {
        val r = repo()
        r.importBackup(file(e("future mood", 10L, emotion = "NOSTALGIA", intensity = 4)))
        val shown = r.observeAll().first().single()
        assertEquals(Emotion.UNKNOWN, shown.emotion)
        assertEquals("NOSTALGIA", shown.storedEmotion)
        val out = JSONObject(r.exportBackup()).getJSONArray("entries").getJSONObject(0)
        assertEquals("NOSTALGIA", out.getString("emotion"))
    }

    @Test
    fun `imported missing emotion is UNKNOWN and re-exports as empty`() = runTest {
        val r = repo()
        r.importBackup(file("""{"text":"no mood","createdAtMillis":5}"""))
        val shown = r.observeAll().first().single()
        assertEquals(Emotion.UNKNOWN, shown.emotion)
        assertEquals("", shown.storedEmotion)
        assertEquals(0, shown.emotionIntensity)
        val out = JSONObject(r.exportBackup()).getJSONArray("entries").getJSONObject(0)
        assertEquals("", out.getString("emotion"))
        assertEquals(0, out.getInt("intensity"))
    }

    @Test
    fun `out of range intensities are stored and re-exported raw`() = runTest {
        val r = repo()
        r.importBackup(file(e("a", 1L, intensity = 9), e("b", 2L, intensity = 0), e("c", 3L, intensity = -3)))
        assertEquals(listOf(9, 0, -3), DiaryBackup.decode(r.exportBackup()).map { it.emotionIntensity })
        assertEquals(setOf(9, 0, -3), r.observeAll().first().map { it.emotionIntensity }.toSet())
    }

    // ---- 5. Editing UNKNOWN keeps the original mood ----

    @Test
    fun `update with UNKNOWN keeps the original stored mood`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        r.importBackup(file(e("old text", 10L, emotion = "NOSTALGIA", intensity = 2)))
        val id = dao.rows.value.single().id
        r.update(id, "new title", "new text", Emotion.UNKNOWN, 4)
        val row = dao.rows.value.single()
        assertEquals("NOSTALGIA", row.emotion)
        assertEquals("new text", row.text)
        assertEquals("new title", row.title)
        assertEquals(4, row.emotionIntensity)
        assertEquals(10L, row.createdAt)
        assertEquals("NOSTALGIA", JSONObject(r.exportBackup()).getJSONArray("entries").getJSONObject(0).getString("emotion"))
    }

    @Test
    fun `update with a real emotion replaces the unknown mood`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        r.importBackup(file(e("x", 10L, emotion = "NOSTALGIA")))
        val id = dao.rows.value.single().id
        r.update(id, "", "x", Emotion.SADNESS, 3)
        assertEquals("SADNESS", dao.rows.value.single().emotion)
        val shown = r.observeAll().first().single()
        assertEquals(Emotion.SADNESS, shown.emotion)
        assertEquals("SADNESS", shown.storedEmotion)
    }

    @Test
    fun `update with a real emotion on a normal entry replaces it`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        val id = r.save("", "x", Emotion.JOY, 3, createdAt = 1L)
        r.update(id, "", "x", Emotion.FEAR, 5)
        assertEquals("FEAR", dao.rows.value.single().emotion)
    }

    // ---- 6. Invalid input via repository ----

    @Test
    fun `importBackup of invalid file throws InvalidBackupException and writes nothing`() = runTest {
        val dao = MemoryDao()
        val engine = FakeEngine()
        val r = repo(dao, engine)
        for (bad in listOf("nope", "[]", """{"format":"x","entries":[]}""", file(e("ok", 1L), """{"text":"","createdAtMillis":2}"""))) {
            try {
                r.importBackup(bad)
                fail("expected InvalidBackupException for $bad")
            } catch (ex: DiaryBackup.InvalidBackupException) {
                // expected
            }
        }
        assertEquals(0, dao.inserts)
        assertTrue(dao.rows.value.isEmpty())
    }

    // ---- 7. Duplicates ----

    @Test
    fun `importing the same file twice adds nothing the second time`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        val f = file(e("a", 1L), e("b", 2L), e("c", 3L))
        assertEquals(EntryRepository.ImportResult(3, 0), r.importBackup(f))
        assertEquals(EntryRepository.ImportResult(0, 3), r.importBackup(f))
        assertEquals(3, dao.rows.value.size)
    }

    @Test
    fun `duplicates inside the same file are skipped and counted`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        val result = r.importBackup(file(e("same", 7L), e("same", 7L, title = "other title", emotion = "FEAR"), e("same", 7L)))
        assertEquals(EntryRepository.ImportResult(1, 2), result)
        assertEquals(1, dao.rows.value.size)
    }

    @Test
    fun `duplicate key is createdAt plus text only`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        r.save("title A", "shared", Emotion.JOY, 3, createdAt = 50L)
        val result = r.importBackup(file(
            e("shared", 50L, title = "title B", emotion = "ANGER", intensity = 1), // dup
            e("shared", 51L),                                                    // different time
            e("Shared", 50L),                                                    // different text (case)
            e("shared ", 50L)                                                    // different text (space)
        ))
        assertEquals(EntryRepository.ImportResult(3, 1), result)
        assertEquals(4, dao.rows.value.size)
        assertEquals("title A", dao.rows.value.first { it.createdAt == 50L && it.text == "shared" }.title)
    }

    @Test
    fun `same text with same timestamp but different entries already in db are both kept on export`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao)
        r.save("", "one", Emotion.JOY, 1, createdAt = 9L)
        r.save("", "two", Emotion.JOY, 1, createdAt = 9L)
        val fresh = MemoryDao()
        assertEquals(EntryRepository.ImportResult(2, 0), repo(fresh).importBackup(r.exportBackup()))
    }

    @Test
    fun `import of empty entries reports zero zero`() = runTest {
        assertEquals(EntryRepository.ImportResult(0, 0), repo().importBackup(file()))
    }

    // ---- 8. All-or-nothing on embedding failure ----

    @Test
    fun `embedding failure on any entry writes nothing`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao, FakeEngine(failOn = "BOOM"))
        r.save("", "pre-existing", Emotion.JOY, 3, createdAt = 1L)
        val before = dao.rows.value
        try {
            r.importBackup(file(e("first fine", 10L), e("second fine", 11L), e("third BOOM", 12L), e("fourth", 13L)))
            fail("expected the embedding failure to propagate")
        } catch (ex: DiaryBackup.InvalidBackupException) {
            fail("embedding failure must not be reported as an invalid backup")
        } catch (ex: Exception) {
            // expected
        }
        assertEquals(before, dao.rows.value)
        assertEquals(1, dao.inserts)
    }

    @Test
    fun `embedding failure on the first entry writes nothing`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao, FakeEngine(failOn = "BOOM"))
        runCatching { r.importBackup(file(e("BOOM first", 10L), e("fine", 11L))) }
        assertTrue(dao.rows.value.isEmpty())
    }

    @Test
    fun `mixed new and duplicate entries are counted separately`() = runTest {
        val dao = MemoryDao()
        val r = repo(dao, FakeEngine(failOn = "BOOM"))
        r.importBackup(file(e("ok", 1L)))
        val res = r.importBackup(file(e("ok", 1L), e("new", 2L)))
        assertEquals(EntryRepository.ImportResult(1, 1), res)
    }

    @Test
    fun `imported rows get an embedding`() = runTest {
        val dao = MemoryDao()
        repo(dao).importBackup(file(e("hello", 1L)))
        assertTrue(dao.rows.value.single().embedding.isNotEmpty())
    }

    // ---- 9. Full repository round trip ----

    @Test
    fun `export from one repo then import into empty repo reproduces entries`() = runTest {
        val src = repo()
        src.save("Morning", "Coffee ☕ and \"thoughts\"\nsecond line \\ end", Emotion.CALM, 2, createdAt = 0L)
        src.save("", "same time A", Emotion.ANGER, 5, createdAt = 1_700_000_000_000L)
        src.save("t", "same time B", Emotion.NEUTRAL, 1, createdAt = 1_700_000_000_000L)
        src.save("t", "x".repeat(50_000), Emotion.SURPRISE, 4, createdAt = 1_800_000_000_000L)
        src.importBackup(file(e("future", 5L, emotion = "NOSTALGIA", intensity = 9)))

        val dst = repo()
        val res = dst.importBackup(src.exportBackup())
        assertEquals(EntryRepository.ImportResult(5, 0), res)

        val a = src.observeAll().first().map { it.key() }.sortedWith(compareBy({ it.createdAt }, { it.text }))
        val b = dst.observeAll().first().map { it.key() }.sortedWith(compareBy({ it.createdAt }, { it.text }))
        assertEquals(a, b)
        assertEquals(src.exportBackup().let { JSONObject(it).getJSONArray("entries").toString() },
            dst.exportBackup().let { JSONObject(it).getJSONArray("entries").toString() })
    }
}
