package com.nova.assistant

import android.content.Context
import android.content.Intent
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

enum class ActionStatus {
    COMPLETED,
    FAILED,
    NEEDS_PERMISSION,
    NEEDS_CONFIRMATION,
    UNSUPPORTED
}

data class ActionResult(
    val status: ActionStatus,
    val message: String,
    val agent: AgentType = AgentType.MAIN_ASSISTANT,
    val artifactFile: File? = null
)

data class ActiveTaskState(
    val kind: String,
    val description: String,
    val awaitingSlot: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

data class PlanStep(
    val agent: AgentType,
    val action: String,
    val input: String
)

/**
 * Multi-Agent Autonomous Orchestrator:
 * - Plans multi-step cross-agent workflows (e.g. Image -> Web Upload, Deep Research -> PDF, Video Script -> Subtitles)
 * - Enforces execution step caps, duplicate-step loop detection, cancellation, error recovery & confirmation gates
 * - Records structured AgentStepEntry traces in NovaState for live UI progress tracking
 */
object NovaOrchestrator {

    const val MAX_AUTONOMOUS_STEPS = 8

    @Volatile
    var activeTask: ActiveTaskState? = null
        private set

    private val cancelRequested = AtomicBoolean(false)

    fun cancelAutonomousRun() {
        cancelRequested.set(true)
        AiRouter.cancelActiveRequest()
        NovaState.setTaskProgress(false, NovaState.taskGoal, "Cancelled by user")
    }

    fun clearActiveTask() {
        activeTask = null
        cancelRequested.set(false)
        NovaState.setTaskProgress(false, "", "Idle")
    }

    fun hasActiveTask(): Boolean {
        val t = activeTask ?: return false
        if (System.currentTimeMillis() - t.createdAtMs > 180_000L) {
            activeTask = null
            return false
        }
        return true
    }

    fun classifyOutcome(reply: String): ActionStatus {
        val l = reply.lowercase(Locale.ROOT)
        return when {
            l.contains("haan ya nahi") || l.contains("say yes or no") || l.contains("confirm") -> ActionStatus.NEEDS_CONFIRMATION
            l.contains("permission") || l.contains("accessibility") || l.contains("allow ") || l.contains("dnd access") -> ActionStatus.NEEDS_PERMISSION
            l.contains("unsupported") || l.contains("available nahi") || l.contains("hardware nahi mila") || l.contains("unavailable") -> ActionStatus.UNSUPPORTED
            l.contains("error") || l.contains("failed") || l.contains("nahi ho paya") || l.contains("could not") -> ActionStatus.FAILED
            else -> ActionStatus.COMPLETED
        }
    }

    fun detectImagePreset(raw: String): ImageStudioManager.StudioPreset {
        val l = raw.lowercase(Locale.ROOT)
        return when {
            l.contains("logo") -> ImageStudioManager.StudioPreset.LOGO
            l.contains("thumbnail") -> ImageStudioManager.StudioPreset.THUMBNAIL
            l.contains("poster") -> ImageStudioManager.StudioPreset.POSTER
            l.contains("banner") -> ImageStudioManager.StudioPreset.BANNER
            else -> ImageStudioManager.StudioPreset.REALISTIC
        }
    }

    fun extractWebsiteTarget(raw: String): String {
        val urlMatch = Regex("https?://[^\\s)]+", RegexOption.IGNORE_CASE).find(raw)
        if (urlMatch != null) return urlMatch.value
        val domainMatch = Regex("\\b([a-zA-Z0-9-]+\\.(?:com|in|org|io|net|ai|dev)(?:/[^\\s]*)?)\\b").find(raw)
        return domainMatch?.groupValues?.get(1)?.let { "https://$it" }.orEmpty()
    }

    /**
     * Pure-JVM testable multi-step workflow planner for cross-agent requests.
     */
    fun detectMultiStepPlan(rawInput: String): List<PlanStep> {
        val clean = HinglishConverter.toHinglish(rawInput).trim()
        val l = clean.lowercase(Locale.ROOT)

        // Pipeline 1: Image generation + Website upload + preview confirmation
        val wantsImage = (l.contains("image") || l.contains("photo") || l.contains("logo") || l.contains("banner") || l.contains("poster") || l.contains("thumbnail")) &&
            (l.contains("generate") || l.contains("create") || l.contains("banao") || l.contains("draw"))
        val wantsWebUpload = l.contains("upload") || l.contains("website") || extractWebsiteTarget(clean).isNotEmpty()
        if (wantsImage && wantsWebUpload) {
            return listOf(
                PlanStep(AgentType.IMAGE, "generate_image", clean),
                PlanStep(AgentType.WEB, "open_web_upload", clean)
            )
        }

        // Pipeline 2: Deep Web Research + Document Report (PDF/DOCX/MD)
        val wantsResearch = l.contains("research") || l.contains("compare websites")
        val wantsDocReport = l.contains("pdf") || l.contains("docx") || l.contains("report") || l.contains("markdown")
        if (wantsResearch && wantsDocReport) {
            return listOf(
                PlanStep(AgentType.RESEARCH, "deep_research", clean),
                PlanStep(AgentType.FILE, "export_report", clean)
            )
        }

        // Pipeline 3: Video Script + Subtitles/Short Reel
        val wantsVideoScript = (l.contains("video") || l.contains("reel")) && l.contains("script") &&
            (l.contains("subtitle") || l.contains("caption") || l.contains("srt") || l.contains("vtt") || l.contains("reel"))
        if (wantsVideoScript) {
            return listOf(
                PlanStep(AgentType.VIDEO, "write_script", clean),
                PlanStep(AgentType.VIDEO, "export_subtitles", clean)
            )
        }

        return emptyList()
    }

    fun executeAutonomousPipeline(context: Context, rawRequest: String, steps: List<PlanStep>): ActionResult {
        cancelRequested.set(false)
        NovaState.setTaskProgress(true, rawRequest.take(64), "Running ${steps.size}-step workflow")
        val seenSignatures = HashSet<String>()
        val outputs = ArrayList<String>()
        var sharedImageFile: File? = null
        var sharedTextBody = ""
        var sharedDocFile: File? = null

        for ((idx, step) in steps.take(MAX_AUTONOMOUS_STEPS).withIndex()) {
            if (cancelRequested.get() || AiRouter.isCancelled()) {
                NovaState.recordAgentStep(step.agent.displayName, step.action, "CANCELLED", "Stopped by user")
                NovaState.setTaskProgress(false, rawRequest.take(64), "Cancelled")
                return ActionResult(ActionStatus.FAILED, "Autonomous workflow cancelled.", step.agent)
            }
            val sig = "${step.agent}:${step.action}:${step.input.take(60)}"
            if (!seenSignatures.add(sig)) {
                NovaState.recordAgentStep(step.agent.displayName, step.action, "LOOP_GUARD", "Skipped repeated step")
                break
            }

            NovaState.update(activeAgent = step.agent.displayName)
            NovaState.setTaskProgress(true, rawRequest.take(64), "Step ${idx + 1}/${steps.size}: ${step.action}")

            when (step.action) {
                "generate_image" -> {
                    val preset = detectImagePreset(step.input)
                    val prompt = step.input
                        .replace(Regex("(?i)\\b(and\\s+upload.*|to\\s+my\\s+website.*|aur\\s+website.*)\\b"), "")
                        .trim()
                        .ifEmpty { step.input }
                    val res = ImageStudioManager.generateImages(context, prompt, preset, variations = 1)
                    if (!res.ok || res.images.isEmpty()) {
                        NovaState.recordAgentStep(step.agent.displayName, step.action, "FAILED", res.message)
                        NovaState.setTaskProgress(false, rawRequest.take(64), "Failed at image generation")
                        // Open Image Studio directly so user can inspect provider key/settings
                        runCatching {
                            context.startActivity(
                                Intent(context, ImageStudioActivity::class.java)
                                    .putExtra(ImageStudioActivity.EXTRA_PROMPT, prompt)
                                    .putExtra(ImageStudioActivity.EXTRA_TARGET_SITE_URL, extractWebsiteTarget(step.input))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                        return ActionResult(ActionStatus.FAILED, "${res.message} Image Studio khol diya hai.", AgentType.IMAGE)
                    }
                    sharedImageFile = res.images.first().file
                    outputs.add("Step 1 (Image Agent): Generated ${sharedImageFile.name} via ${res.images.first().providerLabel}.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", sharedImageFile.name)
                }

                "open_web_upload" -> {
                    val targetUrl = extractWebsiteTarget(step.input)
                    val i = Intent(context, WebAgentActivity::class.java).apply {
                        putExtra(WebAgentActivity.EXTRA_URL, targetUrl)
                        sharedImageFile?.let { putExtra(WebAgentActivity.EXTRA_UPLOAD_FILE, it.absolutePath) }
                        putExtra(
                            WebAgentActivity.EXTRA_GOAL,
                            "Upload the generated image, prepare content preview, and ask user confirmation before publishing."
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(i) }
                    val msg = if (targetUrl.isNotEmpty()) {
                        "Step 2 (Web Agent): Opened $targetUrl with ${sharedImageFile?.name ?: "image"} queued for upload. Web Agent will preview and ask confirmation before publishing."
                    } else {
                        "Step 2 (Web Agent): Opened Web Agent with ${sharedImageFile?.name ?: "image"} ready — enter your website URL, attach/upload, and confirm before publishing."
                    }
                    outputs.add(msg)
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "NEEDS_CONFIRMATION", msg)
                }

                "deep_research" -> {
                    val (report, _) = WebResearchHelper.deepResearchReport(context, step.input, createPdf = false)
                    sharedTextBody = report
                    outputs.add("Step 1 (Research Agent): Verified multi-source research complete (${report.length} chars).")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", report.take(120))
                }

                "export_report" -> {
                    val fmt = DocumentGenerator.detectFormat(step.input)
                    val title = step.input.replace(Regex("(?i)\\b(research|report|pdf|docx|create|banao|save)\\b"), " ")
                        .replace(Regex("\\s+"), " ").trim().ifEmpty { "Nova Research Report" }
                    val doc = DocumentGenerator.generateFromTopicOrBody(
                        context,
                        title,
                        sharedTextBody.ifBlank { step.input },
                        fmt,
                        useAiToExpand = sharedTextBody.isBlank()
                    )
                    sharedDocFile = doc.file
                    outputs.add("Step 2 (Document Agent): Saved ${doc.format.label} '${doc.file.name}' (${doc.bytesCount / 1024} KB).")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", doc.file.name)
                }

                "write_script" -> {
                    sharedTextBody = VideoStudioManager.generateVideoScript(context, step.input, 30)
                    outputs.add("Step 1 (Video Agent): Video script prepared.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", sharedTextBody.take(120))
                }

                "export_subtitles" -> {
                    val vtt = step.input.lowercase(Locale.ROOT).contains("vtt")
                    val subFile = VideoStudioManager.saveSubtitlesFile(context, "nova_script", sharedTextBody.ifBlank { step.input }, vtt = vtt)
                    sharedDocFile = subFile
                    outputs.add("Step 2 (Video Agent): Exported captions file ${subFile.name}.")
                    NovaState.recordAgentStep(step.agent.displayName, step.action, "COMPLETED", subFile.name)
                }
            }
        }

        val combined = if (sharedTextBody.isNotBlank() && outputs.any { it.contains("Research") || it.contains("Video") }) {
            outputs.joinToString("\n") + "\n\n" + sharedTextBody.take(1200)
        } else {
            outputs.joinToString("\n")
        }
        val finalStatus = classifyOutcome(combined)
        NovaState.setTaskProgress(false, rawRequest.take(64), "Completed (${outputs.size} steps)")
        return ActionResult(finalStatus, combined, steps.lastOrNull()?.agent ?: AgentType.MAIN_ASSISTANT, sharedDocFile ?: sharedImageFile)
    }

    fun extractTravelDestination(raw: String): String {
        val clean = HinglishConverter.toHinglish(raw).trim()
        val m1 = Regex("(?:travel plan|trip plan|trip|safar|yatra)\\s+(?:for|to|ke liye|ka|ki)\\s+([a-zA-Z][a-zA-Z\\s]{1,30})", RegexOption.IGNORE_CASE).find(clean)
        val m2 = Regex("([a-zA-Z][a-zA-Z\\s]{1,28})\\s+(?:ka|ki|ke liye)\\s+(?:travel plan|trip plan|trip|yatra)", RegexOption.IGNORE_CASE).find(clean)
        val m3 = Regex("(?:kal|tomorrow|aaj|parso|next week|mujhe|main|hum|going to|travel to)\\s+(?:kal\\s+|aaj\\s+|tomorrow\\s+)?([a-zA-Z][a-zA-Z\\s]{1,24})\\s+(?:jaana|jana|jaane|ja raha|jaa raha|travel karna)", RegexOption.IGNORE_CASE).find(clean)
        val rawDest = (m1?.groupValues?.get(1) ?: m2?.groupValues?.get(1) ?: m3?.groupValues?.get(1)).orEmpty()
        return rawDest
            .replace(Regex("\\b(banao|prepare|karo|please|mera|my|nova|plan|ready)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun tryContinueActiveTask(context: Context, userInput: String): String? {
        if (!hasActiveTask()) return null
        val t = activeTask ?: return null
        val lower = userInput.lowercase(Locale.ROOT).trim()
        if (lower in setOf("cancel", "chhodo", "rehne do", "stop", "nahi")) {
            clearActiveTask()
            return "Active task cancel kar diya hai."
        }
        if (t.kind == "travel_plan" && t.awaitingSlot == "destination") {
            val dest = userInput.replace(Regex("^(?:for|to|main|hum)?\\s*", RegexOption.IGNORE_CASE), "").trim()
            if (dest.length >= 2) {
                clearActiveTask()
                return executeTravelPlanWorkflow(context, dest, userInput)
            }
        }
        return null
    }

    fun executeTravelPlanWorkflow(context: Context, destinationHint: String, rawRequest: String): String {
        val dest = destinationHint.ifBlank { extractTravelDestination(rawRequest) }
        if (dest.isBlank()) {
            activeTask = ActiveTaskState(
                kind = "travel_plan",
                description = "Prepare travel plan",
                awaitingSlot = "destination"
            )
            return "Zaroor! Aap kis jagah (destination) ka travel plan banana chahte ho? Shehar ya station ka naam bolo."
        }

        NovaState.update(activeAgent = "Orchestrator (Travel + Planner)")
        val sections = ArrayList<String>()
        sections.add("Travel Plan ready for $dest:")

        val checklist = RailRadarHelper.getChecklist(context)
        val pendingItems = checklist.filter { !it.checked }.map { it.name }
        sections.add(
            if (pendingItems.isEmpty()) "1. Packing Checklist: Sabhi items packed hain."
            else "1. Packing Checklist (${pendingItems.size} pending): ${pendingItems.take(5).joinToString(", ")}."
        )

        val trainNo = RailRadarHelper.extractTrainNumber(rawRequest) ?: RailRadarHelper.recentTrainNo()
        if (!trainNo.isNullOrBlank()) {
            val trainNote = if (PhoneInfoHelper.isOnline(context) && Prefs.railRadarKey(context).isNotEmpty()) {
                RailRadarHelper.getLiveTrainStatusVoice(context, "train $trainNo status")
            } else {
                "Remembered Train $trainNo — live status dekhne ke liye bolo 'Train $trainNo status'."
            }
            sections.add("2. Train Info: $trainNote")
        } else {
            sections.add("2. Transport: Train status dekhne ke liye train number bolo, ya '$dest ka rasta dikhao' bolo.")
        }

        val weather = if (PhoneInfoHelper.isOnline(context)) NearbyPlacesHelper.fetchWeather(context)
        else "Offline mode — internet ON hone par live weather check kar sakte ho."
        sections.add("3. Weather: $weather")

        DailyPlannerStore.addTask(context, "Travel prep for $dest (ID, ticket, charger, powerbank)")
        sections.add("4. Planner: '$dest travel prep' task Daily Planner me add kar diya hai.")

        if (PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
            val tips = GeminiClient.askWithAgentPrompt(
                context,
                "You are Nova's Travel Planner. Give 2 short practical travel tips for visiting $dest in India (no markdown).",
                "Give 2 quick preparation tips for traveling to $dest.",
                keepContext = false,
                maxTokens = 220
            )
            if (tips.isNotBlank() && !tips.contains("error", ignoreCase = true)) {
                sections.add("5. Smart Tips: $tips")
            }
        }

        clearActiveTask()
        NovaState.recordAgentStep("Travel Agent", "travel_plan", "COMPLETED", dest)
        return sections.joinToString("\n")
    }
}
