package com.sahab.downloader

import java.io.ByteArrayOutputStream
import java.io.InputStream

internal data class VideoCaption(val start: Long, val end: Long, val text: String)

internal object SubRip {
    private val timing = Regex("(\\d{1,4}:\\d{2}:\\d{2}[,.]\\d{3})\\s*-->\\s*(\\d{1,4}:\\d{2}:\\d{2}[,.]\\d{3})(?:\\s.*)?")
    private val blankLine = Regex("\n[ \\t]*\n+")
    private val formatting = Regex("</?(?:b|i|u|font)(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private const val BYTE_LIMIT = 1024 * 1024

    fun read(source: InputStream): List<VideoCaption> {
        val output = ByteArrayOutputStream()
        source.use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                require(output.size() + count <= BYTE_LIMIT) { "Subtitle file is too large" }
                output.write(buffer, 0, count)
            }
        }
        return parse(output.toString(Charsets.UTF_8.name()))
    }

    fun parse(text: String): List<VideoCaption> = blankLine.splitToSequence(text.trimStart('\uFEFF').replace("\r\n", "\n").replace('\r', '\n'))
        .mapNotNull { block ->
            val lines = block.lines()
            val marker = if (lines.firstOrNull()?.trim()?.toIntOrNull() == null) 0 else 1
            val match = lines.getOrNull(marker)?.trim()?.let(timing::matchEntire) ?: return@mapNotNull null
            val start = millis(match.groupValues[1]) ?: return@mapNotNull null
            val end = millis(match.groupValues[2]) ?: return@mapNotNull null
            val caption = lines.drop(marker + 1).joinToString("\n").replace(formatting, "").trim().take(2000)
            if (end <= start || caption.isEmpty()) null else VideoCaption(start, end, caption)
        }.sortedBy(VideoCaption::start).toList()

    private fun millis(value: String): Long? {
        val fields = value.split(':', ',', '.')
        val minutes = fields[1].toInt()
        val seconds = fields[2].toInt()
        if (minutes >= 60 || seconds >= 60) return null
        return ((fields[0].toLong() * 60 + minutes) * 60 + seconds) * 1000 + fields[3].toInt()
    }
}
