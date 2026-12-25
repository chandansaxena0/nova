package com.nova.assistant

import java.util.Locale

/**
 * Pure-JVM Live Voice Error & Pronunciation Auto-Repair pre-processor (Nova v18.3 Ultra Autopilot Pro).
 * 1) Mid-sentence self-correction detection ("Rahul ko — nahi nahi, Amit ko", "Pizza nahi, Biryani", "5 baje — sorry 6 baje")
 * 2) Phonetic & Damerau-Levenshtein (<= 2) STT typo repair against installed apps, contacts, and Indian terms
 * 3) Subtle 1-line correction badge text (`Fixed: "askey" -> "Ashke"`)
 * 4) Screen-aware deictic command detection ("isko play karo", "yeh wala cart mein add karo", "upar scroll karo")
 */
object VoiceIntentRepair {

    data class RepairResult(
        val original: String,
        val repaired: String,
        val corrections: List<String>,
        val isDeictic: Boolean,
        val badgeText: String,
        val usedSelfCorrection: Boolean
    )

    private val PHONETIC_MAP: Map<String, String> = mapOf(
        "askey" to "Ashke",
        "ashkey" to "Ashke",
        "aashkey" to "Ashke",
        "phoenpe" to "PhonePe",
        "fonpe" to "PhonePe",
        "fonepe" to "PhonePe",
        "phonepay" to "PhonePe",
        "swigi" to "Swiggy",
        "sivigi" to "Swiggy",
        "sweegy" to "Swiggy",
        "svigi" to "Swiggy",
        "soptify" to "Spotify",
        "spotifi" to "Spotify",
        "spotfy" to "Spotify",
        "spotyfy" to "Spotify",
        "naukari" to "Naukri",
        "naukridotcom" to "Naukri.com",
        "yootube" to "YouTube",
        "youtbe" to "YouTube",
        "utube" to "YouTube",
        "whatsap" to "WhatsApp",
        "watsap" to "WhatsApp",
        "whastapp" to "WhatsApp",
        "insta" to "Instagram",
        "instagrm" to "Instagram",
        "instgram" to "Instagram",
        "zometo" to "Zomato",
        "jomato" to "Zomato",
        "blinkt" to "Blinkit",
        "zeptoo" to "Zepto",
        "paytmm" to "Paytm",
        "petm" to "Paytm",
        "gpay" to "Google Pay"
    )

    private val CURATED_DICTIONARY = listOf(
        "Ashke", "PhonePe", "Swiggy", "Spotify", "Naukri", "YouTube",
        "WhatsApp", "Instagram", "Zomato", "Paytm", "Blinkit", "Zepto",
        "Hotstar", "JioSaavn", "Google", "Chrome", "Biryani", "MrBeast",
        "Roblox", "Telegram", "Gmail", "Techno", "Gamerz"
    )

    private val PROTECTED_TOKENS = setOf(
        "karo", "kardo", "karna", "bhejo", "bhejna", "kholo", "khol", "lagao", "laga",
        "chalao", "chala", "bajao", "baja", "sunao", "dikhao", "dhundo", "search",
        "order", "play", "open", "call", "message", "reply", "alarm", "timer",
        "reminder", "playlist", "gaana", "gaane", "song", "songs", "music", "video",
        "videos", "reel", "reels", "comment", "follow", "install", "login", "profile",
        "apply", "group", "banao", "banakar", "pizza", "biryani", "shaadi", "wedding",
        "nahi", "sorry", "matlab", "actually", "wait", "change", "galti", "mere",
        "mera", "meri", "ghar", "mein", "hone", "wala", "baje", "kaam", "phone",
        "screen", "scroll", "upar", "niche", "isko", "ispe", "yeh", "band", "chalu",
        "away", "mode", "remote", "trigger", "flashlight", "wifi", "bluetooth",
        "battery", "volume", "weather", "mausam", "news", "story", "joke", "shayari",
        "train", "status", "check", "cancel", "confirm", "stop", "ruko", "pause",
        "number", "handle", "avengers", "tony", "stark", "sheru", "bhai", "amit", "rahul",
        "techno", "gamerz", "mrbeast", "selfie", "photo", "camera", "gallery", "shutter"
    )

