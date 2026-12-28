package com.nova.assistant

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

enum class SkillStepType {
    SPEAK,
    UPDATE_CONFIG,
    HTTP_GET_SUMMARY,
    APP_ACTION,
    WAIT
}

enum class SafeAppAction {
    OPEN_APP,
    SET_TIMER,
    TOGGLE_DND,
    YOUTUBE_SEARCH,
    RAIL_STATUS,
    WHATSAPP_PREPARE_REPLY
}

data class SkillStep(
    val type: SkillStepType,
    val params: Map<String, String> = emptyMap()
) {
    val text: String get() = params["text"] ?: params["message"] ?: params["prompt"] ?: params["query"] ?: ""
    val key: String get() = params["key"] ?: params["configKey"] ?: ""
    val value: String get() = params["value"] ?: params["configValue"] ?: ""
    val url: String get() = params["url"] ?: ""
    val action: String get() = params["action"] ?: params["appAction"] ?: ""
    val target: String get() = params["target"] ?: params["app"] ?: params["contact"] ?: params["query"] ?: ""
    val seconds: Int get() = (params["seconds"] ?: params["waitSeconds"] ?: "1").toIntOrNull()?.coerceIn(1, 30) ?: 1

    fun resolvedAppAction(): SafeAppAction? =
        SafeAppAction.values().firstOrNull { it.name.equals(action.trim(), ignoreCase = true) }

    companion object {
        fun speak(text: String) = SkillStep(SkillStepType.SPEAK, mapOf("text" to text))

        fun updateConfig(key: String, value: String) =
            SkillStep(SkillStepType.UPDATE_CONFIG, mapOf("key" to key, "value" to value))

        fun httpGetSummary(url: String, prompt: String = "") =
            SkillStep(SkillStepType.HTTP_GET_SUMMARY, mapOf("url" to url, "prompt" to prompt))

        fun appAction(action: SafeAppAction, target: String = "", extraText: String = "") =
            SkillStep(
                SkillStepType.APP_ACTION,
                buildMap {
                    put("action", action.name)
                    if (target.isNotBlank()) put("target", target)
                    if (extraText.isNotBlank()) put("text", extraText)
                }
            )

        fun wait(seconds: Int) =
            SkillStep(SkillStepType.WAIT, mapOf("seconds" to seconds.coerceIn(1, 30).toString()))
    }
}

