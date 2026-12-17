package com.group17.agent.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/*
 * Model clients. Both return the model's JSON answer as a JSONObject. Blocking:
 * call from the agent's worker thread, never the main thread.
 *
 * Screen text reaches these prompts; it is wrapped as data by the callers (D16),
 * and nothing a model returns can clear the confirmation gate (D15).
 */

fun interface LlmClient {
    fun chatJson(system: String, user: String): JSONObject
}

class LlmException(msg: String, val httpCode: Int? = null, cause: Throwable? = null) :
    Exception(msg, cause)

/**
 * Which failures are worth another try: dropped connections, rate limits (429)
 * and server-side trouble (5xx, e.g. Gemini's "high demand" 503). A bad key
 * (401/403) or a malformed request (400) will fail the same way again, so those
 * fail at once.
 */
internal fun isRetryable(e: Exception) =
    e !is LlmException || e.httpCode == 429 || (e.httpCode != null && e.httpCode >= 500)

/** Waits before attempts 2 and 3. A busy model usually recovers within seconds. */
internal val RETRY_BACKOFF_MS = longArrayOf(1_500, 4_000)

private fun postJson(url: String, headers: Map<String, String>, body: JSONObject,
                     timeoutMs: Int): JSONObject {
    var last: Exception? = null
    for (attempt in 0..RETRY_BACKOFF_MS.size) {
        if (attempt > 0) Thread.sleep(RETRY_BACKOFF_MS[attempt - 1])
        try {
            return postOnce(url, headers, body, timeoutMs)
        } catch (e: Exception) {
            last = e
            if (!isRetryable(e)) throw e
        }
    }
    throw last as? LlmException ?: LlmException("request failed: ${last?.message}", cause = last)
}

private fun postOnce(url: String, headers: Map<String, String>, body: JSONObject,
                     timeoutMs: Int): JSONObject {
    run {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw LlmException("HTTP $code: ${text.take(200)}", code)
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }
}

/** Groq, OpenAI-compatible. Fast (~1s), so it serves the per-step grounder and verifier. */
class GroqClient(private val apiKey: String,
                 private val model: String = "openai/gpt-oss-120b") : LlmClient {
    override fun chatJson(system: String, user: String): JSONObject {
        if (apiKey.isBlank()) throw LlmException("Groq API key not set")
        val body = JSONObject()
            .put("model", model)
            .put("temperature", 0.1)
            .put("response_format", JSONObject().put("type", "json_object"))
            .put("messages", JSONArray()
                .put(JSONObject().put("role", "system").put("content", system))
                .put(JSONObject().put("role", "user").put("content", user)))
        val resp = postJson("https://api.groq.com/openai/v1/chat/completions",
            mapOf("Authorization" to "Bearer $apiKey",
                  // Groq's edge rejects requests with no User-Agent (403 / 1010).
                  "User-Agent" to "android-agent/0.2"), body, 40_000)
        val content = resp.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
        return JSONObject(content)
    }
}

/** Gemini REST (no SDK), JSON mode. Used by the planner (D17). */
class GeminiClient(private val apiKey: String,
                   private val model: String = "gemini-flash-lite-latest") : LlmClient {
    override fun chatJson(system: String, user: String): JSONObject {
        if (apiKey.isBlank()) throw LlmException("Gemini API key not set")
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts",
                JSONArray().put(JSONObject().put("text", system))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text", user)))))
            .put("generationConfig", JSONObject()
                .put("responseMimeType", "application/json").put("temperature", 0.2))
        val resp = postJson(
            "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent",
            mapOf("x-goog-api-key" to apiKey), body, 60_000)
        val text = resp.getJSONArray("candidates").getJSONObject(0)
            .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getString("text")
        return JSONObject(text)
    }
}
