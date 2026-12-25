package com.nova.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper

/**
 * Android-compliant Screen Understanding & Contextual Overlay Actions (Nova v11.0):
 *   1) Explain current screen via Accessibility UI tree (skips password fields).
 *   2) Contextual Overlay Translate ("Isko translate karo" / "Screen translate karo").
 *   3) Contextual Overlay Smart Reply Draft ("Iska reply draft karo" -> copies ready reply to clipboard).
 *   4) User-selected screenshot / Camera Lens analysis via Multimodal Vision.
 */
object ScreenAnalyzer {

    fun analyzeCurrentScreen(context: Context, userQuestion: String = "Explain what is shown on my screen right now."): String {
        val acc = NovaAccessibility.instance
            ?: return "Current screen samajhne ke liye Settings tab me Accessibility ON karo, ya Hub tab se Camera Lens / screenshot analyze karo."

        val live = acc.captureLiveScreen()
        val graph = live?.graph
        val treeSummary = graph?.let { UiScreenMapper.readVisibleScreenSummary(it) }.orEmpty()
        val snapshot = graph?.promptText ?: acc.captureReadableScreen().orEmpty()
        val needsVision = UiScreenMapper.shouldUseVisionForScreenRead(userQuestion, graph)

        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            if (treeSummary.isNotBlank()) return "Screen par yeh dikh raha hai: $treeSummary"
            val preview = snapshot.lines().take(6).joinToString(" | ")
            return if (preview.isNotBlank()) "Offline screen preview: $preview"
            else "Screen ka readable text abhi capture nahi ho paya."
        }

        if (needsVision) {
            val base64Jpeg = acc.captureScreenBase64Jpeg()
            if (!base64Jpeg.isNullOrBlank()) {
                val visionPrompt = buildString {
                    append("User question: ").append(userQuestion)
                    append("\nDescribe clearly what is actually visible on this phone screen (photo, reel, meme, video, chart, UI) in 1 to 3 natural Roman Hinglish sentences. Never use Devanagari Hindi script or markdown symbols.")
                    if (treeSummary.isNotBlank()) {
                        append("\nAccessibility context: ").append(treeSummary.take(800))
                    }
                }
                val visionReply = GeminiClient.askWithImageBase64(context, "image/jpeg", base64Jpeg, visionPrompt)
                if (visionReply.isNotBlank()) return visionReply
            }
        }

        if (snapshot.isBlank() && treeSummary.isBlank()) {
            return "Screen ka readable text abhi capture nahi ho paya. Dobara try karo."
        }

        val sys = "You are Nova, a warm Indian friend reading the user's screen aloud. Reply in 1 to 3 crisp, natural Roman Hinglish sentences (NEVER Devanagari script, NEVER markdown symbols like ** or ##). Never guess hidden passwords or sensitive data."
        val prompt = "User question: $userQuestion\n\nVisible screen summary:\n$treeSummary\n\nScreen elements:\n${snapshot.take(4500)}"
        return GeminiClient.askWithAgentPrompt(context, sys, prompt, keepContext = true, maxTokens = 360)
    }

    fun translateCurrentScreen(context: Context, rawRequest: String): String {
        val acc = NovaAccessibility.instance
            ?: return "Screen translate karne ke liye Settings tab me Nova Accessibility ON karo."
        val snapshot = acc.captureReadableScreen()
        if (snapshot.isNullOrBlank()) return "Screen par translate karne ke liye readable text nahi mila."
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            return "Screen translate karne ke liye internet aur AI API key chahiye."
        }
        val target = if (rawRequest.lowercase().contains("english")) "clear natural English" else "simple Roman Hinglish"
        val sys = "You are Nova's Overlay Translator. Extract the main visible message/article text from the Android screen elements and translate it cleanly into $target in 2 to 4 concise sentences (no markdown, ignore UI button labels)."
        val reply = GeminiClient.askWithAgentPrompt(context, sys, snapshot.take(4500), keepContext = false, maxTokens = 380)
        copyToClipboardSafe(context, reply)
        return "$reply (Clipboard par copy kar diya hai.)"
    }

    fun draftReplyForCurrentScreen(context: Context, rawRequest: String): String {
        val acc = NovaAccessibility.instance
            ?: return "Screen ke message ka reply draft karne ke liye Settings tab me Nova Accessibility ON karo."
        val snapshot = acc.captureReadableScreen()
        if (snapshot.isNullOrBlank()) return "Screen par koi readable chat ya message nahi mila."
        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            return "Smart reply draft karne ke liye internet aur AI API key chahiye."
        }
        val sys = "You are Nova's Smart Reply Drafter. Read the latest incoming chat/email message visible on the Android screen and write ONLY ONE short, natural, polite reply in Roman Hinglish or English matching the conversation language (no quotes, no explanation, no markdown)."
        val prompt = "User instruction: $rawRequest\n\nVisible screen elements:\n${snapshot.take(4500)}"
        val draft = GeminiClient.askWithAgentPrompt(context, sys, prompt, keepContext = false, maxTokens = 160).trim()
        if (draft.isNotBlank() && !draft.startsWith("No AI key") && !draft.contains("error", ignoreCase = true)) {
            copyToClipboardSafe(context, draft)
            return "Suggested reply (copied to clipboard — paste karke bhej do): $draft"
        }
        return draft
    }

    private fun copyToClipboardSafe(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("nova_overlay", text))
            }
        }
    }

    fun analyzeScreenshotUri(context: Context, uri: Uri, question: String = "Explain what is displayed in this screen capture."): String {
        return FileAssistant.loadAndSummarize(context, uri).let { summary ->
            if (question.isNotBlank() && !question.startsWith("Explain what is displayed")) {
                FileAssistant.answerQuestion(context, question)
            } else summary
        }
    }
}
