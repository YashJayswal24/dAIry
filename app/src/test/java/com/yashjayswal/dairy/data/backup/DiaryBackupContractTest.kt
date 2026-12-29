package com.yashjayswal.dairy.data.backup

import com.yashjayswal.dairy.domain.model.DiaryEntry
import com.yashjayswal.dairy.domain.model.Emotion
import com.yashjayswal.dairy.ui.common.intensityLabel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class DiaryBackupContractTest {

    private fun entry(
        text: String,
        createdAt: Long,
        title: String = "",
        emotion: Emotion = Emotion.JOY,
        intensity: Int = 3,
        stored: String = emotion.name
    ) = DiaryEntry(
        id = 0,
        title = title,
        text = text,
        emotion = emotion,
        emotionIntensity = intensity,
        createdAt = createdAt,
        embedding = floatArrayOf(0.25f, -1f),
        storedEmotion = stored
    )

    private fun roundTrip(vararg entries: DiaryEntry) = DiaryBackup.decode(DiaryBackup.encode(entries.toList()))

    private fun assertInvalid(json: String) {
        try {
            DiaryBackup.decode(json)
            fail("expected InvalidBackupException for: $json")
        } catch (e: DiaryBackup.InvalidBackupException) {
            // expected
        } catch (e: Throwable) {
            fail("expected InvalidBackupException but got ${e::class.java.name}: ${e.message}")
        }
    }

    private fun wrap(vararg entries: String) =
        """{"format":"dairy-backup","version":1,"entries":[${entries.joinToString(",")}]}"""

    // ---- 1. Format ----

    @Test
    fun `encoded root has format version exportedAt entryCount entries`() {
        val json = JSONObject(DiaryBackup.encode(listOf(entry("a", 1000L)), exportedAt = 5000L, zone = ZoneOffset.UTC))
        assertEquals("dairy-backup", json.getString("format"))
        assertEquals(1, json.get("version"))
        assertTrue(json.has("exportedAt"))
        assertEquals(1, json.getInt("entryCount"))
        assertEquals(1, json.getJSONArray("entries").length())
    }

    @Test
    fun `entryCount matches entries length for empty and many`() {
        for (n in listOf(0, 1, 7)) {
            val list = (0 until n).map { entry("t$it", it * 1000L) }
            val json = JSONObject(DiaryBackup.encode(list))
            assertEquals(n, json.getInt("entryCount"))
            assertEquals(n, json.getJSONArray("entries").length())
        }
    }

    @Test
    fun `each entry has required fields and no embedding`() {
        val json = JSONObject(DiaryBackup.encode(listOf(entry("hello", 123456L, title = "T"))))
        val e = json.getJSONArray("entries").getJSONObject(0)
        for (k in listOf("title", "text", "emotion", "intensity", "createdAtMillis", "createdAt")) {
            assertTrue("missing $k", e.has(k))
        }
        assertFalse(e.keys().asSequence().any { it.contains("embed", ignoreCase = true) })
        assertFalse(DiaryBackup.encode(listOf(entry("x", 1L))).contains("embedding", ignoreCase = true))
    }

    @Test
    fun `createdAt is ISO-8601 with offset and matches millis`() {
        val millis = 1_700_000_000_123L
        val zone = ZoneId.of("Asia/Kolkata")
        val e = JSONObject(DiaryBackup.encode(listOf(entry("x", millis)), zone = zone))
            .getJSONArray("entries").getJSONObject(0)
        val parsed = OffsetDateTime.parse(e.getString("createdAt"))
        assertEquals(millis / 1000, parsed.toInstant().epochSecond)
        assertEquals(ZoneOffset.ofHoursMinutes(5, 30), parsed.offset)
        assertEquals(millis, e.getLong("createdAtMillis"))
    }

    @Test
    fun `exportedAt is ISO-8601 parseable`() {
        val json = JSONObject(DiaryBackup.encode(emptyList(), exportedAt = 86_400_000L, zone = ZoneOffset.UTC))
        val parsed = OffsetDateTime.parse(json.getString("exportedAt"))
        assertEquals(86_400L, parsed.toInstant().epochSecond)
    }

    @Test
    fun `entries are sorted by date ascending regardless of input order`() {
        val input = listOf(entry("c", 3000L), entry("a", 1000L), entry("b", 2000L))
        val arr = JSONObject(DiaryBackup.encode(input)).getJSONArray("entries")
        val millis = (0 until arr.length()).map { arr.getJSONObject(it).getLong("createdAtMillis") }
        assertEquals(listOf(1000L, 2000L, 3000L), millis)
        assertEquals(listOf("a", "b", "c"), DiaryBackup.decode(DiaryBackup.encode(input)).map { it.text })
    }

    // ---- 2. Lossless round trip ----

    @Test
    fun `round trip preserves tricky unicode text and title`() {
        val text = "Line1\nLine2\r\n\ttab \"quoted\" back\\slash / slash 😀👨‍👩‍👧 नमस्ते 日本語 \u0000 \u2028 </script>"
        val title = "Title with \"quotes\" and \\ and emoji 🎉"
        val out = roundTrip(entry(text, 42L, title = title)).single()
        assertEquals(text, out.text)
        assertEquals(title, out.title)
    }

    @Test
    fun `round trip preserves very long text`() {
        val text = buildString { repeat(200_000) { append(('a' + it % 26)) ; if (it % 1000 == 0) append("\n😀") } }
        assertEquals(text, roundTrip(entry(text, 1L)).single().text)
    }

    @Test
    fun `round trip preserves createdAt zero and large values`() {
        val out = roundTrip(entry("zero", 0L), entry("big", Long.MAX_VALUE / 2), entry("max", 253_402_300_799_999L))
        assertEquals(setOf(0L, Long.MAX_VALUE / 2, 253_402_300_799_999L), out.map { it.createdAt }.toSet())
    }

    @Test
    fun `round trip keeps entries with identical timestamps`() {
        val out = roundTrip(entry("one", 5L), entry("two", 5L), entry("three", 5L))
        assertEquals(3, out.size)
        assertEquals(setOf("one", "two", "three"), out.map { it.text }.toSet())
        assertTrue(out.all { it.createdAt == 5L })
    }

    @Test
    fun `round trip preserves all emotions and intensities`() {
        val input = Emotion.selectable.mapIndexed { i, e -> entry("e$i", i.toLong(), emotion = e, intensity = i % 5 + 1) }
        val out = DiaryBackup.decode(DiaryBackup.encode(input))
        assertEquals(input.map { it.emotion.name }, out.map { it.emotion })
        assertEquals(input.map { it.emotionIntensity }, out.map { it.emotionIntensity })
    }

    @Test
    fun `round trip preserves empty title`() {
        assertEquals("", roundTrip(entry("x", 1L, title = "")).single().title)
    }

    // ---- 3. Compatibility ----

    @Test
    fun `decode accepts any version number`() {
        for (v in listOf("0", "1", "2", "99", "-1", "1.5")) {
            val json = """{"format":"dairy-backup","version":$v,"entries":[{"text":"x","createdAtMillis":1}]}"""
            assertEquals("version $v", 1, DiaryBackup.decode(json).size)
        }
    }

    @Test
    fun `decode accepts missing version`() {
        assertEquals(1, DiaryBackup.decode("""{"format":"dairy-backup","entries":[{"text":"x","createdAtMillis":1}]}""").size)
    }

    @Test
    fun `decode ignores unknown root and entry fields`() {
        val json = """{"format":"dairy-backup","version":7,"futureRoot":{"a":[1,2]},"entryCount":999,
            "entries":[{"text":"x","createdAtMillis":1,"photo":"base64...","tags":["a"],"embedding":[0.1,0.2]}]}"""
        val e = DiaryBackup.decode(json).single()
        assertEquals("x", e.text)
        assertEquals(1L, e.createdAt)
    }

    @Test
    fun `decode applies defaults for missing optional fields`() {
        val e = DiaryBackup.decode(wrap("""{"text":"only text","createdAtMillis":10}""")).single()
        assertEquals("", e.title)
        assertEquals("", e.emotion)
        assertEquals(0, e.emotionIntensity)
        assertEquals(10L, e.createdAt)
    }

    @Test
    fun `decode does not require entryCount or exportedAt or human createdAt`() {
        val e = DiaryBackup.decode("""{"format":"dairy-backup","entries":[{"text":"t","createdAtMillis":0}]}""").single()
        assertEquals(0L, e.createdAt)
    }

    @Test
    fun `decode uses createdAtMillis not human createdAt`() {
        val e = DiaryBackup.decode(wrap("""{"text":"t","createdAtMillis":1000,"createdAt":"1999-01-01T00:00:00Z"}""")).single()
        assertEquals(1000L, e.createdAt)
    }

    @Test
    fun `decode of empty entries array returns empty list`() {
        assertTrue(DiaryBackup.decode(wrap()).isEmpty())
    }

    // ---- 4. Never guess ----

    @Test
    fun `unknown emotion is kept verbatim through decode and re-encode`() {
        val decoded = DiaryBackup.decode(wrap("""{"text":"t","createdAtMillis":1,"emotion":"NOSTALGIA","intensity":4}""")).single()
        assertEquals("NOSTALGIA", decoded.emotion)
        val reEncoded = DiaryBackup.encode(listOf(entry("t", 1L, emotion = Emotion.UNKNOWN, intensity = 4, stored = decoded.emotion)))
        val e = JSONObject(reEncoded).getJSONArray("entries").getJSONObject(0)
        assertEquals("NOSTALGIA", e.getString("emotion"))
    }

    @Test
    fun `odd emotion strings are not normalised`() {
        for (s in listOf("joy", " JOY", "Joy", "UNKNOWN", "😀", "")) {
            val e = DiaryBackup.decode(wrap(JSONObject().put("text", "t").put("createdAtMillis", 1).put("emotion", s).toString())).single()
            assertEquals(s, e.emotion)
        }
    }

    @Test
    fun `fromStored maps unknown strings to UNKNOWN and known exactly`() {
        assertEquals(Emotion.UNKNOWN, Emotion.fromStored("NOSTALGIA"))
        assertEquals(Emotion.UNKNOWN, Emotion.fromStored(""))
        assertEquals(Emotion.UNKNOWN, Emotion.fromStored("joy"))
        assertEquals(Emotion.UNKNOWN, Emotion.fromStored("UNKNOWN"))
        for (e in Emotion.selectable) assertEquals(e, Emotion.fromStored(e.name))
    }

    @Test
    fun `UNKNOWN is never selectable`() {
        assertFalse(Emotion.UNKNOWN in Emotion.selectable)
        assertEquals(Emotion.entries.size - 1, Emotion.selectable.size)
    }

    @Test
    fun `out of range intensities are kept raw through round trip`() {
        for (i in listOf(9, 0, -3, 6, 1000, Int.MAX_VALUE, Int.MIN_VALUE)) {
            val decoded = DiaryBackup.decode(wrap("""{"text":"t","createdAtMillis":1,"emotion":"JOY","intensity":$i}""")).single()
            assertEquals(i, decoded.emotionIntensity)
            val reEncoded = JSONObject(DiaryBackup.encode(listOf(entry("t", 1L, intensity = decoded.emotionIntensity))))
            assertEquals(i, reEncoded.getJSONArray("entries").getJSONObject(0).getInt("intensity"))
        }
    }

    @Test
    fun `intensityLabel clamps only for display`() {
        assertEquals("–", intensityLabel(0))
        assertEquals("–", intensityLabel(-3))
        assertEquals("–", intensityLabel(Int.MIN_VALUE))
        assertEquals("1/5", intensityLabel(1))
        assertEquals("3/5", intensityLabel(3))
        assertEquals("5/5", intensityLabel(5))
        assertEquals("5/5", intensityLabel(9))
        assertEquals("5/5", intensityLabel(Int.MAX_VALUE))
    }

    // ---- 6. Invalid input ----

    @Test
    fun `non JSON is invalid`() {
        for (s in listOf("", "   ", "not json", "{", "{\"format\":", "null", "42", "\"dairy-backup\"")) assertInvalid(s)
    }

    @Test
    fun `JSON array at root is invalid`() {
        assertInvalid("""[{"text":"t","createdAtMillis":1}]""")
        assertInvalid("[]")
    }

    @Test
    fun `wrong or missing format is invalid`() {
        assertInvalid("""{"version":1,"entries":[]}""")
        assertInvalid("""{"format":"other-app","version":1,"entries":[]}""")
        assertInvalid("""{"format":"DAIRY-BACKUP","version":1,"entries":[]}""")
        assertInvalid("""{"format":null,"version":1,"entries":[]}""")
        assertInvalid("""{"format":1,"version":1,"entries":[]}""")
    }

    @Test
    fun `missing or non array entries is invalid`() {
        assertInvalid("""{"format":"dairy-backup","version":1}""")
        assertInvalid("""{"format":"dairy-backup","version":1,"entries":null}""")
        assertInvalid("""{"format":"dairy-backup","version":1,"entries":{}}""")
        assertInvalid("""{"format":"dairy-backup","version":1,"entries":"[]"}""")
    }

    @Test
    fun `entry that is not an object is invalid`() {
        assertInvalid(wrap("1"))
        assertInvalid(wrap("\"text\""))
        assertInvalid(wrap("null"))
        assertInvalid(wrap("[]"))
        assertInvalid(wrap("""{"text":"ok","createdAtMillis":1}""", "42"))
    }

    @Test
    fun `blank or missing text is invalid`() {
        assertInvalid(wrap("""{"createdAtMillis":1}"""))
        assertInvalid(wrap("""{"text":"","createdAtMillis":1}"""))
        assertInvalid(wrap("""{"text":"   \n\t ","createdAtMillis":1}"""))
        assertInvalid(wrap("""{"text":null,"createdAtMillis":1}"""))
    }

    @Test
    fun `missing or negative or non numeric createdAtMillis is invalid`() {
        assertInvalid(wrap("""{"text":"t"}"""))
        assertInvalid(wrap("""{"text":"t","createdAtMillis":-1}"""))
        assertInvalid(wrap("""{"text":"t","createdAtMillis":null}"""))
        assertInvalid(wrap("""{"text":"t","createdAtMillis":"yesterday"}"""))
    }

    @Test
    fun `one bad entry among good ones rejects the whole file`() {
        assertInvalid(wrap(
            """{"text":"good","createdAtMillis":1}""",
            """{"text":"","createdAtMillis":2}""",
            """{"text":"good2","createdAtMillis":3}"""
        ))
    }

    @Test
    fun `decode of a real export with many entries is stable`() {
        val input = (1..50).map { entry("entry $it\nline", it * 86_400_000L, title = "t$it", emotion = Emotion.selectable[it % Emotion.selectable.size], intensity = it % 7 - 1) }
        val once = DiaryBackup.decode(DiaryBackup.encode(input))
        val twice = DiaryBackup.decode(DiaryBackup.encode(once.map { entry(it.text, it.createdAt, it.title, Emotion.fromStored(it.emotion), it.emotionIntensity, it.emotion) }))
        assertEquals(once, twice)
        assertEquals(50, JSONArray(JSONObject(DiaryBackup.encode(input)).getJSONArray("entries").toString()).length())
    }
}
