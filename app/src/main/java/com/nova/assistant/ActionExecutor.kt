package com.nova.assistant

import android.Manifest
import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.telephony.SmsManager
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Asynchronous, non-blocking Action Executor with built-in Confirmation safety for sensitive actions:
 * Calls, WhatsApp/SMS messages, WhatsApp replies, Emergency location sharing, Duplicate contacts,
 * and Similar app names.
 */
object ActionExecutor {

    private const val YOUTUBE = "com.google.android.youtube"

    private val musicApps = listOf(
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.jio.media.jiobeats",
        "com.gaana",
        "com.bsbportal.music",
        "com.amazon.mp3"
    )

    private val searchLinks = mapOf(
        "com.google.android.youtube" to "https://www.youtube.com/results?search_query={q}",
        "com.google.android.apps.youtube.music" to "https://music.youtube.com/search?q={q}",
        "com.spotify.music" to "spotify:search:{q}",
        "com.google.android.apps.maps" to "geo:0,0?q={q}",
        "com.android.chrome" to "https://www.google.com/search?q={q}",
        "com.google.android.googlequicksearchbox" to "https://www.google.com/search?q={q}",
        "com.amazon.mShop.android.shopping" to "https://www.amazon.in/s?k={q}",
        "in.amazon.mShop.android.shopping" to "https://www.amazon.in/s?k={q}",
        "com.flipkart.android" to "https://www.flipkart.com/search?q={q}",
        "com.jio.media.jiobeats" to "https://www.jiosaavn.com/search/{q}"
    )

    data class PendingConfirmation(
        val prompt: String,
        val createdAtMs: Long = SystemClock.elapsedRealtime(),
        val onConfirm: () -> String,
        val onChoice: ((String) -> String?)? = null,
        val onCancel: (() -> String)? = null,
        val preferChoiceFirst: Boolean = false
    )

    @Volatile
    var pending: PendingConfirmation? = null

    fun clearPending() {
        pending = null
    }

    fun hasActivePending(): Boolean {
        val p = pending ?: return false
        if (SystemClock.elapsedRealtime() - p.createdAtMs > 45_000L) {
            pending = null
            return false
        }
        return true
    }

    /** Handles voice/text reply to an active confirmation prompt ("Haan" / "Nahi" / choice). */
    fun handleConfirmationInput(raw: String, onDone: (String) -> Unit) {
        val p = pending ?: run {
            onDone("")
            return
        }
        val main = Handler(Looper.getMainLooper())
        thread {
            val answer = WakeStopDetector.parseConfirmation(raw)
            val result: String? = when {
                p.preferChoiceFirst && p.onChoice != null -> {
                    val picked = p.onChoice.invoke(raw)
                    if (picked != null) {
                        pending = null
                        picked
                    } else if (answer == WakeStopDetector.ConfirmAnswer.NO) {
                        pending = null
                        p.onCancel?.invoke() ?: "Okay, cancelled."
                    } else if (answer == WakeStopDetector.ConfirmAnswer.YES) {
                        pending = null
                        p.onConfirm()
                    } else null
                }
                answer == WakeStopDetector.ConfirmAnswer.NO -> {
                    pending = null
                    p.onCancel?.invoke() ?: "Okay, cancelled."
                }
                p.onChoice != null -> {
                    val picked = p.onChoice.invoke(raw)
                    if (picked != null) {
                        pending = null
                        picked
                    } else if (answer == WakeStopDetector.ConfirmAnswer.YES) {
                        pending = null
                        p.onConfirm()
                    } else null
                }
                answer == WakeStopDetector.ConfirmAnswer.YES -> {
                    pending = null
                    p.onConfirm()
                }
                else -> null
            }
            main.post { onDone(result ?: "") }
        }
    }

    /** Runs a named workflow/macro with conditions, inline delays, retry-once, cancellation & sensitive-step confirmation. */
    fun runWorkflowAsync(
        context: Context,
        index: AppIndex,
        parser: CommandParser,
        name: String,
        actions: String,
        rawHeard: String,
        onResult: (String) -> Unit
    ) {
        AiRouter.resetCancellation()
        if (MacroStore.hasSensitiveStep(actions)) {
            val prompt = "Workflow '$name' me sensitive action hai ($actions). Chalau? Haan ya Nahi bolo."
            pending = PendingConfirmation(
                prompt = prompt,
                onConfirm = {
                    MacroStore.executeWorkflow(context, name, actions) { step ->
                        executeInternal(context, index, parser.parse(step))
                    }
                }
            )
            onResult(prompt)
            return
        }
        val main = Handler(Looper.getMainLooper())
        thread {
            val combined = MacroStore.executeWorkflow(context, name, actions) { step ->
                executeInternal(context, index, parser.parse(step))
            }
            SmartMemory.recordCommand(context, rawHeard, combined)
            main.post { onResult(combined) }
        }
    }

