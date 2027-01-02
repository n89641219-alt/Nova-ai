package com.nova.ai

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class NovaWakeWordService : Service() {

    private enum class Mode { IDLE, WAKE_WORD, COMMAND, PROCESSING, SPEAKING }

    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var storage: NovaStorage
    private lateinit var powerManager: PowerManager
    private lateinit var windowManager: WindowManager
    private lateinit var voiceManager: NovaVoiceManager

    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var mode: Mode = Mode.IDLE
    private var pendingOverlayAction: PendingAgentAction? = null

    private var overlayView: View? = null
    private var overlayTitleView: TextView? = null
    private var overlayStatusView: TextView? = null
    private var overlayBodyView: TextView? = null
    private var overlayActionRow: LinearLayout? = null

    private var pendingListenRunnable: Runnable? = null
    private var pendingHideRunnable: Runnable? = null
    private var speakingTimeoutRunnable: Runnable? = null

    companion object {
        private const val CHANNEL_ID = "nova_wake_channel"
        private const val NOTIF_ID = 4201
        const val ACTION_STOP = "com.nova.ai.ACTION_STOP_WAKE"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var isAppUsingMic: Boolean = false
            private set

        @Volatile
        private var instance: NovaWakeWordService? = null

        fun start(context: Context) {
            val intent = Intent(context, NovaWakeWordService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, NovaWakeWordService::class.java))
        }

        fun setAppUsingMic(active: Boolean) {
            isAppUsingMic = active
            val svc = instance ?: return
            svc.handler.post {
                if (active) {
                    svc.cancelPendingListen()
                    svc.destroyRecognizer()
                    if (svc.mode == Mode.WAKE_WORD || svc.mode == Mode.COMMAND) {
                        svc.mode = Mode.IDLE
                    }
                } else if (isRunning && svc.mode == Mode.IDLE && !NovaAgentState.killSwitchActive) {
                    svc.scheduleListen(Mode.WAKE_WORD, 700L)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        storage = NovaStorage(this)
        powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()

        voiceManager = NovaVoiceManager(
            context = this,
            scope = serviceScope,
            onListeningChanged = {},
            onSpeakingChanged = { speaking ->
                handler.post { handleSpeakingChanged(speaking) }
            },
            onPartialText = {},
            onFinalText = {},
            onStatusMessage = {},
            shouldAutoRestartLive = { false }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!hasMicPermission()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startAsForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        instance = this
        if (!isAppUsingMic && mode == Mode.IDLE && !NovaAgentState.killSwitchActive) {
            scheduleListen(Mode.WAKE_WORD, 400L)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isRunning = false
        instance = null
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()
        removeOverlay()
        try {
            voiceManager.release()
        } catch (_: Exception) {
        }
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun hasMicPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun currentAssistantName(): String {
        return storage.loadConfig().assistantName.trim().ifBlank { "NOVA" }
    }

    private fun currentWakeWord(): String {
        return currentAssistantName().lowercase(Locale.ROOT)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "NOVA Wake Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps background wake-word listening active"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(subtitle: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, NovaWakeWordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("${currentAssistantName()} Wake Listener")
            .setContentText(subtitle)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(0, "Stop", stopPending)
            .build()
    }

    private fun startAsForeground(): Boolean {
        return try {
            val wake = currentWakeWord().uppercase(Locale.ROOT)
            val notif = buildNotification("Say \"$wake\" over any app")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } else {
                startForeground(NOTIF_ID, notif)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun acquireShortWakeLock(durationMs: Long) {
        try {
            if (wakeLock == null) {
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "nova:wakeword_lock"
                ).apply { setReferenceCounted(false) }
            }
            wakeLock?.acquire(durationMs)
        } catch (_: Exception) {
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun cancelPendingListen() {
        pendingListenRunnable?.let { handler.removeCallbacks(it) }
        pendingListenRunnable = null
    }

    private fun cancelPendingHide() {
        pendingHideRunnable?.let { handler.removeCallbacks(it) }
        pendingHideRunnable = null
    }

    private fun cancelSpeakingTimeout() {
        speakingTimeoutRunnable?.let { handler.removeCallbacks(it) }
        speakingTimeoutRunnable = null
    }

    private fun scheduleOverlayHide(delayMs: Long) {
        cancelPendingHide()
        val r = Runnable {
            if (pendingOverlayAction == null && mode != Mode.COMMAND && mode != Mode.PROCESSING) {
                removeOverlay()
            }
        }
        pendingHideRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun scheduleListen(targetMode: Mode, delayMs: Long) {
        cancelPendingListen()
        val r = Runnable {
            if (!isRunning) return@Runnable
            if (NovaAgentState.killSwitchActive) {
                stopSelf()
                return@Runnable
            }
            if (isAppUsingMic && targetMode == Mode.WAKE_WORD) {
                mode = Mode.IDLE
                return@Runnable
            }
            startListening(targetMode)
        }
        pendingListenRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun startListening(targetMode: Mode) {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            stopSelf()
            return
        }
        destroyRecognizer()
        mode = targetMode

        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(this)
        } catch (_: Exception) {
            scheduleListen(Mode.WAKE_WORD, 2000L)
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
                if (mode == Mode.COMMAND) {
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                    if (!partial.isNullOrBlank()) {
                        updateOverlay("Listening...", partial)
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                val matches = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    .orEmpty()
                val best = matches.firstOrNull().orEmpty().trim()

                if (mode == Mode.WAKE_WORD) {
                    val wakeWord = currentWakeWord()
                    val matched = matches.firstOrNull { extractAfterWakeWord(it, wakeWord) != null }
                    if (matched != null) {
                        val command = extractAfterWakeWord(matched, wakeWord).orEmpty()
                        onWakeDetected(command)
                    } else {
                        scheduleListen(Mode.WAKE_WORD, 450L)
                    }
                } else if (mode == Mode.COMMAND) {
                    if (best.isNotBlank()) {
                        handleCommand(best)
                    } else {
                        updateOverlay("Standing by", "No command heard.")
                        scheduleOverlayHide(2500L)
                        scheduleListen(Mode.WAKE_WORD, 900L)
                    }
                }
            }

            override fun onError(error: Int) {
                if (mode == Mode.COMMAND) {
                    updateOverlay("Standing by", "Didn't catch that. Tap Speak to try again.")
                    scheduleOverlayHide(3000L)
                    scheduleListen(Mode.WAKE_WORD, 1000L)
                    return
                }
                if (mode != Mode.WAKE_WORD) return
                val delay = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 450L
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        stopSelf()
                        return
                    }
                    else -> 1600L
                }
                scheduleListen(Mode.WAKE_WORD, delay)
            }
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (targetMode == Mode.COMMAND) 1800L else 1100L
            )
            putExtra(
                RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                if (targetMode == Mode.COMMAND) 1300L else 900L
            )
        }

        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            scheduleListen(Mode.WAKE_WORD, 1800L)
        }
    }

    private fun extractAfterWakeWord(text: String, wakeWord: String): String? {
        val regex = Regex("\\b${Regex.escape(wakeWord)}\\b", RegexOption.IGNORE_CASE)
        val match = regex.find(text) ?: return null
        return text.substring(match.range.last + 1)
            .trim()
            .trimStart(',', '.', ':', '-', '!', '?', ' ')
    }

    private fun onWakeDetected(inlineCommand: String) {
        acquireShortWakeLock(25_000L)
        cancelPendingHide()
        cancelPendingListen()
        destroyRecognizer()

        if (NovaAgentState.killSwitchActive) {
            updateOverlay("Blocked", "Kill Switch is ON.")
            scheduleOverlayHide(3000L)
            stopSelf()
            return
        }

        if (inlineCommand.isNotBlank()) {
            handleCommand(inlineCommand)
        } else {
            updateOverlay("Listening...", "Bolo, kya karna hai?")
            scheduleListen(Mode.COMMAND, 280L)
        }
    }

    private fun handleCommand(command: String) {
        cancelPendingHide()
        cancelPendingListen()
        destroyRecognizer()
        acquireShortWakeLock(30_000L)
        pendingOverlayAction = null
        overlayActionRow?.visibility = View.GONE
        mode = Mode.PROCESSING

        val config = storage.loadConfig()
        updateOverlay("Thinking...", command)

        serviceScope.launch {
            val result = AiClient.sendMessage(config, emptyList(), command)
            result.onSuccess { reply ->
                val (cleanReply, action) = NovaAgentEngine.extractActionFromReply(reply)
                val displayText = cleanReply.ifBlank { action?.summary ?: reply }
                updateOverlay(config.assistantName, displayText)

                if (config.speakerEnabled) {
                    mode = Mode.SPEAKING
                    voiceManager.speakReply(config, displayText)
                    scheduleSpeakingTimeout(25_000L)
                }

                if (action != null) {
                    if (NovaAgentState.killSwitchActive) {
                        updateOverlay("Blocked", "Kill Switch ON: ${action.summary}")
                    } else {
                        val resolvedAction = if (action.type == AgentActionType.OPEN_APP) {
                            val resolvedPkg = NovaAppPermissions.resolvePackageName(this@NovaWakeWordService, action.target)
                            if (resolvedPkg != null) action.copy(target = resolvedPkg) else action
                        } else action

                        if (NovaAppPermissions.isActionAutoAllowed(this@NovaWakeWordService, resolvedAction)) {
                            executeActionNow(resolvedAction)
                        } else {
                            pendingOverlayAction = resolvedAction
                            overlayStatusView?.text = "Permission required"
                            overlayBodyView?.text = resolvedAction.summary.ifBlank { "Allow this action?" }
                            overlayActionRow?.visibility = View.VISIBLE
                            cancelPendingHide()
                        }
                    }
                }

                if (!config.speakerEnabled && pendingOverlayAction == null) {
                    scheduleOverlayHide(4000L)
                    scheduleListen(Mode.WAKE_WORD, 1000L)
                }
            }.onFailure { err ->
                val errText = err.message ?: "Request failed."
                updateOverlay("Error", errText)
                scheduleOverlayHide(4500L)
                scheduleListen(Mode.WAKE_WORD, 1200L)
            }
        }
    }

    private suspend fun executeActionNow(action: PendingAgentAction) {
        val exec = withContext(Dispatchers.IO) {
            NovaAgentEngine.execute(this@NovaWakeWordService, action)
        }
        exec.onSuccess { msg ->
            updateOverlay("Done", msg)
        }.onFailure { err ->
            updateOverlay("Action Failed", err.message ?: "Action failed.")
        }
        if (mode != Mode.SPEAKING) {
            scheduleOverlayHide(3500L)
            scheduleListen(Mode.WAKE_WORD, 1000L)
        }
    }

    private fun handleSpeakingChanged(speaking: Boolean) {
        if (speaking) {
            mode = Mode.SPEAKING
            cancelPendingListen()
            cancelSpeakingTimeout()
            scheduleSpeakingTimeout(30_000L)
        } else if (mode == Mode.SPEAKING) {
            cancelSpeakingTimeout()
            releaseWakeLock()
            if (pendingOverlayAction == null) {
                scheduleOverlayHide(3000L)
                scheduleListen(Mode.WAKE_WORD, 850L)
            } else {
                mode = Mode.IDLE
            }
        }
    }

    private fun scheduleSpeakingTimeout(delayMs: Long) {
        cancelSpeakingTimeout()
        val r = Runnable {
            if (mode == Mode.SPEAKING) {
                mode = Mode.IDLE
                releaseWakeLock()
                if (pendingOverlayAction == null) {
                    scheduleOverlayHide(2500L)
                    scheduleListen(Mode.WAKE_WORD, 800L)
                }
            }
        }
        speakingTimeoutRunnable = r
        handler.postDelayed(r, delayMs)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun roundedBg(fillHex: String, strokeHex: String? = null, radiusDp: Int = 20): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(fillHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun ensureOverlay() {
        if (overlayView != null) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#111622", "#3B82F6", 24)
            setPadding(dp(18), dp(14), dp(18), dp(14))
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val titleView = TextView(this).apply {
            text = currentAssistantName()
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        }
        overlayTitleView = titleView

        val statusView = TextView(this).apply {
            text = "Listening..."
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 12f
            setPadding(dp(10), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        overlayStatusView = statusView

        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94A3B8"))
            textSize = 16f
            setPadding(dp(8), dp(2), dp(4), dp(2))
            setOnClickListener {
                pendingOverlayAction = null
                voiceManager.stopSpeakingAndPending()
                removeOverlay()
                scheduleListen(Mode.WAKE_WORD, 700L)
            }
        }

        headerRow.addView(titleView)
        headerRow.addView(statusView)
        headerRow.addView(closeBtn)

        val bodyView = TextView(this).apply {
            text = ""
            setTextColor(Color.parseColor("#F1F5F9"))
            textSize = 15f
            maxLines = 5
            setPadding(0, dp(8), 0, dp(10))
        }
        overlayBodyView = bodyView

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(0, 0, 0, dp(8))
        }
        val allowBtn = Button(this).apply {
            text = "Allow"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#3B82F6", null, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                val act = pendingOverlayAction ?: return@setOnClickListener
                pendingOverlayAction = null
                actionRow.visibility = View.GONE
                serviceScope.launch { executeActionNow(act) }
            }
        }
        val cancelBtn = Button(this).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(Color.parseColor("#F1F5F9"))
            background = roundedBg("#262D3D", null, 12)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                pendingOverlayAction = null
                actionRow.visibility = View.GONE
                updateOverlay("Cancelled", "Action cancelled.")
                scheduleOverlayHide(2000L)
                scheduleListen(Mode.WAKE_WORD, 800L)
            }
        }
        actionRow.addView(allowBtn)
        actionRow.addView(cancelBtn)
        overlayActionRow = actionRow

        val bottomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val speakBtn = Button(this).apply {
            text = "Speak Again"
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = roundedBg("#7C3AED", null, 14)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                pendingOverlayAction = null
                overlayActionRow?.visibility = View.GONE
                voiceManager.stopSpeakingAndPending()
                cancelPendingHide()
                updateOverlay("Listening...", "Bolo, kya karna hai?")
                scheduleListen(Mode.COMMAND, 220L)
            }
        }
        val openAppBtn = Button(this).apply {
            text = "Open App"
            isAllCaps = false
            setTextColor(Color.parseColor("#E2E8F0"))
            background = roundedBg("#1E293B", "#334155", 14)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener {
                removeOverlay()
                val open = Intent(this@NovaWakeWordService, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                }
                startActivity(open)
            }
        }
        bottomRow.addView(speakBtn)
        bottomRow.addView(openAppBtn)

        container.addView(headerRow)
        container.addView(bodyView)
        container.addView(actionRow)
        container.addView(bottomRow)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val width = (resources.displayMetrics.widthPixels * 0.92f).toInt()
        val params = WindowManager.LayoutParams(
            width,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(28)
        }

        try {
            windowManager.addView(container, params)
            overlayView = container
        } catch (_: Exception) {
        }
    }

    private fun updateOverlay(status: String, body: String) {
        ensureOverlay()
        overlayTitleView?.text = currentAssistantName()
        overlayStatusView?.text = status
        overlayBodyView?.text = body
    }

    private fun removeOverlay() {
        val view = overlayView ?: return
        try {
            windowManager.removeView(view)
        } catch (_: Exception) {
        }
        overlayView = null
        overlayTitleView = null
        overlayStatusView = null
        overlayBodyView = null
        overlayActionRow = null
    }
}
