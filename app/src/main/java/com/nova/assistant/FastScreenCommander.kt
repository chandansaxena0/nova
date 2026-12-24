package com.nova.assistant

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import java.util.Locale

/**
 * Sub-Second Local Screen Commander (Nova v20.0 Ultimate — <350ms, Zero Cloud LLM Delay).
 * Matches navigation, camera capture/gallery, profile tabs, dual-app chooser dialogs,
 * and fuzzy on-screen clickable targets against the live [IndexedScreenGraph].
 */
object FastScreenCommander {

    sealed class FastAction {
        data class Scroll(val direction: String) : FastAction()
        data class GlobalNav(val actionName: String) : FastAction() // "home" | "back" | "recents"
        object OpenCamera : FastAction()
        data class ClickPhoto(val nodeId: String?) : FastAction()
        data class OpenCameraPhoto(val nodeId: String?) : FastAction()
        data class TapProfileTab(val nodeId: String) : FastAction()
        data class TapVisibleTarget(val nodeId: String, val label: String) : FastAction()
        data class AutoPickDualApp(val nodeId: String, val appLabel: String) : FastAction()
    }

    private val SHUTTER_KEYWORDS = listOf(
        "take photo", "take picture", "capture", "shutter", "camera_shutter",
        "photo_shutter", "shutter_button", "btn_shutter"
    )

    private val PHOTO_PREVIEW_KEYWORDS = listOf(
        "thumbnail", "gallery", "preview", "review", "last photo", "latest photo", "thumb"
    )

    private val CLONE_SUFFIX_REGEX = Regex("""(\s+(1|2|dual|clone|parallel)|\(dual\))$""", RegexOption.IGNORE_CASE)

    /**
     * Pure-JVM dual-app chooser detector:
     * When Android shows "Select an app to open" / "Open with" listing e.g. "Instagram" and "Instagram 1",
     * picks the primary non-cloned app node automatically.
     */
    fun detectDualAppPrimaryNode(graph: IndexedScreenGraph): IndexedUiNode? {
        val textAll = graph.nodes.joinToString(" ") { it.label }.lowercase(Locale.ROOT)
        val pkgLow = graph.packageName.lowercase(Locale.ROOT)
        val isChooser = pkgLow.contains("resolver") ||
            textAll.contains("select an app") ||
            textAll.contains("open with") ||
            textAll.contains("complete action using")
        if (!isChooser) return null

        val candidates = graph.nodes.filter {
            it.clickable && it.label.isNotBlank() &&
                !it.label.equals("Just once", true) &&
                !it.label.equals("Always", true) &&
                !it.label.equals("Cancel", true)
        }
        if (candidates.size < 2) return null

        for (cand in candidates) {
            val base = cand.label.trim()
            if (CLONE_SUFFIX_REGEX.containsMatchIn(base)) continue
            val hasCloneSibling = candidates.any { other ->
                other.id != cand.id &&
                    other.label.trim().startsWith(base, ignoreCase = true) &&
                    CLONE_SUFFIX_REGEX.containsMatchIn(other.label.trim())
            }
            if (hasCloneSibling) return cand
        }
        return null
    }