    /** Executes an enabled DynamicSkill sequentially with confirmation pause & 15s per-step timeout. */
    fun runDynamicSkillAsync(
        context: Context,
        index: AppIndex,
        skill: DynamicSkill,
        rawHeard: String,
        onResult: (String) -> Unit
    ) {
        AiRouter.resetCancellation()
        val main = Handler(Looper.getMainLooper())
        thread {
            val reply = try {
                DynamicSkillRunner.runSkillBlocking(context, index, skill)
            } catch (e: Exception) {
                "Skill chalane me error aaya: ${e.message?.take(80)}"
            }
            SmartMemory.recordCommand(context, rawHeard, reply)
            main.post { onResult(reply) }
        }
    }

    /** Runs multi-step chained commands (e.g. "flashlight on karo aur volume 80 percent karo") sequentially. */
    fun runChainedAsync(context: Context, index: AppIndex, parser: CommandParser, parts: List<String>, rawHeard: String, onResult: (String) -> Unit) {
        AiRouter.resetCancellation()
        val main = Handler(Looper.getMainLooper())
        thread {
            val replies = ArrayList<String>(parts.size)
            for (part in parts) {
                val cmd = parser.parse(part)
                val out = try {
                    executeInternal(context, index, cmd)
                } catch (e: Exception) {
                    "Error (${part.take(24)}): ${e.message?.take(60)}"
                }
                replies.add(out)
            }
            val combined = replies.joinToString(" ")
            SmartMemory.recordCommand(context, rawHeard, combined)
            main.post { onResult(combined) }
        }
    }

    /** Executes multi-step cross-agent pipelines (e.g. Image -> Web Upload, Deep Research -> PDF, Natural Cross-App). */
    fun runAutonomousPipelineAsync(
        context: Context,
        rawHeard: String,
        steps: List<PlanStep>,
        onResult: (String) -> Unit
    ) {
        AiRouter.resetCancellation()
        val main = Handler(Looper.getMainLooper())
        FloatingOrbService.setGlow(context, true)
        FloatingOrbService.postBubble(context, "Multi-task plan ban raha hai...", rawHeard.take(80), 8_000L)
        thread {
            val res = try {
                NovaOrchestrator.executeAutonomousPipeline(context, rawHeard, steps)
            } catch (e: Exception) {
                ActionResult(ActionStatus.FAILED, "Pipeline error: ${e.message?.take(100)}")
            }
            if (!NovaAccessibility.agentRunning && NovaState.onBubbleConfirm == null) {
                FloatingOrbService.setGlow(context, false)
            }
            if (NovaState.onBubbleConfirm == null) {
                FloatingOrbService.postBubble(
                    context,
                    if (res.status == ActionStatus.COMPLETED) "Kaam poora ho gaya ✅" else "Task Update",
                    res.message,
                    12_000L
                )
            }
            SmartMemory.recordCommand(context, rawHeard, res.message)
            main.post { onResult(res.message) }
        }
    }

    /** Executes one parsed command synchronously (used by NovaOrchestrator for background media/system subtasks). */
    fun executeSync(context: Context, index: AppIndex, c: Command): String = executeInternal(context, index, c)

    fun runSubCommandSync(context: Context, rawSubCommand: String): String {
        val idx = AppIndex(context).apply { refresh(false) }
        val parser = CommandParser(idx)
        val cmd = parser.parse(HinglishConverter.toHinglish(rawSubCommand))
        return executeInternal(context, idx, cmd)
    }

    /** Executes [c] off the UI thread so network/location/AI work never freezes the app. */
    fun runAsync(context: Context, index: AppIndex, c: Command, onResult: (String) -> Unit) {
        AiRouter.resetCancellation()
        val main = Handler(Looper.getMainLooper())
        thread {
            val reply = try {
                executeInternal(context, index, c)
            } catch (e: Exception) {
                "Command chalane me error aaya: ${e.message?.take(100)}"
            }
            SmartMemory.recordCommand(context, c.heard, reply)
            main.post { onResult(reply) }
        }
    }

    /** Executes streaming conversational AI commands with incremental UI text + sentence callbacks. */
    fun runStreamingAsync(
        context: Context,
        c: Command,
        onPartial: (String) -> Unit,
        onSentence: (String) -> Unit,
        onDone: (String) -> Unit
    ) {
        AiRouter.resetCancellation()
        val main = Handler(Looper.getMainLooper())
        thread {
            val reply = try {
                MainAssistantAgent.dispatchStreaming(
                    context = context,
                    c = c,
                    onTokenDelta = { acc -> main.post { onPartial(acc) } },
                    onSentence = { sent -> main.post { onSentence(sent) } }
                )
            } catch (e: Exception) {
                "Command chalane me error aaya: ${e.message?.take(100)}"
            }
            SmartMemory.recordCommand(context, c.heard, reply)
            main.post { onDone(reply) }
        }
    }

