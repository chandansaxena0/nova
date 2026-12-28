package com.nova.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class SkillToolResult(
    val ok: Boolean,
    val message: String,
    val skill: DynamicSkill? = null,
    val requiresConfirmation: Boolean = false,
    val confirmationPrompt: String = "",
    val skills: List<DynamicSkill> = emptyList(),
    val jsonData: String = "{}"
)

/**
 * Tool-calling interface registered for Nova's AI Router (Gemini functionDeclarations +
 * OpenAI tool_calls + structured prompt routing):
 *   1. create_dynamic_skill(name, triggerPhrases, steps, requiresConfirmation)
 *   2. list_dynamic_skills()
 *   3. toggle_dynamic_skill(id, enabled)
 *   4. delete_dynamic_skill(id)
 */
object DynamicSkillTools {

    const val TOOL_CREATE = "create_dynamic_skill"
    const val TOOL_LIST = "list_dynamic_skills"
    const val TOOL_TOGGLE = "toggle_dynamic_skill"
    const val TOOL_DELETE = "delete_dynamic_skill"

    val REGISTERED_TOOL_NAMES = setOf(TOOL_CREATE, TOOL_LIST, TOOL_TOGGLE, TOOL_DELETE)

    fun geminiFunctionDeclarations(): JSONArray = JSONArray().apply {
        put(
            JSONObject()
                .put("name", TOOL_CREATE)
                .put(
                    "description",
                    "Create and save a validated custom Nova dynamic skill/routine executed by voice or chat."
                )
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "OBJECT")
                        .put(
                            "properties",
                            JSONObject()
                                .put("name", JSONObject().put("type", "STRING").put("description", "Human-readable skill name"))
                                .put(
                                    "triggerPhrases",
                                    JSONObject()
                                        .put("type", "ARRAY")
                                        .put("items", JSONObject().put("type", "STRING"))
                                        .put("description", "Voice/chat trigger phrases")
                                )
                                .put(
                                    "steps",
                                    JSONObject()
                                        .put("type", "ARRAY")
                                        .put("items", JSONObject().put("type", "OBJECT"))
                                        .put(
                                            "description",
                                            "Ordered steps (max 10). Supported types: SPEAK, UPDATE_CONFIG, HTTP_GET_SUMMARY, APP_ACTION (OPEN_APP|SET_TIMER|TOGGLE_DND|YOUTUBE_SEARCH|RAIL_STATUS|WHATSAPP_PREPARE_REPLY), WAIT (1-30s)."
                                        )
                                )
                                .put(
                                    "requiresConfirmation",
                                    JSONObject().put("type", "BOOLEAN").put("description", "Ask user confirmation before execution")
                                )
                        )
                        .put("required", JSONArray().put("name").put("triggerPhrases").put("steps"))
                )
        )
        put(
            JSONObject()
                .put("name", TOOL_LIST)
                .put("description", "List all saved custom Nova dynamic skills and whether each is enabled.")
                .put("parameters", JSONObject().put("type", "OBJECT").put("properties", JSONObject()))
        )
        put(
            JSONObject()
                .put("name", TOOL_TOGGLE)
                .put("description", "Enable or disable a saved custom dynamic skill by id or name.")
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "OBJECT")
                        .put(
                            "properties",
                            JSONObject()
                                .put("id", JSONObject().put("type", "STRING").put("description", "Skill slug id or name"))
                                .put("enabled", JSONObject().put("type", "BOOLEAN").put("description", "New enabled state"))
                        )
                        .put("required", JSONArray().put("id").put("enabled"))
                )
        )
        put(
            JSONObject()
                .put("name", TOOL_DELETE)
                .put("description", "Delete a saved custom dynamic skill after user confirmation.")
                .put(
                    "parameters",
                    JSONObject()
                        .put("type", "OBJECT")
                        .put(
                            "properties",
                            JSONObject()
                                .put("id", JSONObject().put("type", "STRING").put("description", "Skill slug id or name"))
                        )
                        .put("required", JSONArray().put("id"))
                )
        )
    }

    fun openAiToolsArray(): JSONArray {
        val decls = geminiFunctionDeclarations()
        val out = JSONArray()
        for (i in 0 until decls.length()) {
            val d = decls.getJSONObject(i)
            val fn = JSONObject()
                .put("name", d.getString("name"))
                .put("description", d.getString("description"))
                .put("parameters", lowercaseSchemaTypes(d.getJSONObject("parameters")))
            out.put(JSONObject().put("type", "function").put("function", fn))
        }
        return out
    }

    private fun lowercaseSchemaTypes(obj: JSONObject): JSONObject {
        val copy = JSONObject(obj.toString())
        val keys = copy.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            when (val v = copy.opt(k)) {
                is String -> if (k == "type") copy.put(k, v.lowercase(Locale.ROOT))
                is JSONObject -> copy.put(k, lowercaseSchemaTypes(v))
                is JSONArray -> {
                    for (idx in 0 until v.length()) {
                        val item = v.optJSONObject(idx)
                        if (item != null) v.put(idx, lowercaseSchemaTypes(item))
                    }
                }
            }
        }
        return copy
    }

    fun createDynamicSkill(
        store: DynamicSkillStore,
        name: String,
        triggerPhrases: List<String>,
        rawSteps: List<JSONObject>,
        requiresConfirmation: Boolean = false,
        confirmed: Boolean = false,
        pendingHandler: ((String, () -> String) -> Unit)? = null
    ): SkillToolResult {
        val validation = DynamicSkillStore.validateAndBuildFromJsonSteps(
            name = name,
            triggerPhrases = triggerPhrases,
            rawSteps = rawSteps,
            requiresConfirmation = requiresConfirmation
        )
        if (!validation.ok || validation.skill == null) {
            return SkillToolResult(ok = false, message = validation.error)
        }

        val skill = validation.skill
        val firstTrigger = skill.triggerPhrases.first()
        if (validation.requiresConfirmationOnSave && !confirmed) {
            val prompt = "Confirm karu: '${skill.name}' feature save kar du? (Trigger: $firstTrigger)"
            pendingHandler?.invoke(prompt) {
                val outcome = store.save(skill)
                if (outcome.ok && outcome.skill != null) {
                    "Done! '${outcome.skill.name}' feature save ho gaya (Trigger: ${outcome.skill.triggerPhrases.first()})."
                } else {
                    outcome.error.ifBlank { "Skill save nahi ho paya." }
                }
            }
            return SkillToolResult(
                ok = true,
                message = prompt,
                skill = skill,
                requiresConfirmation = true,
                confirmationPrompt = prompt,
                jsonData = DynamicSkillStore.skillToJson(skill).toString()
            )
        }

        val saved = store.save(skill)
        if (!saved.ok || saved.skill == null) {
            return SkillToolResult(ok = false, message = saved.error)
        }
        val finalSkill = saved.skill
        return SkillToolResult(
            ok = true,
            message = "Done! '${finalSkill.name}' feature save ho gaya (Trigger: ${finalSkill.triggerPhrases.first()}).",
            skill = finalSkill,
            jsonData = DynamicSkillStore.skillToJson(finalSkill).toString()
        )
    }

    fun listDynamicSkills(store: DynamicSkillStore): SkillToolResult {
        val all = store.all()
        val arr = JSONArray()
        all.forEach { s ->
            arr.put(
                JSONObject()
                    .put("id", s.id)
                    .put("name", s.name)
                    .put("enabled", s.enabled)
                    .put("triggerPhrases", JSONArray(s.triggerPhrases))
                    .put("stepCount", s.steps.size)
            )
        }
        val msg = if (all.isEmpty()) {
            "Abhi koi custom dynamic skill saved nahi hai."
        } else {
            "Saved custom skills (${all.size}): " + all.joinToString("; ") { s ->
                val state = if (s.enabled) "ON" else "OFF"
                "${s.name} [$state, trigger: ${s.triggerPhrases.first()}]"
            }
        }
        return SkillToolResult(ok = true, message = msg, skills = all, jsonData = arr.toString())
    }

    fun toggleDynamicSkill(store: DynamicSkillStore, id: String, enabled: Boolean): SkillToolResult {
        val updated = store.setEnabled(id, enabled)
            ?: return SkillToolResult(ok = false, message = "'$id' naam ka koi custom skill nahi mila.")
        val state = if (updated.enabled) "enabled (ON)" else "disabled (OFF)"
        return SkillToolResult(
            ok = true,
            message = "'${updated.name}' ab $state ho gaya.",
            skill = updated,
            jsonData = DynamicSkillStore.skillToJson(updated).toString()
        )
    }

    fun deleteDynamicSkill(
        store: DynamicSkillStore,
        id: String,
        confirmed: Boolean = false,
        pendingHandler: ((String, () -> String) -> Unit)? = null
    ): SkillToolResult {
        val clean = DynamicSkillStore.sanitizeSlug(id)
        val existing = store.all().firstOrNull {
            it.id == clean || it.name.equals(id.trim(), ignoreCase = true)
        } ?: return SkillToolResult(ok = false, message = "'$id' naam ka koi custom skill nahi mila.")

        if (!confirmed) {
            val prompt = "Confirm karu: '${existing.name}' feature delete kar du? Haan ya Nahi bolo."
            pendingHandler?.invoke(prompt) {
                val removed = store.delete(existing.id)
                if (removed != null) "'${removed.name}' skill delete kar diya."
                else "'${existing.name}' pehle hi remove ho chuka hai."
            }
            return SkillToolResult(
                ok = true,
                message = prompt,
                skill = existing,
                requiresConfirmation = true,
                confirmationPrompt = prompt,
                jsonData = DynamicSkillStore.skillToJson(existing).toString()
            )
        }

        val removed = store.delete(existing.id)
            ?: return SkillToolResult(ok = false, message = "'$id' delete nahi ho paya.")
        return SkillToolResult(
            ok = true,
            message = "'${removed.name}' skill delete kar diya.",
            skill = removed
        )
    }

    fun executeToolCall(
        store: DynamicSkillStore,
        toolName: String,
        args: JSONObject,
        confirmed: Boolean = false,
        pendingHandler: ((String, () -> String) -> Unit)? = null
    ): SkillToolResult = when (toolName.trim()) {
        TOOL_CREATE -> {
            val name = args.optString("name").trim()
            val trigsArr = args.optJSONArray("triggerPhrases") ?: JSONArray()
            val triggers = (0 until trigsArr.length()).map { trigsArr.optString(it).trim() }.filter { it.isNotBlank() }
            val stepsArr = args.optJSONArray("steps") ?: JSONArray()
            val steps = (0 until stepsArr.length()).mapNotNull { stepsArr.optJSONObject(it) }
            val reqConf = args.optBoolean("requiresConfirmation", false)
            createDynamicSkill(store, name, triggers, steps, reqConf, confirmed, pendingHandler)
        }
        TOOL_LIST -> listDynamicSkills(store)
        TOOL_TOGGLE -> {
            val id = args.optString("id").trim()
            val enabled = args.optBoolean("enabled", true)
            toggleDynamicSkill(store, id, enabled)
        }
        TOOL_DELETE -> {
            val id = args.optString("id").trim()
            deleteDynamicSkill(store, id, confirmed, pendingHandler)
        }
        else -> SkillToolResult(ok = false, message = "Unknown skill tool: $toolName")
    }

    /** Heuristic router check so natural skill/feature creation & management route to AI tool-calling. */
    fun looksLikeSkillIntent(raw: String): Boolean {
        val low = HinglishConverter.toHinglish(raw).lowercase(Locale.ROOT).trim()
        if (low.isBlank()) return false
        if (low.contains("list custom skill") || low.contains("list dynamic skill") ||
            low.contains("mere custom skill") || low.contains("saved skill") ||
            low.contains("custom skill dikhao") || low.contains("skills dikhao") ||
            low.contains("skill list")
        ) return true

        val mentionsSkillNoun = low.contains("skill") || low.contains("feature") ||
            low.contains("custom rule") || low.contains("custom mode") ||
            low.contains("naya mode banao") || low.contains("custom command")
        if (!mentionsSkillNoun) return false

        return low.contains("banao") || low.contains("create") || low.contains("save") ||
            low.contains("add") || low.contains("sikho") || low.contains("list") ||
            low.contains("dikhao") || low.contains("enable") || low.contains("disable") ||
            low.contains("band karo") || low.contains("chalu karo") ||
            low.contains("delete") || low.contains("hatao") || low.contains("remove")
    }

    fun handleVoiceOrChatManagement(context: Context, userMessage: String): String {
        val store = DynamicSkillStore.get(context)
        val pendingInstaller: (String, () -> String) -> Unit = { prompt, action ->
            ActionExecutor.pending = ActionExecutor.PendingConfirmation(
                prompt = prompt,
                onConfirm = action,
                onCancel = { "Theek hai, cancel kar diya." }
            )
        }

        // Offline/instant list fast-path
        val low = HinglishConverter.toHinglish(userMessage).lowercase(Locale.ROOT).trim()
        if ((low.contains("list") || low.contains("dikhao") || low.contains("kaunse")) &&
            (low.contains("skill") || low.contains("feature")) &&
            !low.contains("banao") && !low.contains("create") && !low.contains("delete")
        ) {
            return listDynamicSkills(store).message
        }

        val outcome = GeminiClient.invokeDynamicSkillTools(context, userMessage, store, pendingInstaller)
        if (outcome != null) return outcome

        // Fallback if AI offline/unavailable
        return "Custom dynamic skill banane ya manage karne ke liye AI key active honi chahiye. Abhi ${store.all().size} custom skills saved hain."
    }
}
