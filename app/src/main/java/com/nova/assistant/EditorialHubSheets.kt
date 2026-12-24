package com.nova.assistant

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import kotlin.concurrent.thread

/**
 * Editorial Slide-Up Bottom Sheets (Nova v15.0 Ultra):
 * Replaces legacy multi-colored cards with clean 1px hairline Stitch lists & instant spring controls
 * for Services, Knowledge Vault, Productivity OS, Study/Syllabus, Smart TV, Workflows & Diagnostics/Offline AI.
 */
object EditorialHubSheets {

    private fun openBaseSheet(
        activity: Activity,
        title: String,
        subtitle: String,
        populate: (BottomSheetDialog, LinearLayout) -> Unit
    ): BottomSheetDialog {
        val dlg = BottomSheetDialog(activity, R.style.Theme_Nova_BottomSheet)
        val view = LayoutInflater.from(activity).inflate(R.layout.sheet_editorial_hub, null)
        dlg.setContentView(view)
        dlg.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dlg.behavior.skipCollapsed = true

        view.findViewById<TextView>(R.id.sheetTitle).text = title
        view.findViewById<TextView>(R.id.sheetSubtitle).text = subtitle
        val btnClose = view.findViewById<ImageButton>(R.id.sheetBtnClose)
        EditorialMotion.attachSpringPress(btnClose)
        btnClose.setOnClickListener { dlg.dismiss() }

        val container = view.findViewById<LinearLayout>(R.id.sheetBodyContainer)
        populate(dlg, container)
        dlg.show()
        return dlg
    }

    private fun dp(c: Context, v: Int): Int = (v * c.resources.displayMetrics.density).toInt()

