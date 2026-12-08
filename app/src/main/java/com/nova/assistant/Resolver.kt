package com.nova.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import kotlin.concurrent.thread

/**
 * Intent-Safe Command Resolver (Nova v15.0 Ultra):
 *   1) Clear local match -> executes immediately offline (zero latency, zero network).
 *   2) Online + AI chain (Primary -> Secondary -> Tertiary) -> AI tool selection & conversational intelligence.
 *   3) Offline or no API key -> routes to OfflineModelManager (Vault FTS5, Memory, Formulas, Extractive Summarizer, or Local llama-server)
 *      or asks a polite clarification question (NEVER randomly opens Google or YouTube!).
 */
object Resolver {

    fun resolve(
        context: Context,
        index: AppIndex,
        parser: CommandParser,
        rawText: String,
        done: (Command) -> Unit
    ) {
        val cleanText = HinglishConverter.toHinglish(rawText)
        val local = parser.parse(cleanText)

        if (!needsAi(local)) {
            done(local)
            return
        }

        val chain = AiRouter.resolveProviderChain(context, AiTaskType.GENERAL_CHAT)
        val online = PhoneInfoHelper.isOnline(context)

        if (chain.isNotEmpty() && online) {
            val apps = index.apps
            val customUrl = Prefs.customAiBaseUrl(context)
            val main = Handler(Looper.getMainLooper())
            thread {
                var aiCmd: Command? = null
                for (provider in chain) {
                    val key = Prefs.aiKey(context, provider)
                    val model = AiRouter.resolveModelForTask(provider, Prefs.aiModel(context, provider), AiTaskType.GENERAL_CHAT)
                    aiCmd = try {
                        GeminiClient.interpret(key, model, cleanText, apps, provider, customUrl)
                    } catch (_: Exception) {
                        null
                    }
                    if (aiCmd != null && usable(aiCmd)) break
                }
                main.post {
                    when {
                        aiCmd != null && usable(aiCmd) -> done(aiCmd)
                        else -> done(Command(Kind.CHAT, query = cleanText, heard = cleanText))
                    }
                }
            }
            return
        }

        if (!online) {
            done(Command(Kind.OFFLINE_LLM, query = cleanText, heard = cleanText))
            return
        }

        // Online without API key: still check OfflineModelManager / clarification without hijacking browser
        val clarify = Command(
            kind = Kind.CLARIFY,
            query = cleanText,
            heard = cleanText,
            body = "Mujhe '$cleanText' ka exact intent clear nahi hua. Kya aap koi app kholna, web search karna, ya AI se sawal puchhna chahte ho? (AI chat ke liye Settings -> AI Model me Gemini, OpenAI, Groq, Claude, Grok, ya OpenRouter key save karein.)"
        )
        done(clarify)
    }

    private fun needsAi(c: Command): Boolean = when (c.kind) {
        Kind.UNKNOWN -> true
        Kind.OPEN -> c.app == null
        Kind.CALL -> c.contact.isBlank()
        Kind.MESSAGE -> c.contact.isBlank() || c.body.isBlank()
        Kind.REPLY -> c.body.isBlank()
        else -> false
    }

    private fun usable(c: Command): Boolean = when (c.kind) {
        Kind.UNKNOWN -> false
        Kind.OPEN -> c.app != null
        Kind.CALL -> c.contact.isNotBlank()
        Kind.MESSAGE -> c.contact.isNotBlank() && c.body.isNotBlank()
        Kind.REPLY -> c.body.isNotBlank()
        Kind.AGENT -> c.body.isNotBlank()
        else -> true
    }
}
