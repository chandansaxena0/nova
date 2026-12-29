package com.nova.assistant

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Notification Intelligence & WhatsApp Automation Engine (Nova v18.0):
 * - Captures active non-ongoing notifications across apps (grouped by app, classified by importance).
 * - Masks sensitive OTP digits automatically when summarizing aloud.
 * - Supports confirmed inline RemoteInput replies for WhatsApp / chat notifications.
 * - Opt-in WhatsApp Remote Command Trigger (trusted senders / trigger prefixes -> Resolver -> ActionExecutor/Autopilot).
 * - Opt-in WhatsApp Away Auto-Reply Mode with strict group-ignore, self/system filter, 20s cooldown & max-5 session guard.
 */
class NovaNotificationListener : NotificationListenerService() {

    data class ChatMessage(
        val key: String,
        val pkg: String,
        val sender: String,
        val messageText: String,
        val action: Notification.Action,
        val time: Long
    )

    data class NotifItem(
        val key: String,
        val pkg: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val important: Boolean,
        val time: Long
    )

    companion object {
        const val AWAY_COOLDOWN_MS = 20_000L
        const val MAX_AWAY_REPLIES_PER_CONTACT = 5

        @Volatile
        var connected = false

        private val messages = LinkedHashMap<String, ChatMessage>()
        private val allNotifs = LinkedHashMap<String, NotifItem>()

        // Deduplication & anti-loop session tracking
        private val recentDispatchedHashes = ConcurrentHashMap<String, Long>()
        private data class AwayContactCounter(val lastReplyAtMs: Long, val count: Int)
        private val awaySessionStats = ConcurrentHashMap<String, AwayContactCounter>()

        private val SYSTEM_OR_SELF_SENDERS = setOf(
            "you", "whatsapp", "whatsapp web", "whatsapp business", "checking for new messages",
            "backup", "security code", "missed voice calls", "missed video calls"
        )

        private val SYSTEM_OR_IGNORED_TEXTS = listOf(
            "this message was deleted",
            "you deleted this message",
            "checking for new messages",
            "missed voice call",
            "missed video call",
            "waiting for this message",
            "messages and calls are end-to-end encrypted"
        )

        private val AUTO_REPLY_LOOP_MARKERS = listOf(
            "[nova auto-reply]",
            "[auto-reply]",
            "nova away mode",
            "away mode active",
            "automated reply"
        )

        fun isWhatsAppPackage(pkg: String): Boolean =
            pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b"

        fun isLikelyGroupTitle(title: String, messageText: String = ""): Boolean {
            val t = title.trim()
            if (t.isEmpty()) return false
            // WhatsApp group notifications commonly appear as:
            // - "Group Name: Sender" or "Sender @ Group Name"
            // - "Group (3 messages): Sender" or "(3 messages)"
            // - "~Sender: text" in BIG_TEXT
            if (Regex("^.+\\(\\d+\\s+messages?\\).*$", RegexOption.IGNORE_CASE).containsMatchIn(t)) return true
            if (t.contains(": ") && !t.startsWith("http", ignoreCase = true)) return true
            if (t.contains(" @ ") || Regex("^[^@]+@[^@]+$").matches(t) && !t.contains(".com", ignoreCase = true)) return true
            if (Regex("^~?[A-Za-z0-9 ._]{2,30}:\\s+.+").containsMatchIn(messageText.trim())) return true
            return false
        }

        /**
         * Pure-JVM 3-signal group chat detector (Nova v18.3 strict 1:1 guard):
         * Returns true if ANY of the 3 WhatsApp group signals holds:
         *  1) Notification.EXTRA_IS_GROUP_CONVERSATION == true
         *  2) Non-empty Notification.EXTRA_CONVERSATION_TITLE differing from sender/title
         *  3) Title/body contains `:`, `messages)`, or `@` group notification formatting
         */
        fun detectWhatsAppGroupChat(
            title: String,
            sender: String,
            messageText: String = "",
            extraIsGroupConversation: Boolean = false,
            conversationTitle: String = ""
        ): Boolean {
            if (extraIsGroupConversation) return true
            val conv = conversationTitle.trim()
            val snd = sender.trim()
            if (conv.isNotEmpty() && !conv.equals(snd, ignoreCase = true)) return true
            return isLikelyGroupTitle(title, messageText) || isLikelyGroupTitle(snd, messageText)
        }

        fun isSystemOrSelfNotification(sender: String, messageText: String): Boolean {
            val s = sender.trim().lowercase(Locale.ROOT)
            val m = messageText.trim().lowercase(Locale.ROOT)
            if (s.isEmpty() || m.isEmpty()) return true
            if (s in SYSTEM_OR_SELF_SENDERS) return true
            if (SYSTEM_OR_IGNORED_TEXTS.any { m.contains(it) }) return true
            // Ignore OTP / verification messages for auto-reply/trigger safety
            if ((m.contains("otp") || m.contains("verification code")) && Regex("\\b\\d{4,8}\\b").containsMatchIn(m)) {
                return true
            }
            return false
        }

        fun isLikelyAutoReplyLoop(messageText: String): Boolean {
            val m = messageText.trim().lowercase(Locale.ROOT)
            return AUTO_REPLY_LOOP_MARKERS.any { m.contains(it) }
        }

        fun isWhatsAppCancelCommand(spoken: String): Boolean {
            val low = HinglishConverter.toHinglish(spoken)
                .trim()
                .lowercase(Locale.ROOT)
                .replace(Regex("\\s+"), " ")
            if (low.isEmpty()) return true
            if (WakeStopDetector.isStopCommand(low)) return true

            val exactCancelSet = setOf(
                "nahi", "no", "nope", "mat", "stop", "band", "ruk", "ruko", "chup",
                "skip", "cancel", "ignore", "chhodo", "chodo", "rehne do", "rhne do",
                "baad mein", "baad me", "mat bhejo", "mat karo", "nahi bhejna",
                "nahi karna", "nahi dena", "reply mat", "reply nahi", "band karo",
                "band ho ja", "no thanks", "nahi yaar", "rehne de"
            )
            if (low in exactCancelSet) return true

            val substringRefusals = listOf(
                "mat bhejo", "mat karo", "nahi bhejna", "nahi karna", "nahi dena",
                "reply mat", "reply nahi", "band karo", "band ho ja",
                "rehne do", "rhne do", "baad mein", "baad me",
                "chhodo", "chodo", "cancel", "skip", "ignore"
            )
            if (substringRefusals.any { low.contains(it) }) return true

            val prefixTokens = setOf(
                "nahi", "no", "nope", "mat", "stop", "band", "ruk", "ruko", "chup",
                "skip", "cancel", "ignore", "chhodo", "chodo"
            )
            val fillerWords = setOf("yaar", "bhai", "ji", "please", "plz", "nova", "abhi", "kar", "karo", "do", "bhejo", "send", "reply")
            val words = low.split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() }
            if (words.isNotEmpty() && words.first() in prefixTokens) {
                val tail = words.drop(1)
                if (tail.isEmpty() || tail.all { it in fillerWords }) return true
            }
            return false
        }

