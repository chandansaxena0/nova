package com.nova.assistant

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan

/**
 * Lightweight, zero-dependency Markdown segmenter & Android Spannable renderer for Nova v17.0.
 * Splits fenced code blocks cleanly from prose so ChatThreadAdapter can render code cards
 * with a 1-tap Copy Code button while keeping inline **bold**, *italic*, `code`, and bullets crisp.
 */
object MarkdownFormatter {

    sealed class MdSegment {
        data class Prose(val text: String) : MdSegment()
        data class CodeBlock(val language: String, val code: String) : MdSegment()
    }

    private val FENCE_REGEX = Regex("```([a-zA-Z0-9_+.-]*)\\s*\\n([\\s\\S]*?)```")

    /** Pure JVM-testable splitter separating prose and fenced code blocks. */
    fun splitSegments(raw: String): List<MdSegment> {
        if (raw.isEmpty()) return emptyList()
        val out = ArrayList<MdSegment>()
        var cursor = 0
        for (m in FENCE_REGEX.findAll(raw)) {
            if (m.range.first > cursor) {
                val before = raw.substring(cursor, m.range.first).trim()
                if (before.isNotEmpty()) out.add(MdSegment.Prose(before))
            }
            val lang = m.groupValues[1].trim().ifEmpty { "code" }
            val code = m.groupValues[2].trimEnd()
            if (code.isNotEmpty()) out.add(MdSegment.CodeBlock(lang, code))
            cursor = m.range.last + 1
        }
        if (cursor < raw.length) {
            val tail = raw.substring(cursor).trim()
            if (tail.isNotEmpty()) out.add(MdSegment.Prose(tail))
        }
        return if (out.isEmpty()) listOf(MdSegment.Prose(raw)) else out
    }

    /** Strips markdown syntax for clean TTS speech playback. */
    fun stripForSpeech(raw: String): String {
        return raw
            .replace(FENCE_REGEX) { "Code block in ${it.groupValues[1].ifEmpty { "text" }}." }
            .replace(Regex("`([^`]+)`"), "$1")
            .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
            .replace(Regex("\\*([^*]+)\\*"), "$1")
            .replace(Regex("(?m)^#{1,6}\\s+"), "")
            .replace(Regex("(?m)^[-*]\\s+"), "")
            .trim()
    }

    /** Formats prose with bold, italic, inline monospace code, headings, and clean bullets. */
    fun formatProse(raw: String, inlineCodeBgColor: Int): CharSequence {
        val sb = SpannableStringBuilder()
        val lines = raw.lines()
        lines.forEachIndexed { idx, line ->
            val trimmed = line.trimStart()
            var working = line
            var isHeading = false
            when {
                trimmed.startsWith("### ") -> {
                    working = trimmed.removePrefix("### ")
                    isHeading = true
                }
                trimmed.startsWith("## ") -> {
                    working = trimmed.removePrefix("## ")
                    isHeading = true
                }
                trimmed.startsWith("# ") -> {
                    working = trimmed.removePrefix("# ")
                    isHeading = true
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    working = "• " + trimmed.substring(2)
                }
            }
            val lineStart = sb.length
            appendInlineFormatted(sb, working, inlineCodeBgColor)
            if (isHeading && sb.length > lineStart) {
                sb.setSpan(StyleSpan(Typeface.BOLD), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(RelativeSizeSpan(1.08f), lineStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (idx < lines.lastIndex) sb.append('\n')
        }
        return sb
    }

    private fun appendInlineFormatted(sb: SpannableStringBuilder, text: String, inlineCodeBgColor: Int) {
        var i = 0
        val n = text.length
        while (i < n) {
            // Inline code: `code`
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    val start = sb.length
                    sb.append(text.substring(i + 1, end))
                    val stop = sb.length
                    sb.setSpan(TypefaceSpan("monospace"), start, stop, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(BackgroundColorSpan(inlineCodeBgColor), start, stop, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }
            // Bold: **text**
            if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    val start = sb.length
                    sb.append(text.substring(i + 2, end))
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            // Italic: *text*
            if (text[i] == '*' && (i + 1 < n && text[i + 1] != ' ')) {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    val start = sb.length
                    sb.append(text.substring(i + 1, end))
                    sb.setSpan(StyleSpan(Typeface.ITALIC), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 1
                    continue
                }
            }
            sb.append(text[i])
            i++
        }
    }
}
