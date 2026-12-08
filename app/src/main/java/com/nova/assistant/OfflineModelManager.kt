package com.nova.assistant

import android.app.ActivityManager
import android.content.Context
import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class OfflineModelSpec(
    val id: String,
    val name: String,
    val sizeMb: Int,
    val minRamGb: Double,
    val downloadUrl: String,
    val fileName: String,
    val description: String
)

data class DeviceSafetyReport(
    val totalRamGb: Double,
    val availRamGb: Double,
    val freeStorageMb: Long,
    val safeForTiny: Boolean,
    val safeForMedium: Boolean,
    val summaryLine: String
)

/**
 * Hybrid On-Device Offline Model Manager & Zero-Internet Knowledge Summarizer (Nova v15.0 Ultra):
 *   1) Strict device safety verification (RAM via ActivityManager + storage via StatFs).
 *   2) Downloads quantized GGUF models to private app storage and verifies GGUF magic header (`GGUF`).
 *   3) Auto-bridges local loopback llama-server/Ollama runtimes (127.0.0.1:8080 / 11434) when active.
 *   4) Provides deterministic pure-Kotlin zero-internet Extractive Q&A & Document Summarizer fallback
 *      across Knowledge Vault, Memory Vault, Tasks, Notes, and Study decks.
 */
object OfflineModelManager {

    val CATALOG: List<OfflineModelSpec> = listOf(
        OfflineModelSpec(
            id = "smollm2_135m",
            name = "SmolLM2 135M (Q4_K_M GGUF)",
            sizeMb = 105,
            minRamGb = 2.0,
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-135M-Instruct-GGUF/resolve/main/SmolLM2-135M-Instruct-Q4_K_M.gguf",
            fileName = "SmolLM2-135M-Instruct-Q4_K_M.gguf",
            description = "Ultra-lightweight quantized GGUF for fast offline summarization & quick answers."
        ),
        OfflineModelSpec(
            id = "qwen25_05b",
            name = "Qwen 2.5 0.5B (Q4_K_M GGUF)",
            sizeMb = 398,
            minRamGb = 3.0,
            downloadUrl = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf",
            fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
            description = "Balanced 0.5B GGUF with strong instruction & Indian-English clarity."
        )
    )

