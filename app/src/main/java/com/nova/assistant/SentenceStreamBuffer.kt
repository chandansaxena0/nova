package com.nova.assistant

/**
 * Pure-Kotlin incremental sentence splitter for True Two-Way Streaming TTS.
 * Emits complete spoken sentences as soon as SSE chunks form natural boundaries,
 * avoiding awkward splits on decimals (3.14), abbreviations (Dr., Mr., Rs.), or bullets (1.).
 */
class SentenceStreamBuffer(
    private val minSentenceChars: Int = 18,
    private val maxBufferChars: Int = 220,
    private val onSentence: (String) -> Unit
) {
    private val buf = StringBuilder()
    private val full = StringBuilder()

    companion object {
        private val ABBREVS = setOf("dr", "mr", "mrs", "ms", "prof", "rs", "no", "st", "etc", "vs", "e.g", "i.e")

        fun cleanForVoice(raw: String): String =
            raw.replace("**", "").replace("##", "").replace("`", "").replace("* ", "")
    }

    fun append(rawDelta: String) {
        if (rawDelta.isEmpty()) return
        val cleaned = cleanForVoice(rawDelta)
        buf.append(cleaned)
        full.append(cleaned)
        drainCompleteSentences()
    }

    fun flush(): String {
        val rem = buf.toString().trim()
        buf.setLength(0)
        if (rem.isNotEmpty()) {
            onSentence(rem)
        }
        return full.toString().trim()
    }

    fun fullText(): String = full.toString().trim()

    private fun drainCompleteSentences() {
        while (true) {
            val idx = findSplitIndex()
            if (idx < 0) break
            val sentence = buf.substring(0, idx + 1).trim()
            buf.delete(0, idx + 1)
            while (buf.isNotEmpty() && buf[0].isWhitespace()) buf.deleteCharAt(0)
            if (sentence.isNotEmpty()) {
                onSentence(sentence)
            }
        }
    }

    private fun findSplitIndex(): Int {
        val len = buf.length
        for (i in 0 until len) {
            val ch = buf[i]
            if (ch == '\n') {
                if (i >= minSentenceChars || buf.substring(0, i).trim().length >= 8) return i
                continue
            }
            if (ch == '।' || ch == '!' || ch == '?') {
                if (i + 1 >= len || buf[i + 1].isWhitespace()) {
                    if (i + 1 >= minSentenceChars) return i
                }
                continue
            }
            if (ch == '.') {
                val atEndOrSpace = i + 1 < len && buf[i + 1].isWhitespace()
                if (!atEndOrSpace) continue
                // Guard against decimals (3.14) and numeric bullets (1. )
                if (i > 0 && buf[i - 1].isDigit()) {
                    val onlyDigitsBefore = (i == 1 || buf[i - 2].isWhitespace())
                    if (onlyDigitsBefore || (i + 1 < len && buf[i + 1].isDigit())) continue
                }
                // Guard against common abbreviations (Dr., Mr., Rs.)
                var start = i - 1
                while (start >= 0 && (buf[start].isLetter() || buf[start] == '.')) start--
                val wordBefore = buf.substring(start + 1, i).lowercase()
                if (wordBefore in ABBREVS) continue
                if (i + 1 >= minSentenceChars) return i
            }
        }
        if (len >= maxBufferChars) {
            val commaOrSpace = buf.lastIndexOf(',', len - 1).takeIf { it >= minSentenceChars }
                ?: buf.lastIndexOf(' ', len - 1).takeIf { it >= minSentenceChars }
            if (commaOrSpace != null) return commaOrSpace
        }
        return -1
    }
}