        fun isBlockedWhatsAppErrorReply(humanReply: String, isCancelled: Boolean = false): Boolean {
            if (isCancelled) return true
            val low = humanReply.trim().lowercase(Locale.ROOT)
            if (low.isBlank()) return true
            val blockedContains = listOf(
                "request cancelled", "error:", "api key", "invalid or expired", "http 4", "http 5"
            )
            if (blockedContains.any { low.contains(it) }) return true
            val blockedPrefixes = listOf(
                "openrouter", "gemini error", "openai error", "claude error", "custom error", "no ai key"
            )
            return blockedPrefixes.any { low.startsWith(it) }
        }

        data class RemoteTriggerDecision(
            val shouldDispatch: Boolean,
            val commandText: String = "",
            val reason: String = ""
        )

        /**
         * Pure-JVM evaluator for WhatsApp Remote Command Triggers.
         * Triggers ONLY when enabled, not a group chat, not self/system, and either:
         * - sender matches a user-configured trusted contact name (e.g. "Tony Stark" or "Self"), OR
         * - message starts with trigger prefix ("nova:" / "play " / "song ").
         */
        fun evaluateRemoteTrigger(
            pkg: String,
            sender: String,
            messageText: String,
            isGroup: Boolean,
            enabled: Boolean,
            trustedSenders: List<String>,
            selfUserName: String = ""
        ): RemoteTriggerDecision {
            if (!enabled) return RemoteTriggerDecision(false, reason = "Remote trigger disabled")
            if (!isWhatsAppPackage(pkg)) return RemoteTriggerDecision(false, reason = "Not WhatsApp")
            if (isGroup) return RemoteTriggerDecision(false, reason = "Group chat ignored")
            if (isSystemOrSelfNotification(sender, messageText)) {
                return RemoteTriggerDecision(false, reason = "System/self/empty notification ignored")
            }
            if (isLikelyAutoReplyLoop(messageText)) {
                return RemoteTriggerDecision(false, reason = "Auto-reply marker ignored")
            }

            val cleanSender = HinglishConverter.toHinglish(sender).trim()
            val senderKey = Normalizer.key(cleanSender)
            val isTrusted = trustedSenders.any { rawTrusted ->
                val t = rawTrusted.trim()
                if (t.isEmpty()) return@any false
                if (t.equals("self", ignoreCase = true)) {
                    val userKey = Normalizer.key(selfUserName)
                    senderKey == "you" || senderKey == "self" || senderKey == "me" ||
                        (userKey.length >= 2 && Normalizer.similarity(userKey, senderKey) >= 0.80)
                } else {
                    val tk = Normalizer.key(HinglishConverter.toHinglish(t))
                    tk.isNotEmpty() && (
                        cleanSender.equals(t, ignoreCase = true) ||
                            Normalizer.similarity(tk, senderKey) >= 0.78
                        )
                }
            }

            val rawMsg = HinglishConverter.toHinglish(messageText).trim()
            val lower = rawMsg.lowercase(Locale.ROOT)
            val hasPrefix = lower.startsWith("nova:") || lower.startsWith("nova ") ||
                lower.startsWith("play ") || lower.startsWith("song ")

            if (!isTrusted && !hasPrefix) {
                return RemoteTriggerDecision(false, reason = "Sender not trusted and no trigger prefix")
            }

            var extracted = when {
                lower.startsWith("nova:") -> rawMsg.substring(5).trim()
                lower.startsWith("nova ") -> rawMsg.substring(5).trim()
                lower.startsWith("song ") -> "play ${rawMsg.substring(5).trim()}"
                else -> rawMsg
            }
            if (extracted.isBlank()) return RemoteTriggerDecision(false, reason = "Empty command after prefix")
            if (SensitiveActionGuard.isHardBlockedGoal(extracted)) {
                return RemoteTriggerDecision(false, reason = "Blocked by security guard")
            }
            return RemoteTriggerDecision(true, commandText = extracted, reason = if (isTrusted) "trusted_sender" else "prefix")
        }