    private val GGUF_MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46) // "GGUF"

    fun modelDir(context: Context): File = File(context.filesDir, "offline_llm").apply { mkdirs() }

    fun evaluateSafety(totalRamBytes: Long, availRamBytes: Long, freeStorageBytes: Long): DeviceSafetyReport {
        val totalGb = totalRamBytes / (1024.0 * 1024.0 * 1024.0)
        val availGb = availRamBytes / (1024.0 * 1024.0 * 1024.0)
        val freeMb = freeStorageBytes / (1024L * 1024L)
        val safeTiny = totalGb >= 2.0 && freeMb >= 300L
        val safeMedium = totalGb >= 3.0 && availGb >= 0.7 && freeMb >= 900L
        val summary = String.format(
            Locale.US,
            "RAM: %.1f GB free / %.1f GB total · Storage: %d MB free",
            availGb, totalGb, freeMb
        )
        return DeviceSafetyReport(totalGb, availGb, freeMb, safeTiny, safeMedium, summary)
    }

    fun checkDeviceSafety(context: Context): DeviceSafetyReport {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        val stat = StatFs(Environment.getDataDirectory().path)
        return evaluateSafety(mi.totalMem, mi.availMem, stat.availableBytes)
    }

    fun installedModels(context: Context): List<Pair<OfflineModelSpec, File>> {
        val dir = modelDir(context)
        return CATALOG.mapNotNull { spec ->
            val f = File(dir, spec.fileName)
            if (f.exists() && f.length() > 1024L) spec to f else null
        }
    }

    fun isValidGgufFile(file: File): Boolean {
        if (!file.exists() || file.length() < 16L) return false
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val hdr = ByteArray(4)
                val read = raf.read(hdr)
                read == 4 && hdr.contentEquals(GGUF_MAGIC)
            }
        }.getOrDefault(false)
    }

    fun deleteModel(context: Context, specId: String): Boolean {
        val spec = CATALOG.firstOrNull { it.id == specId } ?: return false
        return File(modelDir(context), spec.fileName).delete()
    }

    fun downloadModel(
        context: Context,
        spec: OfflineModelSpec,
        onProgress: (Int) -> Unit
    ): Pair<Boolean, String> {
        val safety = checkDeviceSafety(context)
        val needStorageMb = spec.sizeMb * 2L
        if (safety.freeStorageMb < needStorageMb) {
            return false to "Storage kam hai (${safety.freeStorageMb} MB free). ${needStorageMb} MB free space chahiye."
        }
        if (safety.totalRamGb < spec.minRamGb) {
            return false to "Device RAM (${String.format(Locale.US, "%.1f", safety.totalRamGb)} GB) is model (${spec.minRamGb} GB min) ke liye safe nahi hai."
        }

        val target = File(modelDir(context), spec.fileName)
        val part = File(modelDir(context), "${spec.fileName}.part")
        part.delete()

        val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 90000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "NovaAssistant/15.0")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) {
                return false to "Download HTTP $code. Network check karein."
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                part.outputStream().buffered().use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 98L) / total).toInt().coerceIn(0, 98)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (!isValidGgufFile(part)) {
                part.delete()
                return false to "Downloaded file valid GGUF header nahi rakhti. Retry karein."
            }
            target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(100)
            true to "${spec.name} download aur verify ho gaya!"
        } catch (e: Exception) {
            part.delete()
            false to "Download error: ${e.message?.take(80)}"
        } finally {
            conn.disconnect()
        }
    }

    /** Detects if user has a local llama-server or Ollama OpenAI daemon active on loopback. */
    fun probeLoopbackInference(prompt: String, systemPrompt: String): String? {
        val candidates = listOf(
            "http://127.0.0.1:8080/v1",
            "http://127.0.0.1:11434/v1"
        )
        for (base in candidates) {
            runCatching {
                val res = OpenAiCompat.chat(
                    provider = OpenAiCompat.CUSTOM,
                    rawKey = "local",
                    model = "local-gguf",
                    system = systemPrompt,
                    turns = listOf("user" to prompt),
                    temp = 0.4,
                    maxTokens = 400,
                    customBaseUrl = base
                )
                if (res.isNotBlank()) return res
            }
        }
        return null
    }

    /**
     * Pure-Kotlin Deterministic Extractive Summarizer (100% offline, zero network).
     * Scores sentences by keyword density + position and extracts concise takeaways.
     */
    fun summarizeOfflineText(rawText: String, maxSentences: Int = 3): String {
        val clean = rawText.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return "Summarize karne ke liye koi readable text nahi mila."
        val sentences = clean.split(Regex("(?<=[.!?।])\\s+"))
            .map { it.trim() }
            .filter { it.length >= 20 }
        if (sentences.size <= maxSentences) return clean.take(550)

        val freq = HashMap<String, Int>()
        clean.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 4 }
            .forEach { freq[it] = (freq[it] ?: 0) + 1 }

        val ranked = sentences.mapIndexed { idx, s ->
            val words = s.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }
            val tfScore = words.sumOf { freq[it] ?: 0 }.toDouble() / (words.size + 1)
            val posBoost = if (idx == 0) 1.35 else 1.0
            Triple(idx, s, tfScore * posBoost)
        }.sortedByDescending { it.third }
            .take(maxSentences)
            .sortedBy { it.first }
            .map { it.second }

        return ranked.joinToString(" ").take(650)
    }

    /**
     * Zero-internet Offline Assistant Answerer:
     * Combines loopback GGUF server (if active), Knowledge Vault FTS5, Loaded Doc, Saved Memory, Formulas & Math.
     */
    fun runOfflineQuery(context: Context, userMessage: String): String {
        val q = userMessage.trim()
        MathEvaluator.trySolve(q)?.let { return "Offline calculation: $it" }

        ExamSyllabusStore.lookupFormula(q)?.let { return it }

        val localSys = "You are Nova Offline Engine. Answer concisely in 2-4 sentences (no markdown)."
        probeLoopbackInference(q, localSys)?.let { return it }

        val lower = q.lowercase(Locale.ROOT)
        val activeDoc = FileAssistant.activeDoc
        if (activeDoc != null && activeDoc.textContent.isNotBlank() &&
            (lower.contains("summarize") || lower.contains("summary") || lower.contains("file") || lower.contains("doc"))
        ) {
            val summary = summarizeOfflineText(activeDoc.textContent, 3)
            return "Offline summary (${activeDoc.name}): $summary"
        }

        val kbDocs = KnowledgeBaseStore.listDocs(context)
        if (kbDocs.isNotEmpty()) {
            val vaultMatch = KnowledgeBaseStore.queryVault(context, q)
            if (vaultMatch.startsWith("Offline Vault match")) return vaultMatch
        }

        val memHits = SmartMemory.searchMemories(context, q)
        if (memHits.isNotEmpty()) {
            return "Offline memory match: " + memHits.take(3).joinToString("; ") { it.text }
        }

        val installed = installedModels(context)
        val modelHint = if (installed.isNotEmpty()) {
            "GGUF downloaded (${installed.first().first.name}) — local llama-server (port 8080/11434) ya internet ON hone par generative replies chalengi."
        } else {
            "AI Model Settings se Ollama/llama-server link karein ya internet ON karein."
        }
        return "Abhi offline mode active hai. Math, formulas, battery/timer/alarms, tasks, notes, memory search, aur Knowledge Vault Q&A bina internet chalte hain. ($modelHint)"
    }
}
