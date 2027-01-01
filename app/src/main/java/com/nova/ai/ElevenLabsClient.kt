package com.nova.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

object ElevenLabsClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun synthesizeToFile(
        context: Context,
        apiKey: String,
        voiceId: String,
        modelId: String,
        text: String
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        val cleanVoiceId = voiceId.trim()
        val cleanModelId = modelId.trim().ifEmpty { "eleven_multilingual_v2" }
        val cleanText = text.replace(Regex("[*#`_]"), "").replace(Regex("\\s+"), " ").trim()

        if (cleanKey.isBlank() || cleanVoiceId.isBlank()) {
            return@withContext Result.failure(IllegalStateException("ElevenLabs API key ya Voice ID missing hai."))
        }
        if (cleanText.isBlank()) {
            return@withContext Result.failure(IllegalStateException("Empty voice text."))
        }

        try {
            val encodedVoice = URLEncoder.encode(cleanVoiceId, "UTF-8")
            val url = "https://api.elevenlabs.io/v1/text-to-speech/$encodedVoice?output_format=mp3_44100_128"

            val voiceSettings = JSONObject()
                .put("stability", 0.5)
                .put("similarity_boost", 0.75)

            val payload = JSONObject()
                .put("text", cleanText)
                .put("model_id", cleanModelId)
                .put("voice_settings", voiceSettings)

            val request = Request.Builder()
                .url(url)
                .header("xi-api-key", cleanKey)
                .header("Accept", "audio/mpeg")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val rawErr = response.body?.string().orEmpty()
                    throw RuntimeException("ElevenLabs (${response.code}): ${extractError(rawErr)}")
                }
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (bytes.isEmpty()) {
                    throw RuntimeException("ElevenLabs returned empty audio.")
                }

                context.cacheDir
                    .listFiles { file -> file.name.startsWith("nova_el_") && file.name.endsWith(".mp3") }
                    ?.forEach { it.delete() }

                val outFile = File(context.cacheDir, "nova_el_${System.currentTimeMillis()}.mp3")
                outFile.writeBytes(bytes)
                Result.success(outFile)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun extractError(raw: String): String {
        return try {
            val obj = JSONObject(raw)
            when (val detail = obj.opt("detail")) {
                is JSONObject -> detail.optString("message").takeIf { it.isNotBlank() } ?: raw.take(180)
                is String -> detail.takeIf { it.isNotBlank() } ?: raw.take(180)
                else -> raw.take(180)
            }
        } catch (_: Exception) {
            raw.take(180)
        }
    }
}