data class DynamicSkill(
    val id: String,
    val name: String,
    val triggerPhrases: List<String>,
    val steps: List<SkillStep>,
    val enabled: Boolean = true,
    val requiresConfirmation: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

data class SkillValidationOutcome(
    val ok: Boolean,
    val skill: DynamicSkill? = null,
    val requiresConfirmationOnSave: Boolean = false,
    val error: String = ""
)

/**
 * On-device JSON-backed Dynamic Skill & Rule Registry with reactive StateFlow updates.
 * Strictly validates whitelisted step types, HTTPS-only URLs, max step limits,
 * SafeAppAction allowlist, NovaConfig keys, and SensitiveActionGuard hard-blocks.
 */
class DynamicSkillStore(private val storeDir: File) {

    private val lock = Any()
    private val storeFile = File(storeDir, FILE_NAME)
    private val _skillsFlow = MutableStateFlow<List<DynamicSkill>>(emptyList())
    val skillsFlow: StateFlow<List<DynamicSkill>> = _skillsFlow.asStateFlow()

    init {
        reload()
    }

    fun all(): List<DynamicSkill> = _skillsFlow.value

    fun getById(id: String): DynamicSkill? {
        val cleanId = sanitizeSlug(id)
        return _skillsFlow.value.firstOrNull { it.id == cleanId }
    }

    fun reload() {
        synchronized(lock) {
            if (!storeFile.exists()) {
                _skillsFlow.value = emptyList()
                return
            }
            val loaded = runCatching {
                val raw = storeFile.readText(Charsets.UTF_8).trim()
                if (raw.isEmpty()) emptyList() else deserializeSkills(raw)
            }.getOrDefault(emptyList())
            _skillsFlow.value = loaded
        }
    }

    fun saveValidated(
        name: String,
        triggerPhrases: List<String>,
        rawSteps: List<JSONObject>,
        requiresConfirmation: Boolean = false,
        preferredId: String? = null,
        enabled: Boolean = true
    ): SkillValidationOutcome {
        val validation = validateAndBuildFromJsonSteps(
            name = name,
            triggerPhrases = triggerPhrases,
            rawSteps = rawSteps,
            requiresConfirmation = requiresConfirmation,
            preferredId = preferredId,
            enabled = enabled
        )
        if (!validation.ok || validation.skill == null) return validation
        val saved = upsertSkill(validation.skill)
        return validation.copy(skill = saved)
    }

    fun save(skill: DynamicSkill): SkillValidationOutcome {
        val jsonSteps = skill.steps.map { stepToJson(it) }
        val validation = validateAndBuildFromJsonSteps(
            name = skill.name,
            triggerPhrases = skill.triggerPhrases,
            rawSteps = jsonSteps,
            requiresConfirmation = skill.requiresConfirmation,
            preferredId = skill.id,
            enabled = skill.enabled,
            createdAt = skill.createdAt
        )
        if (!validation.ok || validation.skill == null) return validation
        val saved = upsertSkill(validation.skill)
        return validation.copy(skill = saved)
    }

    private fun upsertSkill(skill: DynamicSkill): DynamicSkill {
        synchronized(lock) {
            val current = _skillsFlow.value.toMutableList()
            val idx = current.indexOfFirst { it.id == skill.id }
            if (idx >= 0) {
                current[idx] = skill.copy(createdAt = current[idx].createdAt)
            } else {
                current.add(skill)
            }
            persistLocked(current)
            _skillsFlow.value = current.toList()
            return if (idx >= 0) current[idx] else skill
        }
    }

    fun setEnabled(id: String, enabled: Boolean): DynamicSkill? {
        synchronized(lock) {
            val clean = sanitizeSlug(id)
            val current = _skillsFlow.value.toMutableList()
            val idx = current.indexOfFirst { it.id == clean || it.name.equals(id.trim(), ignoreCase = true) }
            if (idx < 0) return null
            val updated = current[idx].copy(enabled = enabled)
            current[idx] = updated
            persistLocked(current)
            _skillsFlow.value = current.toList()
            return updated
        }
    }

    fun delete(id: String): DynamicSkill? {
        synchronized(lock) {
            val clean = sanitizeSlug(id)
            val current = _skillsFlow.value.toMutableList()
            val idx = current.indexOfFirst { it.id == clean || it.name.equals(id.trim(), ignoreCase = true) }
            if (idx < 0) return null
            val removed = current.removeAt(idx)
            persistLocked(current)
            _skillsFlow.value = current.toList()
            return removed
        }
    }

    private fun persistLocked(skills: List<DynamicSkill>) {
        if (!storeDir.exists()) storeDir.mkdirs()
        val payload = serializeSkills(skills)
        val tmp = File(storeDir, "$FILE_NAME.tmp")
        tmp.writeText(payload, Charsets.UTF_8)
        if (!tmp.renameTo(storeFile)) {
            storeFile.writeText(payload, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        const val FILE_NAME = "nova_dynamic_skills.json"
        const val MAX_STEPS = 10
        private val SLUG_REGEX = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
        private val PRIVATE_HOST_REGEX = Regex(
            "^(localhost|127\\..*|10\\..*|192\\.168\\..*|172\\.(1[6-9]|2\\d|3[01])\\..*|169\\.254\\..*|0\\.0\\.0\\.0|\\[::1])$",
            RegexOption.IGNORE_CASE
        )

        @Volatile
        private var sharedInstance: DynamicSkillStore? = null

        fun get(context: Context): DynamicSkillStore =
            sharedInstance ?: synchronized(this) {
                sharedInstance ?: DynamicSkillStore(context.applicationContext.filesDir).also {
                    sharedInstance = it
                }
            }

        fun sanitizeSlug(raw: String): String {
            val slug = HinglishConverter.toHinglish(raw)
                .lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "-")
                .trim('-')
                .take(48)
            return slug.ifEmpty { "custom-skill" }
        }

        fun isValidHttpsUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim()
            if (!trimmed.lowercase(Locale.ROOT).startsWith("https://")) return false
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val host = uri.host?.trim().orEmpty()
            if (host.isEmpty() || !host.contains('.')) return false
            if (PRIVATE_HOST_REGEX.matches(host)) return false
            return uri.scheme.equals("https", ignoreCase = true)
        }

        fun validateAndBuildFromJsonSteps(
            name: String,
            triggerPhrases: List<String>,
            rawSteps: List<JSONObject>,
            requiresConfirmation: Boolean = false,
            preferredId: String? = null,
            enabled: Boolean = true,
            createdAt: Long = System.currentTimeMillis()
        ): SkillValidationOutcome {
            val cleanName = HinglishConverter.toHinglish(name).trim().take(64)
            if (cleanName.length < 2) {
                return SkillValidationOutcome(false, error = "Skill name kam se kam 2 characters ka hona chahiye.")
            }

            val cleanTriggers = triggerPhrases
                .map { HinglishConverter.toHinglish(it).replace(Regex("\\s+"), " ").trim() }
                .filter { it.length >= 2 }
                .distinctBy { it.lowercase(Locale.ROOT) }
            if (cleanTriggers.isEmpty()) {
                return SkillValidationOutcome(false, error = "Kam se kam ek valid trigger phrase dena zaroori hai.")
            }

            if (rawSteps.isEmpty()) {
                return SkillValidationOutcome(false, error = "Skill me kam se kam 1 step hona chahiye.")
            }
            if (rawSteps.size > MAX_STEPS) {
                return SkillValidationOutcome(false, error = "Ek skill me maximum $MAX_STEPS steps allowed hain.")
            }

            val slug = sanitizeSlug(preferredId?.takeIf { it.isNotBlank() } ?: cleanName)
            if (!SLUG_REGEX.matches(slug)) {
                return SkillValidationOutcome(false, error = "Invalid skill id '$slug'.")
            }

            if (SensitiveActionGuard.isHardBlockedGoal(cleanName) ||
                cleanTriggers.any { SensitiveActionGuard.isHardBlockedGoal(it) }
            ) {
                return SkillValidationOutcome(
                    false,
                    error = "Security Guard: Banking, UPI PIN, OTP, CVV ya password wale skills blocked hain."
                )
            }

            val parsedSteps = ArrayList<SkillStep>(rawSteps.size)
            var forceConfirmExecution = requiresConfirmation
            var needsSaveConfirmation = false

            for ((idx, obj) in rawSteps.withIndex()) {
                val rawType = obj.optString("type").trim().uppercase(Locale.ROOT)
                val stepType = SkillStepType.values().firstOrNull { it.name == rawType }
                    ?: return SkillValidationOutcome(
                        false,
                        error = "Step ${idx + 1} ka type '$rawType' whitelist me nahi hai."
                    )

                val params = extractParamsMap(obj)
                val combinedText = params.values.joinToString(" ")
                if (SensitiveActionGuard.isHardBlockedGoal(combinedText) ||
                    SensitiveActionGuard.evaluate("skill_step", rawType, combinedText, guardEnabled = false).risk ==
                    SensitiveActionGuard.RiskLevel.ALWAYS_BLOCKED
                ) {
                    return SkillValidationOutcome(
                        false,
                        error = "Security Guard ne step ${idx + 1} block kiya (sensitive/banking/OTP/credential action)."
                    )
                }

                val step = SkillStep(stepType, params)
                when (stepType) {
                    SkillStepType.SPEAK -> {
                        if (step.text.isBlank()) {
                            return SkillValidationOutcome(false, error = "Step ${idx + 1} SPEAK text khali hai.")
                        }
                    }
                    SkillStepType.UPDATE_CONFIG -> {
                        val cfgRes = NovaConfig.validate(step.key, step.value)
                        if (!cfgRes.ok) {
                            return SkillValidationOutcome(false, error = "Step ${idx + 1}: ${cfgRes.error}")
                        }
                        if (cfgRes.isHighImpact) {
                            needsSaveConfirmation = true
                        }
                    }
                    SkillStepType.HTTP_GET_SUMMARY -> {
                        if (!isValidHttpsUrl(step.url)) {
                            return SkillValidationOutcome(
                                false,
                                error = "Step ${idx + 1}: HTTP_GET_SUMMARY me sirf valid public https:// URL allowed hai."
                            )
                        }
                        forceConfirmExecution = true
                        needsSaveConfirmation = true
                    }
                    SkillStepType.APP_ACTION -> {
                        val appAct = step.resolvedAppAction()
                            ?: return SkillValidationOutcome(
                                false,
                                error = "Step ${idx + 1}: APP_ACTION '${step.action}' whitelist me nahi hai."
                            )
                        if (appAct in setOf(SafeAppAction.OPEN_APP, SafeAppAction.YOUTUBE_SEARCH) && step.target.isBlank()) {
                            return SkillValidationOutcome(false, error = "Step ${idx + 1}: ${appAct.name} ke liye target chahiye.")
                        }
                        if (appAct == SafeAppAction.WHATSAPP_PREPARE_REPLY) {
                            val tLow = step.target.lowercase(Locale.ROOT)
                            if (tLow.contains("group") || tLow.contains("broadcast")) {
                                return SkillValidationOutcome(
                                    false,
                                    error = "WhatsApp group replies allowed nahi hain (sirf 1:1 ask-first)."
                                )
                            }
                            forceConfirmExecution = true
                            needsSaveConfirmation = true
                        }
                    }
                    SkillStepType.WAIT -> {
                        val rawSec = (params["seconds"] ?: params["waitSeconds"] ?: "").trim()
                        if (rawSec.isNotEmpty() && rawSec.toIntOrNull() == null) {
                            return SkillValidationOutcome(false, error = "Step ${idx + 1}: WAIT seconds number hona chahiye.")
                        }
                    }
                }

                // Normalize WAIT seconds into params so persisted JSON always stays clamped 1..30
                val finalStep = if (stepType == SkillStepType.WAIT) {
                    SkillStep.wait(step.seconds)
                } else if (stepType == SkillStepType.UPDATE_CONFIG) {
                    val v = NovaConfig.validate(step.key, step.value)
                    SkillStep.updateConfig(v.normalizedKey, v.normalizedValue)
                } else {
                    step
                }
                parsedSteps.add(finalStep)
            }

            val skill = DynamicSkill(
                id = slug,
                name = cleanName,
                triggerPhrases = cleanTriggers,
                steps = parsedSteps,
                enabled = enabled,
                requiresConfirmation = forceConfirmExecution,
                createdAt = createdAt
            )
            return SkillValidationOutcome(
                ok = true,
                skill = skill,
                requiresConfirmationOnSave = needsSaveConfirmation
            )
        }

        private fun extractParamsMap(obj: JSONObject): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            obj.optJSONObject("params")?.let { nested ->
                val it = nested.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = nested.opt(k)?.toString()?.trim().orEmpty()
                    if (k.isNotBlank() && v.isNotBlank()) out[k] = v
                }
            }
            val directKeys = listOf(
                "text", "message", "prompt", "query",
                "key", "configKey", "value", "configValue",
                "url", "action", "appAction", "target", "app", "contact",
                "seconds", "waitSeconds"
            )
            for (dk in directKeys) {
                if (obj.has(dk) && !out.containsKey(dk)) {
                    val v = obj.opt(dk)?.toString()?.trim().orEmpty()
                    if (v.isNotBlank()) out[dk] = v
                }
            }
            return out
        }

        fun serializeSkills(skills: List<DynamicSkill>): String {
            val arr = JSONArray()
            skills.forEach { s -> arr.put(skillToJson(s)) }
            return arr.toString(2)
        }

        fun deserializeSkills(rawJson: String): List<DynamicSkill> {
            val arr = JSONArray(rawJson)
            val out = ArrayList<DynamicSkill>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val parsed = skillFromJson(obj) ?: continue
                out.add(parsed)
            }
            return out
        }

        fun skillToJson(skill: DynamicSkill): JSONObject {
            val trigArr = JSONArray()
            skill.triggerPhrases.forEach { trigArr.put(it) }
            val stepsArr = JSONArray()
            skill.steps.forEach { stepsArr.put(stepToJson(it)) }
            return JSONObject()
                .put("id", skill.id)
                .put("name", skill.name)
                .put("triggerPhrases", trigArr)
                .put("steps", stepsArr)
                .put("enabled", skill.enabled)
                .put("requiresConfirmation", skill.requiresConfirmation)
                .put("createdAt", skill.createdAt)
        }

        fun stepToJson(step: SkillStep): JSONObject {
            val pObj = JSONObject()
            step.params.forEach { (k, v) -> pObj.put(k, v) }
            return JSONObject()
                .put("type", step.type.name)
                .put("params", pObj)
        }

        fun skillFromJson(obj: JSONObject): DynamicSkill? {
            val id = obj.optString("id").trim().ifBlank { null }
            val name = obj.optString("name").trim()
            val trigArr = obj.optJSONArray("triggerPhrases") ?: return null
            val triggers = (0 until trigArr.length()).map { trigArr.optString(it).trim() }.filter { it.isNotBlank() }
            val stepsArr = obj.optJSONArray("steps") ?: return null
            val stepObjs = (0 until stepsArr.length()).mapNotNull { stepsArr.optJSONObject(it) }
            val enabled = obj.optBoolean("enabled", true)
            val reqConf = obj.optBoolean("requiresConfirmation", false)
            val created = obj.optLong("createdAt", System.currentTimeMillis())

            val validation = validateAndBuildFromJsonSteps(
                name = name,
                triggerPhrases = triggers,
                rawSteps = stepObjs,
                requiresConfirmation = reqConf,
                preferredId = id,
                enabled = enabled,
                createdAt = created
            )
            return if (validation.ok) validation.skill else null
        }
    }
}
