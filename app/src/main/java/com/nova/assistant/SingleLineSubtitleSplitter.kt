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
    private val INTERNAL_DEBUG_REGEX = Regex(
        """^(?:autopilot\s+update|task\s+update|thinking(?:\.{3}|…)?|planning(?:\.{3}|…)?|checking(?:\.{3}|…)?|resuming(?:\.{3}|…)?|waiting\s+input|paused|idle|stopped\s+by\s+user|stuck\s+recovery|dual\s+app\s+chooser|vision\s+fallback|voice\s+course-correction|tap\s+n\d+\.{0,3}|tap\s+node\.{0,3}|tap\s+screen\.{0,3}|type\s+text\.{0,3}|scrolling\.{0,3}|opening\s+app\.{0,3}|fixed:.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val DEBUG_PREFIX_REGEX = Regex("""^(?:thinking|processing)\s*:\s*""", RegexOption.IGNORE_CASE)

    /**
     * Filters out noisy internal debug labels ("Autopilot Update", "Thinking...", "Tap n4...", "Fixed: ...")
     * and strips markdown noise so only clean, human-readable 1-line subtitles reach the user.
     */
    fun sanitizeSubtitleLine(raw: String): String? {
        var clean = raw
            .replace(MARKDOWN_NOISE_REGEX, "")
            .replace("\r\n", " ")
            .replace("\n", " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (clean.isEmpty()) return null
        clean = DEBUG_PREFIX_REGEX.replace(clean, "").trim()
        if (clean.isEmpty()) return null
        if (INTERNAL_DEBUG_REGEX.matches(clean)) return null
        return clean
    }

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
