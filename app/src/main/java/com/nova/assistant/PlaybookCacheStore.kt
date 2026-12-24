package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class CachedPlaybook(
    val id: String,
    val goal: String,
    val appPackage: String,
    val steps: List<String>,
    val successCount: Int = 1,
    val updatedAtMs: Long = System.currentTimeMillis()
)

/**
 * Self-contained on-device Playbook Cache Store (Nova v22.1).
 * Stores learned automation step sequences cleanly in SharedPreferences JSON.
 */
object PlaybookCacheStore {
    private const val PREF_NAME = "nova_playbooks_v22"
    private const val KEY_LIST = "playbooks_json"

    fun list(context: Context): List<CachedPlaybook> {
        val raw = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_LIST, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val stepsArr = o.optJSONArray("steps") ?: JSONArray()
                val steps = (0 until stepsArr.length()).mapNotNull { j ->
                    stepsArr.optString(j).takeIf { it.isNotBlank() }
                }
                CachedPlaybook(
                    id = o.optString("id"),
                    goal = o.optString("goal"),
                    appPackage = o.optString("appPackage"),
                    steps = steps,
                    successCount = o.optInt("successCount", 1),
                    updatedAtMs = o.optLong("updatedAtMs", 0L)
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(context: Context, playbook: CachedPlaybook) {
        val current = list(context).filterNot { it.id == playbook.id }.toMutableList()
        current.add(0, playbook)
        persist(context, current.take(40))
    }

    fun delete(context: Context, id: String) {
        persist(context, list(context).filterNot { it.id == id })
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().remove(KEY_LIST).apply()
    }

    private fun persist(context: Context, items: List<CachedPlaybook>) {
        val arr = JSONArray()
        for (p in items) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("goal", p.goal)
                    .put("appPackage", p.appPackage)
                    .put("steps", JSONArray(p.steps))
                    .put("successCount", p.successCount)
                    .put("updatedAtMs", p.updatedAtMs)
            )
        }
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, arr.toString())
            .apply()
    }
}
