package com.nova.assistant

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Research Agent engine:
 * - Uses Gemini + Google Search Grounding (returning verified source links) as primary engine.
 * - Falls back to public Wikipedia REST Summary + DuckDuckGo Instant Answer API with links
 *   when grounding isn't available, clearly distinguishing verified facts vs uncertain details.
 */
object WebResearchHelper {

    fun research(context: Context, rawQuery: String): String {
        val cleanQuery = HinglishConverter.toHinglish(rawQuery)
            .replace(Regex("\\b(research|web search|search online|internet par|latest news|fact check|batao|karo)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ").trim()
            .ifEmpty { rawQuery.trim() }

        if (!PhoneInfoHelper.isOnline(context)) {
            return "Internet band hai. Web research aur current news ke liye internet ON karo."
        }

        val lowerQ = cleanQuery.lowercase(Locale.ROOT)
        if (lowerQ.contains("news") || lowerQ.contains("headline") || lowerQ.contains("khabar") || lowerQ.contains("samachar")) {
            fetchDailyNewsBulletin(context, cleanQuery)?.let { return it }
        }

        val today = SimpleDateFormat("dd MMMM yyyy", Locale.ENGLISH).format(Date())
        val sys = """
You are Nova's Research Agent. Today is $today.
Use Google Search to verify information across reliable sources.
Summarize clearly in 3 to 5 concise sentences (Roman Hinglish or English, NO markdown stars/hashtags).
Explicitly distinguish confirmed/verified facts from uncertain or unconfirmed claims.
""".trimIndent()

        val grounded = GeminiClient.askWithSearchGrounding(context, sys, "Research and summarize with verified facts: $cleanQuery")
        if (grounded != null && grounded.text.isNotBlank()) {
            return if (grounded.sources.isNotEmpty()) {
                val links = grounded.sources.joinToString("\n") { (title, url) -> "- $title ($url)" }
                "${grounded.text}\n\nSources:\n$links"
            } else {
                grounded.text
            }
        }

        // Secondary free open-source lookup: Wikipedia + DuckDuckGo Instant Answer
        val wiki = fetchWikipediaSummary(cleanQuery)
        val ddg = fetchDuckDuckGoSummary(cleanQuery)

        val parts = mutableListOf<String>()
        val sources = mutableListOf<String>()
        if (wiki != null) {
            parts.add(wiki.first)
            sources.add("- Wikipedia (${wiki.second})")
        }
        if (ddg != null) {
            parts.add(ddg.first)
            if (ddg.second.isNotEmpty()) sources.add("- Source (${ddg.second})")
        }

        if (parts.isNotEmpty()) {
            val combined = parts.joinToString(" ")
            val refined = if (Prefs.hasAi(context)) {
                GeminiClient.askWithAgentPrompt(
                    context,
                    "Summarize these verified web snippets cleanly in 2 to 4 short sentences (no markdown). Do not invent facts outside the text.",
                    "Topic: $cleanQuery\nWeb snippets:\n$combined",
                    keepContext = true,
                    maxTokens = 400
                )
            } else combined.take(450)
            return if (sources.isNotEmpty()) "$refined\n\nSources:\n${sources.joinToString("\n")}" else refined
        }

        // Fallback to Gemini with honest uncertainty note
        return if (Prefs.hasAi(context)) {
            GeminiClient.askWithAgentPrompt(
                context,
                "You are Nova's Research Agent. Answer clearly in 2 to 4 sentences (no markdown). If live real-time web verification is unavailable, honestly note that live details may have changed.",
                cleanQuery,
                keepContext = true,
                maxTokens = 450
            )
        } else {
            "Web sources se '$cleanQuery' par instant summary nahi mila. Better AI research ke liye Settings me Gemini API key save karo."
        }
    }

    private fun fetchWikipediaSummary(query: String): Pair<String, String>? {
        return try {
            val slug = URLEncoder.encode(query.replace(" ", "_"), "UTF-8")
            val url = URL("https://en.wikipedia.org/api/rest_v1/page/summary/$slug")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 7000
                setRequestProperty("User-Agent", "NovaAssistant/7.0")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val obj = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val extract = obj.optString("extract", "").trim()
                val pageUrl = obj.optJSONObject("content_urls")?.optJSONObject("desktop")?.optString("page")
                    ?: "https://en.wikipedia.org/wiki/$slug"
                if (extract.length > 40) extract.take(600) to pageUrl else null
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchDuckDuckGoSummary(query: String): Pair<String, String>? {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val url = URL("https://api.duckduckgo.com/?q=$q&format=json&no_html=1&skip_disambig=1")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 7000
                setRequestProperty("User-Agent", "NovaAssistant/7.0")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val obj = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val abs = obj.optString("AbstractText", "").trim()
                val srcUrl = obj.optString("AbstractURL", "").trim()
                if (abs.length > 30) abs.take(500) to srcUrl else null
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Daily news headlines bulletin via public Google News India RSS feed. */
    private fun fetchDailyNewsBulletin(context: Context, rawTopic: String): String? {
        return try {
            val cleaned = rawTopic.replace(Regex("(?i)\\b(news|headlines?|khabar|samachar|aaj|ki|ke|today|latest)\\b"), " ").trim()
            val rssUrl = if (cleaned.length >= 3) {
                "https://news.google.com/rss/search?q=${URLEncoder.encode(cleaned, "UTF-8")}&hl=en-IN&gl=IN&ceid=IN:en"
            } else {
                "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en"
            }
            val conn = (URL(rssUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 7000
                setRequestProperty("User-Agent", "NovaAssistant/15.0")
            }
            val titles = ArrayList<String>()
            val links = ArrayList<String>()
            try {
                if (conn.responseCode !in 200..299) return null
                val xml = conn.inputStream.bufferedReader().use { it.readText() }
                val parser = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser()
                parser.setInput(java.io.StringReader(xml))
                var inItem = false
                var tag = ""
                var ev = parser.eventType
                while (ev != org.xmlpull.v1.XmlPullParser.END_DOCUMENT && titles.size < 5) {
                    when (ev) {
                        org.xmlpull.v1.XmlPullParser.START_TAG -> {
                            tag = parser.name
                            if (tag == "item") inItem = true
                        }
                        org.xmlpull.v1.XmlPullParser.TEXT -> if (inItem) {
                            val txt = parser.text?.trim().orEmpty()
                            if (tag == "title" && txt.isNotEmpty() && titles.size < 5) titles.add(txt)
                            else if (tag == "link" && txt.startsWith("http") && links.size < 5) links.add(txt)
                        }
                        org.xmlpull.v1.XmlPullParser.END_TAG -> {
                            if (parser.name == "item") inItem = false
                            tag = ""
                        }
                    }
                    ev = parser.next()
                }
            } finally {
                conn.disconnect()
            }
            if (titles.isEmpty()) return null
            val header = if (cleaned.length >= 3) "Top $cleaned news:" else "Today's Top News:"
            val body = titles.mapIndexed { idx, t -> "${idx + 1}. $t" }.joinToString("\n")
            val src = links.firstOrNull()?.let { "\n\nSources:\n- Google News ($it)" }.orEmpty()
            "$header\n$body$src"
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Multi-Website Deep Research & Report Engine:
     * Fetches multiple sources (Google Grounding + Wikipedia + DuckDuckGo links + readable web pages),
     * compares facts vs uncertain claims, and optionally saves a PDF research report.
     */
    fun deepResearchReport(context: Context, rawQuery: String, createPdf: Boolean = false): Pair<String, DocumentGenerator.GeneratedFile?> {
        val cleanQuery = HinglishConverter.toHinglish(rawQuery)
            .replace(Regex("\\b(deep research|research report|compare websites|pdf report|web research|karo|banao|do)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ").trim()
            .ifEmpty { rawQuery.trim() }

        if (!PhoneInfoHelper.isOnline(context)) {
            return "Internet band hai. Deep multi-website research ke liye internet ON karo." to null
        }

        val today = SimpleDateFormat("dd MMMM yyyy", Locale.ENGLISH).format(Date())
        val collectedSnippets = ArrayList<String>()
        val sourceList = LinkedHashSet<String>()

        // 1) Direct URLs mentioned in prompt, if any
        val directUrls = Regex("https?://[^\\s)]+").findAll(rawQuery).map { it.value }.take(3).toList()
        for (u in directUrls) {
            val txt = fetchReadablePageText(u)
            if (!txt.isNullOrBlank()) {
                collectedSnippets.add("[Source: $u]\n${txt.take(1800)}")
                sourceList.add(u)
            }
        }

        // 2) Gemini Google Search Grounding (if available)
        val grounded = GeminiClient.askWithSearchGrounding(
            context,
            "You are Nova's Deep Research Agent. Today is $today. Provide detailed, source-backed findings and explicitly separate verified facts from uncertain claims.",
            "Conduct deep research on: $cleanQuery"
        )
        if (grounded != null && grounded.text.isNotBlank()) {
            collectedSnippets.add("[Google Search Grounding]\n${grounded.text}")
            grounded.sources.forEach { (title, url) -> sourceList.add("$title ($url)") }
        }

        // 3) Wikipedia + DuckDuckGo Instant + DuckDuckGo HTML Top Web Links
        fetchWikipediaSummary(cleanQuery)?.let { (txt, u) ->
            collectedSnippets.add("[Wikipedia]\n$txt")
            sourceList.add("Wikipedia ($u)")
        }
        fetchDuckDuckGoSummary(cleanQuery)?.let { (txt, u) ->
            collectedSnippets.add("[DuckDuckGo Summary]\n$txt")
            if (u.isNotBlank()) sourceList.add(u)
        }
        val webLinks = fetchDuckDuckGoHtmlLinks(cleanQuery).take(3)
        for ((title, link) in webLinks) {
            if (sourceList.size >= 5) break
            val txt = fetchReadablePageText(link)
            if (!txt.isNullOrBlank()) {
                collectedSnippets.add("[$title - $link]\n${txt.take(1600)}")
                sourceList.add("$title ($link)")
            }
        }

        if (collectedSnippets.isEmpty()) {
            val fallback = research(context, cleanQuery)
            val pdf = if (createPdf) DocumentGenerator.generateFromTopicOrBody(context, "Research: $cleanQuery", fallback, DocumentGenerator.DocFormat.PDF, useAiToExpand = false) else null
            return fallback to pdf
        }

        val synthesis = if (Prefs.hasAi(context)) {
            val sys = """
You are Nova's Deep Research & Comparison Analyst. Today is $today.
Synthesize the fetched multi-website snippets below into a structured research report:
1) Key Summary
2) Verified Facts (supported across sources)
3) Comparison / Differing Points or Unverified / Uncertain Details
Never invent facts or URLs outside the snippets.
""".trimIndent()
            GeminiClient.askWithAgentPrompt(
                context,
                sys,
                "Research Topic: $cleanQuery\n\nCollected Sources:\n${collectedSnippets.joinToString("\n\n").take(9500)}",
                keepContext = false,
                maxTokens = 1100,
                task = AiTaskType.RESEARCH
            )
        } else {
            collectedSnippets.joinToString("\n\n").take(2200)
        }

        val fullReport = buildString {
            append(synthesis.trim())
            if (sourceList.isNotEmpty()) {
                append("\n\nVerified Sources Checked:\n")
                sourceList.forEach { append("- ").append(it).append('\n') }
            }
        }.trim()

        val doc = if (createPdf) {
            DocumentGenerator.generateFromTopicOrBody(context, "Research Report - $cleanQuery", fullReport, DocumentGenerator.DocFormat.PDF, useAiToExpand = false)
        } else null

        return fullReport to doc
    }

    fun fetchReadablePageText(urlStr: String): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 9000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovaAssistant/16.0")
            }
            try {
                if (conn.responseCode !in 200..299) return null
                val ct = conn.contentType.orEmpty().lowercase(Locale.ROOT)
                if (ct.isNotEmpty() && !ct.contains("text") && !ct.contains("html") && !ct.contains("json")) return null
                val raw = conn.inputStream.bufferedReader().use { it.readText().take(90_000) }
                stripHtmlReadable(raw).take(3500).takeIf { it.length >= 60 }
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun stripHtmlReadable(html: String): String = html
        .replace(Regex("(?is)<script[^>]*>.*?</script>"), " ")
        .replace(Regex("(?is)<style[^>]*>.*?</style>"), " ")
        .replace(Regex("(?is)<noscript[^>]*>.*?</noscript>"), " ")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun fetchDuckDuckGoHtmlLinks(query: String): List<Pair<String, String>> {
        return try {
            val q = URLEncoder.encode(query, "UTF-8")
            val conn = (URL("https://html.duckduckgo.com/html/?q=$q").openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovaAssistant/16.0")
            }
            try {
                if (conn.responseCode !in 200..299) return emptyList()
                val html = conn.inputStream.bufferedReader().use { it.readText().take(80_000) }
                val out = ArrayList<Pair<String, String>>()
                val regex = Regex("""<a[^>]+class="[^"]*result__a[^"]*"[^>]+href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                for (m in regex.findAll(html)) {
                    var href = m.groupValues[1].trim()
                    if (href.contains("uddg=")) {
                        val enc = href.substringAfter("uddg=").substringBefore("&")
                        href = java.net.URLDecoder.decode(enc, "UTF-8")
                    }
                    val title = stripHtmlReadable(m.groupValues[2]).take(80)
                    if (href.startsWith("http") && !href.contains("duckduckgo.com")) {
                        out.add((title.ifEmpty { href }) to href)
                        if (out.size >= 4) break
                    }
                }
                out
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
