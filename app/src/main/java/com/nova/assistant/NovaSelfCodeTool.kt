package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale

data class SelfCodeDispatchResult(
    val ok: Boolean,
    val message: String,
    val requiresConfirmation: Boolean = false,
    val confirmationPrompt: String = "",
    val branchSlug: String = "",
    val branchName: String = ""
)

fun interface WorkflowDispatcher {
    fun postWorkflowDispatch(url: String, pat: String, jsonBody: String): HttpClient.HttpResponse
}

/**
 * Layer 3 In-App Self-Code Trigger (`request_native_feature(title, spec)`).
 * - Sanitizes branch slugs safely (`nova-auto/<slug>`).
 * - Enforces the Hard Protected-Path Guard & confirmation gate before GitHub dispatch.
 * - Uses PAT from existing encrypted settings (`Prefs.githubToken`), never hardcoding or logging secrets.
 */
object NovaSelfCodeTool {

    const val TOOL_NAME = "request_native_feature"
    const val DEFAULT_REPO = "chandansaxena0/nova"
    const val WORKFLOW_FILE = "nova-self-code.yml"

    private val PROTECTED_BASENAMES = setOf(
        "mainactivity.kt",
        "novanotificationlistener.kt",
        "novaunittests.kt",
        "securevault.kt",
        "prefs.kt",
        "wakewordengine.kt",
        "openwakewordengine.kt",
        "voskwakeengine.kt",
        "wakestopdetector.kt",
        "acousticfeatureextractor.kt",
        "build.yml",
        "nova-self-code.yml",
        "proguard-rules.pro",
        "build.gradle.kts",
        "settings.gradle.kts",
        "gradle.properties",
        "local.properties",
        "debug.keystore",
        "release.keystore"
    )

    private val ALLOWED_ROOT_PREFIXES = listOf(
        "app/src/main/java/com/nova/assistant/",
        "app/src/test/java/com/nova/assistant/",
        "app/src/main/res/layout/",
        "app/src/main/res/drawable/",
        "app/src/main/res/values/"
    )

    private val defaultDispatcher = WorkflowDispatcher { url, pat, jsonBody ->
        HttpClient.postJson(
            url = url,
            jsonBody = jsonBody,
            headers = mapOf(
                "Accept" to "application/vnd.github+json",
                "Authorization" to "Bearer $pat",
                "X-GitHub-Api-Version" to "2022-11-28"
            ),
            trackActive = true
        )
    }

    fun sanitizeBranchSlug(rawTitleOrSlug: String): String {
        val clean = HinglishConverter.toHinglish(rawTitleOrSlug)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
            .trimEnd('-')
        return if (clean.isBlank() || clean == "main" || clean == "master") "custom-feature" else clean
    }

    fun isProtectedPath(rawPath: String): Boolean {
        val norm = rawPath.trim()
            .replace('\\', '/')
            .removePrefix("./")
            .replace(Regex("/+"), "/")
        if (norm.isBlank() || norm.startsWith("/") || norm == "." || norm == ".." || norm.contains("/../") || norm.startsWith("../")) {
            return true
        }
        val low = norm.lowercase(Locale.ROOT)
        val base = low.substringAfterLast('/')
        if (base in PROTECTED_BASENAMES) return true
        if (low.endsWith(".keystore") || low.endsWith(".jks") || low.endsWith(".p12") || low.endsWith(".pem") || low.endsWith(".key")) {
            return true
        }
        if (low.startsWith(".github/")) return true
        if (base.contains("wake") && base.contains("echo")) return true
        return ALLOWED_ROOT_PREFIXES.none { low.startsWith(it) }
    }

    fun buildConfirmationPrompt(title: String): String =
        "Confirm karu: '${title.trim()}' naya feature bana kar auto-build shuru kar du? (3–5 min lagenge, main branch safe rahegi)"

    fun geminiFunctionDeclaration(): JSONObject = JSONObject()
        .put("name", TOOL_NAME)
        .put(
            "description",
            "Trigger Nova's GitHub Actions Layer 3 self-coding pipeline on an isolated nova-auto/<slug> branch for complex native Kotlin/UI features that DynamicSkillStore cannot handle."
        )
        .put(
            "parameters",
            JSONObject()
                .put("type", "OBJECT")
                .put(
                    "properties",
                    JSONObject()
                        .put("title", JSONObject().put("type", "STRING").put("description", "Short feature title"))
                        .put("spec", JSONObject().put("type", "STRING").put("description", "Detailed Kotlin/UI specification"))
                )
                .put("required", JSONArray().put("title").put("spec"))
        )

    fun openAiToolObject(): JSONObject {
        val fn = JSONObject()
            .put("name", TOOL_NAME)
            .put(
                "description",
                "Trigger GitHub Actions Layer 3 self-coding pipeline on nova-auto/<slug> for deep native Kotlin/UI features."
            )
            .put(
                "parameters",
                JSONObject()
                    .put("type", "object")
                    .put(
                        "properties",
                        JSONObject()
                            .put("title", JSONObject().put("type", "string").put("description", "Short feature title"))
                            .put("spec", JSONObject().put("type", "string").put("description", "Detailed Kotlin/UI specification"))
                    )
                    .put("required", JSONArray().put("title").put("spec"))
            )
        return JSONObject().put("type", "function").put("function", fn)
    }

