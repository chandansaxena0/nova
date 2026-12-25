package com.nova.assistant

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.Locale

data class ScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val cx: Int get() = left + width / 2
    val cy: Int get() = top + height / 2

    fun containsPoint(x: Int, y: Int): Boolean =
        width > 0 && height > 0 && x in left..right && y in top..bottom
}

data class RawUiNode(
    val role: String,
    val text: String = "",
    val contentDesc: String = "",
    val hint: String = "",
    val viewId: String = "",
    val bounds: ScreenRect = ScreenRect(0, 0, 0, 0),
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val password: Boolean = false,
    val visibleToUser: Boolean = true,
    val inDialog: Boolean = false,
    val isLoadingSpinner: Boolean = false,
    val inAdCard: Boolean = false
)

data class IndexedUiNode(
    val id: String,
    val index: Int,
    val role: String,
    val label: String,
    val bounds: ScreenRect,
    val cx: Int,
    val cy: Int,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val focused: Boolean,
    val adMarker: Boolean,
    val viewId: String,
    val line: String
)

data class IndexedScreenGraph(
    val packageName: String,
    val screenTitle: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val keyboardVisible: Boolean,
    val nodes: List<IndexedUiNode>,
    val interactiveCount: Int,
    val isLoading: Boolean,
    val noResultsDetected: Boolean,
    val hasSponsoredAdCard: Boolean,
    val fingerprint: Int,
    val promptText: String
) {
    fun findNode(nodeId: String): IndexedUiNode? {
        val clean = nodeId.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]")
        val withPrefix = if (clean.startsWith("n")) clean else "n$clean"
        return nodes.firstOrNull { it.id.equals(withPrefix, ignoreCase = true) }
    }
}

/**
 * Converts live Android Accessibility trees (and pure-JVM test trees) into a compact,
 * deterministic Indexed Screen Graph (`[n1]`, `[n2]`, ...) with exact center coordinates,
 * Sponsored/Ad tagging, loading/no-results signals, and top-65 prioritization.
 */
object UiScreenMapper {

    const val MAX_INDEXED_NODES = 65
    private const val NOVA_PKG = "com.nova.assistant"

    private val NO_RESULTS_PHRASES = listOf(
        "no results found", "no result found", "nothing found", "no matches found",
        "0 results", "couldn't find", "could not find", "no items found",
        "restaurant closed", "currently unavailable", "not serviceable",
        "try another search", "didn't match any"
    )

    private val LOADING_PHRASES = listOf(
        "loading...", "please wait", "searching...", "fetching", "generating...",
        "creating...", "installing...", "pending...", "connecting..."
    )

    private val VIDEO_SKIP_AD_LABELS = setOf(
        "skip", "skip ad", "skip ads", "skip video", "close ad", "dismiss ad"
    )

    private val PROMO_DISMISS_LABELS = setOf(
        "yay!", "yay", "not now", "maybe later", "no thanks", "no, thanks",
        "skip for now", "dismiss", "close", "later", "got it, thanks"
    )

    private val SYSTEM_PERMISSION_ALLOW_LABELS = setOf(
        "allow", "while using the app", "only this time", "allow all the time",
        "continue", "allow all"
    )

    fun mapRole(
        className: String,
        editable: Boolean = false,
        clickable: Boolean = false,
        checkable: Boolean = false,
        scrollable: Boolean = false
    ): String {
        val simple = className.substringAfterLast('.').lowercase(Locale.ROOT)
        return when {
            editable || simple.contains("edittext") || simple.contains("textfield") || simple.contains("autocomplete") -> "EDIT"
            simple.contains("switch") || simple.contains("toggle") -> "SWITCH"
            checkable || simple.contains("checkbox") || simple.contains("radiobutton") -> "CHECKBOX"
            simple.contains("button") || simple.contains("fab") -> "BUTTON"
            simple.contains("tab") -> "TAB"
            simple.contains("image") -> if (clickable) "BUTTON" else "IMAGE"
            simple.contains("textview") || simple.contains("text") -> "TEXT"
            scrollable || simple.contains("recyclerview") || simple.contains("scrollview") || simple.contains("listview") -> "SCROLL"
            else -> if (clickable) "BUTTON" else "VIEW"
        }
    }

