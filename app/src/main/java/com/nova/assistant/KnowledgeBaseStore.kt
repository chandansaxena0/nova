package com.nova.assistant

import android.content.Context
import java.util.Locale

/**
 * Local Multi-File RAG Knowledge Base Vault for Nova v13.0 Ultimate:
 *   - Permanently indexes user-selected PDFs, DOCX, XLSX, PPTX, CSV, MD, and TXT files in SQLite + FTS5.
 *   - Answers questions across ALL saved documents simultaneously with [Document • Page/Section] citations.
 *   - Zero external vector server required; combines SQLite FTS5 BM25 pre-filtering with weighted TF + title scoring.
 */
object KnowledgeBaseStore {

    private val stopWords = setOf(
        "the", "and", "for", "with", "from", "that", "this", "what", "how", "why", "who",
        "mere", "mera", "meri", "saved", "notes", "vault", "file", "pdf", "explain", "batao",
        "karo", "mein", "me", "se", "ke", "ki", "ka", "ko", "hai", "hain", "kya", "about"
    )

    fun extractQueryTokens(query: String): List<String> = query.lowercase(Locale.ROOT)
        .split(Regex("[^a-z0-9]+"))
        .filter { it.length >= 3 && it !in stopWords }
        .distinct()

    fun saveCurrentLoadedDoc(context: Context): String {
        val doc = FileAssistant.activeDoc
            ?: return "Abhi koi file loaded nahi hai. Pehle Hub tab me 'Pick File' se PDF/DOCX/TXT load karo, phir 'Save to Vault' dabao."
        val chunks: List<Pair<String, String>> = when {
            doc.chunks.isNotEmpty() -> doc.chunks.map { it.label to it.text }
            doc.textContent.isNotBlank() -> FileAssistant.chunkText(doc.textContent, 2200, "Section").map { it.label to it.text }
            else -> return "${doc.name} ek image ya scanned PDF hai jisme text extract nahi hua. Text-based PDF, DOCX, TXT, MD, CSV, XLSX ya PPTX Vault me save kar sakte ho."
        }
        val id = NovaMemoryDb.get(context).upsertKbDocument(doc.name, doc.kind, chunks)
        return if (id > 0L) {
            "'${doc.name}' (${chunks.size} indexed sections) Knowledge Vault me permanently save ho gayi! Ab bina file select kiye kabhi bhi sawal puchh sakte ho."
        } else {
            "File Knowledge Vault me save nahi ho payi."
        }
    }

    fun listDocs(context: Context): List<KbDocRecord> = NovaMemoryDb.get(context).getKbDocuments()

    fun deleteDoc(context: Context, docId: Long) {
        NovaMemoryDb.get(context).deleteKbDocument(docId)
    }

    fun clearVault(context: Context) {
        NovaMemoryDb.get(context).clearKbVault()
    }

    fun listDocsSummary(context: Context): String {
        val docs = listDocs(context)
        if (docs.isEmpty()) {
            return "Knowledge Vault abhi khali hai. Hub tab me koi PDF/DOCX/TXT load karke 'Save to Vault' dabao."
        }
        val lines = docs.take(8).mapIndexed { idx, d ->
            "${idx + 1}. ${d.name} (${d.kind.uppercase(Locale.ROOT)}, ${d.chunkCount} sections)"
        }
        return "Aapke Knowledge Vault me ${docs.size} saved files hain:\n" + lines.joinToString("\n")
    }

    /** Pure JVM-testable weighted multi-document chunk retriever (title match + keyword TF + rare-term boost). */
    fun rankChunks(chunks: List<KbChunkRecord>, query: String, limit: Int = 5): List<KbChunkRecord> {
        if (chunks.isEmpty()) return emptyList()
        val qTokens = extractQueryTokens(query)
        if (qTokens.isEmpty()) return chunks.take(limit)

        val scored = chunks.map { ch ->
            val textLow = ch.text.lowercase(Locale.ROOT)
            val nameLow = ch.docName.lowercase(Locale.ROOT)
            var score = 0.0
            for (tok in qTokens) {
                if (nameLow.contains(tok)) score += 4.5
                var idx = textLow.indexOf(tok)
                var tf = 0
                while (idx >= 0 && tf < 6) {
                    tf++
                    idx = textLow.indexOf(tok, idx + tok.length)
                }
                if (tf > 0) {
                    val lenBoost = if (tok.length >= 6) 1.5 else 1.0
                    score += (2.0 + (tf - 1) * 0.7) * lenBoost
                }
            }
            ch to score
        }.filter { it.second > 0.0 }
            .sortedByDescending { it.second }

        return scored.take(limit).map { it.first }
    }

    fun queryVault(context: Context, userQuestion: String): String {
        val docs = listDocs(context)
        if (docs.isEmpty()) {
            return "Knowledge Vault khali hai. Hub me kisi PDF ya notes file ko load karke 'Save to Vault' dabao."
        }
        val db = NovaMemoryDb.get(context)
        val tokens = extractQueryTokens(userQuestion)
        val ftsHits = db.searchKbFts(tokens, limit = 40)
        val candidatePool = if (ftsHits.isNotEmpty()) ftsHits else db.getAllKbChunks()
        val topChunks = rankChunks(candidatePool, userQuestion, limit = 5)
        if (topChunks.isEmpty()) {
            val names = docs.take(4).joinToString(", ") { it.name }
            return "Aapke saved Vault files ($names) me '$userQuestion' se milta-julta direct content nahi mila."
        }

        val evidence = buildString {
            for (ch in topChunks) {
                val block = "[${ch.docName} • ${ch.label}]\n${ch.text.trim()}\n\n"
                if (length + block.length > 10_500 && isNotEmpty()) break
                append(block)
            }
        }.trim()

        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            val first = topChunks.first()
            return "Offline Vault match (${first.docName}, ${first.label}): ${first.text.replace(Regex("\\s+"), " ").take(380)}"
        }