    private val STRONG_PIVOT_REGEX = Regex(
        """\b(nahi\s+nahi|mera\s+matlab|galti\s+se\s+bol\s+diya|galti\s+se|sorry|actually|wait\s*,|change\s+karo)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SINGLE_SLOT_NAHI_REGEX = Regex(
        """^((?:.*?\b(?:pe|par|se|mein|on|in)\s+)?)([\p{L}0-9@._]+(?:\s+[\p{L}0-9@._]+)?)\s+(?:ko\s+)?nahi\s*[, ]\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val DEICTIC_REGEX = Regex(
        """\b(isko|ispe|is\s+par|is\s+pe|ise|yeh\s+wala|ye\s+wala|yeh\s+wali|this\s+one|is\s+video|is\s+song|is\s+message|is\s+post|is\s+reel|upar\s+scroll|niche\s+scroll|scroll\s+up|scroll\s+down|peeche\s+jao|back\s+jao)\b""",
        RegexOption.IGNORE_CASE
    )

    private val ACTION_TAIL_REGEX = Regex(
        """\b(order|bhejo|bhej|lagao|laga|kholo|khol|play|chalao|bajao|call|message|reply|alarm|timer|reminder|follow|comment|install|apply|add|banao|karo)\b""",
        RegexOption.IGNORE_CASE
    )

    private val LEADING_APP_PREFIX_REGEX = Regex(
        """^([A-Za-z0-9.]{3,16}\s+(?:pe|par|se|on)\s+)(.+)$""",
        RegexOption.IGNORE_CASE
    )

    private val NEGATION_FALSE_SLOTS = setOf(
        "hai", "ho", "kar", "karna", "aa", "ja", "mil", "chal", "pata", "kuch", "mat", "kaam", "samajh"
    )

    private val MULTI_WORD_PHONETIC_FIXES: List<Pair<Regex, String>> = listOf(
        Regex("""\b(you\s+tube\s+music|u\s+tube\s+music)\b""", RegexOption.IGNORE_CASE) to "YouTube Music",
        Regex("""\b(you\s+tube|u\s+tube|u-tube|yoo\s*tube)\b""", RegexOption.IGNORE_CASE) to "YouTube",
        Regex("""\b(insta\s+gram)\b""", RegexOption.IGNORE_CASE) to "Instagram",
        Regex("""\b(whats\s+app|what'?s\s+up|what\s+app|wats\s+app)\b""", RegexOption.IGNORE_CASE) to "WhatsApp",
        Regex("""\b(mr\.?\s*beast|mister\s+beast|mister\s+bist|mr\s+bist)\b""", RegexOption.IGNORE_CASE) to "MrBeast",
        Regex("""\b(tecno\s+camon|techno\s+camon|techno\s+gamers?|tecno\s+gamers?)\b""", RegexOption.IGNORE_CASE) to "Techno Gamerz",
        Regex("""\b(play\s+store)\b""", RegexOption.IGNORE_CASE) to "Play Store",
        Regex("""\b(phone\s+pe|phone\s+pay|fome\s*pe)\b""", RegexOption.IGNORE_CASE) to "PhonePe",
        Regex("""\b(google\s+pay|g\s+pay)\b""", RegexOption.IGNORE_CASE) to "Google Pay",
        Regex("""\b(rob\s*locks|road\s*blocks|row\s*blocks)\b""", RegexOption.IGNORE_CASE) to "Roblox"
    )

    private val KNOWN_APP_NAMES_FOR_FOLLOW = listOf(
        "YouTube Music", "YouTube", "Instagram", "WhatsApp", "Spotify", "Chrome",
        "Swiggy", "Zomato", "Blinkit", "Zepto", "PhonePe", "Paytm", "Google Pay",
        "Play Store", "Telegram", "Gmail", "Maps", "Settings", "Camera", "Snapchat",
        "Facebook", "Twitter", "LinkedIn", "JioSaavn", "Hotstar", "Roblox"
    )

    fun repair(
        rawInput: String,
        installedApps: List<AppInfo> = emptyList(),
        contactNames: List<String> = emptyList()
    ): RepairResult {
        val original = rawInput.trim()
        if (original.isEmpty()) {
            return RepairResult("", "", emptyList(), false, "", false)
        }

        val corrections = ArrayList<String>()
        val preFixed = applyPhrasePhoneticRepairs(original, installedApps, contactNames, corrections)
        val hinglish = HinglishConverter.toHinglish(preFixed)
        val (selfCorrected, didSelfCorrect, selfCorrectionNote) = applySelfCorrection(hinglish)

        val candidates = buildFuzzyCandidates(installedApps, contactNames)
        if (selfCorrectionNote.isNotBlank()) corrections.add(selfCorrectionNote)

        val afterTokens = repairTokens(selfCorrected, candidates, corrections)
        val repaired = applyContextualFollowToKholo(afterTokens, installedApps, corrections)
        val deictic = DEICTIC_REGEX.containsMatchIn(repaired)
        val badge = when {
            corrections.isNotEmpty() -> "Fixed: ${corrections.joinToString(", ")}"
            didSelfCorrect -> "Self-correction applied"
            else -> ""
        }

        return RepairResult(
            original = original,
            repaired = repaired,
            corrections = corrections,
            isDeictic = deictic,
            badgeText = badge,
            usedSelfCorrection = didSelfCorrect
        )
    }

    private fun applyPhrasePhoneticRepairs(
        input: String,
        installedApps: List<AppInfo>,
        contactNames: List<String>,
        correctionsOut: MutableList<String>
    ): String {
        var text = input
        for ((regex, replacement) in MULTI_WORD_PHONETIC_FIXES) {
            text = regex.replace(text) { m ->
                val matched = m.value
                if (!matched.equals(replacement, ignoreCase = true) || matched != replacement) {
                    if (!matched.equals(replacement, ignoreCase = true)) {
                        correctionsOut.add("\"$matched\" -> \"$replacement\"")
                    }
                }
                replacement
            }
        }

        // Contextual "yusuf" -> "YouTube" when paired with app/media/action cues or when not a contact
        val hasYusufContact = contactNames.any { it.contains("yusuf", ignoreCase = true) }
        val yusufContextualRegex = Regex(
            """\b(yusuf)\b(?=\s+(?:follow|kholo|khol|open|par|pe|per|mein|me|se|aur|and|video|videos|shorts|channel|search|music|comment|like)\b)""",
            RegexOption.IGNORE_CASE
        )
        if (yusufContextualRegex.containsMatchIn(text)) {
            text = yusufContextualRegex.replace(text) { m ->
                correctionsOut.add("\"${m.value}\" -> \"YouTube\"")
                "YouTube"
            }
        } else if (!hasYusufContact) {
            val standaloneYusuf = Regex("""\byusuf\b""", RegexOption.IGNORE_CASE)
            val looksLikeContactCall = Regex("""\b(call|dial|message|msg|sms)\s+yusuf\b|\byusuf\s+ko\s+(?:call|message|msg|bhejo|bol)\b""", RegexOption.IGNORE_CASE)
            if (standaloneYusuf.containsMatchIn(text) && !looksLikeContactCall.containsMatchIn(text)) {
                text = standaloneYusuf.replace(text) { m ->
                    correctionsOut.add("\"${m.value}\" -> \"YouTube\"")
                    "YouTube"
                }
            }
        }

        return text.replace(Regex("\\s+"), " ").trim()
    }

    private fun applyContextualFollowToKholo(
        input: String,
        installedApps: List<AppInfo>,
        correctionsOut: MutableList<String>
    ): String {
        val appNames = (KNOWN_APP_NAMES_FOR_FOLLOW + installedApps.map { it.label })
            .map { it.trim() }
            .filter { it.length >= 3 }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .sortedByDescending { it.length }
        if (appNames.isEmpty()) return input

        val appAlternation = appNames.joinToString("|") { Regex.escape(it) }
        // Matches "<App> follow" when followed by continuation/action ("aur", "and", "then", ",", "karo", "par", "pe", etc.) or end of utterance
        val followAfterAppRegex = Regex(
            """\b($appAlternation)\s+(follow)\b(?=\s*(?:$|,|aur\b|and\b|then\b|karo\b|kardo\b|par\b|pe\b|per\b|mein\b|me\b|se\b))""",
            RegexOption.IGNORE_CASE
        )
        return followAfterAppRegex.replace(input) { m ->
            val app = m.groupValues[1]
            val followWord = m.groupValues[2]
            correctionsOut.add("\"$followWord\" -> \"kholo\"")
            "$app kholo"
        }
    }

    internal fun applySelfCorrection(input: String): Triple<String, Boolean, String> {
        val normalized = input
            .replace("—", ", ")
            .replace("–", ", ")
            .replace("--", ", ")
            .replace(Regex("\\s+"), " ")
            .trim()

        // 1) Strong spoken pivots: discard mistaken clause before pivot
        val allStrong = STRONG_PIVOT_REGEX.findAll(normalized).toList()
        if (allStrong.isNotEmpty()) {
            val pivot = allStrong.last()
            val leftRaw = normalized.substring(0, pivot.range.first).trim().trimEnd(',', '-', ' ')
            var rightRaw = normalized.substring(pivot.range.last + 1).trim().trimStart(',', '-', ' ')
            // Handle edge like "Monday ko nahi sorry Tuesday ko..."
            val cleanedLeft = leftRaw.replace(Regex("\\s+nahi$", RegexOption.IGNORE_CASE), "").trim()
            if (rightRaw.isNotBlank()) {
                // Preserve leading "<App> pe/par/se " if user only corrected the item/person after it
                val appMatch = LEADING_APP_PREFIX_REGEX.matchEntire(cleanedLeft)
                val rightHasPreposition = Regex("\\b(pe|par|se|mein|on|in)\\b", RegexOption.IGNORE_CASE).containsMatchIn(rightRaw)
                val result = if (appMatch != null && !rightHasPreposition) {
                    "${appMatch.groupValues[1].trim()} $rightRaw"
                } else {
                    rightRaw
                }
                return Triple(result.replace(Regex("\\s+"), " ").trim(), true, "")
            }
        }

        // 2) Single-slot "X nahi, Y <action>" (e.g., "Pizza nahi, Biryani order karo")
        val m = SINGLE_SLOT_NAHI_REGEX.matchEntire(normalized)
        if (m != null) {
            val prefix = m.groupValues[1].trim()
            val oldSlot = m.groupValues[2].trim()
            val rightRest = m.groupValues[3].trim()
            val oldWords = oldSlot.lowercase(Locale.ROOT).split(Regex("\\s+"))
            val hasComma = normalized.contains(Regex("\\bnahi\\s*,", RegexOption.IGNORE_CASE))
            val isFalseNegation = oldWords.any { it in NEGATION_FALSE_SLOTS }
            if (!isFalseNegation && rightRest.isNotBlank() && (hasComma || ACTION_TAIL_REGEX.containsMatchIn(rightRest))) {
                val rebuilt = if (prefix.isNotBlank()) "$prefix $rightRest" else rightRest
                val newFirst = rightRest.split(Regex("\\s+")).take(oldWords.size).joinToString(" ")
                val note = if (newFirst.isNotBlank() && !oldSlot.equals(newFirst, ignoreCase = true)) {
                    "\"$oldSlot\" -> \"$newFirst\""
                } else ""
                return Triple(rebuilt.replace(Regex("\\s+"), " ").trim(), true, note)
            }
        }

        return Triple(normalized, false, "")
    }

    private fun buildFuzzyCandidates(
        installedApps: List<AppInfo>,
        contactNames: List<String>
    ): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        fun addEntry(raw: String) {
            val clean = HinglishConverter.toHinglish(raw).trim()
            if (clean.length >= 4 && clean.any { it.isLetter() } && !clean.contains(' ')) {
                map.putIfAbsent(clean.lowercase(Locale.ROOT), clean)
            }
            // Also index meaningful multi-word label tokens >= 4 chars (e.g. "Spotify", "Tony", "Stark")
            for (part in clean.split(Regex("\\s+"))) {
                val p = part.trim(',', '.', '!', '?')
                if (p.length >= 4 && p.any { it.isLetter() } && p.lowercase(Locale.ROOT) !in PROTECTED_TOKENS) {
                    map.putIfAbsent(p.lowercase(Locale.ROOT), p)
                }
            }
        }
        CURATED_DICTIONARY.forEach { addEntry(it) }
        installedApps.forEach { addEntry(it.label) }
        contactNames.forEach { addEntry(it) }
        return map
    }

