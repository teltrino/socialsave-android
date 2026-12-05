package com.sahab.downloader

internal enum class VideoSizing(val label: String, val shortLabel: String = label) {
    FIT("Fit"),
    CROP("Crop to fill", "Crop"),
    STRETCH("Stretch to screen", "Stretch"),
    WIDESCREEN("16:9"),
    STANDARD("4:3"),
    ULTRAWIDE("19:6"),
    CENTER("Original size", "Original");

    fun scale(viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int, sourceWidth: Int, sourceHeight: Int): Pair<Float, Float> {
        if (minOf(viewWidth, viewHeight, videoWidth, videoHeight) <= 0) return 1f to 1f
        val wide = viewWidth.toFloat() / videoWidth
        val tall = viewHeight.toFloat() / videoHeight
        return when (this) {
            FIT -> 1f to 1f
            CROP -> maxOf(wide, tall).let { it to it }
            STRETCH -> wide to tall
            WIDESCREEN -> aspect(16f / 9, viewWidth, viewHeight, videoWidth, videoHeight)
            STANDARD -> aspect(4f / 3, viewWidth, viewHeight, videoWidth, videoHeight)
            ULTRAWIDE -> aspect(19f / 6, viewWidth, viewHeight, videoWidth, videoHeight)
            CENTER -> if (sourceWidth > 0 && sourceHeight > 0) {
                sourceWidth.toFloat() / videoWidth to sourceHeight.toFloat() / videoHeight
            } else 1f to 1f
        }
    }

    private fun aspect(ratio: Float, viewWidth: Int, viewHeight: Int, videoWidth: Int, videoHeight: Int): Pair<Float, Float> {
        val width = minOf(viewWidth.toFloat(), viewHeight * ratio)
        return width / videoWidth to width / ratio / videoHeight
    }
}

internal fun videoTimeInputMillis(input: String): Int? {
    val fields = input.trim().split(':')
    if (fields.size > 3) return null
    var seconds = 0L
    for ((index, field) in fields.withIndex()) {
        if (field.isEmpty() || field.any { it !in '0'..'9' }) return null
        val part = field.toIntOrNull() ?: return null
        if (index > 0 && part >= 60) return null
        seconds = seconds * 60 + part
        if (seconds > Int.MAX_VALUE / 1_000L) return null
    }
    return (seconds * 1_000).toInt()
}