        data class AwayReplyDecision(
            val shouldReply: Boolean,
            val reason: String = ""
        )

        /**
         * Pure-JVM evaluator for WhatsApp Away Auto-Reply Mode (STRICTLY 1:1 PERSONAL CHATS ONLY):
         * - ALWAYS blocks ALL group chats (no override allowed)
         * - Ignores self/system/OTP/bot-loop messages
         * - Enforces 20-second cooldown and max 5 auto-replies per contact per session
         */
        fun evaluateAwayAutoReply(
            pkg: String,
            sender: String,
            messageText: String,
            isGroup: Boolean,
            allowGroups: Boolean = false, // Deprecated/ignored: groups are ALWAYS blocked for safety
            awayEnabled: Boolean,
            nowMs: Long = System.currentTimeMillis()
        ): AwayReplyDecision {
            if (!awayEnabled) return AwayReplyDecision(false, "Away mode off")
            if (!isWhatsAppPackage(pkg)) return AwayReplyDecision(false, "Not WhatsApp")
            if (isGroup) return AwayReplyDecision(false, "Group chats strictly blocked for auto-reply")
            if (isSystemOrSelfNotification(sender, messageText)) return AwayReplyDecision(false, "System/self/OTP ignored")
            if (isLikelyAutoReplyLoop(messageText)) return AwayReplyDecision(false, "Auto-reply anti-loop guard")

            val key = Normalizer.key(HinglishConverter.toHinglish(sender))
            if (key.isEmpty()) return AwayReplyDecision(false, "Empty sender key")
            val stat = awaySessionStats[key]
            if (stat != null) {
                if (stat.count >= MAX_AWAY_REPLIES_PER_CONTACT) {
                    return AwayReplyDecision(false, "Max $MAX_AWAY_REPLIES_PER_CONTACT replies reached for $sender")
                }
                if (nowMs - stat.lastReplyAtMs < AWAY_COOLDOWN_MS) {
                    return AwayReplyDecision(false, "20s anti-loop cooldown active for $sender")
                }
            }
            return AwayReplyDecision(true, "Allowed")
        }