    private fun repairTokens(
        sentence: String,
        fuzzyDict: Map<String, String>,
        correctionsOut: MutableList<String>
    ): String {
        val tokens = sentence.split(Regex("\\s+"))
        val out = ArrayList<String>(tokens.size)
        for (rawTok in tokens) {
            if (rawTok.isBlank()) continue
            val leading = rawTok.takeWhile { !it.isLetterOrDigit() && it != '@' && it != '.' }
            val trailing = rawTok.takeLastWhile { !it.isLetterOrDigit() }
            val coreEnd = (rawTok.length - trailing.length).coerceAtLeast(leading.length)
            val core = rawTok.substring(leading.length, coreEnd)
            val low = core.lowercase(Locale.ROOT)

            if (core.isBlank() || core.startsWith("@") || core.contains(".com") || core.contains(".in")) {
                out.add(rawTok)
                continue
            }

            // 1) Exact phonetic map hit
            val phoneticHit = PHONETIC_MAP[low]
            if (phoneticHit != null) {
                if (!core.equals(phoneticHit, ignoreCase = true) || core != phoneticHit) {
                    if (!core.equals(phoneticHit, ignoreCase = true)) {
                        correctionsOut.add("\"$core\" -> \"$phoneticHit\"")
                    }
                }
                out.add("$leading$phoneticHit$trailing")
                continue
            }

            // 2) Skip protected words, numbers, short tokens (<4 chars), or already exact matches
            if (core.length < 4 || low in PROTECTED_TOKENS || fuzzyDict.containsKey(low) || core.any { it.isDigit() }) {
                out.add(rawTok)
                continue
            }

            // 3) Fuzzy Damerau-Levenshtein <= 2 match against installed apps, contacts & curated dictionary
            val maxDist = if (core.length <= 5) 1 else 2
            var bestTarget: String? = null
            var bestDist = maxDist + 1
            var bestSim = 0.0

            for ((candKey, candLabel) in fuzzyDict) {
                if (kotlin.math.abs(candKey.length - low.length) > maxDist) continue
                val d = damerauLevenshtein(low, candKey)
                if (d <= maxDist) {
                    val sim = Normalizer.similarity(low, candKey)
                    val sameHead = low.firstOrNull() == candKey.firstOrNull() ||
                        (low.startsWith("ph") && candKey.startsWith("f")) ||
                        (low.startsWith("f") && candKey.startsWith("ph"))
                    if (sameHead && sim >= 0.68 && (d < bestDist || (d == bestDist && sim > bestSim))) {
                        bestDist = d
                        bestSim = sim
                        bestTarget = candLabel
                    }
                }
            }

            if (bestTarget != null && !core.equals(bestTarget, ignoreCase = true)) {
                correctionsOut.add("\"$core\" -> \"$bestTarget\"")
                out.add("$leading$bestTarget$trailing")
            } else {
                out.add(rawTok)
            }
        }
        return out.joinToString(" ")
    }

    /** Damerau-Levenshtein distance (supports transpositions like "soptify" <-> "spotify" as distance 1). */
    fun damerauLevenshtein(a: String, b: String): Int {
        val n = a.length
        val m = b.length
        if (n == 0) return m
        if (m == 0) return n
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j
        for (i in 1..n) {
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = v
            }
        }
        return dp[n][m]
    }
}