    fun isAdMarkerNode(label: String, viewId: String = "", inAdCard: Boolean = false): Boolean {
        if (inAdCard) return true
        val l = label.trim().lowercase(Locale.ROOT)
        val id = viewId.trim().lowercase(Locale.ROOT)
        if (id.contains("ad_badge") || id.contains("ad_attribution") || id.contains("sponsored") ||
            id.contains("promoted_badge") || id.contains("ad_cta")
        ) {
            return true
        }
        return l == "ad" || l == "ads" || l == "sponsored" || l == "advertisement" ||
            l == "promoted" || l.startsWith("sponsored ") || l.startsWith("sponsored·") ||
            l.startsWith("ad ·") || l.startsWith("ad:") || l.contains("google ads")
    }

    fun isVideoSkipAdLabel(label: String, viewId: String = ""): Boolean {
        val l = label.trim().lowercase(Locale.ROOT)
        val id = viewId.trim().lowercase(Locale.ROOT)
        if (id.contains("skip_ad") || id.contains("ad_skip") || id.contains("skip_button")) return true
        return l in VIDEO_SKIP_AD_LABELS || l.startsWith("skip ad")
    }

    fun shouldAutoDismissOverlay(label: String, viewId: String = ""): Boolean {
        if (isVideoSkipAdLabel(label, viewId)) return true
        val l = label.trim().lowercase(Locale.ROOT)
        val id = viewId.trim().lowercase(Locale.ROOT)
        if (id.contains("interstitial_close") || id.contains("ad_close") || id.contains("close_ad") ||
            id.contains("dismiss_ad") || id.contains("promo_close")
        ) return true
        return l in PROMO_DISMISS_LABELS
    }

    fun isSystemPermissionAllow(packageName: String, label: String): Boolean {
        val pkg = packageName.lowercase(Locale.ROOT)
        val isPermPkg = pkg.contains("permissioncontroller") || pkg.contains("packageinstaller") ||
            pkg.contains("google.android.gms") || pkg == "android"
        if (!isPermPkg) return false
        return label.trim().lowercase(Locale.ROOT) in SYSTEM_PERMISSION_ALLOW_LABELS
    }

    /** Detects active Play Store download/install progress ("Pending...", "Downloading...", "Installing...", "% of"). */
    fun isPlayStoreInstallPending(graph: IndexedScreenGraph): Boolean {
        if (!graph.packageName.equals("com.android.vending", ignoreCase = true)) return false
        if (isPlayStoreReadyToOpen(graph)) return false
        val hasPendingSignals = graph.nodes.any { n ->
            val l = n.label.lowercase(Locale.ROOT)
            l.contains("pending") || l.contains("downloading") || l.contains("installing") ||
                l.contains("waiting for") || l.contains("% of") || Regex("\\b\\d{1,3}%").containsMatchIn(l)
        }
        val hasCancelAndNoInstall = graph.nodes.any { it.clickable && it.label.equals("Cancel", ignoreCase = true) } &&
            graph.nodes.none { it.clickable && it.label.equals("Install", ignoreCase = true) }
        return hasPendingSignals || hasCancelAndNoInstall
    }

    /** Detects when Play Store installation finished and clickable "Open" / "Play" button is ready. */
    fun isPlayStoreReadyToOpen(graph: IndexedScreenGraph): Boolean {
        if (!graph.packageName.equals("com.android.vending", ignoreCase = true)) return false
        val hasOpenOrPlay = graph.nodes.any {
            it.clickable && (it.label.equals("Open", ignoreCase = true) || it.label.equals("Play", ignoreCase = true))
        }
        val stillInstall = graph.nodes.any { it.clickable && it.label.equals("Install", ignoreCase = true) }
        return hasOpenOrPlay && !stillInstall
    }

    /** Detects food-delivery "Replace cart item?" confirmation dialogs and returns the Yes/Replace button nodeId. */
    fun findReplaceCartConfirmNodeId(graph: IndexedScreenGraph): String? {
        val pkg = graph.packageName.lowercase(Locale.ROOT)
        if (!pkg.contains("swiggy") && !pkg.contains("zomato") && !pkg.contains("blinkit") && !pkg.contains("zepto")) {
            return null
        }
        val fullText = graph.nodes.joinToString(" ") { it.label }.lowercase(Locale.ROOT)
        val hasReplaceDialog = fullText.contains("replace cart") || fullText.contains("items already in cart") ||
            fullText.contains("clear previous") || fullText.contains("clear your cart") ||
            fullText.contains("start a fresh cart")
        if (!hasReplaceDialog) return null
        return graph.nodes.firstOrNull { n ->
            n.clickable && n.label.trim().lowercase(Locale.ROOT) in setOf("yes", "replace", "replace item", "clear & add", "ok", "yes, replace")
        }?.id
    }

