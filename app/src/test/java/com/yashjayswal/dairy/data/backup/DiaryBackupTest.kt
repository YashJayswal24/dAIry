package com.yashjayswal.dairy.data.backup

import com.yashjayswal.dairy.domain.model.DiaryEntry
import com.yashjayswal.dairy.domain.model.Emotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.ZoneOffset

class DiaryBackupTest {

    @Test
    fun `encode then decode keeps every exported field`() {
        val entries = listOf(
            DiaryEntry(id = 7, title = "Trip", text = "Seoul \"rain\"\nline 2", emotion = Emotion.CALM, emotionIntensity = 2, createdAt = 1_700_000_000_000),
            DiaryEntry(id = 3, title = "", text = "ünïcödé 😀", emotion = Emotion.JOY, emotionIntensity = 5, createdAt = 1_600_000_000_000)
        )

        val decoded = DiaryBackup.decode(DiaryBackup.encode(entries, zone = ZoneOffset.ofHours(9)))

        assertEquals(
            listOf(
                DiaryBackup.Entry("", "ünïcödé 😀", "JOY", 5, 1_600_000_000_000),
                DiaryBackup.Entry("Trip", "Seoul \"rain\"\nline 2", "CALM", 2, 1_700_000_000_000)
            ),
            decoded
        )
    }

    @Test
    fun `encode writes the format header and a readable date`() {
        val json = DiaryBackup.encode(
            listOf(DiaryEntry(text = "x", emotion = Emotion.JOY, emotionIntensity = 1, createdAt = 0)),
            exportedAt = 0,
            zone = ZoneOffset.ofHours(9)
        )
        val root = org.json.JSONObject(json)
        assertEquals("dairy-backup", root.getString("format"))
        assertEquals(1, root.getInt("version"))
        assertEquals("1970-01-01T09:00:00+09:00", root.getJSONArray("entries").getJSONObject(0).getString("createdAt"))
    }

    @Test
    fun `a newer backup version imports with unknown fields ignored and odd values kept as-is`() {
        val json = """
            {"format":"dairy-backup","version":7,"photos":[],"entries":[
              {"text":"hi","emotion":"NOSTALGIA","intensity":9,"createdAtMillis":5,"tags":["x"]}
            ]}
        """
        assertEquals(listOf(DiaryBackup.Entry("", "hi", "NOSTALGIA", 9, 5)), DiaryBackup.decode(json))
    }

    @Test
    fun `rejects files that are not dAIry backups`() {
        assertThrows(DiaryBackup.InvalidBackupException::class.java) { DiaryBackup.decode("not json") }
        assertThrows(DiaryBackup.InvalidBackupException::class.java) { DiaryBackup.decode("""{"entries":[]}""") }
        assertThrows(DiaryBackup.InvalidBackupException::class.java) {
            DiaryBackup.decode("""{"format":"dairy-backup","entries":[{"text":"no date"}]}""")
        }
    }
}
