package com.nova.ai

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class NovaVoiceInteractionService : VoiceInteractionService()

class NovaVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return NovaVoiceInteractionSession(this)
    }
}

class NovaRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        try {
            listener.error(SpeechRecognizer.ERROR_CLIENT)
        } catch (_: Exception) {
        }
    }

    override fun onCancel(listener: Callback) {}

    override fun onStopListening(listener: Callback) {}
}

class NovaVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {

    private val handler = Handler(Looper.getMainLooper())
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var storage: NovaStorage
    private var voiceManager: NovaVoiceManager? = null
    private var recognizer: SpeechRecognizer? = null
    private var pendingOverlayAction: PendingAgentAction? = null
    private var keepSpeechOnHide: Boolean = false

    private var currentTitle: String = "NOVA"
    private var currentStatus: String = "Listening..."
    private var currentBody: String = "Bolo, kya karna hai?"

    private var titleView: TextView? = null
    private var statusView: TextView? = null
    private var bodyView: TextView? = null
    private var actionRow: LinearLayout? = null

    private val startListenRunnable = Runnable {
        startListeningOnce()
    }

    override fun onCreate() {
        super.onCreate()
        storage = NovaStorage(context)
        voiceManager = NovaVoiceManager(
            context = context,
            scope = sessionScope,
            onListeningChanged = {},
            onSpeakingChanged = {},
            onPartialText = {},
            onFinalText = {},
            onStatusMessage = {},
            shouldAutoRestartLive = { false }
        )
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        NovaWakeWordService.setAppUsingMic(true)
        keepSpeechOnHide = false
        pendingOverlayAction = null
        actionRow?.visibility = View.GONE

        currentTitle = currentAssistantName()
        if (NovaAgentState.killSwitchActive) {
            updateOverlay("Blocked", "Kill Switch is ON.")
            return
        }
        if (!hasMicPermission()) {
            updateOverlay("Mic Needed", "NOVA AI app kholkar mic permission allow karo.")
            return
        }

        updateOverlay("Listening...", "Bolo, kya karna hai?")
        handler.removeCallbacks(startListenRunnable)
        handler.postDelayed(startListenRunnable, 200L)
    }

    override fun onHide() {
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        if (!keepSpeechOnHide) {
            voiceManager?.stopSpeakingAndPending()
        }
        pendingOverlayAction = null
        NovaWakeWordService.setAppUsingMic(false)
        super.onHide()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        try {
            voiceManager?.release()
        } catch (_: Exception) {
        }
        sessionScope.cancel()
        NovaWakeWordService.setAppUsingMic(false)
        super.onDestroy()
    }

    override fun onCreateContentView(): View {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.parseColor("#55000000"))
            setOnClickListener {
                keepSpeechOnHide = false
                hide()
            }
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111622", "#3B82F6", 24)
            setPadding(dp(18), dp(14), dp(18), dp(14))
            isClickable = true
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val tvTitle = TextView(context).apply {
            text = currentTitle
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        titleView = tvTitle

        val tvStatus = TextView(context).apply {
            text = currentStatus
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(dp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusView = tvStatus

        val closeBtn = TextView(context).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 16f
            setPadding(dp(8), dp(2), dp(4), dp(2))
            setOnClickListener {
                keepSpeechOnHide = false
                voiceManager?.stopSpeakingAndPending()
                hide()
            }
        }

        headerRow.addView(tvTitle)
        headerRow.addView(tvStatus)
        headerRow.addView(closeBtn)

        val tvBody = TextView(context).apply {
            text = currentBody
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 15f
            maxLines = 6
            setPadding(0, dp(8), 0, dp(10))
        }
        bodyView = tvBody

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = if (pendingOverlayAction != null) View.VISIBLE else View.GONE
            setPadding(0, 0, 0, dp(8))
        }

        val allowBtn = Button(context).apply {
            text = "Allow"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#3B82F6", null, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                val act = pendingOverlayAction ?: return@setOnClickListener
                pendingOverlayAction = null
                actions.visibility = View.GONE
                sessionScope.launch { executeActionNow(act) }
            }
        }