        fun recordAwayReplySent(sender: String, nowMs: Long = System.currentTimeMillis()) {
            val key = Normalizer.key(HinglishConverter.toHinglish(sender))
            if (key.isEmpty()) return
            val prev = awaySessionStats[key]
            awaySessionStats[key] = AwayContactCounter(
                lastReplyAtMs = nowMs,
                count = (prev?.count ?: 0) + 1
            )
        }

        fun resetAwaySessionGuards() {
            awaySessionStats.clear()
            recentDispatchedHashes.clear()
        }

        fun latestMessages(onlyWhatsApp: Boolean = false): List<ChatMessage> = synchronized(messages) {
            messages.values
                .filter { !onlyWhatsApp || it.pkg.startsWith("com.whatsapp") }
                .sortedByDescending { it.time }
        }

        fun findTarget(whoKey: String): ChatMessage? {
            val all = latestMessages(onlyWhatsApp = false)
            if (all.isEmpty()) return null
            if (whoKey.isBlank()) return all.first()
            return all.filter {
                Normalizer.similarity(whoKey, Normalizer.key(HinglishConverter.toHinglish(it.sender))) >= 0.68
            }.maxByOrNull { it.time }
        }

        fun readLatestSummary(): String {
            if (!connected) {
                return "Messages padhne ke liye Nova ke Settings tab me Notification Access ON karo."
            }
            val wa = latestMessages(onlyWhatsApp = true)
            val list = if (wa.isNotEmpty()) wa else latestMessages(onlyWhatsApp = false)
            if (list.isEmpty()) return "Abhi koi naya WhatsApp ya chat notification nahi hai."
            val latest = list.first()
            val body = maskOtp(HinglishConverter.toHinglish(latest.messageText))
            return "${latest.sender} ka message aaya hai: $body. Reply bhejne ke liye bolo: reply karo aur apna message."
        }

        /** Groups notifications by app, highlights important alerts, and summarizes cleanly. */
        fun summarizeAllNotifications(context: Context): String {
            if (!connected) {
                return "Notifications summarize karne ke liye Settings tab me Notification Access ON karo."
            }
            val list = synchronized(allNotifs) { allNotifs.values.sortedByDescending { it.time } }
            if (list.isEmpty()) {
                return "Abhi koi unread notification nahi hai."
            }

            val important = list.filter { it.important }
            val grouped = list.groupBy { it.appLabel }

            val summaryLines = buildString {
                append("Total ${list.size} notifications hain (${grouped.size} apps se). ")
                if (important.isNotEmpty()) {
                    append("Important (${important.size}): ")
                    important.take(3).forEach { n ->
                        append("${n.appLabel} - ${n.title}: ${maskOtp(HinglishConverter.toHinglish(n.text)).take(70)}; ")
                    }
                }
                val counts = grouped.entries
                    .sortedByDescending { it.value.size }
                    .take(5)
                    .joinToString(", ") { "${it.key} (${it.value.size})" }
                append("Grouped by app: $counts.")
            }

            if (list.size >= 4 && PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
                val rawDigest = list.take(15).joinToString("\n") {
                    "[${if (it.important) "IMPORTANT" else "NORMAL"}] ${it.appLabel} | ${it.title}: ${maskOtp(it.text).take(90)}"
                }
                val sys = "You are Nova's Notification Intelligence. Group similar notifications, highlight important ones first, and give a crisp 2 to 4 sentence spoken summary in Roman Hinglish/English (no markdown, never reveal OTPs)."
                val ai = GeminiClient.askWithAgentPrompt(context, sys, rawDigest, keepContext = false, maxTokens = 300)
                if (!ai.startsWith("Gemini error") && !ai.startsWith("Internet")) return ai
            }
            return summaryLines.trim()
        }