    private fun addDivider(c: Context, parent: LinearLayout) {
        parent.addView(View(c).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 1).coerceAtLeast(1))
            setBackgroundColor(ContextCompat.getColor(c, R.color.nova_outline_variant))
        })
    }

    private fun addSectionLabel(c: Context, parent: LinearLayout, label: String) {
        parent.addView(TextView(c).apply {
            text = label
            textSize = 12f
            setTextColor(ContextCompat.getColor(c, R.color.nova_on_surface_variant))
            setPadding(0, dp(c, 14), 0, dp(c, 6))
        })
        addDivider(c, parent)
    }

    private fun addActionRow(
        c: Context,
        parent: LinearLayout,
        title: String,
        subtitle: String = "",
        badge: String = "",
        isWarning: Boolean = false,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, dp(c, 14), 0, dp(c, 14))
        }
        val textCol = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(c).apply {
            text = title
            textSize = 15f
            setTextColor(ContextCompat.getColor(c, if (isWarning) R.color.nova_on_warning_container else R.color.nova_on_surface))
        })
        if (subtitle.isNotBlank()) {
            textCol.addView(TextView(c).apply {
                text = subtitle
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(c, R.color.nova_on_surface_variant))
                setPadding(0, dp(c, 2), 0, 0)
            })
        }
        row.addView(textCol)
        if (badge.isNotBlank()) {
            row.addView(TextView(c).apply {
                text = badge
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(c, if (isWarning) R.color.nova_on_warning else R.color.nova_primary))
                setPadding(dp(c, 8), 0, dp(c, 6), 0)
            })
        }
        row.addView(ImageView(c).apply {
            layoutParams = LinearLayout.LayoutParams(dp(c, 16), dp(c, 16))
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(ContextCompat.getColor(c, R.color.nova_on_surface_variant))
        })
        EditorialMotion.attachSpringPress(row)
        row.setOnClickListener { onClick() }
        parent.addView(row)
        addDivider(c, parent)
    }

    private fun addFlatInputRow(
        c: Context,
        parent: LinearLayout,
        hint: String,
        ctaText: String,
        inputType: Int = InputType.TYPE_CLASS_TEXT,
        onSubmit: (String) -> Unit
    ): EditText {
        val wrap = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_pill_input_composer)
            setPadding(dp(c, 14), dp(c, 4), dp(c, 6), dp(c, 4))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(c, 10)
                bottomMargin = dp(c, 10)
            }
        }
        val et = EditText(c).apply {
            this.hint = hint
            this.inputType = inputType
            background = null
            textSize = 14f
            setTextColor(ContextCompat.getColor(c, R.color.nova_on_surface))
            setHintTextColor(ContextCompat.getColor(c, R.color.nova_on_surface_variant))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, dp(c, 8), dp(c, 8), dp(c, 8))
        }
        val btn = TextView(c).apply {
            text = ctaText
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(c, R.color.nova_on_primary))
            setBackgroundResource(R.drawable.bg_segmented_active)
            setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8))
            isClickable = true
            isFocusable = true
        }
        EditorialMotion.attachSpringPress(btn)
        btn.setOnClickListener {
            val valStr = et.text?.toString()?.trim().orEmpty()
            onSubmit(valStr)
            et.setText("")
        }
        wrap.addView(et)
        wrap.addView(btn)
        parent.addView(wrap)
        return et
    }

    private fun addPrimaryButton(c: Context, parent: LinearLayout, label: String, onClick: () -> Unit): MaterialButton {
        val btn = MaterialButton(c).apply {
            text = label
            setTextColor(ContextCompat.getColor(c, R.color.nova_on_primary))
            setBackgroundColor(ContextCompat.getColor(c, R.color.nova_primary))
            cornerRadius = dp(c, 12)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(c, 48)).apply {
                topMargin = dp(c, 8)
                bottomMargin = dp(c, 4)
            }
        }
        EditorialMotion.attachSpringPress(btn)
        btn.setOnClickListener { onClick() }
        parent.addView(btn)
        return btn
    }

    private fun addInfoBox(c: Context, parent: LinearLayout, initialText: String = ""): TextView {
        val tv = TextView(c).apply {
            text = initialText
            textSize = 13f
            setTextColor(ContextCompat.getColor(c, R.color.nova_on_surface))
            setBackgroundResource(R.drawable.bg_bubble_nova)
            setPadding(dp(c, 14), dp(c, 12), dp(c, 14), dp(c, 12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(c, 8)
                bottomMargin = dp(c, 8)
            }
        }
        parent.addView(tv)
        return tv
    }

    // ------------------------------------------------------------------ 1. Directory
    fun showHubDirectory(
        activity: Activity,
        onRunCommand: (String) -> Unit,
        onPickDocument: () -> Unit,
        onOpenPermissions: () -> Unit
    ) {
        openBaseSheet(activity, "Power Hubs", "Autonomous agents · studios · workspaces") { dlg, box ->
            addSectionLabel(activity, box, "Next-Gen Autonomous Workspaces")
            addActionRow(activity, box, "AI Image & Video Studios", "Image Gen/Edit/Remove-BG, Video Scripts, SRT & Reel MP4") {
                dlg.dismiss()
                showStudiosSheet(activity)
            }
            addActionRow(activity, box, "Autonomous Web Agent", "Browser automation, forms, upload/download & visual snap") {
                dlg.dismiss()
                activity.startActivity(Intent(activity, WebAgentActivity::class.java))
            }
            addActionRow(activity, box, "Document Generator & File Manager", "Create, preview & share PDF, DOCX, XLSX, PPTX, TXT, MD") {
                dlg.dismiss()
                showDocumentStudioSheet(activity)
            }
            addActionRow(activity, box, "Coding Agent & GitHub", "Generate/debug code, syntax checks & GitHub repo actions") {
                dlg.dismiss()
                showCodingGithubSheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Agent Activity & Task Progress", NovaState.taskProgressSummary) {
                dlg.dismiss()
                showAgentActivitySheet(activity)
            }
            addActionRow(activity, box, "WhatsApp Remote & Away Mode", "Trusted remote triggers & 1:1 Hinglish auto-reply") {
                dlg.dismiss()
                showWhatsAppAutomationSheet(activity)
            }
            addActionRow(activity, box, "Live Control, White Cursor & Mic Tuning", "Hands-free continuous voice control & Noise Cancellation toggle") {
                dlg.dismiss()
                showLiveControlAndAudioSheet(activity)
            }
            addActionRow(activity, box, "Learned Playbooks (0-Token Replay)", "View, replay or clear cached task playbooks") {
                dlg.dismiss()
                showPlaybooksSheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Natural Neural Voice (TTS)", "System Offline TTS, OpenAI, ElevenLabs & Custom Endpoints") {
                dlg.dismiss()
                showNeuralTtsSheet(activity)
            }

            addSectionLabel(activity, box, "Specialist Hubs")
            addActionRow(activity, box, "Services & 12 Agents", "Lens, Screen Translate/Reply, News, Weather, RailRadar, SOS") {
                dlg.dismiss()
                showServicesSheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Document AI & Knowledge Vault", "PDF/DOCX/XLSX/PPTX/CSV RAG, Compare & Doc-to-Flashcards") {
                dlg.dismiss()
                showVaultSheet(activity, onPickDocument, onRunCommand)
            }
            addActionRow(activity, box, "Productivity & Life OS", "Tasks, Voice Notes, Shopping, Habits, INR Expenses & Budgets, Memory") {
                dlg.dismiss()
                showProductivitySheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Study, Exam & Career Coach", "Exam Timetable, Syllabus %, Formula Lookup, Flashcards, Viva") {
                dlg.dismiss()
                showStudySheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Smart TV, Earbuds & Gaming", "Zero-PC ADB TV Remote, Multi-TV Switcher, Roblox") {
                dlg.dismiss()
                showEcosystemSheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Workflows, Focus & Guardian", "Voice Macros, Conditional IF/ELSE Rules, Pomodoro DND") {
                dlg.dismiss()
                showWorkflowsSheet(activity, onRunCommand)
            }
            addActionRow(activity, box, "Diagnostics & Offline AI", "Live telemetry, RAM/GGUF Manager, Local LLM & Perm status") {
                dlg.dismiss()
                showDiagnosticsAndOfflineSheet(activity, onOpenPermissions)
            }
        }
    }

    // ------------------------------------------------------------------ 2. Services & 12 Agents
    fun showServicesSheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Services & Agents", "Instant triggers across 12 specialists") { dlg, box ->
            val quickCmds = listOf(
                Triple("Camera Lens (Vision Agent)", "Solve math, OCR handwritten notes, identify objects", "camera lens se dekho saamne kya hai"),
                Triple("Screen Explain & Translate", "Analyze or translate active screen text", "isko translate karo"),
                Triple("Smart Reply Draft", "Draft a clean reply to screen chat", "iska reply draft karo"),
                Triple("Live Web & Daily News", "India headlines + Google Search grounding", "aaj ki latest news sunao"),
                Triple("Weather & Daily Briefing", "Weather, pending tasks & reminders", "daily briefing sunao"),
                Triple("Train Live Status", "RailRadar voice-only train lookup", "train 12951 live status"),
                Triple("Nearby Petrol Pump / Hospital", "OpenStreetMap lookup & Maps nav", "sabse paas petrol pump dikhao"),
                Triple("Unread Chat Digest", "Summary of WhatsApp / notification alerts", "kis kis ke message aaye hain"),
                Triple("Missed Call Callback", "Check last missed call & set callback", "last missed call kiska tha"),
                Triple("Currency Converter (USD/INR)", "Live + offline forex rates", "100 usd to inr")
            )
            addSectionLabel(activity, box, "Instant Agent Actions")
            quickCmds.forEach { (title, sub, cmd) ->
                addActionRow(activity, box, title, sub) {
                    dlg.dismiss()
                    onRunCommand(cmd)
                }
            }

            addSectionLabel(activity, box, "RailRadar & Emergency Setup")
            val rrKeyInput = EditText(activity).apply {
                hint = "RailRadar API Key (optional)"
                setText(Prefs.railRadarKey(activity))
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 14f
                setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
            }
            val rrUrlInput = EditText(activity).apply {
                hint = "Base URL (${RailRadarHelper.DEFAULT_BASE_URL})"
                setText(Prefs.railRadarBaseUrl(activity))
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 13.5f
                setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 10))
            }
            val wrap = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_nova)
                addView(rrKeyInput)
                addDivider(activity, this)
                addView(rrUrlInput)
            }
            box.addView(wrap)
            addPrimaryButton(activity, box, "Save & Test RailRadar API") {
                val k = rrKeyInput.text?.toString()?.trim().orEmpty()
                val u = rrUrlInput.text?.toString()?.trim().orEmpty().ifEmpty { RailRadarHelper.DEFAULT_BASE_URL }
                Prefs.setRailRadar(activity, k, u)
                Toast.makeText(activity, "Testing RailRadar...", Toast.LENGTH_SHORT).show()
                thread {
                    val res = RailRadarHelper.testConnection(k, u)
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 3. Document AI & Vault
    fun showVaultSheet(activity: Activity, onPickDocument: () -> Unit, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Knowledge Vault", "Local SQLite FTS5 RAG · Cited answers") { dlg, box ->
            val status = addInfoBox(activity, box, FileAssistant.activeDocSummaryLabel())

            addPrimaryButton(activity, box, "Pick PDF / DOCX / XLSX / PPTX / Image") {
                dlg.dismiss()
                onPickDocument()
            }

            addSectionLabel(activity, box, "Ask & Index")
            addActionRow(activity, box, "Save Active Doc to Vault", "Index permanently for multi-doc Q&A") {
                thread {
                    val res = KnowledgeBaseStore.saveCurrentLoadedDoc(activity)
                    Handler(Looper.getMainLooper()).post { status.text = res }
                }
            }
            addActionRow(activity, box, "Generate Voice Flashcards from Doc", "1-tap Doc-to-Flashcards revision quiz") {
                dlg.dismiss()
                onRunCommand("document se flashcards banao")
            }
            addActionRow(activity, box, "Compare Saved Vault Docs", "Side-by-side differences across notes") {
                dlg.dismiss()
                onRunCommand("compare saved documents")
            }

            addFlatInputRow(activity, box, "Ask question across Knowledge Vault...", "Ask") { q ->
                if (q.isNotBlank()) {
                    status.text = "Searching Vault & FTS5..."
                    thread {
                        val ans = KnowledgeBaseStore.queryVault(activity, q)
                        Handler(Looper.getMainLooper()).post { status.text = ans }
                    }
                }
            }

            addSectionLabel(activity, box, "Indexed Vault Documents")
            val docs = KnowledgeBaseStore.listDocs(activity)
            if (docs.isEmpty()) {
                addInfoBox(activity, box, "Vault is empty. Pick any document above and tap Save Active Doc.")
            } else {
                docs.forEach { d ->
                    addActionRow(activity, box, d.name, "${d.kind.uppercase()} · ${d.chunkCount} sections", "Delete", isWarning = true) {
                        KnowledgeBaseStore.deleteDoc(activity, d.id)
                        Toast.makeText(activity, "Deleted ${d.name}", Toast.LENGTH_SHORT).show()
                        dlg.dismiss()
                        showVaultSheet(activity, onPickDocument, onRunCommand)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 4. Productivity & Life OS
    fun showProductivitySheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Productivity & Life OS", "Tasks, Notes, Shopping, Habits, Expenses & Memory") { dlg, box ->
            val outBox = addInfoBox(activity, box, "INR Expenses: ${ExpenseTrackerStore.quickDashboardSummary(activity)}\nActive Timers: ${TimerManager.activeTimers(activity).size} | Pending Tasks: ${DailyPlannerStore.getTasks(activity).count { !it.done }}")

            addSectionLabel(activity, box, "Quick Daily OS Actions")
            addActionRow(activity, box, "Run Morning / Daily Briefing", "Battery, weather, tasks, timers & calendar") {
                dlg.dismiss()
                onRunCommand("daily briefing sunao")
            }

            addFlatInputRow(activity, box, "Log expense (e.g. 250 chai nashta)...", "Add Rs") { text ->
                if (text.isNotBlank()) {
                    outBox.text = ExpenseTrackerStore.handleVoice(activity, "add", text)
                }
            }
            addFlatInputRow(activity, box, "Monthly budget in INR (e.g. 15000)...", "Set Budget", InputType.TYPE_CLASS_NUMBER) { amtStr ->
                val v = amtStr.toDoubleOrNull()
                if (v != null && v > 0.0) {
                    Prefs.setMonthlyBudgetInr(activity, v)
                    outBox.text = "Monthly INR budget set to Rs ${v.toLong()}."
                }
            }

            addSectionLabel(activity, box, "To-Do Tasks & Voice Notes")
            addFlatInputRow(activity, box, "Add task title...", "Add Task") { t ->
                val added = DailyPlannerStore.addTask(activity, t)
                if (added != null) {
                    dlg.dismiss()
                    showProductivitySheet(activity, onRunCommand)
                }
            }
            DailyPlannerStore.getTasks(activity).take(5).forEach { task ->
                val prefix = if (task.done) "[Done] " else ""
                addActionRow(activity, box, "$prefix${task.title}", "Tap to toggle done") {
                    DailyPlannerStore.toggleTask(activity, task.id)
                    dlg.dismiss()
                    showProductivitySheet(activity, onRunCommand)
                }
            }

            addFlatInputRow(activity, box, "Add voice note...", "Save Note") { n ->
                if (n.isNotBlank()) {
                    outBox.text = UltimatePowerHelper.handleNotes(activity, "add", n)
                }
            }
            addActionRow(activity, box, "Auto-Summarize All Notes", "Uses AI or Offline Extractive Engine") {
                thread {
                    val s = UltimatePowerHelper.handleNotes(activity, "summarize", "")
                    Handler(Looper.getMainLooper()).post { outBox.text = s }
                }
            }
            addActionRow(activity, box, "Share Notes via Share Sheet", "Send saved notes cleanly") {
                val notes = UltimatePowerHelper.getNotesList(activity)
                val body = if (notes.isEmpty()) "No saved Nova notes yet." else notes.joinToString("\n- ", prefix = "- ")
                UltimatePowerHelper.shareTextSheet(activity, "Nova Voice Notes", body)
            }

            addSectionLabel(activity, box, "Shopping & Daily Habits")
            addFlatInputRow(activity, box, "Add shopping item...", "Add Item") { s ->
                if (s.isNotBlank()) {
                    ProductivityStore.addShoppingItem(activity, s)
                    outBox.text = ProductivityStore.handleShoppingVoice(activity, "show")
                }
            }
            addFlatInputRow(activity, box, "Add or mark habit...", "Log Habit") { h ->
                if (h.isNotBlank()) {
                    ProductivityStore.addHabit(activity, h)
                    outBox.text = ProductivityStore.handleHabitVoice(activity, "habit done $h")
                }
            }

            addSectionLabel(activity, box, "Encrypted Long-Term Memory")
            addFlatInputRow(activity, box, "Save permanent memory...", "Remember") { m ->
                val saved = SmartMemory.addMemory(activity, m)
                outBox.text = if (saved != null) "Remembered: ${saved.text}" else "Skipped (empty or sensitive password/OTP/ID)."
            }
            addActionRow(activity, box, "Export Encrypted Memories JSON", "Copy / share decrypted backup") {
                val json = SmartMemory.exportMemoriesJson(activity)
                UltimatePowerHelper.shareTextSheet(activity, "Nova Memory Backup JSON", json)
            }
        }
    }

    // ------------------------------------------------------------------ 5. Study, Exam & Career Coach
    fun showStudySheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Study & Exam Coach", "Timetable, Syllabus %, Formulas, Flashcards & Viva") { dlg, box ->
            val info = addInfoBox(activity, box, ExamSyllabusStore.buildExamAndSyllabusSummary(activity))

            addSectionLabel(activity, box, "Exam Timetable & Syllabus")
            addFlatInputRow(activity, box, "e.g. Exam add Physics 25 Dec OR Physics 8/12 chapters", "Update") { q ->
                if (q.isNotBlank()) {
                    info.text = ExamSyllabusStore.handleVoice(activity, q)
                }
            }
            addFlatInputRow(activity, box, "Formula cheat-sheet (e.g. Ohm's law formula)...", "Lookup") { q ->
                if (q.isNotBlank()) {
                    info.text = ExamSyllabusStore.lookupFormula(q) ?: "Online formula explanation ke liye voice/chat me puchho: $q"
                }
            }

            addSectionLabel(activity, box, "Interactive Practice")
            addActionRow(activity, box, "Voice Flashcards (Spaced Repetition)", "Physics, Maths, Chemistry, Bio, GK") {
                dlg.dismiss()
                onRunCommand("physics ke voice flashcards shuru karo")
            }
            addActionRow(activity, box, "Mock Interview & Viva Simulator", "5 questions · 10-pt scoring · Defence / Physics / HR") {
                dlg.dismiss()
                onRunCommand("airforce mock interview shuru karo")
            }
            addActionRow(activity, box, "Check Weak Topics (<70%)", StudyProgressStore.buildProgressSummary(activity).lines().first()) {
                info.text = StudyProgressStore.buildProgressSummary(activity)
            }
        }
    }

    // ------------------------------------------------------------------ 6. Smart TV, Earbuds & Gaming
    fun showEcosystemSheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "TV, Earbuds & Gaming", "Zero-PC ADB Smart TV Remote & Gaming") { dlg, box ->
            val statusBox = addInfoBox(
                activity,
                box,
                "Saved TV: ${Prefs.tvIp(activity).ifEmpty { "Not paired" }}:${Prefs.tvPort(activity)} (${SmartTvController.lastConnectedTv.ifEmpty { "Idle" }})"
            )

            addSectionLabel(activity, box, "Smart TV Wi-Fi Discovery & Pairing")
            val ipInput = addFlatInputRow(activity, box, "Smart TV IP (e.g. 192.168.1.45)", "Pair TV") { ip ->
                if (ip.isNotBlank()) {
                    statusBox.text = "Connecting to $ip (accept prompt on TV screen)..."
                    thread {
                        val res = SmartTvController.testAndPair(activity, ip, Prefs.tvPort(activity))
                        Handler(Looper.getMainLooper()).post { statusBox.text = res }
                    }
                }
            }
            if (Prefs.tvIp(activity).isNotEmpty()) ipInput.setText(Prefs.tvIp(activity))

            addActionRow(activity, box, "Auto-Scan Wi-Fi / Hotspot for TV", "Parallel subnet port-5555 probe") {
                statusBox.text = "Scanning local Wi-Fi / Hotspot for Android TV..."
                thread {
                    val found = SmartTvController.scanLocalTvs()
                    Handler(Looper.getMainLooper()).post {
                        if (found.isNotEmpty()) {
                            ipInput.setText(found.first())
                            Prefs.setTvIp(activity, found.first())
                            statusBox.text = "Found TV(s): ${found.joinToString(", ")}. Tap Pair TV!"
                        } else {
                            statusBox.text = "No ADB TV found. Enable USB/Network Debugging in TV Developer Options."
                        }
                    }
                }
            }

            addSectionLabel(activity, box, "Touch D-Pad & Playback Remote")
            val dpadRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            listOf("Vol -" to "volume_down", "Up" to "up", "OK" to "ok", "Down" to "down", "Vol +" to "volume_up").forEach { (lbl, op) ->
                val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = lbl
                    textSize = 11.5f
                    cornerRadius = dp(activity, 12)
                    setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, dp(activity, 42), 1f).apply { marginEnd = dp(activity, 4) }
                }
                EditorialMotion.attachSpringPress(b)
                b.setOnClickListener {
                    thread {
                        val res = SmartTvController.handleVoiceCommand(activity, op, "")
                        Handler(Looper.getMainLooper()).post { statusBox.text = res }
                    }
                }
                dpadRow.addView(b)
            }
            box.addView(dpadRow)

            val navRow = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(activity, 6)
                }
            }
            listOf("Mute" to "mute", "Home" to "home", "Back" to "back", "Power" to "power", "YouTube" to "launch_app:youtube").forEach { (lbl, cmd) ->
                val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = lbl
                    textSize = 11f
                    cornerRadius = dp(activity, 12)
                    setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, dp(activity, 42), 1f).apply { marginEnd = dp(activity, 4) }
                }
                EditorialMotion.attachSpringPress(b)
                b.setOnClickListener {
                    val parts = cmd.split(":")
                    thread {
                        val res = SmartTvController.handleVoiceCommand(activity, parts[0], parts.getOrElse(1) { "" })
                        Handler(Looper.getMainLooper()).post { statusBox.text = res }
                    }
                }
                navRow.addView(b)
            }
            box.addView(navRow)

            addFlatInputRow(activity, box, "Type text or play on TV YouTube...", "Send TV") { q ->
                if (q.isNotBlank()) {
                    thread {
                        val res = SmartTvController.handleVoiceCommand(activity, "youtube_search", q)
                        Handler(Looper.getMainLooper()).post { statusBox.text = res }
                    }
                }
            }

            addSectionLabel(activity, box, "Gaming")
            addFlatInputRow(activity, box, "Roblox Place ID or Game Name...", "Play Roblox") { q ->
                if (q.isNotBlank()) {
                    dlg.dismiss()
                    onRunCommand("roblox par $q chalao")
                }
            }
        }
    }

    // ------------------------------------------------------------------ 7. Workflows, Focus & Guardian
    fun showWorkflowsSheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Workflows & Focus", "Voice Macros, Conditional Rules & Pomodoro DND") { dlg, box ->
            val outBox = addInfoBox(
                activity,
                box,
                "Focus Mode: ${if (Prefs.focusModeActive(activity)) "ACTIVE" else "OFF"}\n${FocusGuardianHelper.checkThermalAndBatteryWarning(activity) ?: "Thermal & battery state normal."}"
            )

            addSectionLabel(activity, box, "Focus & Privacy Controls")
            addActionRow(activity, box, "Start 25m Pomodoro Focus + DND", "Silences distractions & starts timer") {
                outBox.text = FocusGuardianHelper.startFocusSession(activity, 25)
            }
            addActionRow(activity, box, "Stop Focus Mode & Restore Audio", "Exits DND priority filter") {
                outBox.text = FocusGuardianHelper.stopFocusSession(activity)
            }
            addActionRow(activity, box, "Pause Everything (Privacy Mode)", "Immediate mic + history stop", isWarning = true) {
                ActionExecutor.pauseEverything(activity)
                FloatingOrbService.syncState(activity)
                dlg.dismiss()
                Toast.makeText(activity, "Privacy Mode enabled — Mic & History paused", Toast.LENGTH_LONG).show()
            }

            addSectionLabel(activity, box, "Custom Conditional Macros")
            addFlatInputRow(activity, box, "Trigger = actions (e.g. night mode = if battery < 25: battery saver on; wifi off)", "Save Macro") { line ->
                val parts = line.split("=", limit = 2)
                if (parts.size == 2 && MacroStore.save(activity, parts[0], parts[1])) {
                    outBox.text = "Saved macro '${parts[0].trim()}'."
                    dlg.dismiss()
                    showWorkflowsSheet(activity, onRunCommand)
                } else {
                    outBox.text = "Format: trigger = step1; if condition: step2"
                }
            }

            val macros = MacroStore.all(activity)
            if (macros.isEmpty()) {
                addInfoBox(activity, box, "No saved macros yet. Try saving one above!")
            } else {
                macros.forEach { m ->
                    addActionRow(activity, box, m.trigger, m.actions, "Run") {
                        dlg.dismiss()
                        onRunCommand(m.trigger)
                    }
                }
            }

            addSectionLabel(activity, box, "Recent Workflow Runs")
            addInfoBox(activity, box, MacroStore.recentRunsSummary(activity))
        }
    }

    // ------------------------------------------------------------------ 8. Diagnostics & Offline LLM Manager
    fun showDiagnosticsAndOfflineSheet(activity: Activity, onOpenPermissions: () -> Unit) {
        openBaseSheet(activity, "Diagnostics & Offline AI", "Live telemetry, RAM check & local GGUF models") { dlg, box ->
            val safety = OfflineModelManager.checkDeviceSafety(activity)
            val diagText = NovaDiagnostics.buildDiagnosticsReport(activity)
            val diagBox = addInfoBox(activity, box, "${safety.summaryLine}\n\n$diagText")

            addPrimaryButton(activity, box, "Copy Sanitized Diagnostics Report") {
                val report = NovaDiagnostics.buildSanitizedExportReport(activity)
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("nova_diag", report))
                Toast.makeText(activity, "Sanitized report copied (API keys redacted).", Toast.LENGTH_SHORT).show()
            }

            addActionRow(activity, box, "Open OEM Battery / Autostart Settings", "For Vivo, OriginOS, Xiaomi, Samsung reliability") {
                Toast.makeText(activity, NovaDiagnostics.openOemBackgroundSettings(activity), Toast.LENGTH_LONG).show()
            }
            addActionRow(activity, box, "Review System Permissions", "Check Mic, Calendar, Accessibility, Overlay") {
                dlg.dismiss()
                onOpenPermissions()
            }

            addSectionLabel(activity, box, "On-Device Offline GGUF Manager")
            val installedIds = OfflineModelManager.installedModels(activity).map { it.first.id }.toSet()
            OfflineModelManager.CATALOG.forEach { spec ->
                val installed = spec.id in installedIds
                addActionRow(
                    activity,
                    box,
                    spec.name,
                    "${spec.sizeMb} MB · Min ${spec.minRamGb} GB RAM · ${spec.description}",
                    if (installed) "Delete" else "Download",
                    isWarning = installed
                ) {
                    if (installed) {
                        OfflineModelManager.deleteModel(activity, spec.id)
                        Toast.makeText(activity, "Deleted ${spec.name}", Toast.LENGTH_SHORT).show()
                        dlg.dismiss()
                        showDiagnosticsAndOfflineSheet(activity, onOpenPermissions)
                    } else {
                        diagBox.text = "Downloading ${spec.name} (${spec.sizeMb} MB)..."
                        thread {
                            val (ok, msg) = OfflineModelManager.downloadModel(activity, spec) { pct ->
                                Handler(Looper.getMainLooper()).post {
                                    diagBox.text = "Downloading ${spec.name}: $pct%"
                                }
                            }
                            Handler(Looper.getMainLooper()).post {
                                Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                                diagBox.text = if (ok) "$msg\n\n$diagText" else msg
                            }
                        }
                    }
                }
            }

            addActionRow(activity, box, "Probe Local Loopback LLM (8080/11434)", "Connects to Termux llama-server or Ollama") {
                diagBox.text = "Checking http://127.0.0.1:8080/v1 and :11434/v1..."
                thread {
                    val reply = OfflineModelManager.probeLoopbackInference("Say OK.", "Reply cleanly.")
                    Handler(Looper.getMainLooper()).post {
                        diagBox.text = reply?.let { "Local GGUF server active! Reply: $it" }
                            ?: "No local llama-server (port 8080) or Ollama (11434) running. Built-in Offline FTS5 & Extractive Summarizer remains active zero-internet."
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 9. AI Studios Sheet
    fun showStudiosSheet(activity: Activity) {
        openBaseSheet(activity, "AI Media Studios", "Image Generation, Editing & Video Studio") { dlg, box ->
            addActionRow(activity, box, "Open AI Image Studio", "Text-to-Image, Logo, Thumbnail, Remove BG, Upload to Web") {
                dlg.dismiss()
                activity.startActivity(Intent(activity, ImageStudioActivity::class.java))
            }
            addActionRow(activity, box, "Open AI Video Studio", "Video Scripts, SRT/VTT Captions, Short Reel MP4 & Veo/Custom API") {
                dlg.dismiss()
                activity.startActivity(Intent(activity, VideoStudioActivity::class.java))
            }
            addActionRow(activity, box, "Open Autonomous Web Agent", "Browse websites, fill forms, upload images & inspect visuals") {
                dlg.dismiss()
                activity.startActivity(Intent(activity, WebAgentActivity::class.java))
            }
            val savedImgs = ImageStudioManager.listSavedImages(activity).size
            val savedVids = VideoStudioManager.listSavedVideos(activity).size
            addInfoBox(activity, box, "Studio Library: $savedImgs generated/edited image(s), $savedVids reel/subtitle file(s).")
        }
    }

    // ------------------------------------------------------------------ 10. Document Generator & File Manager
    fun showDocumentStudioSheet(activity: Activity) {
        openBaseSheet(activity, "Document Studio & Files", "Create, preview, save & share PDF, DOCX, XLSX, PPTX, TXT, MD") { dlg, box ->
            val statusBox = addInfoBox(activity, box, "Tap a format below or enter title/topic to generate a document on-device.")

            val titleInput = EditText(activity).apply {
                hint = "Document Title (e.g. Solar Energy Report)"
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 14f
                setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 8))
            }
            val contentInput = EditText(activity).apply {
                hint = "Topic or content (leave short for AI expansion, or paste full text/table rows)..."
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 13.5f
                minLines = 3
                setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 10))
            }
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_nova)
                addView(titleInput)
                addDivider(activity, this)
                addView(contentInput)
            }
            box.addView(card)

            addSectionLabel(activity, box, "Create Document Format")
            val row1 = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            val row2 = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(activity, 6)
                }
            }
            val fmtButtons = listOf(
                DocumentGenerator.DocFormat.PDF,
                DocumentGenerator.DocFormat.DOCX,
                DocumentGenerator.DocFormat.XLSX,
                DocumentGenerator.DocFormat.PPTX,
                DocumentGenerator.DocFormat.TXT,
                DocumentGenerator.DocFormat.MD
            )
            fmtButtons.forEachIndexed { idx, fmt ->
                val b = MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = fmt.label
                    textSize = 12f
                    cornerRadius = dp(activity, 12)
                    layoutParams = LinearLayout.LayoutParams(0, dp(activity, 42), 1f).apply { marginEnd = dp(activity, 4) }
                }
                EditorialMotion.attachSpringPress(b)
                b.setOnClickListener {
                    val t = titleInput.text?.toString()?.trim().orEmpty().ifEmpty { "Nova ${fmt.label} Document" }
                    val c = contentInput.text?.toString()?.trim().orEmpty().ifEmpty { t }
                    statusBox.text = "Generating ${fmt.label}..."
                    thread {
                        val gen = DocumentGenerator.generateFromTopicOrBody(activity, t, c, fmt, useAiToExpand = true)
                        Handler(Looper.getMainLooper()).post {
                            statusBox.text = "Created ${gen.file.name} (${(gen.bytesCount / 1024).coerceAtLeast(1)} KB)\n\n${gen.preview}"
                            dlg.dismiss()
                            showDocumentStudioSheet(activity)
                        }
                    }
                }
                if (idx < 3) row1.addView(b) else row2.addView(b)
            }
            box.addView(row1)
            box.addView(row2)

            addSectionLabel(activity, box, "Saved Documents")
            val files = DocumentGenerator.listGeneratedFiles(activity)
            if (files.isEmpty()) {
                addInfoBox(activity, box, "No generated documents yet.")
            } else {
                files.take(10).forEach { file ->
                    addActionRow(
                        activity,
                        box,
                        file.name,
                        "${file.extension.uppercase()} · ${(file.length() / 1024).coerceAtLeast(1)} KB · Tap to Share",
                        "Share"
                    ) {
                        DocumentGenerator.shareFile(activity, file)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 11. Coding Agent & GitHub Sheet
    fun showCodingGithubSheet(activity: Activity, onRunCommand: (String) -> Unit) {
        openBaseSheet(activity, "Coding Agent & GitHub", "Code Gen, Debugging, Syntax Check & Repo Inspector") { dlg, box ->
            val statusBox = addInfoBox(
                activity,
                box,
                "Configured Repo: ${Prefs.githubRepo(activity).ifEmpty { "Not set" }} | PAT: ${if (Prefs.githubToken(activity).isNotEmpty()) "Encrypted Ready" else "Not set (public repos readable)"}"
            )

            addSectionLabel(activity, box, "GitHub Repository Connection")
            val repoInput = EditText(activity).apply {
                hint = "owner/repo (e.g. chandansaxena0/nova)"
                setText(Prefs.githubRepo(activity))
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 13.5f
                setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 8))
            }
            val tokenInput = EditText(activity).apply {
                hint = "GitHub PAT (optional, Keystore encrypted)"
                setText(Prefs.githubToken(activity))
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface))
                setHintTextColor(ContextCompat.getColor(activity, R.color.nova_on_surface_variant))
                background = null
                textSize = 13.5f
                setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 10))
            }
            val ghCard = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_bubble_nova)
                addView(repoInput)
                addDivider(activity, this)
                addView(tokenInput)
            }
            box.addView(ghCard)

            addPrimaryButton(activity, box, "Save & Inspect GitHub Repo / Actions / Release") {
                val repo = repoInput.text?.toString()?.trim().orEmpty()
                val tok = tokenInput.text?.toString()?.trim().orEmpty()
                Prefs.setGithubConfig(activity, tok, repo)
                statusBox.text = "Fetching GitHub status for $repo..."
                thread {
                    val info = CodingAgentHelper.fetchRepoOverview(activity, repo)
                    Handler(Looper.getMainLooper()).post { statusBox.text = info }
                }
            }

            addSectionLabel(activity, box, "Code Assistant & Static Check")
            addFlatInputRow(activity, box, "Ask Coding Agent (generate, explain, debug)...", "Run") { q ->
                if (q.isNotBlank()) {
                    dlg.dismiss()
                    onRunCommand("coding agent $q")
                }
            }
            addFlatInputRow(activity, box, "Paste JSON/code to run static syntax & secret check...", "Verify") { code ->
                if (code.isNotBlank()) {
                    statusBox.text = CodingAgentHelper.verifyCodeSyntax(code).summary
                }
            }
        }
    }

    // ------------------------------------------------------------------ 12. Agent Activity & Task Progress Sheet
    fun showAgentActivitySheet(activity: Activity) {
        openBaseSheet(activity, "Agent Activity & Task Progress", "Live orchestrator execution trace & cancellation") { dlg, box ->
            val stateSummary = buildString {
                append("Active Agent: ").append(NovaState.activeAgent).append('\n')
                append("Task Running: ").append(if (NovaState.taskRunning) "YES" else "Idle").append('\n')
                if (NovaState.taskGoal.isNotBlank()) append("Goal: ").append(NovaState.taskGoal).append('\n')
                append("Progress: ").append(NovaState.taskProgressSummary)
            }
            val infoBox = addInfoBox(activity, box, stateSummary)

            if (NovaState.taskRunning || AiRouter.isCancelled().not()) {
                addActionRow(activity, box, "Stop / Cancel Active AI & Agent Tasks", "Stops streaming AI, orchestrator & accessibility loop", isWarning = true) {
                    NovaOrchestrator.cancelAutonomousRun()
                    NovaAccessibility.instance?.stopAgent()
                    infoBox.text = "Cancelled active AI & autonomous tasks."
                    dlg.dismiss()
                }
            }

            addSectionLabel(activity, box, "Recent Agent Step Trace")
            val entries = NovaState.agentTrace.toList()
            if (entries.isEmpty()) {
                addInfoBox(activity, box, "No autonomous agent steps recorded yet in this session.")
            } else {
                entries.take(15).forEach { e ->
                    addActionRow(activity, box, "${e.agent} · ${e.step}", e.detail, e.status) {
                        infoBox.text = "[${e.status}] ${e.agent}\nStep: ${e.step}\nDetail: ${e.detail}"
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 13. WhatsApp Automation Sheet (v18.0)
    fun showWhatsAppAutomationSheet(activity: Activity) {
        openBaseSheet(activity, "WhatsApp Automation", "Remote command triggers & Away Mode auto-reply") { dlg, box ->
            val notifState = if (NovaNotificationListener.connected) "Notification Access: READY"
            else "Notification Access OFF — enable in Settings -> Permissions"
            val remoteOn = Prefs.whatsappRemoteTriggerEnabled(activity)
            val awayOn = Prefs.whatsappAwayAutoReplyEnabled(activity)
            val infoBox = addInfoBox(
                activity,
                box,
                "$notifState\nRemote Trigger: ${if (remoteOn) "ON" else "OFF"} | Away Auto-Reply: ${if (awayOn) "ON" else "OFF"}\nTrusted Senders: ${Prefs.whatsappTrustedSenders(activity).ifBlank { "None (prefixes: nova:, play, song)" }}"
            )

            addSectionLabel(activity, box, "Privacy-First Toggles (Default OFF)")
            addActionRow(
                activity,
                box,
                "WhatsApp Remote Command Trigger",
                "Run commands sent by trusted senders or starting with nova: / play / song",
                if (remoteOn) "ON" else "OFF"
            ) {
                Prefs.setWhatsappRemoteTriggerEnabled(activity, !remoteOn)
                dlg.dismiss()
                showWhatsAppAutomationSheet(activity)
            }
            addActionRow(
                activity,
                box,
                "WhatsApp Away Auto-Reply Mode (1:1 Only)",
                "Polite Hinglish AI replies on 1:1 chats only (strictly disabled on all group chats, 20s cooldown, max 5/contact)",
                if (awayOn) "ON" else "OFF"
            ) {
                Prefs.setWhatsappAwayAutoReplyEnabled(activity, !awayOn)
                dlg.dismiss()
                showWhatsAppAutomationSheet(activity)
            }

            addSectionLabel(activity, box, "Trusted Senders & Custom Away Note")
            val trustedEt = addFlatInputRow(
                activity,
                box,
                "Trusted names CSV (e.g. Tony Stark, Self)",
                "Save Senders"
            ) { csv ->
                Prefs.setWhatsappTrustedSenders(activity, csv)
                infoBox.text = "Saved trusted senders: ${csv.ifBlank { "(cleared)" }}"
            }
            trustedEt.setText(Prefs.whatsappTrustedSenders(activity))

            val awayEt = addFlatInputRow(
                activity,
                box,
                "Optional Away note (e.g. Driving right now)",
                "Save Note"
            ) { note ->
                Prefs.setWhatsappAwayCustomMessage(activity, note)
                infoBox.text = "Saved away note: ${note.ifBlank { "(default Hinglish)" }}"
            }
            awayEt.setText(Prefs.whatsappAwayCustomMessage(activity))

            addActionRow(activity, box, "Reset Anti-Loop Session Counters", "Clears per-contact 20s cooldown & 5-reply session limits") {
                NovaNotificationListener.resetAwaySessionGuards()
                infoBox.text = "Session auto-reply counters reset cleanly."
            }
        }
    }

    // ------------------------------------------------------------------ 14. Live Control & Audio Tuning (v20.0)
    fun showLiveControlAndAudioSheet(activity: Activity) {
        openBaseSheet(activity, "Live Control & Audio", "Hands-free white cursor & raw mic settings") { dlg, box ->
            val liveOn = NovaState.liveControlActive || Prefs.liveHandsFreeMode(activity)
            val ncOn = Prefs.noiseCancellationEnabled(activity)
            addInfoBox(
                activity,
                box,
                "AudioSource: ${NovaState.audioSourceName} | NoiseFloor: ${NovaState.noiseFloorRms} RMS\n" +
                    "Noise Cancellation: ${if (ncOn) "ON" else "OFF (Recommended raw MIC)"}\n" +
                    "Live Hands-Free Control: ${if (liveOn) "ACTIVE" else "OFF"}"
            )
            addActionRow(
                activity,
                box,
                "Live Hands-Free Control Mode",
                "Keep mic continuously ready with white pointer cursor & sub-second commands",
                if (liveOn) "ON" else "OFF"
            ) {
                val next = !liveOn
                Prefs.setLiveHandsFreeMode(activity, next)
                val act = if (next) ListenService.ACTION_START_LIVE_CONTROL else ListenService.ACTION_STOP_LIVE_CONTROL
                runCatching {
                    androidx.core.content.ContextCompat.startForegroundService(
                        activity,
                        Intent(activity, ListenService::class.java).setAction(act)
                    )
                }
                dlg.dismiss()
                showLiveControlAndAudioSheet(activity)
            }
            addActionRow(
                activity,
                box,
                "Hardware Noise Cancellation (NS + AEC)",
                "Default OFF so OEM filters don't muffle wake word; toggle ON only in loud environments",
                if (ncOn) "ON" else "OFF"
            ) {
                val next = !ncOn
                Prefs.setNoiseCancellationEnabled(activity, next)
                if (ListenService.running) {
                    runCatching {
                        activity.startService(
                            Intent(activity, ListenService::class.java).setAction(ListenService.ACTION_APPLY_SETTINGS)
                        )
                    }
                }
                dlg.dismiss()
                showLiveControlAndAudioSheet(activity)
            }
        }
    }

    // ------------------------------------------------------------------ 15. Learned Playbooks Sheet (v21.0 Apex)
    fun showPlaybooksSheet(activity: Activity, onReplayGoal: (String) -> Unit) {
        openBaseSheet(activity, "Learned Playbook Cache", "0-token instant replay with self-healing AI fallback") { dlg, box ->
            val items = PlaybookCacheStore.listPlaybooks(activity)
            val appHealthSummary = AppHealthTracker.getTelemetrySummary(activity)
            addInfoBox(
                activity,
                box,
                "Saved Playbooks: ${items.size}\n$appHealthSummary"
            )
            if (items.isEmpty()) {
                addInfoBox(activity, box, "Complete any multi-step Autopilot task once — Nova automatically learns & caches it for 0-token instant replay next time.")
            } else {
                addSectionLabel(activity, box, "Cached Playbooks (Tap to Replay)")
                items.take(25).forEach { pb ->
                    val pkgShort = pb.targetPackage.substringAfterLast('.').ifBlank { "App" }
                    addActionRow(
                        activity,
                        box,
                        pb.rawGoal,
                        "$pkgShort · ${pb.steps.size} steps · Replayed ${pb.successCount}x",
                        "Run"
                    ) {
                        dlg.dismiss()
                        onReplayGoal(pb.rawGoal)
                    }
                }
                addPrimaryButton(activity, box, "Clear All Cached Playbooks") {
                    PlaybookCacheStore.clearPlaybooks(activity)
                    dlg.dismiss()
                    showPlaybooksSheet(activity, onReplayGoal)
                }
            }
        }
    }

    // ------------------------------------------------------------------ 16. Neural TTS Engine Sheet (v21.0 Apex)
    fun showNeuralTtsSheet(activity: Activity) {
        openBaseSheet(activity, "Neural Voice (TTS)", "Human-like cloud voice with 2.5s latency fallback to Android TTS") { dlg, box ->
            val currentProvider = Prefs.ttsProvider(activity)
            val autoMute = Prefs.autoMuteTtsOnMedia(activity)
            val infoBox = addInfoBox(
                activity,
                box,
                "Active TTS Provider: ${NeuralTtsEngine.providerLabel(currentProvider)}\n" +
                    "Voice ID / Name: ${Prefs.ttsNeuralVoice(activity).ifBlank { "nova" }}\n" +
                    "Auto-Mute on YouTube/Spotify Playback: ${if (autoMute) "ON" else "OFF"}"
            )

            addSectionLabel(activity, box, "Select TTS Provider")
            listOf(
                NeuralTtsEngine.PROVIDER_SYSTEM to "System Android TTS (Offline Default)",
                NeuralTtsEngine.PROVIDER_OPENAI to "OpenAI TTS (/v1/audio/speech)",
                NeuralTtsEngine.PROVIDER_ELEVENLABS to "ElevenLabs Multilingual v2",
                NeuralTtsEngine.PROVIDER_CUSTOM to "Custom Neural TTS URL"
            ).forEach { (id, label) ->
                addActionRow(activity, box, label, "", if (currentProvider == id) "Active" else "") {
                    Prefs.setTtsProvider(activity, id)
                    dlg.dismiss()
                    showNeuralTtsSheet(activity)
                }
            }

            addSectionLabel(activity, box, "Voice, API Key & Media Auto-Mute")
            val voiceEt = addFlatInputRow(activity, box, "Voice (e.g. nova, alloy, shimmer or ElevenLabs ID)", "Save Voice") { v ->
                if (v.isNotBlank()) {
                    Prefs.setTtsNeuralVoice(activity, v)
                    infoBox.text = "Saved Neural Voice: $v"
                }
            }
            voiceEt.setText(Prefs.ttsNeuralVoice(activity))

            val keyEt = addFlatInputRow(activity, box, "Dedicated Neural TTS Key (optional; OpenAI reuses AI Key)", "Save Key") { k ->
                Prefs.setNeuralTtsApiKey(activity, k)
                infoBox.text = if (k.isBlank()) "Neural TTS key cleared." else "Neural TTS key encrypted cleanly in Keystore."
            }
            keyEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD

            if (currentProvider == NeuralTtsEngine.PROVIDER_CUSTOM) {
                val urlEt = addFlatInputRow(activity, box, "Custom TTS POST URL (e.g. http://127.0.0.1:8880/v1/audio/speech)", "Save URL") { u ->
                    Prefs.setTtsCustomUrl(activity, u)
                    infoBox.text = "Saved Custom TTS URL: $u"
                }
                urlEt.setText(Prefs.ttsCustomUrl(activity))
            }

            addActionRow(
                activity,
                box,
                "Auto-Mute Narration During Media Playback",
                "Automatically silences autopilot speech once music/video plays",
                if (autoMute) "ON" else "OFF"
            ) {
                Prefs.setAutoMuteTtsOnMedia(activity, !autoMute)
                dlg.dismiss()
                showNeuralTtsSheet(activity)
            }
        }
    }
}
