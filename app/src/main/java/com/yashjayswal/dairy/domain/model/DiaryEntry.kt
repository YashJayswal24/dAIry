package com.yashjayswal.dairy.domain.model

data class DiaryEntry(
    val id: Long = 0,
    val title: String = "",
    val text: String,
    val emotion: Emotion,
    val emotionIntensity: Int, // 1..5
    val createdAt: Long,
    val embedding: FloatArray? = null,
    // The mood exactly as stored. Differs from emotion.name only when
    // emotion is UNKNOWN (e.g. a backup from a newer app said "NOSTALGIA"):
    // it is kept so nothing is lost and re-export writes it back unchanged.
    val storedEmotion: String = emotion.name
)

enum class Emotion {
    JOY, SADNESS, ANGER, FEAR, SURPRISE, CALM, NEUTRAL,

    // Placeholder for a stored mood this app version doesn't know. Never
    // offered in the picker; see DiaryEntry.storedEmotion.
    UNKNOWN;

    companion object {
        val selectable: List<Emotion> = entries - UNKNOWN

        fun fromStored(name: String): Emotion =
            entries.firstOrNull { it != UNKNOWN && it.name == name } ?: UNKNOWN
    }
}
