package com.xiangqi.app.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

object ClaudeClient {

    // Replace with your Anthropic API key to enable automatic explanations.
    // Leave as empty string to use clipboard/manual mode only.
    private const val API_KEY = ""

    private const val MODEL = "claude-haiku-4-5-20251001"
    private const val API_URL = "https://api.anthropic.com/v1/messages"

    val isConfigured: Boolean get() = API_KEY.isNotBlank()

    suspend fun explain(prompt: String): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("model", MODEL)
            put("max_tokens", 300)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
        }.toString()

        val conn = java.net.URL(API_URL).openConnection() as java.net.HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("x-api-key", API_KEY)
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            conn.setRequestProperty("content-type", "application/json")
            conn.connectTimeout = 10_000
            conn.readTimeout = 30_000
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val responseCode = conn.responseCode
            val stream = if (responseCode in 200..299) conn.inputStream else conn.errorStream
            val response = stream.bufferedReader(Charsets.UTF_8).readText()

            if (responseCode !in 200..299) {
                throw RuntimeException("API error $responseCode: $response")
            }

            // Parse: {"content":[{"type":"text","text":"..."}], ...}
            JSONObject(response)
                .getJSONArray("content")
                .getJSONObject(0)
                .getString("text")
                .trim()
        } finally {
            conn.disconnect()
        }
    }
}