    private fun executeInternal(context: Context, index: AppIndex, c: Command): String {
        if (c.kind == Kind.AGENT) {
            val rawIntent = c.heard.ifBlank { c.body }.ifBlank { c.query }
            if (SensitiveActionGuard.isHardBlockedGoal(rawIntent)) {
                return "Security Guard: Paise transfer, UPI PIN, password, CVV ya factory reset jaise high-risk kaam Nova nahi karta."
            }
        } else {
            val guard = SensitiveActionGuard.evaluate(
                action = c.kind.name.lowercase(Locale.ROOT),
                target = c.contact.ifBlank { c.app?.label.orEmpty() },
                body = c.body.ifBlank { c.query }.ifBlank { c.heard },
                guardEnabled = Prefs.sensitiveActionGuard(context)
            )
            if (guard.risk == SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED) {
                return "Security Guard: ${guard.reason}"
            }
        }
        return MainAssistantAgent.dispatch(context, index, c) { cmd ->
            executeCorePhoneAction(context, index, cmd)
        }
    }

    private fun executeCorePhoneAction(context: Context, index: AppIndex, c: Command): String = when (c.kind) {
        Kind.OPEN -> openApp(context, c)
        Kind.SEARCH -> search(context, c)
        Kind.PLAY -> play(context, index, c)
        Kind.ROBLOX -> RobloxHelper.launchGame(context, index, c.query)
        Kind.CALL -> prepareCall(context, c)
        Kind.MESSAGE -> prepareMessage(context, index, c)
        Kind.REPLY -> prepareReply(context, c)
        Kind.READ_WHATSAPP -> NovaNotificationListener.readLatestSummary()
        Kind.PRIVACY_PAUSE -> handlePrivacyPause(context, c.query)
        Kind.MUSIC_CONTROL -> musicControl(context, index, c.query)
        Kind.REMINDER -> createReminder(context, c)
        Kind.ALARM -> createAlarm(context, c)
        Kind.PHONE_INFO -> phoneInfo(context, index, c.query)
        Kind.DATE_TIME -> currentDateTime()
        Kind.CLIPBOARD -> handleClipboard(context, c.query)
        Kind.EMERGENCY -> handleEmergency(context, c.query)
        Kind.AGENT -> startAgent(
            context = context,
            goal = c.autopilotPlan?.goal?.ifBlank { c.body } ?: c.body,
            initialAppHint = c.autopilotPlan?.targetApp?.ifBlank { c.app?.label.orEmpty() } ?: c.app?.label.orEmpty(),
            plan = c.autopilotPlan
        )
        else -> "Sorry, I did not understand that command."
    }

    // ---- Apps, Search, YouTube, Music ----
    private fun openApp(context: Context, c: Command): String {
        if (c.candidateApps.size >= 2) {
            val names = c.candidateApps.joinToString(" ya ") { it.label }
            val prompt = "Ek jaise apps mile: $names. Kaunsa kholun?"
            pending = PendingConfirmation(
                prompt = prompt,
                onConfirm = {
                    val first = c.candidateApps.first()
                    if (launch(context, first.pkg)) "Opened ${first.label}." else "Could not open ${first.label}."
                },
                onChoice = { spoken ->
                    val k = Normalizer.key(HinglishConverter.toHinglish(spoken))
                    val picked = c.candidateApps.maxByOrNull { Normalizer.similarity(k, it.key) }
                    if (picked != null && Normalizer.similarity(k, picked.key) >= 0.45) {
                        if (launch(context, picked.pkg)) "Opened ${picked.label}." else "Could not open ${picked.label}."
                    } else null
                }
            )
            return prompt
        }
        val app = c.app ?: return "No installed app found for: \"${c.heard}\""
        return if (launch(context, app.pkg)) "Opened ${app.label}." else "Could not open ${app.label}."
    }

    private fun search(context: Context, c: Command): String {
        val q = HinglishConverter.toHinglish(c.query)
        val app = c.app
        if (q.isEmpty()) {
            return if (app != null) openApp(context, c)
            else "What should I search for? For example: \"Search MrBeast on YouTube\"."
        }
        if (app == null) {
            return if (view(context, "https://www.google.com/search?q=${Uri.encode(q)}", null))
                "Searching Google for '$q'."
            else "Could not open search."
        }
        if (app.pkg == RobloxHelper.ROBLOX_PKG) {
            return RobloxHelper.launchGame(context, AppIndex(context).apply { refresh(true) }, q)
        }
        if (searchInApp(context, app, q)) return "Searching '$q' in ${app.label}."

        if (Prefs.hasAi(context) && NovaAccessibility.instance != null) {
            launch(context, app.pkg)
            return startAgent(context, "In ${app.label}, search for \"$q\".")
        }
        copyToClipboard(context, q)
        launch(context, app.pkg)
        return "Opened ${app.label}. Copied '$q' - paste it into the search box."
    }

