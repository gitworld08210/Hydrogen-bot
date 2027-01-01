package com.hydrogen.agent.llm

import org.json.JSONObject
import java.net.URI

/** Where the model runs. Every provider speaks the OpenAI chat completions API. */
enum class Provider(
    val title: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val needsKey: Boolean,
) {
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-helium", true),
    OPENROUTER("OpenRouter (GPT, Claude, more)", "https://openrouter.ai/api/v1", "openai/gpt-6.1-terra", true),
    CUSTOM("My own server (Ollama, LM Studio)", "http://192.168.1.10:11434/v1", "", false),
    ;

    /**
     * The id the API wants. People type the name they see ("Gemini 3.8 Flash"), and Gemini ids are that
     * name in lower case with dashes ("gemini-3.8-flash").
     */
    fun modelId(typed: String): String = when (this) {
        GEMINI -> typed.trim().lowercase().removePrefix("models/").replace(Regex("[\\s_]+"), "-")
        else -> typed.trim()
    }

    /** Extra request fields for this provider. */
    fun extras(): JSONObject = when (this) {
        GEMINI -> JSONObject().put("reasoning_effort", "low")
        else -> JSONObject()
    }
}

object ServerAddress {
    /** HTTPS anywhere; plain HTTP only on this phone or the local network. Returns an error message or null. */
    fun problem(baseUrl: String): String? {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return "That isn't a web address."
        val host = uri.host ?: return "The address needs a host name."
        return when (uri.scheme?.lowercase()) {
            "https" -> null
            "http" -> if (isLocal(host)) null else "Use https. Plain http is only allowed on your own network."
            else -> "The address must start with https:// or http://."
        }
    }

    private fun isLocal(host: String): Boolean {
        if (host.equals("localhost", ignoreCase = true)) return true
        val parts = host.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        val (a, b) = parts
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }
}
