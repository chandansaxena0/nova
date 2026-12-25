package com.nova.assistant

/**
 * Splits spoken replies, live transcripts, or autopilot step updates into short
 * single-line phrases so the Nova overlay NEVER stacks 4–5 lines on screen.
 * Each line appears cleanly, stays long enough to read, then rolls out before the next line enters.
 */
object SingleLineSubtitleSplitter {

    data class SubtitleChunk(
        val text: String,
        val durationMs: Long
    )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val SENTENCE_SPLIT_REGEX = Regex("(?<=[.!?।\\n])\\s+")
    private val MARKDOWN_NOISE_REGEX = Regex("[*`_#~]+")

    fun splitIntoLines(rawText: String, maxCharsPerLine: Int = 36): List<SubtitleChunk> {
        val cleaned = rawText
            .replace(MARKDOWN_NOISE_REGEX, "")
            .replace("\r\n", "\n")
            .replace("\n", ". ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (cleaned.isEmpty()) return emptyList()

        val limit = maxCharsPerLine.coerceIn(18, 56)
        val sentences = cleaned.split(SENTENCE_SPLIT_REGEX)
            .map { it.trim().trimEnd('.') }
            .filter { it.isNotEmpty() }

        val lines = mutableListOf<String>()
        for (sentence in sentences) {
            if (sentence.length <= limit) {
                lines.add(sentence)
                continue
            }
            val words = sentence.split(" ").filter { it.isNotBlank() }
            val current = StringBuilder()
            for (word in words) {
                if (current.isEmpty()) {
                    if (word.length > limit) {
                        lines.add(word.take(limit - 1) + "…")
                    } else {
                        current.append(word)
                    }
                } else if (current.length + 1 + word.length <= limit) {
                    current.append(' ').append(word)
                } else {
                    lines.add(current.toString())
                    current.setLength(0)
                    if (word.length > limit) {
                        lines.add(word.take(limit - 1) + "…")
                    } else {
                        current.append(word)
                    }
                }
            }
            if (current.isNotEmpty()) {
                lines.add(current.toString())
            }
        }

        return lines.map { line ->
            val wordCount = line.split(" ").count { it.isNotBlank() }.coerceAtLeast(1)
            val duration = (1200L + wordCount * 220L).coerceIn(1500L, 2400L)
            SubtitleChunk(text = line, durationMs = duration)
        }
    }
}