    /**
     * Pure-JVM <1ms command matcher against [graph]. Returns null when cloud AI planning is needed.
     */
    fun matchCommand(rawCommand: String, graph: IndexedScreenGraph?): FastAction? {
        val clean = HinglishConverter.toHinglish(rawCommand).trim()
        if (clean.isEmpty()) return null
        val low = clean.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

        // 1) Instant Navigation
        when {
            low in setOf("scroll", "scroll again", "scroll down", "niche scroll", "neeche scroll", "scroll down karo", "niche scroll karo") ->
                return FastAction.Scroll("down")
            low in setOf("scroll up", "upar scroll", "scroll up karo", "upar scroll karo") ->
                return FastAction.Scroll("up")
            low in setOf("scroll left", "swipe left") ->
                return FastAction.Scroll("left")
            low in setOf("scroll right", "swipe right") ->
                return FastAction.Scroll("right")
            low in setOf("go to home screen", "go home", "home screen", "home", "home par jao") ->
                return FastAction.GlobalNav("home")
            low in setOf("back", "go back", "peeche", "peeche jao", "back jao") ->
                return FastAction.GlobalNav("back")
            low in setOf("recents", "recent apps", "open recents") ->
                return FastAction.GlobalNav("recents")
        }

        // 2) Camera Instant Capture & Photo Preview
        if (low in setOf("open camera", "camera kholo", "camera chalu karo", "camera")) {
            return FastAction.OpenCamera
        }
        if (low in setOf("click photo", "take photo", "take a photo", "photo khicho", "capture photo", "click a photo", "take picture", "photo lo")) {
            val shutterId = graph?.nodes?.firstOrNull { n ->
                n.clickable && (
                    SHUTTER_KEYWORDS.any { k -> n.label.lowercase(Locale.ROOT).contains(k) || n.viewId.lowercase(Locale.ROOT).contains(k) }
                    )
            }?.id
            return FastAction.ClickPhoto(shutterId)
        }
        if (low in setOf("open the photo", "open photo", "photo dikhao", "show photo", "view photo", "open last photo", "photo kholo")) {
            val previewId = graph?.nodes?.firstOrNull { n ->
                n.clickable && !n.adMarker && (
                    PHOTO_PREVIEW_KEYWORDS.any { k -> n.label.lowercase(Locale.ROOT).contains(k) || n.viewId.lowercase(Locale.ROOT).contains(k) }
                    )
            }?.id
            return FastAction.OpenCameraPhoto(previewId)
        }

        if (graph == null) return null

        // 3) Profile Tab Instant Tap
        if (low in setOf("go to my profile", "open my profile", "open profile", "profile kholo", "my profile", "profile")) {
            val navCandidates = graph.nodes.filter { n ->
                n.clickable && !n.adMarker && n.label.trim().lowercase(Locale.ROOT) in setOf("profile", "my profile", "account", "you")
            }
            val bottomTab = navCandidates.maxByOrNull { it.cy * 2 + it.cx }
            if (bottomTab != null) {
                return FastAction.TapProfileTab(bottomTab.id)
            }
        }

        // 4) Visible On-Screen Fuzzy Tap: "play <item>", "open <item>", "tap <item>", "click <item>"
        val m = Regex("""^(play|open|tap|click)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(low)
        if (m != null) {
            val verb = m.groupValues[1].lowercase(Locale.ROOT)
            val targetRaw = m.groupValues[2].trim()
            // Multi-app / store commands ("play Kesariya on Spotify", "open YouTube", etc.) fall through unless matched on screen
            val mentionsExternalAppPreposition = targetRaw.contains(" on ") || targetRaw.contains(" pe ") ||
                targetRaw.contains(" par ") || targetRaw.contains(" in ")
            if (!mentionsExternalAppPreposition && targetRaw.length >= 2) {
                val bestNode = findBestClickableNodeForTarget(graph, targetRaw, preferMediaTitle = (verb == "play"))
                if (bestNode != null) {
                    return FastAction.TapVisibleTarget(bestNode.id, bestNode.label)
                }
            }
        }

        return null
    }

    private fun findBestClickableNodeForTarget(
        graph: IndexedScreenGraph,
        targetRaw: String,
        preferMediaTitle: Boolean
    ): IndexedUiNode? {
        val targetKey = Normalizer.key(targetRaw)
        if (targetKey.isEmpty()) return null

        var bestNode: IndexedUiNode? = null
        var bestScore = 0.0

        for (n in graph.nodes) {
            if (!n.clickable || n.adMarker) continue
            val lbl = n.label.trim()
            if (lbl.isEmpty()) continue
            val lblLow = lbl.lowercase(Locale.ROOT)
            val lblKey = Normalizer.key(lbl)
            if (lblKey.isEmpty()) continue

            var score = when {
                lblLow == targetRaw || lblKey == targetKey -> 1.0
                lblLow.contains(targetRaw) || lblKey.contains(targetKey) -> 0.92
                targetRaw.length >= 4 && targetRaw.contains(lblLow) && lblLow.length >= 4 -> 0.80
                else -> Normalizer.similarity(targetKey, lblKey)
            }
            if (preferMediaTitle && n.cy in (graph.screenHeight / 8)..(graph.screenHeight * 88 / 100)) {
                score += 0.04
            }
            if (score >= 0.72 && score > bestScore) {
                bestScore = score
                bestNode = n
            }
        }
        return bestNode
    }

    /** Attempts sub-second local screen execution via [NovaAccessibility]. Returns human reply if handled, null otherwise. */
    fun tryExecuteFast(context: Context, rawCommand: String): String? {
        val acc = NovaAccessibility.instance
        if (rawCommand.trim().equals("open camera", true) || rawCommand.trim().equals("camera kholo", true)) {
            if (acc == null) {
                val i = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { context.startActivity(i) }.isSuccess) return "Camera khol diya."
            }
        }
        if (acc == null) return null
        val live = UiScreenMapper.captureLiveScreen(acc)
        val action = matchCommand(rawCommand, live?.graph) ?: return null
        return acc.executeFastAction(action, live)
    }
}
