package com.nova.assistant

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Autonomous Web Agent Activity:
 * - Interactive embedded WebView with persistent opt-out Cookie session management
 * - DOM inspection + JS automation (open, search, click, scroll, fill forms, upload/download files)
 * - Visual screenshot capture -> Multimodal AI inspection & preview
 * - Multi-step autonomous execution loop with loop-detection, cancellation & sensitive-action confirmation gate
 */
class WebAgentActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_GOAL = "extra_goal"
        const val EXTRA_UPLOAD_FILE = "extra_upload_file"
        private const val MAX_WEB_STEPS = 20

        private val sensitiveActionRegex = Regex(
            "\\b(publish|post|submit|delete|remove|buy|purchase|checkout|pay|order|send|confirm|transfer)\\b",
            RegexOption.IGNORE_CASE
        )
        private val hardBlockedWebRegex = Regex(
            "\\b(delete|remove account|buy|purchase|checkout|pay|payment|order|transfer|bank|upi|password|otp)\\b",
            RegexOption.IGNORE_CASE
        )

        fun normalizeTargetUrl(raw: String): String {
            val t = raw.trim()
            if (t.isEmpty()) return "https://duckduckgo.com"
            if (t.startsWith("http://") || t.startsWith("https://")) return t
            if (!t.contains(" ") && t.contains(".")) return "https://$t"
            return "https://duckduckgo.com/?q=${URLEncoder.encode(t, "UTF-8")}"
        }

        fun launchAutonomous(context: Context, url: String, goal: String, uploadFilePath: String = "") {
            val i = Intent(context, WebAgentActivity::class.java).apply {
                putExtra(EXTRA_URL, normalizeTargetUrl(url))
                putExtra(EXTRA_GOAL, goal)
                if (uploadFilePath.isNotBlank()) putExtra(EXTRA_UPLOAD_FILE, uploadFilePath)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(i) }
        }
    }

    private lateinit var webView: WebView
    private lateinit var urlInput: EditText
    private lateinit var goalInput: EditText
    private lateinit var statusText: TextView
    private lateinit var attachmentBanner: TextView
    private lateinit var btnRunGoal: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val agentRunning = AtomicBoolean(false)
    private val agentCancelled = AtomicBoolean(false)

    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var attachedUploadFile: File? = null

    private val pickUploadLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            val cb = filePathCallback
            if (cb != null) {
                cb.onReceiveValue(if (uri != null) arrayOf(uri) else null)
                filePathCallback = null
            } else if (uri != null) {
                copyUriToUploadCache(uri)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        Prefs.applyThemeMode(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_web_agent)

        webView = findViewById(R.id.novaWebView)
        urlInput = findViewById(R.id.webUrlInput)
        goalInput = findViewById(R.id.webGoalInput)
        statusText = findViewById(R.id.webAgentStatusText)
        attachmentBanner = findViewById(R.id.webAttachmentBanner)
        btnRunGoal = findViewById(R.id.btnWebRunGoal)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = true
            loadsImagesAutomatically = true
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString().orEmpty()
                return !(u.startsWith("http://") || u.startsWith("https://"))
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val cleanUrl = url.orEmpty()
                urlInput.setText(cleanUrl)
                if (!agentRunning.get()) {
                    statusText.text = "Loaded: ${view?.title?.take(36) ?: cleanUrl.take(40)}"
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val queued = attachedUploadFile
                if (queued != null && queued.exists() && filePathCallback != null) {
                    filePathCallback.onReceiveValue(arrayOf(Uri.fromFile(queued)))
                    Toast.makeText(this@WebAgentActivity, "Auto-attached ${queued.name}", Toast.LENGTH_SHORT).show()
                    return true
                }
                this@WebAgentActivity.filePathCallback?.onReceiveValue(null)
                this@WebAgentActivity.filePathCallback = filePathCallback
                pickUploadLauncher.launch(arrayOf("*/*"))
                return true
            }
        }

        webView.setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            downloadWebFile(url, contentDisposition, mimeType)
        }

        setupButtons()

        val uploadPath = intent.getStringExtra(EXTRA_UPLOAD_FILE).orEmpty()
        if (uploadPath.isNotBlank()) {
            val f = File(uploadPath)
            if (f.exists()) {
                attachedUploadFile = f
                attachmentBanner.visibility = View.VISIBLE
                attachmentBanner.text = "Ready to upload: ${f.name} (will auto-attach to file inputs)"
            }
        } else {
            ImageStudioManager.lastGeneratedFile?.takeIf { it.exists() }?.let { f ->
                attachedUploadFile = f
                attachmentBanner.visibility = View.VISIBLE
                attachmentBanner.text = "Studio image ready: ${f.name}"
            }
        }

        val startUrl = intent.getStringExtra(EXTRA_URL).orEmpty()
        val startGoal = intent.getStringExtra(EXTRA_GOAL).orEmpty()
        val target = normalizeTargetUrl(startUrl.ifBlank { startGoal.ifBlank { "https://duckduckgo.com" } })
        urlInput.setText(target)
        webView.loadUrl(target)

        if (startGoal.isNotBlank()) {
            goalInput.setText(startGoal)
            mainHandler.postDelayed({
                if (!isFinishing && !isDestroyed) runAutonomousGoal(startGoal)
            }, 1800L)
        }
    }

    private fun setupButtons() {
        findViewById<View>(R.id.btnWebBack).setOnClickListener {
            agentCancelled.set(true)
            finish()
        }
        findViewById<View>(R.id.btnWebClearCookies).setOnClickListener {
            CookieManager.getInstance().removeAllCookies {
                CookieManager.getInstance().flush()
                Toast.makeText(this, "Browser cookies & login sessions cleared.", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnWebGo).setOnClickListener {
            val target = normalizeTargetUrl(urlInput.text?.toString().orEmpty())
            webView.loadUrl(target)
        }
        urlInput.setOnEditorActionListener { _, act, _ ->
            if (act == EditorInfo.IME_ACTION_GO || act == EditorInfo.IME_ACTION_DONE) {
                webView.loadUrl(normalizeTargetUrl(urlInput.text?.toString().orEmpty()))
                true
            } else false
        }
        findViewById<View>(R.id.btnWebNavBack).setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }
        findViewById<View>(R.id.btnWebReadPage).setOnClickListener {
            readAndSummarizeCurrentPage()
        }
        findViewById<View>(R.id.btnWebScreenshot).setOnClickListener {
            captureAndAnalyzeScreenshot()
        }
        findViewById<View>(R.id.btnWebAttachFile).setOnClickListener {
            pickUploadLauncher.launch(arrayOf("*/*"))
        }
        btnRunGoal.setOnClickListener {
            if (agentRunning.get()) {
                agentCancelled.set(true)
                statusText.text = "Stopping Web Agent..."
            } else {
                val g = goalInput.text?.toString()?.trim().orEmpty()
                if (g.isNotBlank()) runAutonomousGoal(g)
            }
        }
        goalInput.setOnEditorActionListener { _, act, _ ->
            if (act == EditorInfo.IME_ACTION_SEND || act == EditorInfo.IME_ACTION_DONE) {
                val g = goalInput.text?.toString()?.trim().orEmpty()
                if (g.isNotBlank() && !agentRunning.get()) runAutonomousGoal(g)
                true
            } else false
        }
    }

    private fun copyUriToUploadCache(uri: Uri) {
        thread {
            runCatching {
                val dir = File(filesDir, "nova_downloads").apply { mkdirs() }
                val out = File(dir, "upload_${System.currentTimeMillis()}")
                contentResolver.openInputStream(uri)?.use { inp -> FileOutputStream(out).use { fos -> inp.copyTo(fos) } }
                attachedUploadFile = out
                mainHandler.post {
                    attachmentBanner.visibility = View.VISIBLE
                    attachmentBanner.text = "Attached file: ${out.name}"
                }
            }
        }
    }

    private fun downloadWebFile(urlStr: String, contentDisposition: String?, mimeType: String?) {
        statusText.text = "Downloading file..."
        thread {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10000
                    readTimeout = 30000
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    mainHandler.post { Toast.makeText(this, "Download failed (HTTP $code)", Toast.LENGTH_SHORT).show() }
                    return@thread
                }
                val guessedName = android.webkit.URLUtil.guessFileName(urlStr, contentDisposition, mimeType)
                val dir = File(filesDir, "nova_downloads").apply { mkdirs() }
                val out = File(dir, guessedName)
                conn.inputStream.use { inp -> FileOutputStream(out).use { fos -> inp.copyTo(fos) } }
                conn.disconnect()
                mainHandler.post {
                    statusText.text = "Downloaded: ${out.name}"
                    Toast.makeText(this, "Saved ${out.name} (${out.length() / 1024} KB)", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                mainHandler.post {
                    Toast.makeText(this, "Download error: ${e.message?.take(80)}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun readAndSummarizeCurrentPage() {
        statusText.text = "Reading website content..."
        evalJsSync("""
            (function(){
              return JSON.stringify({
                title: document.title || '',
                url: location.href,
                text: (document.body ? document.body.innerText : '').slice(0, 4500)
              });
            })();
        """.trimIndent()) { rawJson ->
            val clean = unquoteJsJson(rawJson)
            val obj = runCatching { JSONObject(clean) }.getOrNull()
            val text = obj?.optString("text").orEmpty()
            val title = obj?.optString("title").orEmpty()
            if (text.isBlank()) {
                showInfoDialog("Page Reader", "No readable text found on this page yet.")
                return@evalJsSync
            }
            if (!PhoneInfoHelper.isOnline(this) || !Prefs.hasAi(this)) {
                showInfoDialog(title.ifEmpty { "Page Text" }, text.take(1600))
                return@evalJsSync
            }
            thread {
                val summary = GeminiClient.askWithAgentPrompt(
                    this,
                    "Summarize the visible webpage content clearly in 3-5 bullet lines. Stick strictly to the text.",
                    "Title: $title\nURL: ${obj?.optString("url")}\n\n$text",
                    keepContext = false,
                    maxTokens = 550
                )
                mainHandler.post {
                    statusText.text = "Page summarized"
                    showInfoDialog(title.ifEmpty { "Web Summary" }, summary)
                }
            }
        }
    }

    private fun captureWebViewBitmap(): Bitmap? {
        val w = webView.width.coerceAtLeast(1)
        val h = webView.height.coerceAtLeast(1)
        if (w <= 1 || h <= 1) return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        webView.draw(canvas)
        return bmp
    }

    private fun captureAndAnalyzeScreenshot() {
        val bmp = captureWebViewBitmap() ?: return
        statusText.text = "Analyzing visual screenshot..."
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 75, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        bmp.recycle()

        if (!PhoneInfoHelper.isOnline(this) || !Prefs.hasAi(this)) {
            Toast.makeText(this, "Screenshot captured. Save an AI Vision key in Settings for visual analysis.", Toast.LENGTH_LONG).show()
            return
        }
        thread {
            val reply = GeminiClient.askWithImageBase64(
                this,
                "image/jpeg",
                b64,
                "Describe what is visible on this webpage screenshot and list the main buttons, forms, or actions available."
            )
            mainHandler.post {
                statusText.text = "Visual analysis ready"
                showInfoDialog("Visual Web Inspection", reply)
            }
        }
    }

    // ------------------------------------------------------------------ Multi-Step Autonomous Web Loop

    private fun runAutonomousGoal(goal: String) {
        if (!Prefs.hasAi(this)) {
            Toast.makeText(this, "Save an AI key in Settings to run autonomous Web Agent steps.", Toast.LENGTH_LONG).show()
            return
        }
        AiRouter.resetCancellation()
        agentRunning.set(true)
        agentCancelled.set(false)
        btnRunGoal.text = "Stop"
        statusText.text = "Planning web workflow..."
        FloatingOrbService.setGlow(this, true)
        FloatingOrbService.postBubble(this, "Web Agent shuru ho gaya", goal.take(80), 10_000L)

        thread {
            val trace = ArrayList<String>()
            var lastActionSig = ""
            var repeatCount = 0
            var finalMsg = "Web workflow stopped."
            val autoSend = Prefs.autoSendCrossApp(this)

            try {
                for (step in 1..MAX_WEB_STEPS) {
                    if (agentCancelled.get() || AiRouter.isCancelled()) {
                        finalMsg = "Web Agent stopped by user."
                        break
                    }
                    mainHandler.post { statusText.text = "Step $step/$MAX_WEB_STEPS: Checking popups & DOM..." }

                    // Dismiss obstructive cookie banners, promotional popups, or video ads automatically
                    val popupDismissed = dismissWebPopupsBlocking()
                    if (popupDismissed.isNotEmpty() && !popupDismissed.startsWith("none")) {
                        trace.add("Step $step: auto_skip_ad -> $popupDismissed")
                        FloatingOrbService.postBubble(this, "Ad / popup skip kiya ✨", popupDismissed, 6_000L)
                        Thread.sleep(700L)
                    }

                    val domJson = readDomSnapshotBlocking()
                    if (domJson == null) {
                        finalMsg = "Could not inspect page DOM."
                        break
                    }

                    val next = decideNextWebAction(goal, trace, domJson, autoSend)
                    if (next == null) {
                        finalMsg = "AI planner returned invalid web step."
                        break
                    }

                    val action = next.optString("action", "done").lowercase(Locale.ROOT)
                    val target = next.optString("target", "").trim()
                    val value = next.optString("value", "").trim()
                    val reason = next.optString("reason", "").trim()

                    val sig = "$action|$target|$value"
                    if (sig == lastActionSig && action != "wait") {
                        repeatCount++
                        if (repeatCount >= 2) {
                            finalMsg = "Loop detected on '$action' — stopped safely."
                            break
                        }
                    } else {
                        lastActionSig = sig
                        repeatCount = 0
                    }

                    if (hardBlockedWebRegex.containsMatchIn("$action $target $reason")) {
                        finalMsg = "Blocked payment/password/delete action safely."
                        break
                    }

                    if (action == "done") {
                        finalMsg = reason.ifEmpty { "Web task completed!" }
                        break
                    }
                    if (action == "fail") {
                        finalMsg = reason.ifEmpty { "Could not complete web task." }
                        break
                    }

                    // Safety confirmation gate before publishing, posting, or sending (unless Hands-Free Auto-Send is enabled)
                    val needsConfirm = Prefs.webRequireSensitiveConfirm(this) && !autoSend &&
                        (action == "ask_confirm" ||
                            (action in setOf("click", "submit") &&
                                (sensitiveActionRegex.containsMatchIn(target) || sensitiveActionRegex.containsMatchIn(reason))))

                    if (needsConfirm) {
                        FloatingOrbService.postBubble(this, "Confirm Web Action", "${action}: ${target.ifEmpty { reason }}", 15_000L)
                        val approved = requestUserConfirmationBlocking(
                            title = "Confirm Web Action",
                            detail = "Nova is ready to $action '${target.ifEmpty { reason }}'.\n\nPreview this page carefully before confirming."
                        )
                        if (!approved) {
                            finalMsg = "Paused/cancelled before sensitive action: ${target.ifEmpty { reason }}."
                            break
                        }
                        if (action == "ask_confirm") {
                            trace.add("Step $step: User confirmed '$reason'")
                            continue
                        }
                    } else if (action == "ask_confirm" && autoSend) {
                        trace.add("Step $step: Hands-Free Auto-Send active, continuing '$reason'")
                        continue
                    }

                    mainHandler.post { statusText.text = "Step $step: $action ${target.take(24)}" }
                    FloatingOrbService.postBubble(this, reason.ifEmpty { "Web step: $action" }, target.take(60), 8_000L)
                    val execNote = executeWebActionBlocking(action, target, value)
                    trace.add("Step $step: $action($target) -> $execNote")
                    Thread.sleep(if (action == "wait") 2600L else 1200L)
                }
            } catch (e: Exception) {
                finalMsg = "Web Agent error: ${e.message?.take(120)}"
            } finally {
                agentRunning.set(false)
                FloatingOrbService.setGlow(this, false)
                FloatingOrbService.postBubble(this, "Web Agent Done", finalMsg.take(80), 9_000L)
                mainHandler.post {
                    btnRunGoal.text = "Run Agent"
                    statusText.text = finalMsg.take(60)
                    showInfoDialog("Web Agent Result", "$finalMsg\n\nTrace:\n${trace.joinToString("\n")}")
                }
            }
        }
    }

    private fun decideNextWebAction(goal: String, trace: List<String>, domJson: String, autoSend: Boolean): JSONObject? {
        val sys = """
You are Nova's Autonomous Web Browser Agent.
Choose ONE next browser action as JSON ONLY:
{"action":"open_url|click|type|enter|scroll|trigger_upload|skip_ad|wait|ask_confirm|done|fail","target":"url or text/selector/label","value":"text to type or up/down","reason":"short explanation in Hinglish"}
Rules:
- Judge the latest DOM snapshot before acting again.
- Never enter passwords, OTPs, bank, purchase, delete, or card details -> return "fail".
- If a cookie modal, ad banner, interstitial, "Skip Ad", "No thanks", "Not now", or "×" popup blocks the page, use "skip_ad".
- If a page is still generating an image/reply/upload, use "wait".
- If an image/file attachment is queued (${attachedUploadFile?.name ?: "none"}) and a file input exists, use "trigger_upload".
- AUTO_SEND=$autoSend: if false, return "ask_confirm" before final Publish/Post/Send; if true, tap the non-payment Publish/Send button and verify on the next DOM before "done".
Output ONLY valid JSON.
""".trimIndent()
        val prompt = "Goal: $goal\nAttached file: ${attachedUploadFile?.name ?: "none"}\nAUTO_SEND=$autoSend\nPrevious steps:\n${trace.takeLast(8).joinToString("\n").ifEmpty { "(none)" }}\n\nDOM Snapshot:\n${domJson.take(6500)}"
        val reply = GeminiClient.askWithAgentPrompt(this, sys, prompt, keepContext = false, maxTokens = 360, task = AiTaskType.REASONING)
        val start = reply.indexOf('{')
        val end = reply.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { JSONObject(reply.substring(start, end + 1)) }.getOrNull()
    }

    private fun dismissWebPopupsBlocking(): String {
        val latch = CountDownLatch(1)
        var out = "none"
        val js = """
            (function(){
              var labels = ['skip ad','skip video','close ad','dismiss ad','no thanks','not now','maybe later','accept all','reject all','i agree','dismiss','close'];
              var nodes = document.querySelectorAll('button,a,[role="button"],.close,[aria-label*="close" i],[aria-label*="skip" i],[class*="skip" i]');
              for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                var r = el.getBoundingClientRect();
                if (r.width === 0 || r.height === 0) continue;
                var txt = ((el.innerText || el.value || el.getAttribute('aria-label') || el.title || '') + '').toLowerCase().trim();
                var cls = (el.className || '') + ' ' + (el.id || '');
                for (var j = 0; j < labels.length; j++) {
                  if (txt === labels[j] || txt.indexOf('skip ad') === 0 || txt.indexOf('close ad') === 0) {
                    el.click();
                    return 'dismissed: ' + txt.slice(0,25);
                  }
                }
                if ((txt === '×' || txt === '✕' || txt === 'x') && /ad|modal|popup|banner|overlay|cookie|consent/i.test(cls + ' ' + (el.parentElement ? el.parentElement.className : ''))) {
                  el.click();
                  return 'dismissed modal x';
                }
              }
              return 'none';
            })();
        """.trimIndent()
        mainHandler.post {
            webView.evaluateJavascript(js) { res ->
                out = unquoteJsJson(res)
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return out
    }

    private fun readDomSnapshotBlocking(): String? {
        val latch = CountDownLatch(1)
        var out: String? = null
        val js = """
            (function(){
              var els = [];
              var nodes = document.querySelectorAll('a,button,input,textarea,select,[role="button"],[role="textbox"]');
              for (var i = 0; i < nodes.length && els.length < 70; i++) {
                var n = nodes[i];
                var r = n.getBoundingClientRect();
                if (r.width === 0 && r.height === 0) continue;
                var type = (n.getAttribute('type') || '').toLowerCase();
                if (type === 'password') continue;
                var lbl = (n.innerText || n.value || n.placeholder || n.getAttribute('aria-label') || n.name || n.id || '').trim().replace(/\s+/g,' ').slice(0,55);
                els.push({tag:n.tagName.toLowerCase(), type:type, label:lbl, id:n.id||'', name:n.name||''});
              }
              return JSON.stringify({
                url: location.href,
                title: document.title,
                text: (document.body ? document.body.innerText : '').replace(/\s+/g,' ').slice(0,2200),
                elements: els
              });
            })();
        """.trimIndent()
        mainHandler.post {
            webView.evaluateJavascript(js) { res ->
                out = unquoteJsJson(res)
                latch.countDown()
            }
        }
        latch.await(5, TimeUnit.SECONDS)
        return out
    }

    private fun executeWebActionBlocking(action: String, target: String, value: String): String {
        if (action == "skip_ad") {
            val d = dismissWebPopupsBlocking()
            if (d != "none") return d
        }
        val latch = CountDownLatch(1)
        var note = "ok"
        mainHandler.post {
            when (action) {
                "open_url" -> {
                    webView.loadUrl(normalizeTargetUrl(target))
                    note = "navigated"
                    latch.countDown()
                }
                "scroll" -> {
                    val dy = if (value.equals("up", true) || target.equals("up", true)) -700 else 700
                    webView.evaluateJavascript("window.scrollBy(0, $dy); 'scrolled';") {
                        note = "scrolled"
                        latch.countDown()
                    }
                }
                "wait" -> {
                    note = "waited"
                    latch.countDown()
                }
                "enter" -> {
                    val js = """
                        (function(){
                          var el = document.activeElement;
                          if (el) {
                            el.dispatchEvent(new KeyboardEvent('keydown', {key:'Enter', keyCode:13, which:13, bubbles:true}));
                            el.dispatchEvent(new KeyboardEvent('keyup', {key:'Enter', keyCode:13, which:13, bubbles:true}));
                            if (el.form) el.form.submit();
                            return 'sent enter';
                          }
                          return 'no active element';
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js) { r ->
                        note = unquoteJsJson(r)
                        latch.countDown()
                    }
                }
                "trigger_upload" -> {
                    val js = """
                        (function(){
                          var f = document.querySelector('input[type="file"]');
                          if (f) { f.click(); return 'clicked file input'; }
                          return 'no file input found';
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js) { r ->
                        note = unquoteJsJson(r)
                        latch.countDown()
                    }
                }
                "type" -> {
                    val tEsc = JSONObject.quote(target.lowercase(Locale.ROOT))
                    val vEsc = JSONObject.quote(value)
                    val js = """
                        (function(){
                          var q = $tEsc;
                          var val = $vEsc;
                          var inputs = document.querySelectorAll('input:not([type="password"]),textarea,[contenteditable="true"],[role="textbox"]');
                          for (var i=0;i<inputs.length;i++){
                            var el = inputs[i];
                            var meta = ((el.placeholder||'')+' '+(el.name||'')+' '+(el.id||'')+' '+(el.getAttribute('aria-label')||'')).toLowerCase();
                            if (!q || meta.indexOf(q) !== -1) {
                              el.focus();
                              if (el.isContentEditable) el.innerText = val; else el.value = val;
                              el.dispatchEvent(new Event('input', {bubbles:true}));
                              el.dispatchEvent(new Event('change', {bubbles:true}));
                              return 'typed into ' + (meta || el.tagName);
                            }
                          }
                          return 'input not found';
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js) { r ->
                        note = unquoteJsJson(r)
                        latch.countDown()
                    }
                }
                else -> { // click / submit / skip_ad fallback
                    val tEsc = JSONObject.quote(target.lowercase(Locale.ROOT))
                    val js = """
                        (function(){
                          var q = $tEsc;
                          var nodes = document.querySelectorAll('a,button,input[type="submit"],[role="button"]');
                          for (var i=0;i<nodes.length;i++){
                            var el = nodes[i];
                            var txt = ((el.innerText||el.value||el.getAttribute('aria-label')||el.title||'')+'').toLowerCase().trim();
                            if (txt && (txt === q || txt.indexOf(q) !== -1)) {
                              el.scrollIntoView({block:'center'});
                              el.click();
                              return 'clicked ' + txt.slice(0,32);
                            }
                          }
                          return 'element not found';
                        })();
                    """.trimIndent()
                    webView.evaluateJavascript(js) { r ->
                        note = unquoteJsJson(r)
                        latch.countDown()
                    }
                }
            }
        }
        latch.await(6, TimeUnit.SECONDS)
        return note
    }

    private fun requestUserConfirmationBlocking(title: String, detail: String): Boolean {
        val latch = CountDownLatch(1)
        var approved = false
        mainHandler.post {
            val previewBmp = captureWebViewBitmap()
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(40, 24, 40, 12)
            }
            if (previewBmp != null) {
                container.addView(ImageView(this).apply {
                    setImageBitmap(previewBmp)
                    adjustViewBounds = true
                    maxHeight = (resources.displayMetrics.density * 220).toInt()
                })
            }
            container.addView(TextView(this).apply {
                text = detail
                setPadding(0, 20, 0, 0)
            })
            AlertDialog.Builder(this)
                .setTitle(title)
                .setView(container)
                .setCancelable(false)
                .setPositiveButton("Confirm & Proceed") { _, _ ->
                    approved = true
                    previewBmp?.recycle()
                    latch.countDown()
                }
                .setNegativeButton("Cancel") { _, _ ->
                    approved = false
                    previewBmp?.recycle()
                    latch.countDown()
                }
                .show()
        }
        latch.await(90, TimeUnit.SECONDS)
        return approved
    }

    private fun evalJsSync(js: String, onDone: (String?) -> Unit) {
        mainHandler.post { webView.evaluateJavascript(js, onDone) }
    }

    private fun unquoteJsJson(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            if (raw.startsWith("\"")) JSONObject("{\"v\":$raw}").getString("v") else raw
        }.getOrDefault(raw)
    }

    private fun showInfoDialog(title: String, body: String) {
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(body)
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onDestroy() {
        agentCancelled.set(true)
        runCatching { webView.destroy() }
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            AuraTapBurstOverlay.install(this).spawnBurstRaw(ev.rawX, ev.rawY)
        }
        return super.dispatchTouchEvent(ev)
    }
}