    /** Converts Vision 1000x1000 normalized coordinates to real screen pixels. */
    fun normalizedToScreenPx(
        normX: Double,
        normY: Double,
        screenWidth: Int,
        screenHeight: Int
    ): Pair<Float, Float> {
        val w = screenWidth.coerceAtLeast(100)
        val h = screenHeight.coerceAtLeast(100)
        val nx = normX.coerceIn(0.0, 1000.0)
        val ny = normY.coerceIn(0.0, 1000.0)
        val px = ((nx / 1000.0) * w).toFloat().coerceIn(2f, (w - 2).toFloat())
        val py = ((ny / 1000.0) * h).toFloat().coerceIn(2f, (h - 2).toFloat())
        return px to py
    }

    private val PRIORITIZED_SOCIAL_ACTION_IDS = setOf(
        "like_button", "row_feed_button_like", "like",
        "comment_button", "row_feed_button_comment", "comment",
        "share_button", "row_feed_button_share", "share",
        "save_button", "row_feed_button_save", "save", "bookmark",
        "subscribe_button", "follow_button", "subscribe", "follow",
        "search_button", "action_bar_search_edit_text", "search_edit_text",
        "shutter_button", "photo_shutter"
    )

    fun isPrioritizedSocialActionId(viewId: String): Boolean {
        val sid = shortViewId(viewId).lowercase(Locale.ROOT)
        if (sid.isBlank()) return false
        return sid in PRIORITIZED_SOCIAL_ACTION_IDS || PRIORITIZED_SOCIAL_ACTION_IDS.any {
            it.contains('_') && sid.contains(it)
        }
    }

    fun countReadableTextNodes(graph: IndexedScreenGraph): Int =
        graph.nodes.count { it.label.trim().length >= 2 }

    fun shouldUseVisionForScreenRead(question: String, graph: IndexedScreenGraph?): Boolean {
        val q = question.lowercase(Locale.ROOT)
        val asksVisual = q.contains("yeh photo") || q.contains("ye photo") || q.contains("photo kya") ||
            q.contains("image kya") || q.contains("screen dekho") || q.contains("what is this photo") ||
            q.contains("what is in this photo") || q.contains("meme") || q.contains("chart")
        if (asksVisual) return true
        if (graph == null) return true
        return countReadableTextNodes(graph) < 6
    }

    fun readVisibleScreenSummary(graph: IndexedScreenGraph): String {
        val labels = graph.nodes
            .map { it.label.trim() }
            .filter { it.length >= 2 }
            .distinct()
            .take(18)
        return buildString {
            if (graph.screenTitle.isNotBlank()) {
                append(graph.screenTitle).append(": ")
            }
            append(labels.joinToString(", "))
        }.trim()
    }