        fun sendInlineReply(context: Context, target: ChatMessage, replyText: String): String {
            val cleanReply = HinglishConverter.toHinglish(replyText).trim()
            if (isBlockedWhatsAppErrorReply(cleanReply, AiRouter.isCancelled())) {
                return "Reply generate nahi ho paya, isliye kuch nahi bheja."
            }
            return try {
                val inputs = target.action.remoteInputs ?: return "Is notification me inline reply support nahi hai."
                val ri = inputs.first { it.allowFreeFormInput }
                val intent = Intent()
                val bundle = Bundle()
                bundle.putCharSequence(ri.resultKey, cleanReply)
                RemoteInput.addResultsToIntent(inputs, intent, bundle)
                target.action.actionIntent.send(context, 0, intent)
                "${target.sender} ko reply bhej diya: \"$cleanReply\""
            } catch (e: Exception) {
                "Reply nahi ja paya: ${e.message}"
            }
        }

        /** Groups unread chat messages by sender, skipping OTPs/promos, and summarizes who messaged. */
        fun buildUnreadDigest(context: Context): String {
            if (!connected) {
                return "Unread messages dekhne ke liye Settings tab me Notification Access ON karo."
            }
            val chats = latestMessages(onlyWhatsApp = false)
            if (chats.isEmpty()) {
                return "Abhi kisi ka koi unread chat message nahi hai."
            }
            val grouped = chats.groupBy { it.sender }
            val parts = grouped.entries.take(5).map { (sender, msgs) ->
                val latestText = maskOtp(HinglishConverter.toHinglish(msgs.first().messageText)).take(75)
                val countTag = if (msgs.size > 1) " (${msgs.size} msgs)" else ""
                "$sender$countTag: $latestText"
            }
            return "Unread messages (${grouped.size} senders): " + parts.joinToString("; ") +
                ". Kisi ko reply karne ke liye bolo: '<naam> ko reply bhejo <message>'."
        }

