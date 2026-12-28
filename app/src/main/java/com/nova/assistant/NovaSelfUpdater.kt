package com.nova.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

data class NovaUpdateRelease(
    val tagName: String,
    val buildNumber: Long,
    val title: String,
    val apkUrl: String,
    val assetName: String,
    val assetSizeBytes: Long,
    val htmlUrl: String = ""
)

data class UpdateCheckResult(
    val foundUpdate: Boolean,
    val message: String,
    val release: NovaUpdateRelease? = null
)

/**
 * One-Tap In-App Auto-Updater for Nova Layer 3 `nova-auto-*` GitHub Releases.
 * - Tracks `lastSeenTag` persistently in filesDir (`nova_updater_state.json`).
 * - Queries `GET /repos/chandansaxena0/nova/releases?per_page=5` for newer `nova-auto-*` APKs.
 * - Prompts user in Hinglish and installs via OkHttp HTTPS stream + FileProvider APK intent.
 */
object NovaSelfUpdater {

    const val DEFAULT_REPO = NovaSelfCodeTool.DEFAULT_REPO
    private const val STATE_FILE = "nova_updater_state.json"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private val AUTO_TAG_REGEX = Regex("^nova-auto-(\\d+)$", RegexOption.IGNORE_CASE)

    private val _availableUpdateFlow = MutableStateFlow<NovaUpdateRelease?>(null)
    val availableUpdateFlow: StateFlow<NovaUpdateRelease?> = _availableUpdateFlow.asStateFlow()

    fun parseAutoBuildNumber(tagName: String): Long? =
        AUTO_TAG_REGEX.matchEntire(tagName.trim())?.groupValues?.getOrNull(1)?.toLongOrNull()

    fun isNewerRelease(candidateTag: String, lastSeenTag: String?): Boolean {
        val candNum = parseAutoBuildNumber(candidateTag) ?: return false
        val prev = lastSeenTag?.trim().orEmpty()
        if (prev.isEmpty()) return true
        val prevNum = parseAutoBuildNumber(prev)
        return if (prevNum != null) candNum > prevNum else !candidateTag.equals(prev, ignoreCase = true)
    }