    /**
     * Pure-JVM deterministic Indexed Screen Graph builder.
     * Filters invisible/password/off-screen/zero-size nodes, prioritizes top 65 meaningful elements,
     * and formats `[n1] ROLE "label" (cx, cy) flags`.
     */
    fun buildIndexedGraph(
        packageName: String,
        screenTitle: String,
        screenWidth: Int,
        screenHeight: Int,
        keyboardVisible: Boolean,
        rawNodes: List<RawUiNode>,
        maxNodes: Int = MAX_INDEXED_NODES
    ): IndexedScreenGraph {
        val sw = screenWidth.coerceAtLeast(100)
        val sh = screenHeight.coerceAtLeast(100)

        var anyLoadingSpinner = false
        val adBadgeCenters = ArrayList<Pair<Int, Int>>()

        // Pass 1: collect explicit ad badges & loading spinner indicators
        for (raw in rawNodes) {
            if (!raw.visibleToUser || raw.password) continue
            if (raw.isLoadingSpinner) anyLoadingSpinner = true
            val lbl = bestLabel(raw)
            if (isAdMarkerNode(lbl, raw.viewId, raw.inAdCard) && raw.bounds.width > 0 && raw.bounds.height > 0) {
                adBadgeCenters.add(raw.bounds.cx to raw.bounds.cy)
            }
        }

        data class ScoredCandidate(
            val raw: RawUiNode,
            val label: String,
            val adMarker: Boolean,
            val score: Int,
            val orderIndex: Int
        )

        val candidates = ArrayList<ScoredCandidate>(rawNodes.size)
        val seenKeys = HashSet<String>()

        rawNodes.forEachIndexed { idx, raw ->
            if (!raw.visibleToUser || raw.password) return@forEachIndexed
            val b = raw.bounds
            val validSize = b.width > 0 && b.height > 0
            val onScreen = b.right > 0 && b.bottom > 0 && b.left < sw && b.top < sh
            if (!validSize || !onScreen) return@forEachIndexed

            val shortId = shortViewId(raw.viewId)
            val prioritizedSocialId = isPrioritizedSocialActionId(shortId)
            val label = bestLabel(raw).ifBlank { readableLabelFromViewId(shortId) }
            val isGiantBackgroundShell = b.width >= (sw * 0.92f).toInt() && b.height >= (sh * 0.65f).toInt() &&
                !raw.editable && !raw.scrollable && bestLabel(raw).isBlank() && !prioritizedSocialId
            if (isGiantBackgroundShell) return@forEachIndexed
            val isAnonymousClickable = raw.clickable && label.isBlank() && shortId.isBlank() && !raw.editable && !raw.scrollable
            if (isAnonymousClickable) return@forEachIndexed
            val meaningful = raw.clickable || raw.editable || raw.scrollable || label.isNotBlank() || prioritizedSocialId
            if (!meaningful) return@forEachIndexed

            // Deduplicate identical label + nearly identical coordinates
            val dedup = "${raw.role}:${label.lowercase(Locale.ROOT)}:${shortId.lowercase(Locale.ROOT)}:${b.cx / 12}:${b.cy / 12}:${raw.editable}"
            if (!seenKeys.add(dedup)) return@forEachIndexed

            val containsBadge = adBadgeCenters.any { (ax, ay) ->
                b.containsPoint(ax, ay) && b.height <= (sh * 0.45f)
            }
            val isAd = isAdMarkerNode(label, raw.viewId, raw.inAdCard || containsBadge)

            var score = 0
            if (raw.inDialog) score += 45
            if (raw.editable) score += 40
            if (prioritizedSocialId) score += 36
            if (raw.clickable && label.isNotBlank()) score += 32
            else if (raw.clickable) score += 22
            if (isAd) score += 24
            if (raw.scrollable) score += 16
            if (label.isNotBlank()) score += 14
            if (raw.focused || raw.selected || raw.checked) score += 8
            // Slight top-to-bottom preference
            score += ((1.0 - (b.top.toFloat() / sh.toFloat()).coerceIn(0f, 1f)) * 6f).toInt()

            candidates.add(ScoredCandidate(raw, label, isAd, score, idx))
        }

        val capped = candidates
            .sortedWith(compareByDescending<ScoredCandidate> { it.score }.thenBy { it.orderIndex })
            .take(maxNodes.coerceIn(1, MAX_INDEXED_NODES))
            .sortedWith(compareBy<ScoredCandidate> { it.raw.bounds.top / 24 }.thenBy { it.raw.bounds.left }.thenBy { it.orderIndex })

        val indexedNodes = ArrayList<IndexedUiNode>(capped.size)
        val lines = StringBuilder()

        capped.forEachIndexed { pos, item ->
            val nId = "n${pos + 1}"
            val raw = item.raw
            val lbl = item.label.replace("\"", "'").take(72)
            val cx = raw.bounds.cx
            val cy = raw.bounds.cy
            val sid = shortViewId(raw.viewId)
            val prioritizedSocialId = isPrioritizedSocialActionId(sid)
            val line = buildString {
                append('[').append(nId).append("] ").append(raw.role)
                if (lbl.isNotBlank()) append(" \"").append(lbl).append('"')
                append(" (").append(cx).append(", ").append(cy).append(')')
                if (raw.editable) append(" editable focused=").append(raw.focused)
                if (sid.isNotBlank() && (raw.clickable || raw.editable || prioritizedSocialId)) append(" id=").append(sid.take(36))
                if (raw.clickable) append(" clickable")
                if (raw.scrollable) append(" scrollable")
                if (raw.selected) append(" selected")
                if (raw.checkable) append(" checked=").append(raw.checked)
                if (item.adMarker) append(" ad_marker")
                if (raw.inDialog) append(" dialog")
            }
            lines.append(line).append('\n')
            indexedNodes.add(
                IndexedUiNode(
                    id = nId,
                    index = pos + 1,
                    role = raw.role,
                    label = item.label,
                    bounds = raw.bounds,
                    cx = cx,
                    cy = cy,
                    clickable = raw.clickable,
                    editable = raw.editable,
                    scrollable = raw.scrollable,
                    focused = raw.focused,
                    adMarker = item.adMarker,
                    viewId = raw.viewId,
                    line = line
                )
            )
        }

        val allTextLower = indexedNodes.joinToString(" ") { it.label }.lowercase(Locale.ROOT)
        val noResults = NO_RESULTS_PHRASES.any { allTextLower.contains(it) }
        val textLoading = LOADING_PHRASES.any { allTextLower.contains(it) }
        val interactiveCount = indexedNodes.count { it.clickable || it.editable }
        val resolvedTitle = screenTitle.trim().ifBlank {
            indexedNodes.firstOrNull { !it.clickable && !it.editable && it.label.length in 3..45 }?.label.orEmpty()
        }

        val focusedEdit = indexedNodes.firstOrNull { it.editable && it.focused }
            ?: if (keyboardVisible) {
                indexedNodes.firstOrNull {
                    it.editable && (it.label.contains("search", ignoreCase = true) ||
                        shortViewId(it.viewId).contains("search", ignoreCase = true))
                } ?: indexedNodes.singleOrNull { it.editable }
            } else null

        val header = buildString {
            append("package=").append(packageName.ifBlank { "unknown" })
            if (resolvedTitle.isNotBlank()) append(" | title=\"").append(resolvedTitle.replace("\"", "'").take(48)).append('"')
            append(" | screen=").append(sw).append('x').append(sh)
            append(" | keyboardVisible=").append(keyboardVisible)
            if (focusedEdit != null) {
                val editDesc = focusedEdit.label.ifBlank { shortViewId(focusedEdit.viewId) }.replace("\"", "'").take(40)
                append(" | focusedInput=\"[").append(focusedEdit.id).append("] ").append(editDesc).append('"')
            }
            if (anyLoadingSpinner || textLoading) append(" | loading=true")
            if (noResults) append(" | noResults=true")
            append('\n')
            if (focusedEdit != null) {
                val sid = shortViewId(focusedEdit.viewId)
                append("FOCUSED_EDIT_TEXT: [").append(focusedEdit.id).append("] ")
                if (focusedEdit.label.isNotBlank()) {
                    append('"').append(focusedEdit.label.replace("\"", "'").take(64)).append("\" ")
                }
                append("editable=true focused=").append(focusedEdit.focused)
                if (sid.isNotBlank()) append(" id=").append(sid.take(36))
                append(" (").append(focusedEdit.cx).append(", ").append(focusedEdit.cy).append(')')
                append(" -> ALREADY focused & ready for type_text (do NOT tap Search icon again)\n")
            }
            append(lines)
        }

        return IndexedScreenGraph(
            packageName = packageName,
            screenTitle = resolvedTitle,
            screenWidth = sw,
            screenHeight = sh,
            keyboardVisible = keyboardVisible,
            nodes = indexedNodes,
            interactiveCount = interactiveCount,
            isLoading = anyLoadingSpinner || textLoading,
            noResultsDetected = noResults,
            hasSponsoredAdCard = indexedNodes.any { it.adMarker },
            fingerprint = header.hashCode(),
            promptText = header.trimEnd()
        )
    }

