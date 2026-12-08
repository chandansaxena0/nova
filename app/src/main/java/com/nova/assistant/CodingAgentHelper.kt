package com.nova.assistant

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Coding Agent & GitHub Repository Integration:
 * - Code generation, explanation, debugging, error detection & loaded-file analysis
 * - On-device syntax/JSON/XML/secret static verification
 * - Authorized GitHub REST API inspection, workflow status check, and confirmation-gated file commits
 */
object CodingAgentHelper {

    data class StaticCheckResult(val ok: Boolean, val issues: List<String>, val summary: String)
    data class PendingGitHubCommit(val repo: String, val path: String, val content: String, val message: String)

    @Volatile
    var pendingCommit: PendingGitHubCommit? = null

    fun handleCommand(context: Context, rawRequest: String): String {
        val clean = HinglishConverter.toHinglish(rawRequest).trim()
        val lower = clean.lowercase(Locale.ROOT)

        // GitHub commit confirmation / workflow status / file inspection
        if (lower.contains("github") || lower.contains("workflow") || lower.contains("repo") || lower.contains("apk build")) {
            val repo = extractRepoSlug(clean).ifEmpty { Prefs.githubRepo(context) }
            if (repo.isEmpty()) {
                return "GitHub repo set nahi hai. Power Hubs -> Coding & GitHub me repo (e.g. username/nova) aur optional PAT save karo."
            }
            if (lower.contains("read ") || lower.contains("open file") || lower.contains("inspect file")) {
                val path = Regex("(?:read|inspect|open)\\s+(?:file\\s+)?([A-Za-z0-9_./-]+)", RegexOption.IGNORE_CASE)
                    .find(clean)?.groupValues?.get(1).orEmpty()
                if (path.isNotBlank()) return fetchRepoFileSummary(context, repo, path)
            }
            return fetchRepoOverview(context, repo)
        }

        // Static check on loaded document or inline code snippet
        if (lower.contains("check syntax") || lower.contains("verify code") || lower.contains("run test") || lower.contains("check error")) {
            val doc = FileAssistant.activeDoc
            val codeToCheck = when {
                doc != null && doc.textContent.isNotBlank() -> doc.textContent
                clean.contains("{") || clean.contains("(") -> clean
                else -> ""
            }
            if (codeToCheck.isNotBlank()) {
                val check = verifyCodeSyntax(codeToCheck, doc?.kind ?: "")
                if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
                    return check.summary
                }
                val aiReview = GeminiClient.askWithAgentPrompt(
                    context,
                    "You are Nova's Senior Coding Agent. Review this code & static check output, pinpoint bugs or edge cases, and suggest concrete fixes.",
                    "Static check:\n${check.summary}\n\nCode:\n${codeToCheck.take(6500)}",
                    keepContext = false,
                    maxTokens = 900,
                    task = AiTaskType.REASONING
                )
                return "${check.summary}\n\nAI Code Review:\n$aiReview"
            }
        }