        val sys = "You are Nova's Personal Knowledge Vault Agent. Answer STRICTLY from the user's saved study notes/documents below. Always cite the document name and page/section clearly (no markdown stars or hashtags). If the exact answer is not in the notes, say so honestly."
        val prompt = "User Question: $userQuestion\n\nMatched Passages from User's Vault:\n$evidence"
        return GeminiClient.askWithAgentPrompt(context, sys, prompt, keepContext = true, maxTokens = 750)
    }

    /** Compares multiple saved Vault documents side-by-side (differences, overlapping topics & key takeaways). */
    fun compareVaultDocs(context: Context, userQuery: String = "Compare saved documents"): String {
        val docs = listDocs(context)
        if (docs.size < 2) {
            return "Compare karne ke liye Knowledge Vault me kam se kam 2 documents save hone chahiye (abhi ${docs.size} saved hain)."
        }
        val db = NovaMemoryDb.get(context)
        val allChunks = db.getAllKbChunks()
        val chosenDocs = docs.filter { d ->
            userQuery.lowercase(Locale.ROOT).contains(d.name.substringBeforeLast('.').lowercase(Locale.ROOT))
        }.ifEmpty { docs.take(2) }.take(3)

        val excerpts = buildString {
            chosenDocs.forEach { d ->
                val docChunks = allChunks.filter { it.docId == d.id }.take(2)
                append("[Document: ${d.name}]\n")
                docChunks.forEach { c -> append("${c.label}: ${c.text.trim().take(1600)}\n") }
                append('\n')
            }
        }.trim()

        if (!PhoneInfoHelper.isOnline(context) || !Prefs.hasAi(context)) {
            val summary = chosenDocs.joinToString(" vs ") { d ->
                val preview = allChunks.firstOrNull { it.docId == d.id }?.text.orEmpty()
                "${d.name} (${d.chunkCount} sections): ${OfflineModelManager.summarizeOfflineText(preview, 2)}"
            }
            return "Offline comparison: $summary"
        }

        val sys = "You are Nova's Multi-Document Analyst. Compare these documents concisely: highlight key differences, overlapping concepts, and clear takeaways citing each filename (no markdown stars/hashtags)."
        return GeminiClient.askWithAgentPrompt(context, sys, "$excerpts\n\nComparison request: $userQuery", keepContext = true, maxTokens = 750, task = AiTaskType.REASONING)
    }

    /** 1-Tap Document-to-Flashcards converter using active loaded document or top Knowledge Vault doc. */
    fun generateFlashcardsFromDoc(context: Context, topicOrDoc: String = ""): String {
        val loaded = FileAssistant.activeDoc
        val (title, sampleText) = if (loaded != null && loaded.textContent.isNotBlank()) {
            loaded.name to loaded.textContent.take(6000)
        } else {
            val docs = listDocs(context)
            val target = docs.firstOrNull {
                topicOrDoc.isNotBlank() && it.name.contains(topicOrDoc, ignoreCase = true)
            } ?: docs.firstOrNull()
            if (target == null) {
                return "Pehle Knowledge Vault / Document Hub me koi PDF, DOCX ya notes file load ya save karein, phir Doc-to-Flashcards chalayein."
            }
            val chunks = NovaMemoryDb.get(context).getAllKbChunks().filter { it.docId == target.id }
            target.name to chunks.take(4).joinToString("\n") { it.text }.take(6000)
        }

        if (PhoneInfoHelper.isOnline(context) && Prefs.hasAi(context)) {
            val prompt = """
Create 5 crisp revision flashcards strictly from this study document ("$title") in clean Roman Hinglish/English (no markdown).
Format EVERY line strictly as:
Q: short question | A: short answer | K: keyword1, keyword2
Document content:
$sampleText
""".trimIndent()
            val raw = runCatching {
                GeminiClient.askWithAgentPrompt(context, "Generate concise Q/A flashcards only in the exact Q|A|K line format.", prompt, keepContext = false, maxTokens = 550)
            }.getOrDefault("")
            val parsed = raw.lines().mapNotNull { line ->
                val parts = line.split("|")
                if (parts.size < 2) return@mapNotNull null
                val q = parts[0].substringAfter("Q:", parts[0]).trim()
                val a = parts[1].substringAfter("A:", parts[1]).trim()
                val k = parts.getOrNull(2)?.substringAfter("K:", "")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
                if (q.length > 6 && a.isNotBlank()) VoiceFlashcardManager.Flashcard(q, a, k) else null
            }
            if (parsed.isNotEmpty()) {
                return VoiceFlashcardManager.startCustomDeck(context, title.substringBeforeLast('.'), parsed)
            }
        }

        val sentences = sampleText.split(Regex("(?<=[.!?])\\s+")).filter { it.length in 25..180 }.take(5)
        if (sentences.isEmpty()) return "Is document se offline flashcards extract nahi ho paye."
        val offlineCards = sentences.mapIndexed { idx, s ->
            val words = s.split(Regex("\\s+")).filter { it.length >= 5 }.distinct().take(3)
            VoiceFlashcardManager.Flashcard(
                question = "Point ${idx + 1} (${title.substringBeforeLast('.')}) kis baare me batata hai?",
                answer = s.trim(),
                keywords = words
            )
        }
        return VoiceFlashcardManager.startCustomDeck(context, title.substringBeforeLast('.'), offlineCards)
    }
}
