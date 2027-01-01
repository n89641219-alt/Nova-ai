package com.nova.ai

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

class NovaVoiceManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onListeningChanged: (Boolean) -> Unit,
    private val onSpeakingChanged: (Boolean) -> Unit,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit,
    private val onStatusMessage: (String) -> Unit,
    private val shouldAutoRestartLive: () -> Boolean
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ttsEngine: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var ttsSynthJob: Job? = null

    private var isListening = false
    private var isSpeaking = false
    private var speakGeneration = 0
    private var retryCount = 0

    init {
        val tts = TextToSpeech(context) { status ->
            ttsReady = (status == TextToSpeech.SUCCESS)
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                mainHandler.post {
                    if (utteranceId == "nova_$speakGeneration") {
                        isSpeaking = true
                        onSpeakingChanged(true)
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                mainHandler.post {
                    if (utteranceId == "nova_$speakGeneration") finishSpeaking(speakGeneration)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                mainHandler.post {
                    if (utteranceId == "nova_$speakGeneration") finishSpeaking(speakGeneration)
                }
            }
        })
        ttsEngine = tts
    }

    fun speakReply(config: NovaConfig, text: String) {
        stopSpeakingAndPending()
        val gen = speakGeneration
        val cleaned = text.replace(Regex("[*#`_]"), "").replace(Regex("\\s+"), " ").trim()
        if (!config.speakerEnabled || cleaned.isEmpty()) {
            if (shouldAutoRestartLive()) scheduleListen(480L)
            return
        }

        if (config.voiceEngine == VoiceEngine.ELEVENLABS) {
            if (config.elevenLabsApiKey.isBlank() || config.elevenLabsVoiceId.isBlank()) {
                onStatusMessage("ElevenLabs key/Voice ID missing — using Android TTS.")
                speakWithSystemTts(config.voiceStyle, cleaned, gen)
                return
            }
            isSpeaking = true
            onSpeakingChanged(true)
            ttsSynthJob = scope.launch {
                val res = ElevenLabsClient.synthesizeToFile(
                    context = context,
                    apiKey = config.elevenLabsApiKey,
                    voiceId = config.elevenLabsVoiceId,
                    modelId = config.elevenLabsModelId,
                    text = cleaned
                )
                if (gen != speakGeneration) return@launch
                res.onSuccess { file ->
                    playAudioFile(file, gen) { errMsg ->
                        onStatusMessage(errMsg)
                        speakWithSystemTts(config.voiceStyle, cleaned, gen)
                    }
                }.onFailure { err ->
                    if (err is CancellationException || gen != speakGeneration) return@onFailure
                    onStatusMessage("ElevenLabs fallback: ${err.message?.take(70) ?: "failed"}")
                    speakWithSystemTts(config.voiceStyle, cleaned, gen)
                }
            }
        } else {
            speakWithSystemTts(config.voiceStyle, cleaned, gen)
        }
    }

    private fun playAudioFile(file: File, gen: Int, onFail: (String) -> Unit) {
        mainHandler.post {
            if (gen != speakGeneration) return@post
            releaseMediaPlayer()
            val player = MediaPlayer()
            mediaPlayer = player
            try {
                player.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                player.setDataSource(file.absolutePath)
                player.setOnPreparedListener { mp ->
                    if (gen != speakGeneration) {
                        releaseMediaPlayer()
                        return@setOnPreparedListener
                    }
                    isSpeaking = true
                    onSpeakingChanged(true)
                    mp.start()
                }
                player.setOnCompletionListener {
                    releaseMediaPlayer()
                    finishSpeaking(gen)
                }
                player.setOnErrorListener { _, what, extra ->
                    releaseMediaPlayer()
                    if (gen == speakGeneration) onFail("Audio error ($what/$extra) — using Android TTS.")
                    true
                }
                player.prepareAsync()
            } catch (_: Exception) {
                releaseMediaPlayer()
                if (gen == speakGeneration) onFail("Playback failed — using Android TTS.")
            }
        }
    }

    private fun speakWithSystemTts(voiceStyle: String, cleaned: String, gen: Int) {
        mainHandler.post {
            if (gen != speakGeneration) return@post
            val tts = ttsEngine
            if (!ttsReady || tts == null) {
                finishSpeaking(gen)
                return@post
            }
            tts.language = Locale.getDefault()
            tts.setPitch(when (voiceStyle) { "Male" -> 0.85f; "Female" -> 1.15f; else -> 1.0f })
            tts.setSpeechRate(1.03f)
            isSpeaking = true
            onSpeakingChanged(true)
            val status = tts.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "nova_$gen")
            if (status == TextToSpeech.ERROR) finishSpeaking(gen)
        }
    }

    private fun finishSpeaking(gen: Int) {
        if (gen != speakGeneration) return
        isSpeaking = false
        onSpeakingChanged(false)
        if (shouldAutoRestartLive() && !isListening) scheduleListen(550L)
    }

    fun toggleListening() {
        if (isListening) stopListeningOnly() else interruptAndListen(resetRetries = true)
    }

    fun interruptAndListen(resetRetries: Boolean = true) {
        stopSpeakingAndPending()
        if (resetRetries) retryCount = 0
        val hadRecognizer = speechRecognizer != null
        destroyRecognizer()
        mainHandler.postDelayed({ beginRecognizerSession() }, if (hadRecognizer) 240L else 120L)
    }

    fun scheduleListen(delayMs: Long) {
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.postDelayed({
            if (!isListening && !isSpeaking) interruptAndListen(resetRetries = true)
        }, delayMs)
    }

    private fun beginRecognizerSession() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatusMessage("Speech recognition unavailable on this device.")
            return
        }
        try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    retryCount = 0
                    onListeningChanged(true)
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListening = false
                    onListeningChanged(false)
                }
                override fun onError(error: Int) {
                    isListening = false
                    onListeningChanged(false)
                    handleRecognizerError(error)
                }
                override fun onResults(results: Bundle?) {
                    isListening = false
                    onListeningChanged(false)
                    val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (spoken.isNotBlank()) onFinalText(spoken)
                    else if (shouldAutoRestartLive()) scheduleListen(600L)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) onPartialText(partial)
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            speechRecognizer = recognizer
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }
            recognizer.startListening(intent)
        } catch (e: Exception) {
            destroyRecognizer()
            onStatusMessage("Mic error: ${e.message ?: "failed"}")
        }
    }

    private fun handleRecognizerError(error: Int) {
        val transient = error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == 11
        when {
            error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                if (shouldAutoRestartLive()) scheduleListen(650L)
            }
            transient && retryCount < 2 -> {
                retryCount++
                onStatusMessage("Reconnecting mic ($error)...")
                mainHandler.postDelayed({ destroyRecognizer() }, 80L)
                mainHandler.postDelayed({
                    if (!isListening && !isSpeaking) beginRecognizerSession()
                }, 850L)
            }
            error == 11 -> onStatusMessage("Speech service disconnected (11). Check Google Speech app/internet.")
            error == SpeechRecognizer.ERROR_CLIENT -> onStatusMessage("Mic reset needed (5). Tap mic again.")
            error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> onStatusMessage("Mic busy (8). Wait a moment and retry.")
            else -> onStatusMessage("Voice error ($error). Try again.")
        }
    }

    fun stopListeningOnly() {
        mainHandler.removeCallbacksAndMessages(null)
        destroyRecognizer()
    }

    fun stopSpeakingAndPending() {
        speakGeneration++
        mainHandler.removeCallbacksAndMessages(null)
        ttsSynthJob?.cancel()
        ttsSynthJob = null
        releaseMediaPlayer()
        ttsEngine?.stop()
        isSpeaking = false
        onSpeakingChanged(false)
    }

    fun stopAll() {
        stopSpeakingAndPending()
        destroyRecognizer()
    }

    fun release() {
        stopAll()
        ttsEngine?.shutdown()
        ttsEngine = null
    }

    private fun releaseMediaPlayer() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {}
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {}
        mediaPlayer = null
    }

    private fun destroyRecognizer() {
        try { speechRecognizer?.cancel() } catch (_: Exception) {}
        try { speechRecognizer?.destroy() } catch (_: Exception) {}
        speechRecognizer = null
        isListening = false
        onListeningChanged(false)
    }
}
