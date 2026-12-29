package com.yashjayswal.dairy.ui.common

import com.yashjayswal.dairy.domain.model.Emotion

fun Emotion.label(): String = name.lowercase().replaceFirstChar(Char::uppercase)

// Stored intensity is kept as given (see DiaryBackup); only the screen
// clamps it to the 1-5 scale. 0 means "missing".
fun intensityLabel(intensity: Int): String =
    if (intensity <= 0) "–" else "${intensity.coerceIn(1, 5)}/5"

fun Emotion.emoji(): String = when (this) {
    Emotion.JOY -> "😊"
    Emotion.SADNESS -> "😢"
    Emotion.ANGER -> "😠"
    Emotion.FEAR -> "😨"
    Emotion.SURPRISE -> "😲"
    Emotion.CALM -> "😌"
    Emotion.NEUTRAL -> "😐"
    Emotion.UNKNOWN -> "❓"
}
