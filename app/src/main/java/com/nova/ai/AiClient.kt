package com.nova.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object AiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun sendMessage(
        config: NovaConfig,
        history: List<ChatMessage>,
        userPrompt: String
    ): Result<String> = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("API key missing. Tap Settings (top-right) to add your ${config.provider.label} key.")
            )
        }

        val systemPrompt = buildString {
            append("You are ${config.assistantName}, a minimalist, voice-first Android AI assistant. ")
            append("Personality: ${config.personality}. ")
            append("Voice persona: ${config.voiceStyle}. ")
            append("Keep responses clear, natural for voice output, and concise unless asked for depth.")
        }

        val recentHistory = history.takeLast(12)

        try {
            val reply = when (config.provider) {
                AiProvider.GEMINI -> callGemini(config, systemPrompt, recentHistory, userPrompt)
                AiProvider.CLAUDE -> callClaude(config, systemPrompt, recentHistory, userPrompt)
                AiProvider.OPENAI -> callOpenAiCompatible(
                    baseUrl = AiProvider.OPENAI.defaultBaseUrl,
                    config = config,
                    systemPrompt = systemPrompt,
                    history = recentHistory,
                    userPrompt = userPrompt
                )
                AiProvider.GROK -> callOpenAiCompatible(
                    baseUrl = AiProvider.GROK.defaultBaseUrl,
                    config = config,
                    systemPrompt = systemPrompt,
                    history = recentHistory,
                    userPrompt = userPrompt
                )
                AiProvider.CUSTOM -> callOpenAiCompatible(
                    baseUrl = config.customBaseUrl.trimEnd('/'),
                    config = config,
                    systemPrompt = systemPrompt,
                    history = recentHistory,
                    userPrompt = userPrompt
                )
            }
            Result.success(reply.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun callGemini(
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.ifBlank { AiProvider.GEMINI.defaultModel }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${config.apiKey}"

        val contents = JSONArray()
        history.forEach { msg ->
            contents.put(
                JSONObject().apply {
                    put("role", if (msg.role == "assistant") "model" else "user")
                    put("parts", JSONArray().put(JSONObject().put("text", msg.content)))
                }
            )
        }
        contents.put(
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
            }
        )

        val bodyJson = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
            put("contents", contents)
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw RuntimeException("Gemini API error (${response.code}): ${extractError(raw)}")
            }
            val json = JSONObject(raw)
            val candidates = json.optJSONArray("candidates")
                ?: throw RuntimeException("No response from Gemini.")
            val parts = candidates.getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
            return parts.getJSONObject(0).getString("text")
        }
    }

    private fun callClaude(
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.ifBlank { AiProvider.CLAUDE.defaultModel }
        val messages = JSONArray()
        history.forEach { msg ->
            messages.put(
                JSONObject().apply {
                    put("role", if (msg.role == "assistant") "assistant" else "user")
                    put("content", msg.content)
                }
            )
        }
        messages.put(
            JSONObject().apply {
                put("role", "user")
                put("content", userPrompt)
            }
        )

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("max_tokens", 1024)
            put("system", systemPrompt)
            put("messages", messages)
        }

        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", config.apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw RuntimeException("Claude API error (${response.code}): ${extractError(raw)}")
            }
            val contentArray = JSONObject(raw).getJSONArray("content")
            return contentArray.getJSONObject(0).getString("text")
        }
    }

    private fun callOpenAiCompatible(
        baseUrl: String,
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.ifBlank { config.provider.defaultModel }
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            history.forEach { msg ->
                put(
                    JSONObject()
                        .put("role", if (msg.role == "assistant") "assistant" else "user")
                        .put("content", msg.content)
                )
            }
            put(JSONObject().put("role", "user").put("content", userPrompt))
        }

        val bodyJson = JSONObject().apply {
            put("model", model)
            put("messages", messages)
        }

        val endpoint = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer ${config.apiKey}")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw RuntimeException("${config.provider.label} error (${response.code}): ${extractError(raw)}")
            }
            val choices = JSONObject(raw).getJSONArray("choices")
            return choices.getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    private fun extractError(raw: String): String {
        return try {
            val obj = JSONObject(raw)
            obj.optJSONObject("error")?.optString("message")
                ?.takeIf { it.isNotBlank() }
                ?: raw.take(180)
        } catch (_: Exception) {
            raw.take(180)
        }
    }
}
