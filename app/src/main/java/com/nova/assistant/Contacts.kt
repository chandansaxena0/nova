package com.nova.assistant

import android.content.Context
import android.provider.ContactsContract

data class ContactHit(val name: String, val number: String, val score: Double)

object Contacts {

    /**
     * Finds up to [limit] best-matching contacts for [key] (normalized Latin name).
     * Handles both English and Devanagari contact names and detects duplicate matches.
     */
    fun findAll(context: Context, key: String, limit: Int = 3): List<ContactHit> {
        if (key.length < 2) return emptyList()
        val nameCol = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        val numCol = ContactsContract.CommonDataKinds.Phone.NUMBER

        val byName = LinkedHashMap<String, ContactHit>()
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(nameCol, numCol), null, null, null
            )?.use { c ->
                val ni = c.getColumnIndex(nameCol)
                val pi = c.getColumnIndex(numCol)
                while (c.moveToNext()) {
                    val name = c.getString(ni)?.trim() ?: continue
                    val number = c.getString(pi)?.trim() ?: continue
                    if (number.isEmpty()) continue
                    val latin = if (HinglishConverter.hasDevanagari(name)) {
                        HinglishConverter.transliterate(name)
                    } else name
                    val fullKey = Normalizer.key(latin)
                    val firstWordKey = Normalizer.key(latin.substringBefore(" "))
                    val sFull = Normalizer.similarity(key, fullKey)
                    val sFirst = if (firstWordKey.length >= 2) Normalizer.similarity(key, firstWordKey) * 0.96 else 0.0
                    val s = maxOf(sFull, sFirst)
                    if (s >= 0.70) {
                        val dedupKey = "${name.lowercase()}_${number.filter { it.isDigit() }.takeLast(10)}"
                        val existing = byName[dedupKey]
                        if (existing == null || s > existing.score) {
                            byName[dedupKey] = ContactHit(name, number, s)
                        }
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }

        val sorted = byName.values.sortedByDescending { it.score }
        if (sorted.isEmpty()) return emptyList()
        // If top match is an exact match (1.0) and next match is significantly lower, return exact match only
        val top = sorted.first()
        if (top.score >= 0.99 && (sorted.size == 1 || sorted[1].score < 0.92)) {
            return listOf(top)
        }
        return sorted.take(limit)
    }

    data class EmailHit(val name: String, val email: String, val score: Double)

    fun find(context: Context, key: String): ContactHit? = findAll(context, key, 1).firstOrNull()

    /** Pure-JVM fuzzy Hinglish/partial name similarity score (0.0..1.0). */
    fun scoreNameMatch(query: String, contactName: String): Double {
        val q = Normalizer.key(HinglishConverter.toHinglish(query))
        val nk = Normalizer.key(HinglishConverter.toHinglish(contactName))
        if (q.isEmpty() || nk.isEmpty()) return 0.0
        if (nk == q) return 1.0
        var score = Normalizer.similarity(q, nk)
        val qt = q.split(' ').filter { it.length >= 2 }
        val nt = nk.split(' ').filter { it.length >= 2 }
        if (qt.isNotEmpty() && nt.isNotEmpty()) {
            val exactTokens = qt.count { t -> nt.any { it == t || it.startsWith(t) } }
            if (exactTokens == qt.size) score = maxOf(score, if (qt.size >= 2) 0.94 else 0.88)
            else if (exactTokens > 0) score = maxOf(score, 0.55 + 0.15 * exactTokens / qt.size)
        }
        return score
    }

    /** Extracts clean 1- and 2-word candidate person names from a natural Hinglish/English instruction. */
    fun extractNameCandidates(rawText: String): List<String> {
        val cleaned = HinglishConverter.toHinglish(rawText)
        val stopWords = setOf(
            "me", "mein", "ko", "par", "pe", "ka", "ki", "ke", "se", "aur", "and", "or",
            "to", "for", "from", "with", "in", "on", "at", "the", "my", "mera", "meri",
            "send", "bhejo", "bhejna", "mail", "email", "outlook", "gmail", "whatsapp",
            "telegram", "instagram", "sms", "message", "msg", "call", "open", "kholo",
            "khol", "karo", "kar", "karna", "hai", "ho", "raha", "manager", "boss",
            "sick", "leave", "image", "photo", "pic", "picture", "banakar", "banao",
            "generate", "create", "play", "bajao", "song", "gaana", "music", "video",
            "kal", "aaj", "tomorrow", "today", "please", "bhai", "yaar", "ek", "koi",
            "office", "nahi", "sakta", "mere", "realistic", "chatgpt", "meta"
        )
        val rawTokens = cleaned.replace(Regex("[^A-Za-z0-9 ]"), " ")
            .split(Regex("\\s+"))
            .map { it.trim() }
            .filter { it.length >= 3 && it.lowercase() !in stopWords }
        if (rawTokens.isEmpty()) return emptyList()
        val candidates = LinkedHashSet<String>()
        for (i in rawTokens.indices) {
            if (i + 1 < rawTokens.size) {
                candidates.add("${rawTokens[i]} ${rawTokens[i + 1]}".lowercase())
            }
            candidates.add(rawTokens[i].lowercase())
        }
        return candidates.toList()
    }

    private fun readEmailRows(context: Context): List<Pair<String, String>> {
        val rows = ArrayList<Pair<String, String>>()
        try {
            context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Email.CONTENT_URI,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY,
                    android.provider.ContactsContract.CommonDataKinds.Email.ADDRESS
                ),
                null, null, null
            )?.use { cur ->
                val nc = cur.getColumnIndex(android.provider.ContactsContract.CommonDataKinds.Email.DISPLAY_NAME_PRIMARY)
                val ec = cur.getColumnIndex(android.provider.ContactsContract.CommonDataKinds.Email.ADDRESS)
                while (cur.moveToNext()) {
                    val n = (if (nc >= 0) cur.getString(nc) else null)?.trim().orEmpty()
                    val e = (if (ec >= 0) cur.getString(ec) else null)?.trim().orEmpty()
                    if (e.contains('@')) rows.add(n to e)
                }
            }
        } catch (_: Exception) {}
        return rows
    }

    /** Finds matching contact email addresses (fuzzy Hinglish/English name match). */
    fun findEmails(context: Context, key: String, limit: Int = 5): List<EmailHit> {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CONTACTS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        if (Normalizer.key(HinglishConverter.toHinglish(key)).isEmpty()) return emptyList()
        val results = LinkedHashMap<String, EmailHit>()
        for ((name, email) in readEmailRows(context)) {
            val score = scoreNameMatch(key, name)
            if (score >= 0.48) {
                val ek = email.lowercase()
                val prev = results[ek]
                if (prev == null || score > prev.score) {
                    results[ek] = EmailHit(name.ifEmpty { email }, email, score)
                }
            }
        }
        return results.values.sortedByDescending { it.score }.take(limit)
    }

    /**
     * Pre-resolves any contact names mentioned inside a natural command into phone numbers
     * and email addresses so cross-app automation (Outlook/Gmail/WhatsApp) never has to guess.
     */
    fun lookupContactContext(context: Context, rawText: String): String {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CONTACTS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return ""
        val candidates = extractNameCandidates(rawText)
        if (candidates.isEmpty()) return ""
        val emailRows = readEmailRows(context).filter { it.first.isNotBlank() }

        val phoneHits = LinkedHashMap<String, ContactHit>()
        val emailHits = LinkedHashMap<String, EmailHit>()
        for (cand in candidates.take(12)) {
            val ph = findAll(context, cand, 2).firstOrNull()
            if (ph != null && ph.score >= 0.65) {
                val prev = phoneHits[ph.name.lowercase()]
                if (prev == null || ph.score > prev.score) phoneHits[ph.name.lowercase()] = ph
            }
            for ((name, email) in emailRows) {
                val sc = scoreNameMatch(cand, name)
                if (sc >= 0.72) {
                    val ek = email.lowercase()
                    val prev = emailHits[ek]
                    if (prev == null || sc > prev.score) emailHits[ek] = EmailHit(name, email, sc)
                }
            }
        }
        if (phoneHits.isEmpty() && emailHits.isEmpty()) return ""
        val combined = LinkedHashMap<String, StringBuilder>()
        for (e in emailHits.values.sortedByDescending { it.score }.take(3)) {
            val sb = combined.getOrPut(e.name) { StringBuilder("- ${e.name}") }
            sb.append(" | email: ").append(e.email)
        }
        for (p in phoneHits.values.sortedByDescending { it.score }.take(3)) {
            val sb = combined.getOrPut(p.name) { StringBuilder("- ${p.name}") }
            sb.append(" | phone: ").append(p.number)
        }
        return combined.values.joinToString("\n")
    }

    /** Reverse lookup contact display name from incoming phone number (last 10 digits match). */
    fun findNameByNumber(context: Context, incomingNumber: String): String? {
        val targetDigits = incomingNumber.filter { it.isDigit() }.takeLast(10)
        if (targetDigits.length < 7) return null
        val nameCol = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        val numCol = ContactsContract.CommonDataKinds.Phone.NUMBER
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(nameCol, numCol), null, null, null
            )?.use { c ->
                val ni = c.getColumnIndex(nameCol)
                val pi = c.getColumnIndex(numCol)
                while (c.moveToNext()) {
                    val num = c.getString(pi)?.filter { it.isDigit() }?.takeLast(10) ?: continue
                    if (num == targetDigits) {
                        val name = c.getString(ni)?.trim()
                        if (!name.isNullOrEmpty()) return HinglishConverter.toHinglish(name)
                    }
                }
            }
        } catch (_: SecurityException) {
            return null
        }
        return null
    }

    /** Returns up to [limit] distinct contact display names for fast VoiceIntentRepair fuzzy matching. */
    fun listDisplayNames(context: Context, limit: Int = 120): List<String> {
        val out = LinkedHashSet<String>()
        val nameCol = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(nameCol), null, null, null
            )?.use { c ->
                val ni = c.getColumnIndex(nameCol)
                while (c.moveToNext() && out.size < limit) {
                    val name = c.getString(ni)?.trim().orEmpty()
                    if (name.length >= 2) {
                        out.add(HinglishConverter.toHinglish(name))
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return out.toList()
    }
}
