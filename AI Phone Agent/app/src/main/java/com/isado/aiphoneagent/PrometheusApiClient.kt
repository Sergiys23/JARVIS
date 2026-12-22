package com.isado.aiphoneagent

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Minimal HTTPS client for the Prometheus backend.
 * The OpenAI API key must remain on the server.
 * The device token is user-provided and should be revocable/rotated.
 */
class PrometheusApiClient(
    private val baseUrl: String,
    private val deviceToken: String
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    fun respond(
        message: String,
        history: List<Pair<String, String>> = emptyList()
    ): String {
        require(message.isNotBlank()) { "Повідомлення порожнє" }
        require(message.length <= 6000) { "Повідомлення задовге" }
        require(baseUrl.startsWith("https://")) {
            "Для мережевого доступу потрібен HTTPS"
        }
        require(deviceToken.length >= 32) {
            "Токен пристрою не налаштований"
        }

        val historyJson = JSONArray()
        history.takeLast(12).forEach { (role, content) ->
            require(role == "user" || role == "assistant")
            historyJson.put(
                JSONObject()
                    .put("role", role)
                    .put("content", content.take(4000))
            )
        }

        val payload = JSONObject()
            .put("message", message)
            .put("history", historyJson)
            .toString()

        val request = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/v1/respond")
            .header("Authorization", "Bearer $deviceToken")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Помилка сервера: HTTP ${response.code}")
            }
            val json = JSONObject(body)
            return json.optString("text").ifBlank {
                "Сервер не повернув текстову відповідь."
            }
        }
    }
}