        private fun maskOtp(text: String): String =
            if (text.lowercase(Locale.ROOT).let { it.contains("otp") || it.contains("verification code") || it.contains("pin") }) {
                text.replace(Regex("\\b\\d{4,8}\\b"), "[hidden code]")
            } else text
    }

    override fun onListenerConnected() {
        connected = true
        try {
            activeNotifications?.forEach { capture(it, allowAutomation = false) }
        } catch (_: Exception) {}
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        capture(sbn, allowAutomation = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        synchronized(messages) { messages.remove(sbn.key) }
        synchronized(allNotifs) { allNotifs.remove(sbn.key) }
    }

    private fun capture(sbn: StatusBarNotification, allowAutomation: Boolean) {
        val n = sbn.notification ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
            ?: ""
        if (title.isEmpty() && text.isEmpty()) return

        if (!sbn.isOngoing) {
            JarvisThreatSentinel.inspectAndAlert(this, title, text)
            val appLabel = resolveAppLabel(pkg)
            val combined = "$title $text".lowercase(Locale.ROOT)
            val important = pkg.startsWith("com.whatsapp") ||
                pkg.contains("dialer") || pkg.contains("messaging") || pkg.contains("calendar") ||
                pkg.contains("gm") || pkg.contains("bank") ||
                combined.contains("missed call") || combined.contains("urgent") ||
                combined.contains("delivered") || combined.contains("alarm") ||
                combined.contains("reminder") || combined.contains("train")

            synchronized(allNotifs) {
                allNotifs[sbn.key] = NotifItem(
                    key = sbn.key,
                    pkg = pkg,
                    appLabel = appLabel,
                    title = title.ifEmpty { appLabel },
                    text = text,
                    important = important,
                    time = sbn.postTime
                )
                while (allNotifs.size > 40) {
                    val oldest = allNotifs.keys.firstOrNull() ?: break
                    allNotifs.remove(oldest)
                }
            }
        }

        val act = n.actions?.firstOrNull { a ->
            a.remoteInputs?.any { it.allowFreeFormInput } == true
        } ?: return
        if (title.isEmpty()) return

        val chatMsg = ChatMessage(
            key = sbn.key,
            pkg = pkg,
            sender = title,
            messageText = text,
            action = act,
            time = sbn.postTime
        )
        val isNewKey = synchronized(messages) { !messages.containsKey(sbn.key) }
        synchronized(messages) {
            messages[sbn.key] = chatMsg
            while (messages.size > 30) {
                val oldestKey = messages.keys.firstOrNull() ?: break
                messages.remove(oldestKey)
            }
        }

        if (isNewKey && !isWhatsAppPackage(pkg) && ListenService.running && !Prefs.privacyPaused(this) &&
            Prefs.headsetReadNotifs(this) && HeadsetAutoReceiver.isAudioHeadsetConnected(this)
        ) {
            val safeBody = maskOtp(HinglishConverter.toHinglish(text)).take(80)
            val cleanTitle = HinglishConverter.toHinglish(title).ifBlank { "Sender" }
            if (act != null) {
                val prompt = "$cleanTitle ka message: $safeBody. Reply bhejna hai to apna jawab bolo, ya Nahi bolo."
                val appCtx = applicationContext
                ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                    prompt = prompt,
                    preferChoiceFirst = true,
                    onConfirm = { "Kya reply bhejna hai? Apna message bolo." },
                    onChoice = { spoken ->
                        val ans = WakeStopDetector.parseConfirmation(spoken)
                        if (ans == WakeStopDetector.ConfirmAnswer.NO) null
                        else {
                            val replyText = HinglishConverter.toHinglish(spoken).trim()
                            if (replyText.isBlank()) null
                            else sendInlineReply(appCtx, chatMsg, replyText)
                        }
                    },
                    onCancel = { "Theek hai, reply cancel kar diya." }
                )
                runCatching {
                    androidx.core.content.ContextCompat.startForegroundService(
                        appCtx,
                        Intent(appCtx, ListenService::class.java)
                            .setAction(ListenService.ACTION_ASK_AND_LISTEN)
                            .putExtra("message", prompt)
                    )
                }
            } else {
                val alert = "$cleanTitle ka message: $safeBody"
                runCatching {
                    startService(
                        Intent(this, ListenService::class.java)
                            .setAction(ListenService.ACTION_SPEAK_ALERT)
                            .putExtra("message", alert)
                    )
                }
            }
        }

        if (allowAutomation && !Prefs.privacyPaused(this) && isWhatsAppPackage(pkg)) {
            val extraIsGroup = Build.VERSION.SDK_INT >= 28 &&
                extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
            val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
            val isGroup = detectWhatsAppGroupChat(
                title = title,
                sender = title,
                messageText = text,
                extraIsGroupConversation = extraIsGroup,
                conversationTitle = convTitle
            )
            processWhatsAppAutomation(chatMsg, isGroup)
        }
    }

    private fun processWhatsAppAutomation(chatMsg: ChatMessage, isGroup: Boolean) {
        if (isGroup) return // Hard block: never record, ask-reply, auto-reply, or trigger on group chats
        if (isSystemOrSelfNotification(chatMsg.sender, chatMsg.messageText)) return
        if (isLikelyAutoReplyLoop(chatMsg.messageText)) return

        val now = System.currentTimeMillis()
        val dedupHash = "${chatMsg.sender.lowercase(Locale.ROOT)}|${chatMsg.messageText.trim()}"
        val prevAt = recentDispatchedHashes[dedupHash]
        if (prevAt != null && now - prevAt < 8_000L) return
        recentDispatchedHashes[dedupHash] = now

        val cleanSender = HinglishConverter.toHinglish(chatMsg.sender).trim()
        val cleanMsg = HinglishConverter.toHinglish(chatMsg.messageText).trim()
        NovaState.recordWhatsAppIncoming(cleanSender, cleanMsg)
        val appCtx = applicationContext

        // 1) Opt-in WhatsApp Remote Command Trigger (1:1 trusted senders only)
        val remoteDecision = evaluateRemoteTrigger(
            pkg = chatMsg.pkg,
            sender = chatMsg.sender,
            messageText = chatMsg.messageText,
            isGroup = isGroup,
            enabled = Prefs.whatsappRemoteTriggerEnabled(appCtx),
            trustedSenders = Prefs.whatsappTrustedSenderList(appCtx),
            selfUserName = Prefs.userName(appCtx)
        )
        if (remoteDecision.shouldDispatch) {
            thread {
                runCatching {
                    val idx = AppIndex(appCtx).apply { refresh(true) }
                    val contacts = Contacts.listDisplayNames(appCtx)
                    val repaired = VoiceIntentRepair.repair(remoteDecision.commandText, idx.apps, contacts)
                    val parser = CommandParser(idx)
                    val badgeTitle = if (repaired.badgeText.isNotBlank()) repaired.badgeText else "WhatsApp Trigger ($cleanSender)"
                    FloatingOrbService.postBubble(
                        appCtx,
                        badgeTitle,
                        repaired.repaired.take(80),
                        8_000L
                    )
                    Resolver.resolve(appCtx, idx, parser, repaired.repaired) { cmd ->
                        thread {
                            val reply = ActionExecutor.executeSync(appCtx, idx, cmd)
                            NovaState.recordAgentStep("WhatsAppRemote", chatMsg.sender, "EXECUTED", reply.take(120))
                        }
                    }
                }
            }
            return
        }

        // 2) Opt-in WhatsApp Away Auto-Reply Mode (Strictly 1:1 personal chats only, zero AI tag)
        val awayDecision = evaluateAwayAutoReply(
            pkg = chatMsg.pkg,
            sender = chatMsg.sender,
            messageText = chatMsg.messageText,
            isGroup = isGroup,
            allowGroups = false,
            awayEnabled = Prefs.whatsappAwayAutoReplyEnabled(appCtx),
            nowMs = now
        )
        if (awayDecision.shouldReply) {
            recordAwayReplySent(chatMsg.sender, now)
            thread {
                runCatching {
                    val customHint = Prefs.whatsappAwayCustomMessage(appCtx)
                    val recentHistory = NovaState.getWhatsAppHistory(cleanSender)
                    val userPrompt = buildString {
                        append("Sender: ").append(cleanSender).append('\n')
                        if (recentHistory.isNotEmpty()) {
                            append("Recent messages:\n")
                            recentHistory.takeLast(5).forEach { append("- ").append(it).append('\n') }
                        } else {
                            append("Message: ").append(cleanMsg).append('\n')
                        }
                        if (customHint.isNotBlank()) append("User status note: ").append(customHint).append('\n')
                    }
                    val sys = "You are texting on WhatsApp as the user themselves in warm Roman Hinglish. Write ONE short casual human reply (under 18 words, ZERO tags like [Nova Auto-Reply], zero quotes, zero Devanagari, never promise payments or OTPs)."
                    val aiReply = if (PhoneInfoHelper.isOnline(appCtx) && Prefs.hasAi(appCtx)) {
                        GeminiClient.askWithAgentPrompt(appCtx, sys, userPrompt, keepContext = false, maxTokens = 80)
                    } else ""
                    val rawBody = if (isBlockedWhatsAppErrorReply(aiReply, AiRouter.isCancelled())) {
                        customHint.ifBlank { "Abhi thoda busy hoon yaar, thodi der mein text karta hoon." }
                    } else {
                        aiReply.trim()
                    }
                    val finalReply = GeminiClient.cleanHumanWhatsAppReply(rawBody)
                    val sendStatus = sendInlineReply(appCtx, chatMsg, finalReply)
                    NovaState.recordAgentStep("WhatsAppAway", chatMsg.sender, "REPLIED", sendStatus.take(120))
                }
            }
            return
        }

        // 3) Interactive Ask-User-First 1:1 WhatsApp Assistant
        if (Prefs.privateEarbudsMode(appCtx) && !HeadsetAutoReceiver.isAudioHeadsetConnected(appCtx)) {
            return
        }
        if (!ActionExecutor.hasActivePending() &&
            !NovaAccessibility.agentRunning &&
            !NovaState.autopilotActive &&
            androidx.core.content.ContextCompat.checkSelfPermission(appCtx, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            val safeSnippet = maskOtp(cleanMsg).take(120)
            val prompt = "$cleanSender ne WhatsApp par pucha hai: '$safeSnippet'. Kya reply bhejun?"
            NovaState.updateWaGuard("WAITING", cleanSender, safeSnippet)
            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                prompt = prompt,
                preferChoiceFirst = true,
                onConfirm = {
                    val history = NovaState.getWhatsAppHistory(cleanSender)
                    val reply = GeminiClient.craftWhatsAppHumanReply(
                        context = appCtx,
                        sender = cleanSender,
                        recentHistory = history,
                        incomingMsg = cleanMsg,
                        userInstruction = "Haan, theek hai bol do"
                    )
                    if (isBlockedWhatsAppErrorReply(reply, AiRouter.isCancelled())) {
                        NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Blocked invalid/error reply")
                        "Reply generate nahi ho paya, isliye kuch nahi bheja."
                    } else {
                        val status = sendInlineReply(appCtx, chatMsg, reply)
                        if (status.startsWith("Reply generate nahi ho paya")) {
                            NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Blocked unsafe reply")
                            status
                        } else {
                            NovaState.updateWaGuard("REPLIED", cleanSender, reply)
                            "$cleanSender ko bhej diya: $reply"
                        }
                    }
                },
                onChoice = { spoken ->
                    if (isWhatsAppCancelCommand(spoken)) {
                        NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Cancelled by voice: \"$spoken\"")
                        "Theek hai, reply cancel kar diya."
                    } else {
                        val history = NovaState.getWhatsAppHistory(cleanSender)
                        val reply = GeminiClient.craftWhatsAppHumanReply(
                            context = appCtx,
                            sender = cleanSender,
                            recentHistory = history,
                            incomingMsg = cleanMsg,
                            userInstruction = spoken
                        )
                        if (isBlockedWhatsAppErrorReply(reply, AiRouter.isCancelled())) {
                            NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Blocked invalid/error reply")
                            "Reply generate nahi ho paya, isliye kuch nahi bheja."
                        } else {
                            val status = sendInlineReply(appCtx, chatMsg, reply)
                            if (status.startsWith("Reply generate nahi ho paya")) {
                                NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Blocked unsafe reply")
                                status
                            } else {
                                NovaState.updateWaGuard("REPLIED", cleanSender, reply)
                                NovaState.recordAgentStep("WhatsAppInteractive", cleanSender, "REPLIED", reply.take(120))
                                "$cleanSender ko bhej diya: $reply"
                            }
                        }
                    }
                },
                onCancel = {
                    NovaState.updateWaGuard("SAFE REFUSAL", cleanSender, "Cancelled before send")
                    "Theek hai, reply cancel kar diya."
                }
            )
            runCatching {
                androidx.core.content.ContextCompat.startForegroundService(
                    appCtx,
                    Intent(appCtx, ListenService::class.java)
                        .setAction(ListenService.ACTION_ASK_AND_LISTEN)
                        .putExtra("message", prompt)
                )
            }
        }
    }

    private fun resolveAppLabel(pkg: String): String = try {
        val ai = packageManager.getApplicationInfo(pkg, 0)
        packageManager.getApplicationLabel(ai).toString()
    } catch (_: Exception) {
        pkg.substringAfterLast('.')
    }
}