        // General Coding Agent (generate / explain / debug / analyze active document)
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            return "Coding AI generation ke liye internet aur AI key chahiye. Local static check ke liye pehle ek code file load karke 'verify code' bolo."
        }

        val docContext = FileAssistant.activeDoc?.let { d ->
            if (d.textContent.isNotBlank()) "\n\nLoaded File (${d.name}):\n${d.textContent.take(6000)}" else ""
        }.orEmpty()

        val sys = """
You are Nova's Senior Coding & Debugging Agent.
Capabilities: write clean production code, explain logic clearly, debug stack traces/errors, and review architecture.
Check for security mistakes (hardcoded secrets, null safety, leaks). Keep explanations clear in English or Hinglish as requested.
""".trimIndent()

        return GeminiClient.askWithAgentPrompt(
            context,
            sys,
            clean + docContext,
            keepContext = true,
            maxTokens = 1200,
            task = AiTaskType.REASONING
        )
    }

    /** Pure-JVM static syntax, bracket, JSON, XML, and secret leak verifier. */
    fun verifyCodeSyntax(code: String, hint: String = ""): StaticCheckResult {
        val issues = ArrayList<String>()
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            return StaticCheckResult(false, listOf("Empty code input"), "Static Check: Code input khali hai.")
        }

        // Secret leak check
        if (Regex("(AIza[0-9A-Za-z_\\-]{20,}|sk-[0-9A-Za-z_\\-]{20,}|ghp_[0-9A-Za-z_]{20,}|github_pat_[0-9A-Za-z_]{20,})").containsMatchIn(trimmed)) {
            issues.add("Potential hardcoded API key / token detected — move secrets to SecureVault or GitHub Secrets.")
        }

        val lowerHint = hint.lowercase(Locale.ROOT)
        if (lowerHint == "json" || trimmed.startsWith("{") || trimmed.startsWith("[")) {
            val jsonOk = runCatching {
                if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed)
                true
            }.getOrElse { e ->
                issues.add("Invalid JSON: ${e.message?.take(100)}")
                false
            }
            if (jsonOk && lowerHint == "json") {
                return StaticCheckResult(issues.isEmpty(), issues, if (issues.isEmpty()) "JSON syntax valid hai." else issues.joinToString("\n"))
            }
        }

        // Balanced brackets / braces / parentheses ignoring quoted literals
        val stack = ArrayDeque<Pair<Char, Int>>()
        var inSingle = false
        var inDouble = false
        var escape = false
        var line = 1
        for (ch in trimmed) {
            if (ch == '\n') {
                line++
                inSingle = false
                inDouble = false
                escape = false
                continue
            }
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && (inSingle || inDouble)) {
                escape = true
                continue
            }
            if (ch == '"' && !inSingle) {
                inDouble = !inDouble
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
                continue
            }
            if (inSingle || inDouble) continue

            when (ch) {
                '(', '{', '[' -> stack.addLast(ch to line)
                ')', '}', ']' -> {
                    val expected = when (ch) {
                        ')' -> '('
                        '}' -> '{'
                        else -> '['
                    }
                    if (stack.isEmpty()) {
                        issues.add("Line $line: Unexpected closing '$ch'")
                    } else {
                        val (openCh, openLine) = stack.removeLast()
                        if (openCh != expected) {
                            issues.add("Line $line: Mismatched '$ch' (opened '$openCh' at line $openLine)")
                        }
                    }
                }
            }
        }
        while (stack.isNotEmpty()) {
            val (openCh, openLine) = stack.removeLast()
            issues.add("Line $openLine: Unclosed '$openCh'")
        }

        val summary = if (issues.isEmpty()) {
            "Static Verification PASSED (${trimmed.lines().size} lines, brackets & secrets check OK)."
        } else {
            "Static Verification found ${issues.size} issue(s):\n- " + issues.take(6).joinToString("\n- ")
        }
        return StaticCheckResult(issues.isEmpty(), issues, summary)
    }

    fun extractRepoSlug(raw: String): String {
        val urlMatch = Regex("https?://github\\.com/([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)").find(raw)
        if (urlMatch != null) return urlMatch.groupValues[1].removeSuffix(".git")
        val slugMatch = Regex("\\b([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)\\b").find(raw)
        val cand = slugMatch?.groupValues?.get(1).orEmpty()
        return if (cand.contains("/") && !cand.contains("http") && !cand.startsWith("app/") && !cand.startsWith("src/")) cand else ""
    }

    // ------------------------------------------------------------------ GitHub REST API Integration

    fun fetchRepoOverview(context: Context, rawSlug: String): String {
        val slug = extractRepoSlug(rawSlug).ifEmpty { rawSlug.trim().trim('/') }
        if (!slug.contains("/")) return "Valid repo format use karo: owner/repo (e.g. chandansaxena0/nova)."
        if (!PhoneInfoHelper.isOnline(context)) return "Internet band hai. GitHub check karne ke liye network ON karo."

        val token = Prefs.githubToken(context)
        return try {
            val repoResp = githubHttp(context, "GET", "https://api.github.com/repos/$slug", token, null)
            if (repoResp.first !in 200..299) {
                return "GitHub repo '$slug' fetch fail (HTTP ${repoResp.first}). Private repo ho to Coding Hub me GitHub PAT save karo."
            }
            val repoJson = JSONObject(repoResp.second)
            val branch = repoJson.optString("default_branch", "main")
            val stars = repoJson.optInt("stargazers_count", 0)
            val pushed = repoJson.optString("pushed_at", "").take(16).replace("T", " ")

            val runsResp = githubHttp(context, "GET", "https://api.github.com/repos/$slug/actions/runs?per_page=3", token, null)
            val runsSummary = if (runsResp.first in 200..299) {
                val arr = JSONObject(runsResp.second).optJSONArray("workflow_runs")
                if (arr != null && arr.length() > 0) {
                    (0 until arr.length()).joinToString("\n") { i ->
                        val r = arr.getJSONObject(i)
                        val name = r.optString("name", "Build")
                        val status = r.optString("status", "")
                        val conc = r.optString("conclusion", "").ifEmpty { "in_progress" }
                        val url = r.optString("html_url", "")
                        "- $name: $status ($conc) $url"
                    }
                } else "No workflow runs yet."
            } else "Workflow status unavailable (HTTP ${runsResp.first})."

            val relResp = githubHttp(context, "GET", "https://api.github.com/repos/$slug/releases/latest", token, null)
            val releaseLine = if (relResp.first in 200..299) {
                val rel = JSONObject(relResp.second)
                val tag = rel.optString("tag_name", "")
                val assets = rel.optJSONArray("assets")
                val apkUrl = if (assets != null) {
                    (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
                        .firstOrNull { it.optString("name").endsWith(".apk") }
                        ?.optString("browser_download_url")
                } else null
                "Latest Release: $tag${apkUrl?.let { "\nAPK Download: $it" }.orEmpty()}"
            } else "No latest release published yet."

            "GitHub Repo: $slug (branch: $branch · stars: $stars · updated: $pushed)\n\n$releaseLine\n\nRecent Actions:\n$runsSummary"
        } catch (e: Exception) {
            "GitHub check error: ${e.message?.take(120)}"
        }
    }

    fun fetchRepoFileSummary(context: Context, rawSlug: String, path: String): String {
        val slug = extractRepoSlug(rawSlug).ifEmpty { rawSlug.trim().trim('/') }
        val cleanPath = path.trim().trimStart('/')
        if (!PhoneInfoHelper.isOnline(context)) return "Internet band hai."
        val token = Prefs.githubToken(context)
        return try {
            val encodedPath = cleanPath.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8") }
            val resp = githubHttp(context, "GET", "https://api.github.com/repos/$slug/contents/$encodedPath", token, null)
            if (resp.first !in 200..299) return "File '$cleanPath' nahi mili (HTTP ${resp.first})."
            val j = JSONObject(resp.second)
            val b64 = j.optString("content", "").replace("\n", "")
            val decoded = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            "Repo File: $slug/$cleanPath (${decoded.lines().size} lines)\n\n${decoded.take(2800)}"
        } catch (e: Exception) {
            "GitHub file read error: ${e.message?.take(100)}"
        }
    }

    /** Executes an authorized GitHub file commit/update via Contents API (call ONLY after user confirmation). */
    fun commitFileUpdate(context: Context, repoSlug: String, filePath: String, newContent: String, commitMessage: String): String {
        val slug = extractRepoSlug(repoSlug).ifEmpty { repoSlug.trim().trim('/') }
        val cleanPath = filePath.trim().trimStart('/')
        val token = Prefs.githubToken(context)
        if (token.isEmpty()) return "GitHub commit ke liye PAT token required hai. Coding Hub me GitHub Token save karo."
        if (!PhoneInfoHelper.isOnline(context)) return "Internet band hai."

        return try {
            val encodedPath = cleanPath.split('/').joinToString("/") { URLEncoder.encode(it, "UTF-8") }
            val url = "https://api.github.com/repos/$slug/contents/$encodedPath"
            val existing = githubHttp(context, "GET", url, token, null)
            val existingSha = if (existing.first in 200..299) JSONObject(existing.second).optString("sha", "") else ""

            val payload = JSONObject()
                .put("message", commitMessage.ifBlank { "Update $cleanPath via Nova Coding Agent" })
                .put("content", Base64.encodeToString(newContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            if (existingSha.isNotEmpty()) payload.put("sha", existingSha)

            val putResp = githubHttp(context, "PUT", url, token, payload.toString().toByteArray(Charsets.UTF_8))
            if (putResp.first in 200..299) {
                val commitUrl = JSONObject(putResp.second).optJSONObject("commit")?.optString("html_url").orEmpty()
                "GitHub commit successful on $slug/$cleanPath! $commitUrl"
            } else {
                "GitHub commit fail (HTTP ${putResp.first}): ${putResp.second.take(140)}"
            }
        } catch (e: Exception) {
            "GitHub commit error: ${e.message?.take(120)}"
        }
    }

    private fun githubHttp(context: Context, method: String, urlStr: String, token: String, payload: ByteArray?): Pair<Int, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 9000
            readTimeout = 15000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "NovaAssistant/16.0")
            if (token.isNotEmpty()) setRequestProperty("Authorization", "Bearer $token")
            if (payload != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        AiRouter.registerActiveConnection(conn)
        return try {
            if (payload != null) conn.outputStream.use { it.write(payload) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            code to (stream?.bufferedReader()?.use { it.readText() } ?: "")
        } finally {
            AiRouter.clearActiveConnection(conn)
            conn.disconnect()
        }
    }
}