    fun requestNativeFeature(
        title: String,
        spec: String,
        githubPat: String,
        repoSlug: String = DEFAULT_REPO,
        isOnline: Boolean = true,
        confirmed: Boolean = false,
        approvalText: String? = null,
        dispatcher: WorkflowDispatcher = defaultDispatcher,
        pendingHandler: ((String, () -> String) -> Unit)? = null
    ): SelfCodeDispatchResult {
        val cleanTitle = HinglishConverter.toHinglish(title).trim().take(80)
        val cleanSpec = HinglishConverter.toHinglish(spec).trim().take(2500)
        if (cleanTitle.length < 3 || cleanSpec.length < 5) {
            return SelfCodeDispatchResult(false, "Feature title aur specification thoda clear bataiye.")
        }

        if (SensitiveActionGuard.isHardBlockedGoal("$cleanTitle $cleanSpec")) {
            return SelfCodeDispatchResult(
                false,
                "Security Guard: Banking, UPI PIN, OTP, password ya factory reset features self-code nahi kiye ja sakte."
            )
        }

        val slug = sanitizeBranchSlug(cleanTitle)
        val branchName = "nova-auto/$slug"
        val prompt = buildConfirmationPrompt(cleanTitle)

        val isApproved = confirmed || (
            !approvalText.isNullOrBlank() &&
                WakeStopDetector.parseConfirmation(approvalText) == WakeStopDetector.ConfirmAnswer.YES
            )
        if (!isApproved) {
            pendingHandler?.invoke(prompt) {
                requestNativeFeature(
                    title = cleanTitle,
                    spec = cleanSpec,
                    githubPat = githubPat,
                    repoSlug = repoSlug,
                    isOnline = isOnline,
                    confirmed = true,
                    dispatcher = dispatcher
                ).message
            }
            return SelfCodeDispatchResult(
                ok = true,
                message = prompt,
                requiresConfirmation = true,
                confirmationPrompt = prompt,
                branchSlug = slug,
                branchName = branchName
            )
        }

        val cleanPat = githubPat.trim()
        if (cleanPat.isEmpty()) {
            return SelfCodeDispatchResult(
                ok = false,
                message = "GitHub PAT missing hai. Settings -> Coding & GitHub me token save karo.",
                branchSlug = slug,
                branchName = branchName
            )
        }
        if (!isOnline) {
            return SelfCodeDispatchResult(
                ok = false,
                message = "Internet off hai, isliye GitHub self-code workflow trigger nahi ho paya.",
                branchSlug = slug,
                branchName = branchName
            )
        }

        val cleanRepo = repoSlug.trim().trim('/').ifBlank { DEFAULT_REPO }
        val url = "https://api.github.com/repos/$cleanRepo/actions/workflows/$WORKFLOW_FILE/dispatches"
        val payload = JSONObject()
            .put("ref", "main")
            .put(
                "inputs",
                JSONObject()
                    .put("branch_slug", slug)
                    .put("feature_title", cleanTitle)
                    .put("feature_spec", cleanSpec)
            )
            .toString()

        return try {
            val resp = dispatcher.postWorkflowDispatch(url, cleanPat, payload)
            if (resp.code in 200..299) {
                SelfCodeDispatchResult(
                    ok = true,
                    message = "Auto-build shuru ho gaya! '$cleanTitle' branch $branchName par ban raha hai (3–5 min me APK release ready hogi).",
                    branchSlug = slug,
                    branchName = branchName
                )
            } else {
                val safeErr = resp.body.take(120).replace(cleanPat, "[REDACTED]")
                SelfCodeDispatchResult(
                    ok = false,
                    message = "GitHub workflow trigger fail hua (HTTP ${resp.code}): ${safeErr.ifBlank { "Check PAT permissions (actions:write)" }}",
                    branchSlug = slug,
                    branchName = branchName
                )
            }
        } catch (_: UnknownHostException) {
            SelfCodeDispatchResult(false, "GitHub se connect nahi ho paya (offline / DNS error).", branchSlug = slug, branchName = branchName)
        } catch (_: SocketTimeoutException) {
            SelfCodeDispatchResult(false, "GitHub workflow dispatch timeout ho gaya. Thodi der baad try karo.", branchSlug = slug, branchName = branchName)
        } catch (e: Exception) {
            val msg = (e.message ?: "network error").replace(cleanPat, "[REDACTED]").take(100)
            SelfCodeDispatchResult(false, "GitHub workflow start karne me dikkat aayi: $msg", branchSlug = slug, branchName = branchName)
        }
    }

    fun requestFromContext(
        context: Context,
        title: String,
        spec: String,
        confirmed: Boolean = false
    ): String {
        val pat = Prefs.githubToken(context)
        val repo = Prefs.githubRepo(context).ifBlank { DEFAULT_REPO }
        val online = PhoneInfoHelper.isOnline(context)
        val pendingInstaller: (String, () -> String) -> Unit = { prompt, action ->
            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                prompt = prompt,
                onConfirm = action,
                onCancel = { "Theek hai, auto-build cancel kar diya." }
            )
        }
        return requestNativeFeature(
            title = title,
            spec = spec,
            githubPat = pat,
            repoSlug = repo,
            isOnline = online,
            confirmed = confirmed,
            pendingHandler = pendingInstaller
        ).message
    }

    fun looksLikeSelfCodeIntent(raw: String): Boolean {
        val low = HinglishConverter.toHinglish(raw).lowercase(Locale.ROOT).trim()
        if (low.isBlank()) return false
        val hasBuildVerb = low.contains("apk") || low.contains("native feature") ||
            low.contains("self code") || low.contains("self-code") ||
            low.contains("kotlin") || low.contains("github action") ||
            low.contains("auto build") || low.contains("auto-build")
        val hasRequestVerb = low.contains("banao") || low.contains("build") ||
            low.contains("add karo") || low.contains("implement") || low.contains("code karo")
        return hasBuildVerb && hasRequestVerb
    }
}
