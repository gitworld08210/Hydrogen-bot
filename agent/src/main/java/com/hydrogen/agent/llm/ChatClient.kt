package com.hydrogen.agent.llm

import com.hydrogen.agent.core.Model
import com.hydrogen.agent.core.ModelReply
import com.hydrogen.agent.core.ToolCall
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ModelError(message: String) : Exception(message)

/** OpenAI-compatible chat completions with tool calls. */
class ChatClient(
    baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val extras: JSONObject = JSONObject(),
    private val retryDelayMillis: Long = 2000,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false)
        .build(),
) : Model {
    private val url = baseUrl.trim().trimEnd('/') + "/chat/completions"

    override suspend fun complete(messages: JSONArray, tools: JSONArray): ModelReply {
        val body = JSONObject().put("model", model).put("messages", messages).put("tools", tools)
        extras.keys().forEach { body.put(it, extras.get(it)) }
        val request = Request.Builder()
            .url(url)
            .header("X-Title", "Hydrogen Agent")
            .apply { if (apiKey.isNotBlank()) header("Authorization", "Bearer ${apiKey.trim()}") }
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        var attempt = 0
        while (true) {
            attempt++
            val (code, text) = try {
                send(request)
            } catch (e: IOException) {
                if (attempt >= ATTEMPTS) throw ModelError("Can't reach the model server: ${e.message}")
                delay(retryDelayMillis * attempt)
                continue
            }
            if (code in 200..299) return parse(text)
            if (code !in RETRYABLE || attempt >= ATTEMPTS) {
                val message = errorText(text)
                throw ModelError("Model error $code: $message${hint(code, message)}")
            }
            // Rate limits need longer to clear than a busy server.
            delay(retryDelayMillis * attempt * if (code == 429) 5 else 1)
        }
    }

    private suspend fun send(request: Request): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { it.code to (it.body?.string().orEmpty()) }
                    continuation.resume(result)
                } catch (e: IOException) {
                    continuation.resumeWithException(e)
                }
            }
        })
    }

    private fun parse(text: String): ModelReply {
        val message = try {
            JSONObject(text).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        } catch (e: JSONException) {
            throw ModelError("The model sent a reply I can't read.")
        }
        // Send back only what chat completions accepts, but keep tool calls untouched:
        // Gemini rejects the next turn without the thought_signature inside them.
        val echo = JSONObject().put("role", "assistant").put("content", message.opt("content") ?: JSONObject.NULL)
        for (key in listOf("tool_calls", "reasoning_details", "extra_content")) {
            if (message.has(key) && !message.isNull(key)) echo.put(key, message.get(key))
        }
        val calls = message.optJSONArray("tool_calls")
        val toolCalls = (0 until (calls?.length() ?: 0)).map { i ->
            val call = calls!!.getJSONObject(i)
            if (call.optString("id").isEmpty()) call.put("id", "call_$i")
            val function = call.getJSONObject("function")
            ToolCall(call.getString("id"), function.getString("name"), function.optString("arguments"))
        }
        val content = if (message.isNull("content")) "" else message.optString("content")
        return ModelReply(echo, content, toolCalls)
    }

    /** What to fix for the two usual setup mistakes. */
    private fun hint(code: Int, message: String): String = when {
        code == 401 || message.contains("API key", ignoreCase = true) -> "\nCheck the API key under the Model button."
        code in listOf(400, 404) && message.contains("model", ignoreCase = true) ->
            "\nCheck the model name under the Model button."
        else -> ""
    }

    private fun errorText(body: String): String {
        val message = runCatching {
            val json = if (body.trimStart().startsWith("[")) JSONArray(body).getJSONObject(0) else JSONObject(body)
            json.getJSONObject("error").getString("message")
        }.getOrDefault(body)
        val safe = if (apiKey.isNotBlank()) message.replace(apiKey.trim(), "***") else message
        return safe.take(300)
    }

    private companion object {
        const val ATTEMPTS = 3
        val RETRYABLE = setOf(408, 429, 500, 502, 503, 504)
    }
}