    private fun play(context: Context, index: AppIndex, c: Command): String {
        val q = HinglishConverter.toHinglish(c.query)
        val prefPkg = Prefs.preferredMusicPkg(context)
        val installedMusic = musicApps.mapNotNull { index.byPackage(it) }
        val app: AppInfo? = c.app
            ?: (if (prefPkg.isNotEmpty()) index.byPackage(prefPkg) else null)
            ?: installedMusic.firstOrNull()

        if (q.isEmpty()) {
            if (installedMusic.isEmpty()) {
                return "No supported music app (Spotify, YouTube Music, JioSaavn) is installed. Say a song name to play it on YouTube."
            }
            val chosenMusic = app ?: installedMusic.first()
            launch(context, chosenMusic.pkg)
            musicControl(context, index, "play_resume")
            return "Opening ${chosenMusic.label} and playing music."
        }

        if (app?.pkg == YOUTUBE) return playYoutube(context, q)

        if (app == null) {
            // Do not blindly launch random apps — fall back cleanly to YouTube search
            return playYoutube(context, q)
        }

        val deepLink = searchLinks[app.pkg]?.replace("{q}", Uri.encode(q))
        val launched = (deepLink != null && view(context, deepLink, app.pkg)) || start(
            context,
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                setPackage(app.pkg)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                putExtra(SearchManager.QUERY, q)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        if (launched) {
            NovaAccessibility.instance?.playFirstMusicResult(app.pkg, q)
            return "Playing '$q' in ${app.label}."
        }
        return search(context, c.copy(app = app))
    }

    private fun playYoutube(context: Context, q: String): String {
        val ok = view(context, "https://www.youtube.com/results?search_query=${Uri.encode(q)}", YOUTUBE)
            || view(context, "https://www.youtube.com/results?search_query=${Uri.encode(q)}", null)
        if (!ok) return "Could not open YouTube."
        val acc = NovaAccessibility.instance
        return if (acc != null) {
            acc.playFirstYoutubeVideo()
            "Searching '$q' on YouTube and playing the first video."
        } else {
            "YouTube par '$q' ke search results khol diye hain."
        }
    }

    private fun musicControl(context: Context, index: AppIndex, action: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (action) {
            "volume_up" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "Volume increased."
            }
            "volume_down" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "Volume decreased."
            }
            "volume_max" -> {
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, max, AudioManager.FLAG_SHOW_UI)
                "Volume set to maximum."
            }
            "mute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "Volume muted."
            }
            "pause" -> {
                sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
                "Music paused."
            }
            "play_resume" -> {
                if (am.isMusicActive) {
                    "Music is already playing."
                } else {
                    val installedMusic = musicApps.mapNotNull { index.byPackage(it) }
                    if (installedMusic.isEmpty()) {
                        "No supported music app is installed. Tell me which song to play on YouTube."
                    } else {
                        sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
                        "Play command sent."
                    }
                }
            }
            "next" -> {
                sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
                "Playing the next song."
            }
            "previous" -> {
                sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                "Playing the previous song."
            }
            else -> "I did not understand that music control."
        }
    }

    private fun sendMediaKey(am: AudioManager, keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    // ---- Calling with Confirmation & Duplicate Contact Handling ----
    private fun prepareCall(context: Context, c: Command): String {
        val raw = c.contact.trim()
        if (raw.isEmpty()) return "Whom should I call? For example: \"Call Rahul\"."

        // Spoken numeric phone number
        if (raw.none { it.isLetter() }) {
            val digits = raw.filter { it.isDigit() || it == '+' }
            if (digits.length >= 3) {
                val prompt = "$digits par call lagau? Haan ya Nahi bolo."
                pending = PendingConfirmation(prompt = prompt, onConfirm = { executeCall(context, digits, digits) })
                return prompt
            }
        }

        if (!granted(context, Manifest.permission.READ_CONTACTS)) {
            return "Contacts permission is needed. Allow Contacts from the Nova Settings tab."
        }

        val hits = Contacts.findAll(context, c.contactKey, limit = 3)
        if (hits.isEmpty()) return "No contact found named \"$raw\"."

        if (hits.size > 1) {
            val listText = hits.mapIndexed { idx, h -> "${idx + 1}. ${h.name}" }.joinToString(", ")
            val prompt = "Ek se zyada contacts mile: $listText. Kisko call lagau? Naam ya number 1, 2 bolo."
            pending = PendingConfirmation(
                prompt = prompt,
                onConfirm = { executeCall(context, hits.first().name, hits.first().number) },
                onChoice = { spoken ->
                    val chosen = pickContactChoice(hits, spoken)
                    if (chosen != null) executeCall(context, chosen.name, chosen.number) else null
                }
            )
            return prompt
        }

        val hit = hits.first()
        val prompt = "Kya main ${hit.name} ko call lagau? Haan ya Nahi bolo."
        pending = PendingConfirmation(
            prompt = prompt,
            onConfirm = { executeCall(context, hit.name, hit.number) }
        )
        return prompt
    }

    private fun executeCall(context: Context, name: String, number: String): String {
        val canCall = granted(context, Manifest.permission.CALL_PHONE)
        val cleanNumber = number.trim().replace(Regex("[^+0-9*#]"), "")
        if (canCall && cleanNumber.isNotEmpty()) {
            // Use TelecomManager.placeCall() so Android 15 / Vivo OriginOS Background Activity Launch never blocks voice calls
            val placedViaTelecom = runCatching {
                val tm = context.getSystemService(Context.TELECOM_SERVICE) as? android.telecom.TelecomManager
                if (tm != null) {
                    val uri = Uri.fromParts("tel", cleanNumber, null)
                    tm.placeCall(uri, android.os.Bundle())
                    true
                } else false
            }.getOrDefault(false)
            if (placedViaTelecom) return "Calling $name."
        }
        val i = Intent(
            if (canCall) Intent.ACTION_CALL else Intent.ACTION_DIAL,
            Uri.parse("tel:" + Uri.encode(cleanNumber.ifEmpty { number }))
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return when {
            !start(context, i) -> "Could not place the call."
            canCall -> "Calling $name."
            else -> "Opened the dialer with $name's number."
        }
    }

    // ---- WhatsApp / SMS Messaging with Mandatory Confirmation ----
    private fun prepareMessage(context: Context, index: AppIndex, c: Command): String {
        if (c.contact.isBlank()) return "Whom should I message? For example: \"Message Rahul on WhatsApp that I am coming\"."
        val body = HinglishConverter.toHinglish(c.body)
        if (body.isBlank()) return "What should the message say? For example: \"Message Rahul that I will be there in 5 minutes\"."

        if (!granted(context, Manifest.permission.READ_CONTACTS)) {
            return "Allow Contacts permission so I can find the contact."
        }

        val hits = Contacts.findAll(context, c.contactKey, limit = 3)
        if (hits.isEmpty()) return "No contact found named \"${c.contact}\"."

        val waPkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { index.isInstalled(it) }
        val useSms = c.sms || (c.app != null && c.app.label.lowercase().contains("messag")) || waPkg == null
        val channelName = if (useSms) "SMS" else "WhatsApp"

        if (hits.size > 1) {
            val listText = hits.mapIndexed { i, h -> "${i + 1}. ${h.name}" }.joinToString(", ")
            val prompt = "$listText me se kisko $channelName message bhejun: \"$body\"? Naam ya 1, 2 bolo."
            pending = PendingConfirmation(
                prompt = prompt,
                onConfirm = { dispatchMessage(context, hits.first(), body, useSms, waPkg) },
                onChoice = { spoken ->
                    val chosen = pickContactChoice(hits, spoken)
                    if (chosen != null) dispatchMessage(context, chosen, body, useSms, waPkg) else null
                }
            )
            return prompt
        }

        val hit = hits.first()
        val prompt = "${hit.name} ko $channelName par bhejun: \"$body\"? Haan ya Nahi bolo."
        pending = PendingConfirmation(
            prompt = prompt,
            onConfirm = { dispatchMessage(context, hit, body, useSms, waPkg) }
        )
        return prompt
    }

    private fun dispatchMessage(context: Context, hit: ContactHit, body: String, useSms: Boolean, waPkg: String?): String {
        return if (!useSms && waPkg != null) {
            val digits = waNumber(hit.number)
            val ok = view(context, "https://wa.me/$digits?text=${Uri.encode(body)}", waPkg)
            if (!ok) return "Could not open WhatsApp."
            val acc = NovaAccessibility.instance
            if (acc != null) {
                acc.sendWhatsApp()
                "Sending WhatsApp message to ${hit.name}: \"$body\""
            } else {
                "Opened the WhatsApp chat with ${hit.name} and typed your message. Tap Send."
            }
        } else {
            sendSms(context, hit, body)
        }
    }

    private fun prepareReply(context: Context, c: Command): String {
        val body = HinglishConverter.toHinglish(c.body)
        if (body.isBlank()) return "What should the reply say? For example: \"Reply that I will call in a while\"."
        if (!NovaNotificationListener.connected) {
            return "Turn on Notification Access for Nova to reply on WhatsApp."
        }
        val target = NovaNotificationListener.findTarget(c.contactKey)
            ?: return if (c.contact.isBlank()) "There is no new chat notification right now."
            else "No new notification found from \"${c.contact}\"."

        val prompt = "${target.sender} ko reply bhejun: \"$body\"? Haan ya Nahi bolo."
        pending = PendingConfirmation(
            prompt = prompt,
            onConfirm = { NovaNotificationListener.sendInlineReply(context, target, body) }
        )
        return prompt
    }

    private fun pickContactChoice(hits: List<ContactHit>, spoken: String): ContactHit? {
        val lower = HinglishConverter.toHinglish(spoken).lowercase(Locale.ROOT)
        return when {
            lower.contains("1") || lower.contains("first") || lower.contains("pehla") -> hits.getOrNull(0)
            lower.contains("2") || lower.contains("second") || lower.contains("doosra") || lower.contains("dusra") -> hits.getOrNull(1)
            lower.contains("3") || lower.contains("third") || lower.contains("teesra") -> hits.getOrNull(2)
            else -> {
                val k = Normalizer.key(lower)
                hits.maxByOrNull { Normalizer.similarity(k, Normalizer.key(HinglishConverter.toHinglish(it.name))) }
                    ?.takeIf { Normalizer.similarity(k, Normalizer.key(HinglishConverter.toHinglish(it.name))) >= 0.45 }
            }
        }
    }

    // ---- Reminders & Alarms ----
    private fun createReminder(context: Context, c: Command): String {
        val triggerMs = computeTriggerTime(c)
        val item = ReminderStore.add(context, c.body, triggerMs, repeatDaily = c.heard.lowercase().contains("daily") || c.heard.lowercase().contains("roz"))
        return "Reminder set: \"${item.title}\" - ${ReminderStore.formatTime(item.triggerAtMs)}."
    }

    private fun createAlarm(context: Context, c: Command): String {
        val cal = Calendar.getInstance()
        if (c.extraHour in 0..23) {
            cal.set(Calendar.HOUR_OF_DAY, c.extraHour)
            cal.set(Calendar.MINUTE, c.extraMinute.coerceIn(0, 59))
        } else {
            cal.add(Calendar.MINUTE, if (c.extraMinutes > 0) c.extraMinutes else 10)
        }
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, cal.get(Calendar.HOUR_OF_DAY))
            putExtra(AlarmClock.EXTRA_MINUTES, cal.get(Calendar.MINUTE))
            putExtra(AlarmClock.EXTRA_MESSAGE, c.body)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (start(context, intent)) {
            "Alarm set for ${cal.get(Calendar.HOUR_OF_DAY)}:${String.format(Locale.US, "%02d", cal.get(Calendar.MINUTE))}."
        } else {
            // Fallback to Nova's own exact reminder alarm
            val item = ReminderStore.add(context, "Alarm: ${c.body}", cal.timeInMillis)
            "Nova alarm set: ${ReminderStore.formatTime(item.triggerAtMs)}."
        }
    }

    private fun computeTriggerTime(c: Command): Long {
        val cal = Calendar.getInstance()
        if (c.extraMinutes > 0) {
            cal.add(Calendar.MINUTE, c.extraMinutes)
            return cal.timeInMillis
        }
        if (c.extraHour in 0..23) {
            cal.set(Calendar.HOUR_OF_DAY, c.extraHour)
            cal.set(Calendar.MINUTE, c.extraMinute.coerceIn(0, 59))
            cal.set(Calendar.SECOND, 0)
            if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }
        cal.add(Calendar.MINUTE, 10)
        return cal.timeInMillis
    }

    // ---- Phone Info, Date/Time, Clipboard, Translate, Study, Emergency ----
    private fun phoneInfo(context: Context, index: AppIndex, topic: String): String = when (topic) {
        "battery" -> {
            val b = PhoneInfoHelper.battery(context)
            val ch = if (b.charging) "charging" else "not charging"
            "Phone battery ${b.percent}% hai, $ch. Battery health ${b.health} aur temperature ${b.tempC} degree Celsius hai."
        }
        "wifi" -> PhoneInfoHelper.wifiStatus(context)
        "bluetooth" -> PhoneInfoHelper.bluetoothStatus(context)
        "internet" -> "Internet status: ${PhoneInfoHelper.internetStatus(context)}."
        "storage" -> "Phone me ${PhoneInfoHelper.storageStatus()}."
        "screentime" -> PhoneInfoHelper.screenTimeAndUsage(context, index)
        else -> PhoneInfoHelper.fullSummary(context, index)
    }

    private fun currentDateTime(): String {
        val dateStr = SimpleDateFormat("EEEE, dd MMMM yyyy", Locale.ENGLISH).format(Date())
        val timeStr = SimpleDateFormat("hh:mm a", Locale.ENGLISH).format(Date())
        return "Today is $dateStr and the time is $timeStr."
    }

    private fun handleClipboard(context: Context, op: String): String {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = try {
            cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (clip.isEmpty()) {
            return "Clipboard khali hai (Android privacy ke karan clipboard sirf tab read hota hai jab Nova screen par ho)."
        }
        return when (op) {
            "read" -> "Clipboard me likha hai: ${clip.take(300)}"
            "summarize" -> GeminiClient.ask(context, "Summarize this copied text in 2-3 short Hinglish sentences:\n$clip", keepContext = false)
            "translate" -> GeminiClient.ask(context, "Translate this text between Hindi/Hinglish and English clearly:\n$clip", keepContext = false)
            "grammar" -> GeminiClient.ask(context, "Fix grammar and make this text clean and natural:\n$clip", keepContext = false)
            "reply" -> GeminiClient.ask(context, "Draft a short polite Hinglish reply to this message:\n$clip", keepContext = false)
            else -> "Clipboard: ${clip.take(300)}"
        }
    }

    private fun handleTranslate(context: Context, query: String): String {
        return GeminiClient.ask(
            context,
            "Handle this translation, grammar correction, or simplification request clearly (no markdown):\n$query",
            keepContext = false
        )
    }

    private fun handleStudy(context: Context, query: String): String {
        MathEvaluator.trySolve(query)?.let { ans ->
            return "Iska answer hai: $ans."
        }
        FollowUpTracker.markActive()
        return GeminiClient.ask(
            context,
            "Act as a clear Indian Maths & Science tutor. Answer in simple Hinglish/English step-by-step (no markdown symbols):\n$query",
            keepContext = !Prefs.privacyPaused(context)
        )
    }

    private fun handleEmergency(context: Context, mode: String): String {
        val savedName = Prefs.emergencyName(context)
        val savedNum = Prefs.emergencyNumber(context)

        if (mode == "location") {
            val targetName = savedName.ifEmpty { "Emergency Contact" }
            val prompt = if (savedNum.isNotEmpty()) {
                "Share your current GPS location with $targetName ($savedNum)? Say Yes or No."
            } else {
                "Open the Android share sheet to share your current GPS location? Say Yes or No."
            }
            pending = PendingConfirmation(
                prompt = prompt,
                onConfirm = {
                    val link = NearbyPlacesHelper.getLocationShareLink(context)
                        ?: return@PendingConfirmation "Could not get your location. Turn on Location permission and GPS."
                    val msg = "EMERGENCY: Mujhe madad chahiye. Meri live location: $link"
                    if (savedNum.isNotEmpty()) {
                        sendSms(context, ContactHit(targetName, savedNum, 1.0), msg)
                    } else {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, msg)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (start(context, Intent.createChooser(share, "Share Emergency Location").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
                            "Opened the share sheet for your emergency location."
                        } else "Could not open the share sheet."
                    }
                }
            )
            return prompt
        }

        if (mode == "voice_sos") {
            val dialNum = savedNum.ifEmpty { "112" }
            val label = if (savedNum.isNotEmpty()) savedName.ifEmpty { savedNum } else "Emergency Helpline 112"
            val canDirectCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
            val callIntent = Intent(
                if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL,
                Uri.parse("tel:$dialNum")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            start(context, callIntent)
            val appCtx = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching {
                    val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.mode = AudioManager.MODE_IN_CALL
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
            }, 700L)
            val link = NearbyPlacesHelper.getLocationShareLink(context)
            val smsStatus = if (savedNum.isNotEmpty() && !link.isNullOrBlank()) {
                sendSms(context, ContactHit(label, savedNum, 1.0), "VOICE SOS: Mujhe turant madad chahiye! Live location: $link")
            } else if (!link.isNullOrBlank()) {
                "Location ready: $link"
            } else {
                "GPS link unavailable."
            }
            return "Voice SOS active! $label ko speakerphone par call aur location bhej raha hoon. $smsStatus"
        }

        val dialNum = if (mode == "call" && savedNum.isNotEmpty()) savedNum else "112"
        val label = if (dialNum == "112") "Emergency Helpline 112" else savedName
        val i = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialNum")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(context, i)) {
            "Opened the dialer for $label. India Emergency: 112 (All), 100 (Police), 108 (Ambulance)."
        } else "Could not open the emergency dialer."
    }

    fun pauseEverything(context: Context): String {
        Prefs.setPrivacyPaused(context, true)
        Prefs.setWake(context, false)
        clearPending()
        VoiceFlashcardManager.stopSession()
        FollowUpTracker.reset()
        GeminiClient.clearChatHistory()
        NovaAccessibility.instance?.stopAgent()
        ListenService.running = false
        context.stopService(Intent(context, ListenService::class.java))
        NovaState.update(
            mode = ListenMode.STOPPED,
            status = "Privacy Pause ON — Wake, Mic, History & AI Context paused.",
            micActive = false,
            remainingSec = 0
        )
        return "Privacy mode ON. Wake word, background mic, history saving aur AI chat context sab pause kar diye hain."
    }

    fun resumeFromPrivacyPause(context: Context): String {
        Prefs.setPrivacyPaused(context, false)
        NovaState.update(status = "Privacy Pause OFF — Nova ready hai.")
        return "Privacy mode OFF. Nova is ready again."
    }

    private fun handlePrivacyPause(context: Context, mode: String): String =
        if (mode == "off") resumeFromPrivacyPause(context) else pauseEverything(context)

    // ---- Helpers ----
    private fun startAgent(
        context: Context,
        goal: String,
        initialAppHint: String = "",
        plan: AutopilotPlan? = null
    ): String {
        val provider = AiRouter.resolveProviderChain(context, AiTaskType.REASONING).firstOrNull()
            ?: Prefs.aiProvider(context)
        val key = Prefs.aiKey(context, provider).ifEmpty { Prefs.activeKey(context) }
        val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.REASONING)
        val customUrl = Prefs.customAiBaseUrl(context)
        val acc = NovaAccessibility.instance
        return when {
            goal.isBlank() -> "I did not understand what to do."
            key.isEmpty() -> "Save an AI key (Gemini, OpenAI, Groq, Claude, Grok or OpenRouter) in Settings for screen automation."
            acc == null -> {
                val msg = "Is app ke andar automatic type aur generate karne ke liye Android Settings -> Accessibility -> Nova ko ON karein."
                FloatingOrbService.postConfirm(
                    context = context,
                    title = "Accessibility Permission ON Karein",
                    detail = msg,
                    confirmLabel = "Enable Now",
                    cancelLabel = "Dismiss",
                    onConfirm = {
                        runCatching {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }
                    },
                    onCancel = {}
                )
                msg
            }
            else -> {
                acc.startAgent(
                    goal = goal,
                    key = key,
                    model = model,
                    provider = provider,
                    customBaseUrl = customUrl,
                    initialAppHint = initialAppHint,
                    extraContext = plan?.screenContext.orEmpty(),
                    subGoals = plan?.subGoals.orEmpty(),
                    initialSpeech = plan?.initialSpeech.orEmpty()
                )
                plan?.initialSpeech?.ifBlank { "Nova Autopilot shuru ho gaya: $goal" }
                    ?: "Nova is working on: $goal"
            }
        }
    }

    private fun waNumber(number: String): String {
        var d = number.filter { it.isDigit() }
        if (d.startsWith("00")) d = d.drop(2)
        else if (d.length == 11 && d.startsWith("0")) d = "91" + d.drop(1)
        else if (d.length == 10) d = "91$d"
        return d
    }

    private fun sendSms(context: Context, hit: ContactHit, body: String): String {
        if (granted(context, Manifest.permission.SEND_SMS)) {
            try {
                val sm = smsManager(context)
                sm.sendMultipartTextMessage(hit.number, null, sm.divideMessage(body), null, null)
                return "SMS sent to ${hit.name}."
            } catch (_: Exception) {}
        }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(hit.number)))
            .putExtra("sms_body", body)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (start(context, i)) "Opened the SMS to ${hit.name}. Tap Send." else "SMS nahi khul paya."
    }

    @Suppress("DEPRECATION")
    private fun smsManager(context: Context): SmsManager =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(SmsManager::class.java)
        else SmsManager.getDefault()

    private fun granted(context: Context, p: String): Boolean =
        ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    private fun searchInApp(context: Context, app: AppInfo, q: String): Boolean {
        val link = searchLinks[app.pkg]
        if (link != null && view(context, link.replace("{q}", Uri.encode(q)), app.pkg)) return true
        val i = Intent(Intent.ACTION_SEARCH).apply {
            setPackage(app.pkg)
            putExtra(SearchManager.QUERY, q)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return start(context, i)
    }

    private fun launch(context: Context, pkg: String): Boolean {
        val i = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return start(context, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun view(context: Context, url: String, pkg: String?): Boolean {
        val i = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (pkg != null) i.setPackage(pkg)
        return start(context, i)
    }

    private fun start(context: Context, i: Intent): Boolean = try {
        context.startActivity(i)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun copyToClipboard(context: Context, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("nova", text))
    }
}