    fun shortViewId(viewId: String): String {
        val clean = viewId.trim()
        if (clean.isBlank()) return ""
        return clean.substringAfterLast('/').substringAfterLast(':').trim()
    }

    private fun readableLabelFromViewId(shortId: String): String {
        if (shortId.isBlank()) return ""
        val low = shortId.lowercase(Locale.ROOT)
        // Skip generic layout container IDs so they never masquerade as buttons
        if (low in setOf("container", "root", "content", "frame", "wrapper", "overlay", "background", "layout", "view")) return ""
        val keywords = listOf(
            "like", "comment", "share", "subscribe", "follow", "search", "reel", "clips",
            "home", "profile", "shorts", "play", "pause", "next", "back", "close", "send",
            "message", "save", "bookmark", "menu", "more", "settings", "add", "create",
            "shutter", "capture"
        )
        return if (keywords.any { low.contains(it) }) {
            shortId.replace('_', ' ').replace(Regex("\\s+"), " ").trim().take(36)
        } else ""
    }

    private fun bestLabel(raw: RawUiNode): String {
        val t = raw.text.replace('\n', ' ').trim()
        if (t.isNotBlank()) return t
        val d = raw.contentDesc.replace('\n', ' ').trim()
        if (d.isNotBlank()) return d
        return raw.hint.replace('\n', ' ').trim()
    }

