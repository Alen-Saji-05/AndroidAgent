package com.group17.agent

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Talks to the PC agent (executor/server.py) through `adb reverse`, so the
 * phone's own localhost:8765 is tunnelled to the PC. Nothing goes over the
 * Wi-Fi network directly. Blocking calls: run off the main thread.
 */
class AgentClient(private val base: String = "http://127.0.0.1:8765") {

    class AgentException(msg: String) : Exception(msg)

    fun health(): Boolean = try {
        request("GET", "/health").optBoolean("ok")
    } catch (e: Exception) {
        false
    }

    /** Submit a command. Returns the task id. */
    fun submit(goal: String): Int {
        val body = JSONObject().put("goal", goal).toString()
        return request("POST", "/task", body).getInt("id")
    }

    fun status(): JSONObject = request("GET", "/status")

    private fun request(method: String, path: String, body: String? = null): JSONObject {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 3000
            conn.readTimeout = 5000
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: "{}"
            val json = JSONObject(text)
            if (code !in 200..299) {
                throw AgentException(json.optString("error", "HTTP $code"))
            }
            return json
        } finally {
            conn.disconnect()
        }
    }
}
