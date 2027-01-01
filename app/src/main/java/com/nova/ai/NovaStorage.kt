package com.nova.ai

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class AiProvider(val label: String, val defaultModel: String, val defaultBaseUrl: String) {
    GEMINI("Google Gemini", "gemini-2.5-flash", "https://generativelanguage.googleapis.com"),
    OPENAI("OpenAI", "gpt-4o-mini", "https://api.openai.com/v1"),
    CLAUDE("Anthropic Claude", "claude-3-5-sonnet-latest", "https://api.anthropic.com/v1"),
    GROK("xAI Grok", "grok-2-latest", "https://api.x.ai/v1"),
    CUSTOM("Custom OpenAI API", "gpt-4o-mini", "https://api.openai.com/v1")
}

data class ChatMessage(
    val id: Long = System.currentTimeMillis(),
    val role: String,
    val content: String
)

data class NovaConfig(
    val provider: AiProvider = AiProvider.GEMINI,
    val apiKey: String = "",
    val model: String = AiProvider.GEMINI.defaultModel,
    val customBaseUrl: String = AiProvider.CUSTOM.defaultBaseUrl,
    val assistantName: String = "NOVA",
    val personality: String = "Smart, concise, witty, and helpful",
    val voiceStyle: String = "Neutral",
    val speakerEnabled: Boolean = true
)

class NovaStorage(context: Context) {
    private val prefs = context.getSharedPreferences("nova_prefs", Context.MODE_PRIVATE)
    private val keyAlias = "nova_ai_aes_key"

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    private fun decrypt(encoded: String): String {
        if (encoded.isEmpty()) return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size <= 12) return ""
            val iv = combined.copyOfRange(0, 12)
            val encrypted = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    fun loadConfig(): NovaConfig {
        val providerName = prefs.getString("provider", AiProvider.GEMINI.name) ?: AiProvider.GEMINI.name
        val provider = runCatching { AiProvider.valueOf(providerName) }.getOrDefault(AiProvider.GEMINI)
        val encryptedKey = prefs.getString("key_${provider.name}", "") ?: ""
        return NovaConfig(
            provider = provider,
            apiKey = decrypt(encryptedKey),
            model = prefs.getString("model_${provider.name}", provider.defaultModel) ?: provider.defaultModel,
            customBaseUrl = prefs.getString("custom_base_url", AiProvider.CUSTOM.defaultBaseUrl) ?: AiProvider.CUSTOM.defaultBaseUrl,
            assistantName = prefs.getString("assistant_name", "NOVA") ?: "NOVA",
            personality = prefs.getString("personality", "Smart, concise, witty, and helpful") ?: "Smart, concise, witty, and helpful",
            voiceStyle = prefs.getString("voice_style", "Neutral") ?: "Neutral",
            speakerEnabled = prefs.getBoolean("speaker_enabled", true)
        )
    }

    fun saveConfig(config: NovaConfig) {
        prefs.edit()
            .putString("provider", config.provider.name)
            .putString("key_${config.provider.name}", encrypt(config.apiKey.trim()))
            .putString("model_${config.provider.name}", config.model.trim().ifEmpty { config.provider.defaultModel })
            .putString("custom_base_url", config.customBaseUrl.trim().ifEmpty { AiProvider.CUSTOM.defaultBaseUrl })
            .putString("assistant_name", config.assistantName.trim().ifEmpty { "NOVA" })
            .putString("personality", config.personality.trim().ifEmpty { "Smart, concise, witty, and helpful" })
            .putString("voice_style", config.voiceStyle)
            .putBoolean("speaker_enabled", config.speakerEnabled)
            .apply()
    }

    fun loadKeyForProvider(provider: AiProvider): String {
        val encryptedKey = prefs.getString("key_${provider.name}", "") ?: ""
        return decrypt(encryptedKey)
    }

    fun loadModelForProvider(provider: AiProvider): String {
        return prefs.getString("model_${provider.name}", provider.defaultModel) ?: provider.defaultModel
    }

    fun loadHistory(): List<ChatMessage> {
        val raw = prefs.getString("chat_history", "[]") ?: "[]"
        val list = mutableListOf<ChatMessage>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    ChatMessage(
                        id = obj.optLong("id", i.toLong()),
                        role = obj.optString("role", "user"),
                        content = obj.optString("content", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun saveHistory(messages: List<ChatMessage>) {
        val arr = JSONArray()
        messages.takeLast(50).forEach { msg ->
            arr.put(
                JSONObject().apply {
                    put("id", msg.id)
                    put("role", msg.role)
                    put("content", msg.content)
                }
            )
        }
        prefs.edit().putString("chat_history", arr.toString()).apply()
    }

    fun clearHistory() {
        prefs.edit().remove("chat_history").apply()
    }
}
