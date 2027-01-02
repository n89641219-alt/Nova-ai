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
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun sendMessage(
        config: NovaConfig,
        history: List<ChatMessage>,
        userPrompt: String
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleanKey = config.apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("API key missing. Settings khol ke ${config.provider.label} key daalo.")
            )
        }

        val systemPrompt = buildString {
            append("You are ${config.assistantName}, a minimalist, voice-first Android AI assistant. ")
            append("Personality: ${config.personality}. ")
            append("Voice persona: ${config.voiceStyle}. ")
            append("\n\n" + NovaAgentEngine.agentSystemPrompt())                
            append("Keep responses natural, clear for voice output, and concise unless asked for detail.")
        }

        val cleanHistory = history
            .filter { it.content.isNotBlank() && !it.content.startsWith("Error:") }
            .takeLast(12)

        try {
            val reply = when (config.provider) {
                AiProvider.GEMINI -> callGemini(cleanKey, config, systemPrompt, cleanHistory, userPrompt)
                AiProvider.CLAUDE -> callClaude(cleanKey, config, systemPrompt, cleanHistory, userPrompt)
                AiProvider.OPENAI -> callOpenAiCompatible(AiProvider.OPENAI.defaultBaseUrl, cleanKey, config, systemPrompt, cleanHistory, userPrompt)
                AiProvider.GROK -> callOpenAiCompatible(AiProvider.GROK.defaultBaseUrl, cleanKey, config, systemPrompt, cleanHistory, userPrompt)
                AiProvider.INFERWAY, AiProvider.CUSTOM -> {
                    val base = normalizeBaseUrl(config.customBaseUrl)
                    if (!base.startsWith("http://") && !base.startsWith("https://")) {
                        throw IllegalStateException("${config.provider.label} Base URL missing hai. Settings mein https://... URL daalo.")
                    }
                    if (config.model.isBlank()) {
                        throw IllegalStateException("Model ID missing hai. Settings mein Fetch Models dabao ya Model ID likho.")
                    }
                    callOpenAiCompatible(base, cleanKey, config, systemPrompt, cleanHistory, userPrompt)
                }
            }
            Result.success(reply.trim())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchAvailableModels(
        baseUrl: String,
        apiKey: String
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        val cleanBase = normalizeBaseUrl(baseUrl)
        val cleanKey = apiKey.trim()
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext Result.failure(IllegalStateException("Pehle valid Base URL (https://...) daalo."))
        }
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Pehle API key daalo."))
        }

        try {
            val request = Request.Builder()
                .url("$cleanBase/models")
                .header("Authorization", "Bearer $cleanKey")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw RuntimeException("Models fetch failed (${response.code}): ${extractError(raw)}")
                }
                val data = JSONObject(raw).optJSONArray("data")
                    ?: throw RuntimeException("No 'data' model list returned by endpoint.")
                val ids = mutableListOf<String>()
                for (i in 0 until data.length()) {
                    val id = data.optJSONObject(i)?.optString("id").orEmpty()
                    if (id.isNotBlank()) ids.add(id)
                }
                if (ids.isEmpty()) throw RuntimeException("Endpoint returned 0 models.")
                Result.success(ids.distinct().sorted())
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun normalizeBaseUrl(raw: String): String {
        return raw.trim()
            .trimEnd('/')
            .removeSuffix("/chat/completions")
            .removeSuffix("/models")
            .trimEnd('/')
    }

    private fun callGemini(
        apiKey: String,
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.trim().removePrefix("models/").ifBlank { "gemini-3.5-flash-lite" }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

        val validTurns = mutableListOf<Pair<String, String>>()
        for (msg in history) {
            val role = if (msg.role == "assistant") "model" else "user"
            if (validTurns.isEmpty() && role == "model") continue
            if (validTurns.isNotEmpty() && validTurns.last().first == role) {
                validTurns[validTurns.lastIndex] = role to (validTurns.last().second + "\n" + msg.content)
            } else {
                validTurns.add(role to msg.content)
            }
        }
        if (validTurns.isNotEmpty() && validTurns.last().first == "user") {
            validTurns.removeAt(validTurns.lastIndex)
        }

        val contents = JSONArray()
        validTurns.forEach { (role, text) ->
            contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        contents.put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userPrompt))))

        val bodyJson = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
            .put("contents", contents)

        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw RuntimeException("Gemini API (${response.code}): ${extractError(raw)}")
            val candidates = JSONObject(raw).optJSONArray("candidates") ?: throw RuntimeException("Empty candidates.")
            if (candidates.length() == 0) throw RuntimeException("0 candidates returned.")
            val candidate = candidates.getJSONObject(0)
            val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
            val answer = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.getJSONObject(i)
                        if (part.optBoolean("thought", false)) continue
                        val text = part.optString("text", "")
                        if (text.isNotBlank()) {
                            if (isNotEmpty()) append("\n")
                            append(text)
                        }
                    }
                }
            }
            if (answer.isBlank()) throw RuntimeException("No text reply (finishReason: ${candidate.optString("finishReason", "UNKNOWN")})")
            return answer
        }
    }

    private fun callClaude(
        apiKey: String,
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.trim().ifBlank { AiProvider.CLAUDE.defaultModel }
        val messages = JSONArray()
        history.forEach { msg ->
            messages.put(JSONObject().put("role", if (msg.role == "assistant") "assistant" else "user").put("content", msg.content))
        }
        messages.put(JSONObject().put("role", "user").put("content", userPrompt))

        val bodyJson = JSONObject()
            .put("model", model)
            .put("max_tokens", 1024)
            .put("system", systemPrompt)
            .put("messages", messages)

        val request = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw RuntimeException("Claude (${response.code}): ${extractError(raw)}")
            return JSONObject(raw).getJSONArray("content").getJSONObject(0).getString("text")
        }
    }

    private fun callOpenAiCompatible(
        baseUrl: String,
        apiKey: String,
        config: NovaConfig,
        systemPrompt: String,
        history: List<ChatMessage>,
        userPrompt: String
    ): String {
        val model = config.model.trim().ifBlank { config.provider.defaultModel }
        val messages = JSONArray().apply {
            put(JSONObject().put("role", "system").put("content", systemPrompt))
            history.forEach { msg ->
                put(JSONObject().put("role", if (msg.role == "assistant") "assistant" else "user").put("content", msg.content))
            }
            put(JSONObject().put("role", "user").put("content", userPrompt))
        }

        val bodyJson = JSONObject().put("model", model).put("messages", messages)
        val request = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw RuntimeException("${config.provider.label} (${response.code}): ${extractError(raw)}")
            return JSONObject(raw).getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
        }
    }

    private fun extractError(raw: String): String {
        return try {
            val obj = JSONObject(raw)
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
                ?: raw.take(200)
        } catch (_: Exception) {
            raw.take(200)
        }
    }
}