        val cancelBtn = Button(context).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(Color.parseColor("#F1F5F9"))
            background = roundedBg("#262D3D", null, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                pendingOverlayAction = null
                actions.visibility = View.GONE
                updateOverlay("Cancelled", "Action cancelled.")
            }
        }

        actions.addView(allowBtn)
        actions.addView(cancelBtn)
        actionRow = actions

        val bottomRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val speakBtn = Button(context).apply {
            text = "Speak Again"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#7C3AED", null, 14)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                pendingOverlayAction = null
                actionRow?.visibility = View.GONE
                keepSpeechOnHide = false
                voiceManager?.stopSpeakingAndPending()
                if (!hasMicPermission()) {
                    updateOverlay("Mic Needed", "NOVA AI app kholkar mic permission allow karo.")
                    return@setOnClickListener
                }
                updateOverlay("Listening...", "Bolo, kya karna hai?")
                handler.removeCallbacks(startListenRunnable)
                handler.postDelayed(startListenRunnable, 150L)
            }
        }

        val openAppBtn = Button(context).apply {
            text = "Open App"
            isAllCaps = false
            setTextColor(Color.parseColor("#E2E8F0"))
            background = roundedBg("#1E293B", "#334155", 14)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                keepSpeechOnHide = false
                val open = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                context.startActivity(open)
                hide()
            }
        }

        bottomRow.addView(speakBtn)
        bottomRow.addView(openAppBtn)

        card.addView(headerRow)
        card.addView(tvBody)
        card.addView(actions)
        card.addView(bottomRow)

        val width = (context.resources.displayMetrics.widthPixels * 0.94f).toInt()
        val cardParams = FrameLayout.LayoutParams(
            width,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(24)
        }
        root.addView(card, cardParams)
        return root
    }

    private fun startListeningOnce() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            updateOverlay("Unavailable", "Speech recognition is device par available nahi hai.")
            return
        }
        destroyRecognizer()

        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(context)
        } catch (_: Exception) {
            updateOverlay("Error", "Mic start nahi ho paya.")
            return
        }
        recognizer = sr

        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!partial.isNullOrBlank()) {
                    updateOverlay("Listening...", partial)
                }
            }

            override fun onResults(results: Bundle?) {
                val best = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    .orEmpty()
                    .trim()
                if (best.isNotBlank()) {
                    handleCommand(best)
                } else {
                    destroyRecognizer()
                    updateOverlay("Standing by", "Kuch sunayi nahi diya. Speak Again tap karo.")
                }
            }

            override fun onError(error: Int) {
                destroyRecognizer()
                updateOverlay("Standing by", "Samajh nahi aaya. Speak Again tap karo.")
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
        }

        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            updateOverlay("Error", "Mic start nahi ho paya.")
        }
    }

    private fun handleCommand(command: String) {
        destroyRecognizer()
        pendingOverlayAction = null
        actionRow?.visibility = View.GONE
        val config = storage.loadConfig()
        updateOverlay("Thinking...", command)

        sessionScope.launch {
            val result = AiClient.sendMessage(config, emptyList(), command)
            result.onSuccess { reply ->
                val (cleanReply, action) = NovaAgentEngine.extractActionFromReply(reply)
                val displayText = cleanReply.ifBlank { action?.summary ?: reply }
                updateOverlay(config.assistantName, displayText)

                if (config.speakerEnabled) {
                    voiceManager?.speakReply(config, displayText)
                }

                if (action != null) {
                    if (NovaAgentState.killSwitchActive) {
                        updateOverlay("Blocked", "Kill Switch ON: ${action.summary}")
                    } else {
                        val resolvedAction = if (action.type == AgentActionType.OPEN_APP) {
                            val resolvedPkg = NovaAppPermissions.resolvePackageName(context, action.target)
                            if (resolvedPkg != null) action.copy(target = resolvedPkg) else action
                        } else action

                        if (NovaAppPermissions.isActionAutoAllowed(context, resolvedAction)) {
                            executeActionNow(resolvedAction)
                        } else {
                            pendingOverlayAction = resolvedAction
                            updateOverlay("Permission required", resolvedAction.summary.ifBlank { "Allow this action?" })
                            actionRow?.visibility = View.VISIBLE
                        }
                    }
                }
            }.onFailure { err ->
                updateOverlay("Error", err.message ?: "Request failed.")
            }
        }
    }

    private suspend fun executeActionNow(action: PendingAgentAction) {
        keepSpeechOnHide = true
        val exec = withContext(Dispatchers.IO) {
            NovaAgentEngine.execute(context, action)
        }
        exec.onSuccess { msg ->
            updateOverlay("Done", msg)
        }.onFailure { err ->
            keepSpeechOnHide = false
            updateOverlay("Action Failed", err.message ?: "Action failed.")
        }
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun currentAssistantName(): String {
        return storage.loadConfig().assistantName.trim().ifBlank { "NOVA" }
    }

    private fun updateOverlay(status: String, body: String) {
        currentTitle = currentAssistantName()
        currentStatus = status
        currentBody = body
        titleView?.text = currentTitle
        statusView?.text = currentStatus
        bodyView?.text = currentBody
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private fun roundedBg(fillHex: String, strokeHex: String? = null, radiusDp: Int = 20): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }
}