    fun readLastSeenTag(storeDir: File): String {
        val f = File(storeDir, STATE_FILE)
        if (!f.exists()) return ""
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)).optString("lastSeenTag", "").trim() }
            .getOrDefault("")
    }

    fun writeLastSeenTag(storeDir: File, tag: String) {
        runCatching {
            if (!storeDir.exists()) storeDir.mkdirs()
            val f = File(storeDir, STATE_FILE)
            val prev = if (f.exists()) runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull() else null
            val obj = (prev ?: JSONObject())
                .put("lastSeenTag", tag.trim())
                .put("updatedAt", System.currentTimeMillis())
            f.writeText(obj.toString(), Charsets.UTF_8)
        }
    }

    private fun readLastCheckedAt(storeDir: File): Long {
        val f = File(storeDir, STATE_FILE)
        if (!f.exists()) return 0L
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)).optLong("lastCheckedAt", 0L) }
            .getOrDefault(0L)
    }

    private fun writeLastCheckedAt(storeDir: File, atMs: Long) {
        runCatching {
            if (!storeDir.exists()) storeDir.mkdirs()
            val f = File(storeDir, STATE_FILE)
            val prev = if (f.exists()) runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull() else null
            val obj = (prev ?: JSONObject()).put("lastCheckedAt", atMs)
            f.writeText(obj.toString(), Charsets.UTF_8)
        }
    }

    fun parseLatestNewerAutoRelease(releasesJson: String, lastSeenTag: String?): NovaUpdateRelease? {
        val arr = runCatching { JSONArray(releasesJson) }.getOrNull() ?: return null
        var best: NovaUpdateRelease? = null
        for (i in 0 until arr.length()) {
            val rel = arr.optJSONObject(i) ?: continue
            if (rel.optBoolean("draft", false)) continue
            val tag = rel.optString("tag_name").trim()
            val buildNum = parseAutoBuildNumber(tag) ?: continue
            if (!isNewerRelease(tag, lastSeenTag)) continue

            val assets = rel.optJSONArray("assets") ?: continue
            var chosenApkUrl = ""
            var chosenAssetName = ""
            var chosenSize = 0L
            for (j in 0 until assets.length()) {
                val asset = assets.optJSONObject(j) ?: continue
                val aName = asset.optString("name").trim()
                val dlUrl = asset.optString("browser_download_url").trim()
                val sz = asset.optLong("size", 0L)
                if (aName.endsWith(".apk", ignoreCase = true) && DynamicSkillStore.isValidHttpsUrl(dlUrl)) {
                    // Prefer signed release APK when both release and debug APKs exist
                    val isReleaseAsset = aName.contains("release", ignoreCase = true)
                    if (chosenApkUrl.isEmpty() || isReleaseAsset) {
                        chosenApkUrl = dlUrl
                        chosenAssetName = aName
                        chosenSize = sz
                        if (isReleaseAsset) break
                    }
                }
            }
            if (chosenApkUrl.isEmpty()) continue

            val rawName = rel.optString("name").trim()
            val cleanTitle = rawName
                .replace(Regex("^Nova Auto #\\d+:\\s*", RegexOption.IGNORE_CASE), "")
                .ifBlank { tag }

            val candidate = NovaUpdateRelease(
                tagName = tag,
                buildNumber = buildNum,
                title = cleanTitle,
                apkUrl = chosenApkUrl,
                assetName = chosenAssetName,
                assetSizeBytes = chosenSize,
                htmlUrl = rel.optString("html_url").trim()
            )
            if (best == null || candidate.buildNumber > best.buildNumber) {
                best = candidate
            }
        }
        return best
    }

    fun buildUpdatePrompt(release: NovaUpdateRelease): String =
        "Naya feature ready hai: ${release.title}. Update install karu?"

    fun looksLikeUpdateCheckCommand(raw: String): Boolean {
        val low = HinglishConverter.toHinglish(raw)
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (low.isBlank()) return false
        return low.contains("update check") ||
            low.contains("check update") ||
            low.contains("check for update") ||
            low.contains("naya update") ||
            low.contains("nova update") ||
            low.contains("new update")
    }

    fun checkForUpdate(
        context: Context,
        repoSlug: String = DEFAULT_REPO,
        throttle: Boolean = false
    ): UpdateCheckResult {
        val storeDir = context.applicationContext.filesDir
        val now = System.currentTimeMillis()
        if (throttle && now - readLastCheckedAt(storeDir) < CHECK_INTERVAL_MS) {
            val cached = _availableUpdateFlow.value
            return if (cached != null) {
                UpdateCheckResult(true, buildUpdatePrompt(cached), cached)
            } else {
                UpdateCheckResult(false, "Nova pehle se latest build par hai.")
            }
        }
        if (!PhoneInfoHelper.isOnline(context)) {
            return UpdateCheckResult(false, "Internet off hai, update check nahi ho paya.")
        }

        val cleanRepo = repoSlug.trim().trim('/').ifBlank { DEFAULT_REPO }
        val url = "https://api.github.com/repos/$cleanRepo/releases?per_page=5"
        val headers = LinkedHashMap<String, String>().apply {
            put("Accept", "application/vnd.github+json")
            put("X-GitHub-Api-Version", "2022-11-28")
            val pat = Prefs.githubToken(context)
            if (pat.isNotBlank()) put("Authorization", "Bearer $pat")
        }

        val resp = runCatching { HttpClient.get(url, headers, trackActive = true) }.getOrNull()
            ?: return UpdateCheckResult(false, "GitHub releases check karne me network error aaya.")
        writeLastCheckedAt(storeDir, now)

        if (resp.code !in 200..299) {
            return UpdateCheckResult(false, "GitHub releases check fail hua (HTTP ${resp.code}).")
        }

        val lastSeen = readLastSeenTag(storeDir)
        val newer = parseLatestNewerAutoRelease(resp.body, lastSeen)
            ?: return UpdateCheckResult(false, "Abhi koi naya auto-build update nahi aaya hai.")

        _availableUpdateFlow.value = newer
        return UpdateCheckResult(true, buildUpdatePrompt(newer), newer)
    }

    fun checkAndPromptForUpdate(
        context: Context,
        repoSlug: String = DEFAULT_REPO
    ): String {
        val res = checkForUpdate(context, repoSlug, throttle = false)
        val release = res.release ?: return res.message
        ActionExecutor.pending = ActionExecutor.PendingConfirmation(
            prompt = res.message,
            onConfirm = { downloadAndInstall(context, release) },
            onCancel = {
                writeLastSeenTag(context.applicationContext.filesDir, release.tagName)
                _availableUpdateFlow.value = null
                "Theek hai, ${release.tagName} abhi skip kar diya."
            }
        )
        return res.message
    }

    fun downloadAndInstall(context: Context, release: NovaUpdateRelease): String {
        if (!DynamicSkillStore.isValidHttpsUrl(release.apkUrl)) {
            return "Security Guard: Update URL valid HTTPS nahi hai."
        }
        val appCtx = context.applicationContext
        val updatesDir = File(appCtx.cacheDir, "updates").apply { if (!exists()) mkdirs() }
        val apkFile = File(updatesDir, "${release.tagName}.apk")

        val downloadOk = runCatching {
            val reqBuilder = Request.Builder().url(release.apkUrl).get()
            val pat = Prefs.githubToken(appCtx)
            if (pat.isNotBlank() && release.apkUrl.contains("api.github.com")) {
                reqBuilder.header("Authorization", "Bearer $pat")
                reqBuilder.header("Accept", "application/octet-stream")
            }
            HttpClient.shared.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val stream = resp.body?.byteStream() ?: return@runCatching false
                FileOutputStream(apkFile).use { out ->
                    stream.copyTo(out)
                }
            }
            apkFile.exists() && apkFile.length() > 100_000L
        }.getOrDefault(false)

        if (!downloadOk) {
            runCatching { apkFile.delete() }
            return "APK download fail ho gaya ya file incomplete hai."
        }

        writeLastSeenTag(appCtx.filesDir, release.tagName)
        _availableUpdateFlow.value = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !appCtx.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${appCtx.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appCtx.startActivity(permIntent)
            }
            return "APK download ho gaya! Android Settings me Nova ko 'Install unknown apps' permission allow karo, fir update install ho jayega."
        }

        return runCatching {
            val uri = FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            appCtx.startActivity(installIntent)
            "Update (${release.title}) ka installer khol diya hai — Install tap karein!"
        }.getOrElse { err ->
            "Installer kholne me error aaya: ${err.message?.take(80)}"
        }
    }
}