    // ---- Android Live Accessibility Tree Capture ----

    data class LiveCapture(
        val graph: IndexedScreenGraph,
        val nodeLookup: Map<String, AccessibilityNodeInfo>,
        val rectLookup: Map<String, Rect>
    )

    data class WindowCandidate(
        val packageName: String,
        val isApplicationWindow: Boolean,
        val isSystemWindow: Boolean,
        val isFocused: Boolean,
        val isActive: Boolean,
        val layer: Int,
        val title: String = "",
        val childCount: Int = 0
    )

    private val ACTIONABLE_SYSTEM_WINDOW_PKGS = listOf(
        "permissioncontroller", "packageinstaller", "intentresolver", "resolver"
    )
    private val TRANSIENT_TOAST_HINTS = listOf(
        "toast", "audio booster", "volume", "brightness", "snackbar"
    )

    /**
     * Pure-JVM window selector: keeps the active foreground app window above transient
     * OEM system toasts/overlays, while allowing real permission/system dialogs when focused/interactive.
     */
    fun selectBestWindowIndex(candidates: List<WindowCandidate>): Int {
        if (candidates.isEmpty()) return -1
        val valid = candidates.withIndex().filter { (_, c) ->
            c.packageName.isNotBlank() &&
                c.packageName != NOVA_PKG &&
                (c.isApplicationWindow || c.isSystemWindow)
        }
        if (valid.isEmpty()) return -1

        val actionableSystem = valid.filter { (_, c) ->
            if (!c.isSystemWindow) return@filter false
            val pkgLow = c.packageName.lowercase(Locale.ROOT)
            val titleLow = c.title.lowercase(Locale.ROOT)
            val isToast = TRANSIENT_TOAST_HINTS.any { titleLow.contains(it) }
            !isToast && (
                ACTIONABLE_SYSTEM_WINDOW_PKGS.any { pkgLow.contains(it) } ||
                    (c.isFocused && c.childCount >= 2)
                )
        }
        if (actionableSystem.isNotEmpty()) {
            return actionableSystem.maxByOrNull { (_, c) ->
                (if (c.isFocused) 10_000 else 0) + c.layer
            }?.index ?: -1
        }

        val appWins = valid.filter { (_, c) -> c.isApplicationWindow }
        if (appWins.isNotEmpty()) {
            return appWins.maxByOrNull { (_, c) ->
                (if (c.isFocused) 10_000 else 0) + (if (c.isActive) 5_000 else 0) + c.layer
            }?.index ?: -1
        }

        return valid.maxByOrNull { (_, c) -> c.layer }?.index ?: -1
    }

    fun captureLiveScreen(service: AccessibilityService): LiveCapture? {
        val windows = runCatching { service.windows }.getOrNull().orEmpty()
        val keyboardVisible = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }

        val winCandidates = windows.map { w ->
            val rootNode = runCatching { w.root }.getOrNull()
            WindowCandidate(
                packageName = rootNode?.packageName?.toString().orEmpty(),
                isApplicationWindow = w.type == AccessibilityWindowInfo.TYPE_APPLICATION,
                isSystemWindow = w.type == AccessibilityWindowInfo.TYPE_SYSTEM,
                isFocused = w.isFocused,
                isActive = w.isActive,
                layer = w.layer,
                title = if (Build.VERSION.SDK_INT >= 24) w.title?.toString().orEmpty() else "",
                childCount = rootNode?.childCount ?: 0
            )
        }
        val bestIdx = selectBestWindowIndex(winCandidates)
        val activeWin = if (bestIdx in windows.indices) windows[bestIdx] else null

