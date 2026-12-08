package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ShoppingItem(val id: Long, val name: String, val bought: Boolean)
data class HabitItem(val id: Long, val name: String, val streak: Int, val lastDoneDay: String)

/**
 * Offline Personal Productivity Store (Nova v12.0 Ultimate):
 *   - Shopping List ("Shopping list me doodh add karo", "Shopping list dikhao", "Shopping list clear karo")
 *   - Daily Habit Tracker with streaks ("Habit add karo morning walk", "Morning walk habit done", "Habits dikhao")
 */
object ProductivityStore {

    private const val PREF = "nova_productivity_v12"
    private const val KEY_SHOPPING = "shopping_json"
    private const val KEY_HABITS = "habits_json"

    private fun p(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun todayStr(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    // ---------------- Shopping List ----------------

    fun getShoppingList(c: Context): List<ShoppingItem> {
        val raw = p(c).getString(KEY_SHOPPING, "[]") ?: "[]"
        val out = ArrayList<ShoppingItem>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name", "").trim()
                if (name.isNotEmpty()) {
                    out.add(ShoppingItem(o.optLong("id"), name, o.optBoolean("bought", false)))
                }
            }
        }
        return out
    }

    fun addShoppingItem(c: Context, rawName: String): ShoppingItem? {
        val clean = HinglishConverter.toHinglish(rawName).trim()
        if (clean.isEmpty()) return null
        val list = getShoppingList(c).toMutableList()
        val existing = list.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) {
            if (existing.bought) {
                val idx = list.indexOf(existing)
                list[idx] = existing.copy(bought = false)
                saveShoppingList(c, list)
            }
            return existing
        }
        val item = ShoppingItem(System.currentTimeMillis(), clean, false)
        list.add(0, item)
        saveShoppingList(c, list.take(80))
        return item
    }

    fun toggleShoppingItem(c: Context, id: Long) {
        val updated = getShoppingList(c).map { if (it.id == id) it.copy(bought = !it.bought) else it }
        saveShoppingList(c, updated)
    }

    fun deleteShoppingItem(c: Context, id: Long) {
        saveShoppingList(c, getShoppingList(c).filterNot { it.id == id })
    }

    fun clearShoppingList(c: Context) {
        saveShoppingList(c, emptyList())
    }

    private fun saveShoppingList(c: Context, list: List<ShoppingItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("bought", it.bought))
        }
        p(c).edit().putString(KEY_SHOPPING, arr.toString()).apply()
    }

    fun handleShoppingVoice(c: Context, rawRequest: String): String {
        val lower = HinglishConverter.toHinglish(rawRequest).lowercase(Locale.ROOT)
        if (lower.contains("clear") || lower.contains("delete all") || lower.contains("khali")) {
            clearShoppingList(c)
            return "Shopping list clear kar di hai."
        }
        if (lower.contains("add") || lower.contains("jodo") || lower.contains("likho") || lower.contains("daalo")) {
            val item = extractCleanSubject(
                rawRequest,
                "\\b(nova|shopping|grocery|groceries|list|me|mein|add|jodo|likho|daalo|karo|do|ek|item)\\b"
            )
            val added = addShoppingItem(c, item)
                ?: return "Shopping list me kya add karun? Bolo jaise: 'Shopping list me doodh add karo'."
            return "'${added.name}' shopping list me add kar diya hai."
        }
        if (lower.contains("bought") || lower.contains("done") || lower.contains("le liya") || lower.contains("tick")) {
            val list = getShoppingList(c)
            val hit = list.firstOrNull { !it.bought && lower.contains(it.name.lowercase(Locale.ROOT)) }
            if (hit != null) {
                toggleShoppingItem(c, hit.id)
                return "'${hit.name}' ko bought mark kar diya hai."
            }
        }
        val pending = getShoppingList(c).filter { !it.bought }
        return if (pending.isEmpty()) {
            "Aapki shopping list abhi khali hai. Bolo: 'Shopping list me milk add karo'."
        } else {
            "Shopping list me ${pending.size} items hain: " + pending.take(8).joinToString(", ") { it.name } + "."
        }
    }

    // ---------------- Habit Tracker ----------------

    fun getHabits(c: Context): List<HabitItem> {
        val raw = p(c).getString(KEY_HABITS, "[]") ?: "[]"
        val out = ArrayList<HabitItem>()
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name", "").trim()
                if (name.isNotEmpty()) {
                    out.add(HabitItem(o.optLong("id"), name, o.optInt("streak", 0), o.optString("lastDoneDay", "")))
                }
            }
        }
        return out
    }

    fun addHabit(c: Context, rawName: String): HabitItem? {
        val clean = HinglishConverter.toHinglish(rawName).trim()
        if (clean.isEmpty()) return null
        val list = getHabits(c).toMutableList()
        val existing = list.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        if (existing != null) return existing
        val item = HabitItem(System.currentTimeMillis(), clean, 0, "")
        list.add(0, item)
        saveHabits(c, list.take(40))
        return item
    }

    fun markHabitDoneToday(c: Context, id: Long): HabitItem? {
        val today = todayStr()
        var updatedItem: HabitItem? = null
        val list = getHabits(c).map { h ->
            if (h.id == id) {
                val next = if (h.lastDoneDay == today) h else h.copy(streak = h.streak + 1, lastDoneDay = today)
                updatedItem = next
                next
            } else h
        }
        saveHabits(c, list)
        return updatedItem
    }

    fun deleteHabit(c: Context, id: Long) {
        saveHabits(c, getHabits(c).filterNot { it.id == id })
    }

    fun isDoneToday(h: HabitItem): Boolean = h.lastDoneDay == todayStr()

    private fun saveHabits(c: Context, list: List<HabitItem>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("streak", it.streak)
                    .put("lastDoneDay", it.lastDoneDay)
            )
        }
        p(c).edit().putString(KEY_HABITS, arr.toString()).apply()
    }

    fun handleHabitVoice(c: Context, rawRequest: String): String {
        val lower = HinglishConverter.toHinglish(rawRequest).lowercase(Locale.ROOT)
        if (lower.contains("add") || lower.contains("jodo") || lower.contains("naya") || lower.contains("new") || lower.contains("create")) {
            val name = extractCleanSubject(
                rawRequest,
                "\\b(nova|habit|habits|tracker|me|mein|add|jodo|naya|new|create|banao|karo|ek)\\b"
            )
            val added = addHabit(c, name)
                ?: return "Kaunsi habit track karni hai? Bolo jaise: 'Habit add karo morning walk'."
            return "Habit '${added.name}' add ho gayi! Roz complete karke apna streak badhao."
        }
        if (lower.contains("done") || lower.contains("complete") || lower.contains("kar liya") || lower.contains("poora") || lower.contains("check")) {
            val list = getHabits(c)
            val hit = list.firstOrNull { h ->
                h.name.lowercase(Locale.ROOT).split(" ").any { w -> w.length >= 3 && lower.contains(w) }
            } ?: list.firstOrNull { !isDoneToday(it) }
            if (hit != null) {
                val res = markHabitDoneToday(c, hit.id)
                return "Shabash! '${hit.name}' aaj complete mark kar diya. Current streak: ${res?.streak ?: hit.streak} din!"
            }
            return "Abhi koi habit add nahi hai. Bolo: 'Habit add karo 1600m running'."
        }
        val list = getHabits(c)
        return if (list.isEmpty()) {
            "Abhi koi habit tracker me nahi hai. Bolo: 'Habit add karo morning walk'."
        } else {
            "Aapki habits: " + list.take(6).joinToString("; ") { h ->
                val tag = if (isDoneToday(h)) "Done today" else "Pending"
                "${h.name} (${h.streak}d streak, $tag)"
            }
        }
    }

    private fun extractCleanSubject(raw: String, stripRegex: String): String =
        HinglishConverter.toHinglish(raw)
            .replace(Regex(stripRegex, RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
}
