@file:OptIn(ExperimentalMaterial3Api::class)

package com.nova.ai

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = BgDark,
                    surface = SurfaceDark,
                    primary = AccentBlue,
                    secondary = AccentViolet,
                    onBackground = TextPrimary,
                    onSurface = TextPrimary
                )
            ) {
                NovaApp()
            }
        }
    }
}

@Composable
fun NovaApp() {
    val context = LocalContext.current
    val storage = remember { NovaStorage(context) }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var config by remember { mutableStateOf(storage.loadConfig()) }
    var sessions by remember { mutableStateOf(storage.loadSessions()) }
    var activeSessionId by remember { mutableStateOf(sessions.firstOrNull()?.id ?: UUID.randomUUID().toString()) }
    val messages = remember {
        mutableStateListOf<ChatMessage>().apply {
            sessions.firstOrNull()?.messages?.let { addAll(it) }
        }
    }

    var inputText by remember { mutableStateOf("") }
    var isListening by remember { mutableStateOf(false) }
    var isThinking by remember { mutableStateOf(false) }
    var isSpeaking by remember { mutableStateOf(false) }
    var isLiveMode by remember { mutableStateOf(false) }
    var isLiveMuted by remember { mutableStateOf(false) }
    var statusBanner by remember { mutableStateOf("") }
    var showSettings by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }

    val listState = rememberLazyListState()
    var ttsReady by remember { mutableStateOf(false) }
    var ttsEngine by remember { mutableStateOf<TextToSpeech?>(null) }
    var speechRecognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }
    val onTtsDoneHolder = remember { object { var action: () -> Unit = {} } }

    DisposableEffect(Unit) {
        val tts = TextToSpeech(context) { status -> if (status == TextToSpeech.SUCCESS) ttsReady = true }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) { mainHandler.post { isSpeaking = true } }
            override fun onDone(utteranceId: String?) { mainHandler.post { isSpeaking = false; onTtsDoneHolder.action() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { mainHandler.post { isSpeaking = false; onTtsDoneHolder.action() } }
        })
        ttsEngine = tts
        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            tts.stop()
            tts.shutdown()
            speechRecognizer?.destroy()
        }
    }

    fun persistCurrentSession() {
        val title = messages.firstOrNull { it.role == "user" }?.content?.take(34)?.ifBlank { "New Chat" } ?: "New Chat"
        storage.saveSession(ChatSession(id = activeSessionId, title = title, messages = messages.toList()))
        sessions = storage.loadSessions()
    }

    fun stopAllVoiceAndJobs() {
        mainHandler.removeCallbacksAndMessages(null)
        activeJob?.cancel()
        activeJob = null
        isThinking = false
        ttsEngine?.stop()
        isSpeaking = false
        speechRecognizer?.stopListening()
        isListening = false
    }

    fun speakReply(text: String) {
        if (!config.speakerEnabled || !ttsReady) {
            onTtsDoneHolder.action()
            return
        }
        val tts = ttsEngine ?: return
        val cleaned = text.replace(Regex("[*#`_]"), "").replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty()) {
            onTtsDoneHolder.action()
            return
        }
        tts.language = Locale.getDefault()
        tts.setPitch(when (config.voiceStyle) { "Male" -> 0.85f; "Female" -> 1.15f; else -> 1.0f })
        tts.setSpeechRate(1.03f)
        tts.speak(cleaned, TextToSpeech.QUEUE_FLUSH, null, "nova_${System.currentTimeMillis()}")
    }

    fun submitPrompt(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || isThinking) return
        mainHandler.removeCallbacksAndMessages(null)
        ttsEngine?.stop()
        isSpeaking = false
        statusBanner = ""

        val cleanHistory = messages.filter { !it.content.startsWith("Error:") }
        messages.add(ChatMessage(role = "user", content = prompt))
        persistCurrentSession()
        inputText = ""
        isThinking = true

        activeJob = scope.launch {
            val result = AiClient.sendMessage(config, cleanHistory, prompt)
            isThinking = false
            result.onSuccess { reply ->
                messages.add(ChatMessage(role = "assistant", content = reply))
                persistCurrentSession()
                speakReply(reply)
            }.onFailure { err ->
                val errText = err.message ?: "Request failed."
                statusBanner = errText
                messages.add(ChatMessage(role = "assistant", content = "Error: $errText"))
                persistCurrentSession()
            }
        }
    }

    fun startVoiceRecognition() {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            statusBanner = "Speech recognition unavailable on this device."
            return
        }
        mainHandler.removeCallbacksAndMessages(null)
        ttsEngine?.stop()
        isSpeaking = false
        statusBanner = ""

        if (isListening) {
            speechRecognizer?.stopListening()
            isListening = false
            return
        }

        speechRecognizer?.destroy()
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { isListening = true }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { isListening = false }
            override fun onError(error: Int) {
                isListening = false
                if (isLiveMode && !isLiveMuted && !isThinking && !isSpeaking &&
                    (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                ) {
                    mainHandler.postDelayed({
                        if (isLiveMode && !isLiveMuted && !isListening && !isThinking && !isSpeaking) startVoiceRecognition()
                    }, 600)
                } else if (error != SpeechRecognizer.ERROR_NO_MATCH && error != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    statusBanner = "Voice error ($error). Try again."
                }
            }
            override fun onResults(results: Bundle?) {
                isListening = false
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (spoken.isNotBlank()) submitPrompt(spoken)
                else if (isLiveMode && !isLiveMuted) {
                    mainHandler.postDelayed({ if (isLiveMode && !isLiveMuted && !isListening) startVoiceRecognition() }, 500)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                if (partial.isNotBlank()) inputText = partial
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        speechRecognizer = recognizer

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        recognizer.startListening(intent)
    }

    onTtsDoneHolder.action = {
        if (isLiveMode && !isLiveMuted && !isThinking) {
            mainHandler.postDelayed({
                if (isLiveMode && !isLiveMuted && !isListening && !isThinking && !isSpeaking) startVoiceRecognition()
            }, 450)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoiceRecognition() else {
            isLiveMode = false
            statusBanner = "Microphone permission is required for voice mode."
        }
    }

    fun requestMicAndStart(enterLive: Boolean = false) {
        if (enterLive) {
            isLiveMode = true
            isLiveMuted = false
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) startVoiceRecognition() else micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    fun startNewChat() {
        stopAllVoiceAndJobs()
        activeSessionId = UUID.randomUUID().toString()
        messages.clear()
        statusBanner = ""
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                NovaHistoryDrawerContent(
                    assistantName = config.assistantName,
                    sessions = sessions,
                    activeSessionId = activeSessionId,
                    onNewChat = { startNewChat(); scope.launch { drawerState.close() } },
                    onSelectSession = { s ->
                        stopAllVoiceAndJobs()
                        activeSessionId = s.id
                        messages.clear()
                        messages.addAll(s.messages)
                        statusBanner = ""
                        scope.launch { drawerState.close() }
                    },
                    onDeleteSession = { id ->
                        storage.deleteSession(id)
                        sessions = storage.loadSessions()
                        if (id == activeSessionId) startNewChat()
                    },
                    onClearAll = {
                        storage.clearAllSessions()
                        sessions = emptyList()
                        startNewChat()
                        scope.launch { drawerState.close() }
                    }
                )
            }
        ) {
            Scaffold(
                containerColor = BgDark,
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = BgDark, titleContentColor = TextPrimary),
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Rounded.Menu, contentDescription = "History", tint = TextPrimary)
                            }
                        },
                        title = {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(config.assistantName, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Surface(color = CardDark, shape = RoundedCornerShape(999.dp)) {
                                        Text(config.provider.label, color = AccentBlue, fontSize = 11.sp, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                                    }
                                }
                                Text(
                                    text = when {
                                        isListening -> "Listening..."
                                        isThinking -> "Thinking..."
                                        isSpeaking -> "Speaking (tap mic to interrupt)"
                                        config.apiKey.isBlank() -> "Tap settings to add API key"
                                        else -> config.model
                                    },
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { requestMicAndStart(enterLive = true) }) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = "Live Mode", tint = AccentViolet)
                            }
                            IconButton(onClick = {
                                val next = config.copy(speakerEnabled = !config.speakerEnabled)
                                config = next
                                storage.saveConfig(next)
                                if (!next.speakerEnabled) { ttsEngine?.stop(); isSpeaking = false }
                            }) {
                                Icon(
                                    imageVector = if (config.speakerEnabled) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                                    contentDescription = "Speaker",
                                    tint = if (config.speakerEnabled) AccentBlue else TextMuted
                                )
                            }
                            IconButton(onClick = { showSettings = true }) {
                                Icon(Icons.Rounded.Settings, contentDescription = "Settings", tint = TextPrimary)
                            }
                        }
                    )
                },
                bottomBar = {
                    Column(
                        modifier = Modifier.fillMaxWidth().background(BgDark).navigationBarsPadding().imePadding().padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        if (statusBanner.isNotBlank()) {
                            Text(statusBanner, color = DangerRed, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp, start = 4.dp))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = inputText,
                                onValueChange = { inputText = it },
                                modifier = Modifier.weight(1f),
                                placeholder = { Text("Ask ${config.assistantName}...", color = TextMuted) },
                                shape = RoundedCornerShape(24.dp),
                                maxLines = 4,
                                                          keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { submitPrompt(inputText) }),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = SurfaceDark,
                                    unfocusedContainerColor = SurfaceDark,
                                    focusedBorderColor = AccentBlue,
                                    unfocusedBorderColor = Color(0xFF262D3D),
                                    focusedTextColor = TextPrimary,
                                    unfocusedTextColor = TextPrimary
                                )
                            )
                            if (isSpeaking || isThinking || isListening) {
                                Box(
                                    modifier = Modifier.size(48.dp).clip(CircleShape).background(DangerRed).clickable { stopAllVoiceAndJobs() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = Color.White)
                                }
                            }
                            val showSend = inputText.isNotBlank() && !isListening
                            Box(
                                modifier = Modifier
                                    .size(50.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(if (isListening) listOf(DangerRed, AccentViolet) else listOf(AccentBlue, AccentViolet)))
                                    .clickable { if (showSend) submitPrompt(inputText) else requestMicAndStart(enterLive = false) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (showSend) Icons.AutoMirrored.Rounded.Send else Icons.Rounded.Mic,
                                    contentDescription = if (showSend) "Send" else "Voice",
                                    tint = Color.White
                                )
                            }
                        }
                    }
                }
            ) { innerPadding ->
                if (messages.isEmpty()) {
                    NovaOrbEmptyState(
                        assistantName = config.assistantName,
                        isActive = isListening || isThinking || isSpeaking,
                        hasApiKey = config.apiKey.isBlank().not(),
                        onOrbClick = { requestMicAndStart(enterLive = true) },
                        onOpenSettings = { showSettings = true },
                        modifier = Modifier.fillMaxSize().padding(innerPadding)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize().padding(innerPadding),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(messages, key = { it.id }) { message ->
                            ChatBubble(message = message, assistantName = config.assistantName)
                        }
                        if (isThinking) {
                            item {
                                Text("${config.assistantName} is thinking...", color = AccentBlue, fontSize = 13.sp, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
                            }
                        }
                    }
                }
            }
        }

        if (isLiveMode) {
            NovaLiveVoiceOverlay(
                assistantName = config.assistantName,
                isListening = isListening,
                isThinking = isThinking,
                isSpeaking = isSpeaking,
                isMuted = isLiveMuted,
                speakerEnabled = config.speakerEnabled,
                liveText = inputText,
                lastReply = messages.lastOrNull { it.role == "assistant" }?.content.orEmpty(),
                onOrbTap = {
                    isLiveMuted = false
                    requestMicAndStart(enterLive = true)
                },
                onToggleMute = {
                    isLiveMuted = !isLiveMuted
                    if (isLiveMuted) {
                        mainHandler.removeCallbacksAndMessages(null)
                        speechRecognizer?.stopListening()
                        isListening = false
                    } else {
                        requestMicAndStart(enterLive = true)
                    }
                },
                onToggleSpeaker = {
                    val next = config.copy(speakerEnabled = !config.speakerEnabled)
                    config = next
                    storage.saveConfig(next)
                    if (!next.speakerEnabled) { ttsEngine?.stop(); isSpeaking = false }
                },
                onEndCall = {
                    isLiveMode = false
                    isLiveMuted = false
                    stopAllVoiceAndJobs()
                }
            )
        }

        if (showSettings) {
            NovaSettingsSheet(
                initialConfig = config,
                storage = storage,
                onDismiss = { showSettings = false },
                onSave = { updated ->
                    config = updated
                    storage.saveConfig(updated)
                    statusBanner = ""
                    showSettings = false
                }
            )
        }
    }
}


        