        val root = activeWin?.root
            ?: service.rootInActiveWindow?.takeIf { it.packageName?.toString() != NOVA_PKG }
            ?: return null

        val pkg = root.packageName?.toString().orEmpty()
        val winTitle = if (Build.VERSION.SDK_INT >= 24) activeWin?.title?.toString().orEmpty() else ""
        val dm = service.resources.displayMetrics
        val sw = dm.widthPixels.coerceAtLeast(100)
        val sh = dm.heightPixels.coerceAtLeast(100)

        val collectedRaw = ArrayList<RawUiNode>(140)
        val collectedInfos = ArrayList<AccessibilityNodeInfo>(140)
        val isDialogWin = activeWin?.type == AccessibilityWindowInfo.TYPE_SYSTEM

        fun walk(node: AccessibilityNodeInfo, ancestorInAd: Boolean, depth: Int) {
            if (collectedRaw.size >= 180 || depth > 28) return
            if (!node.isVisibleToUser) return

            val r = Rect()
            node.getBoundsInScreen(r)
            val cls = node.className?.toString().orEmpty()
            val text = node.text?.toString()?.replace('\n', ' ')?.trim()?.take(80).orEmpty()
            val desc = node.contentDescription?.toString()?.replace('\n', ' ')?.trim()?.take(80).orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= 26) node.hintText?.toString()?.trim()?.take(50).orEmpty() else ""
            val viewId = node.viewIdResourceName?.substringAfter(":id/").orEmpty()
            val isSpinner = cls.contains("ProgressBar", ignoreCase = true)

            val selfAd = isAdMarkerNode(text.ifBlank { desc }, viewId, ancestorInAd)
            val role = mapRole(
                className = cls,
                editable = node.isEditable,
                clickable = node.isClickable,
                checkable = node.isCheckable,
                scrollable = node.isScrollable
            )
            val inDialog = isDialogWin || cls.contains("Dialog", ignoreCase = true) ||
                viewId.contains("alertTitle", ignoreCase = true)

            val raw = RawUiNode(
                role = role,
                text = text,
                contentDesc = desc,
                hint = hint,
                viewId = viewId,
                bounds = ScreenRect(r.left, r.top, r.right, r.bottom),
                clickable = node.isClickable,
                editable = node.isEditable,
                scrollable = node.isScrollable,
                focused = node.isFocused,
                selected = node.isSelected,
                checkable = node.isCheckable,
                checked = node.isChecked,
                password = node.isPassword,
                visibleToUser = node.isVisibleToUser,
                inDialog = inDialog,
                isLoadingSpinner = isSpinner,
                inAdCard = selfAd
            )
            collectedRaw.add(raw)
            collectedInfos.add(node)

            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                walk(child, selfAd, depth + 1)
            }
        }

        walk(root, false, 0)

        val graph = buildIndexedGraph(
            packageName = pkg,
            screenTitle = winTitle,
            screenWidth = sw,
            screenHeight = sh,
            keyboardVisible = keyboardVisible || collectedRaw.any { it.editable && it.focused },
            rawNodes = collectedRaw
        )

        val nodeLookup = HashMap<String, AccessibilityNodeInfo>(graph.nodes.size)
        val rectLookup = HashMap<String, Rect>(graph.nodes.size)
        for (indexed in graph.nodes) {
            // Match back to original AccessibilityNodeInfo via exact bounds + role
            val matchIdx = collectedRaw.indexOfFirst { r ->
                val resolvedLbl = bestLabel(r).ifBlank { readableLabelFromViewId(shortViewId(r.viewId)) }
                !r.password && r.visibleToUser &&
                    r.bounds == indexed.bounds &&
                    r.role == indexed.role &&
                    resolvedLbl == indexed.label
            }
            if (matchIdx >= 0) {
                nodeLookup[indexed.id] = collectedInfos[matchIdx]
            }
            rectLookup[indexed.id] = Rect(
                indexed.bounds.left,
                indexed.bounds.top,
                indexed.bounds.right,
                indexed.bounds.bottom
            )
        }

        return LiveCapture(graph, nodeLookup, rectLookup)
    }
}
