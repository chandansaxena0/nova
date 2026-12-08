package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

data class ExamEntry(val subject: String, val dateStr: String, val epochMs: Long)
data class SyllabusEntry(val subject: String, val doneChapters: Int, val totalChapters: Int) {
    val pct: Int get() = if (totalChapters <= 0) 0 else ((doneChapters * 100.0) / totalChapters).toInt().coerceIn(0, 100)
}

/**
 * Voice-Controlled Exam Timetable, Syllabus Progress Tracker & Offline Formula Cheat-Sheet (Nova v15.0 Ultra).
 */
object ExamSyllabusStore {

    private const val PREF = "nova_exam_syllabus_v15"
    private const val KEY_EXAMS = "exams_json"
    private const val KEY_SYLLABUS = "syllabus_json"

    private fun p(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private val formulaBank: List<Pair<List<String>, String>> = listOf(
        listOf("ohm", "ohms law", "voltage current resistance") to
            "Ohm's Law: V = I into R (Voltage equals Current multiplied by Resistance).",
        listOf("newton second", "force mass", "f=ma", "second law") to
            "Newton's Second Law: F = m into a (Force equals Mass multiplied by Acceleration, unit Newton).",
        listOf("kinetic energy", "ke formula") to
            "Kinetic Energy: KE = (1/2) into m into v square.",
        listOf("potential energy", "pe formula") to
            "Gravitational Potential Energy: PE = m into g into h.",
        listOf("quadratic", "shridharacharya", "roots equation") to
            "Quadratic Formula: x = (-b plus or minus under-root(b square minus 4ac)) divided by 2a.",
        listOf("pythagoras", "right triangle", "hypotenuse") to
            "Pythagoras Theorem: Hypotenuse square = Base square plus Perpendicular square (c^2 = a^2 + b^2).",
        listOf("ideal gas", "pv=nrt", "gas law") to
            "Ideal Gas Equation: P into V = n into R into T (where R = 8.314 J/mol K).",
        listOf("einstein", "mass energy", "e=mc2") to
            "Mass-Energy Equivalence: E = m into c square.",
        listOf("speed distance time", "velocity", "average speed") to
            "Speed = Distance divided by Time; Distance = Speed into Time.",
        listOf("simple interest", "si formula") to
            "Simple Interest: SI = (P into R into T) divided by 100.",
        listOf("compound interest", "ci formula") to
            "Compound Interest: A = P into (1 + R/100) power n, and CI = A minus P.",
        listOf("area circle", "circle area", "circumference") to
            "Circle Area = pi into r square, Circumference = 2 into pi into r.",
        listOf("sin^2", "trigonometric identity", "sin square cos square") to
            "Core Trig Identity: sin^2(theta) + cos^2(theta) = 1; sec^2(theta) - tan^2(theta) = 1.",
        listOf("coulomb", "electrostatic force") to
            "Coulomb's Law: F = (1 / 4 pi epsilon0) into (q1 q2 / r square), k = 9 into 10 power 9.",
        listOf("work done", "work formula") to
            "Work Done: W = F into d into cos(theta), measured in Joules.",
        listOf("density", "mass volume") to
            "Density: rho = Mass divided by Volume.",
        listOf("bmi", "body mass index") to
            "BMI = Weight in kg divided by (Height in meters) square."
    )

    fun lookupFormula(rawQuery: String): String? {
        val lower = HinglishConverter.toHinglish(rawQuery).lowercase(Locale.ROOT)
        val hasFormulaCue = lower.contains("formula") || lower.contains("theorem") ||
            lower.contains("law") || lower.contains("equation") || lower.contains("cheat")
        for ((keys, ans) in formulaBank) {
            if (keys.any { k -> lower.contains(k) } && (hasFormulaCue || keys.any { it.contains("=") || it.contains("law") || it.contains("theorem") })) {
                return ans
            }
        }
        return null
    }

    fun getExams(c: Context): List<ExamEntry> {
        val raw = p(c).getString(KEY_EXAMS, "[]") ?: "[]"
        val out = ArrayList<ExamEntry>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val subj = o.optString("subject").trim()
                val ds = o.optString("dateStr").trim()
                val ms = o.optLong("epochMs", 0L)
                if (subj.isNotEmpty()) out.add(ExamEntry(subj, ds, ms))
            }
        }
        return out.sortedBy { it.epochMs }
    }

    fun addExam(c: Context, subject: String, dateText: String): ExamEntry? {
        val cleanSubj = HinglishConverter.toHinglish(subject).trim()
        if (cleanSubj.isEmpty()) return null
        val epoch = parseDateMs(dateText) ?: (System.currentTimeMillis() + 7L * 24 * 3600_000L)
        val formatted = SimpleDateFormat("dd MMM yyyy", Locale.ENGLISH).format(Date(epoch))
        val list = getExams(c).filterNot { it.subject.equals(cleanSubj, ignoreCase = true) }.toMutableList()
        val entry = ExamEntry(cleanSubj, formatted, epoch)
        list.add(entry)
        val arr = JSONArray()
        list.take(25).forEach { arr.put(JSONObject().put("subject", it.subject).put("dateStr", it.dateStr).put("epochMs", it.epochMs)) }
        p(c).edit().putString(KEY_EXAMS, arr.toString()).apply()
        return entry
    }

    fun getSyllabus(c: Context): List<SyllabusEntry> {
        val raw = p(c).getString(KEY_SYLLABUS, "[]") ?: "[]"
        val out = ArrayList<SyllabusEntry>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val subj = o.optString("subject").trim()
                val done = o.optInt("done", 0)
                val tot = o.optInt("total", 0)
                if (subj.isNotEmpty() && tot > 0) out.add(SyllabusEntry(subj, done.coerceIn(0, tot), tot))
            }
        }
        return out
    }

    fun upsertSyllabus(c: Context, subject: String, doneChapters: Int, totalChapters: Int): SyllabusEntry? {
        val cleanSubj = HinglishConverter.toHinglish(subject).trim()
        if (cleanSubj.isEmpty() || totalChapters <= 0) return null
        val entry = SyllabusEntry(cleanSubj, doneChapters.coerceIn(0, totalChapters), totalChapters)
        val list = getSyllabus(c).filterNot { it.subject.equals(cleanSubj, ignoreCase = true) }.toMutableList()
        list.add(0, entry)
        val arr = JSONArray()
        list.take(25).forEach { arr.put(JSONObject().put("subject", it.subject).put("done", it.doneChapters).put("total", it.totalChapters)) }
        p(c).edit().putString(KEY_SYLLABUS, arr.toString()).apply()
        return entry
    }

    fun daysRemaining(epochMs: Long, nowMs: Long = System.currentTimeMillis()): Int {
        val diff = epochMs - nowMs
        return if (diff <= 0L) 0 else ceil(diff / (24.0 * 3600_000.0)).toInt()
    }

    fun buildExamAndSyllabusSummary(c: Context): String {
        val exams = getExams(c)
        val syl = getSyllabus(c)
        if (exams.isEmpty() && syl.isEmpty()) {
            return "Abhi koi exam date ya syllabus save nahi hai. Bolo jaise: 'Exam add karo Physics 20 Dec' ya 'Syllabus Physics 8 out of 12 done'."
        }
        val sb = StringBuilder()
        if (exams.isNotEmpty()) {
            sb.append("Upcoming Exams:\n")
            exams.take(5).forEach { e ->
                val d = daysRemaining(e.epochMs)
                val syllabus = syl.firstOrNull { it.subject.equals(e.subject, ignoreCase = true) }
                val targetNote = if (syllabus != null && d > 0) {
                    val left = (syllabus.totalChapters - syllabus.doneChapters).coerceAtLeast(0)
                    val perDay = ceil(left.toDouble() / d).toInt()
                    " • ${syllabus.pct}% done ($perDay ch/day target)"
                } else ""
                sb.append("- ${e.subject}: ${e.dateStr} ($d days left$targetNote)\n")
            }
        }
        if (syl.isNotEmpty()) {
            sb.append("Syllabus Progress:\n")
            syl.take(6).forEach { s ->
                sb.append("- ${s.subject}: ${s.doneChapters}/${s.totalChapters} chapters (${s.pct}%)\n")
            }
        }
        return sb.toString().trim()
    }

    fun handleVoice(c: Context, rawRequest: String): String {
        lookupFormula(rawRequest)?.let { return it }

        val clean = HinglishConverter.toHinglish(rawRequest).trim()
        val lower = clean.lowercase(Locale.ROOT)

        // Clear
        if (lower.contains("clear") && (lower.contains("exam") || lower.contains("syllabus"))) {
            p(c).edit().remove(KEY_EXAMS).remove(KEY_SYLLABUS).apply()
            return "Exam timetable aur syllabus tracker clear kar diya hai."
        }

        // Syllabus chapter progress: "Syllabus Physics 8 out of 12 done" / "Maths 6/10 chapters"
        val sylMatch = Regex("(?i)(?:syllabus\\s+)?([a-zA-Z]+)\\s+(?:me|mein)?\\s*(\\d{1,3})\\s*(?:out of|/|of|me se)\\s*(\\d{1,3})")
            .find(clean)
        if (sylMatch != null && (lower.contains("syllabus") || lower.contains("chapter") || lower.contains("done"))) {
            val subj = sylMatch.groupValues[1].replaceFirstChar { it.uppercase(Locale.ROOT) }
            val done = sylMatch.groupValues[2].toIntOrNull() ?: 0
            val tot = sylMatch.groupValues[3].toIntOrNull() ?: 1
            val saved = upsertSyllabus(c, subj, done, tot)
            if (saved != null) {
                return "${saved.subject} syllabus update ho gaya: ${saved.doneChapters}/${saved.totalChapters} chapters (${saved.pct}% complete)."
            }
        }

        // Exam add: "Exam add karo Physics 20 Dec" or "Chemistry exam 15 January"
        val examMatch = Regex("(?i)(?:exam\\s+(?:add|set|save)\\s+(?:karo|do)?\\s*)?([a-zA-Z]{3,20})\\s+(?:exam\\s+)?(?:on|ko|hai)?\\s*(\\d{1,2}\\s+[a-zA-Z]{3,10}(?:\\s+\\d{4})?|\\d{1,2}[/-]\\d{1,2}(?:[/-]\\d{2,4})?)")
            .find(clean)
        if (examMatch != null && (lower.contains("exam") || lower.contains("test") || lower.contains("paper"))) {
            val rawSubj = examMatch.groupValues[1].trim()
            if (rawSubj.lowercase(Locale.ROOT) !in setOf("add", "set", "exam", "mere", "mera", "karo")) {
                val datePart = examMatch.groupValues[2].trim()
                val added = addExam(c, rawSubj.replaceFirstChar { it.uppercase(Locale.ROOT) }, datePart)
                if (added != null) {
                    val left = daysRemaining(added.epochMs)
                    return "${added.subject} exam (${added.dateStr}) save kar liya — $left din bache hain!"
                }
            }
        }

        return buildExamAndSyllabusSummary(c)
    }

    fun parseDateMs(raw: String): Long? {
        val clean = raw.trim().replace(Regex("\\s+"), " ")
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val candidates = listOf(
            "dd MMM yyyy" to clean,
            "d MMM yyyy" to clean,
            "dd MMMM yyyy" to clean,
            "dd MMM" to "$clean $year",
            "d MMM" to "$clean $year",
            "dd MMMM" to "$clean $year",
            "dd/MM/yyyy" to clean,
            "dd-MM-yyyy" to clean,
            "dd/MM" to "$clean/$year",
            "dd-MM" to "$clean-$year"
        )
        for ((pat, str) in candidates) {
            runCatching {
                val sdf = SimpleDateFormat(pat, Locale.ENGLISH).apply { isLenient = false }
                val d = sdf.parse(str) ?: return@runCatching
                val cal = Calendar.getInstance().apply { time = d }
                if (!pat.contains("yyyy") && cal.timeInMillis < System.currentTimeMillis() - 86_400_000L) {
                    cal.add(Calendar.YEAR, 1)
                }
                return cal.timeInMillis
            }
        }
        return null
    }
}
