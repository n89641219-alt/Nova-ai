@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package com.nova.ai

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    val drawerState = rememberDrawerState(DrawerValue.Closed)

    var config by remember { mutableStateOf(storage.loadConfig()) }
    var sessions by remember { mutableStateOf(storage.loadSessions()) }
    var activeSessionId by remember { mutableStateOf(sessions.firstOrNull()?.id ?: UUID.randomUUID().toString()) }
    val messages = remember {
        mutableStateListOf<ChatMessage>().apply { sessions.firstOrNull()?.messages?.let { addAll(it) } }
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
    var pendingAction by remember { mutableStateOf<PendingAgentAction?>(null) }
    var killSwitchActive by remember { mutableStateOf(NovaAgentState.killSwitchActive) }
    var menuMessageId by remember { mutableStateOf<Long?>(null) }
    var editingMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var editDraftText by remember { mutableStateOf("") }

    val listState = rememberLazyListState()
    val onFinalHolder = remember { object { var action: (String) -> Unit = {} } }

    val voiceManager = remember {
        NovaVoiceManager(
            context = context,
            scope = scope,
            onListeningChanged = { isListening = it },
            onSpeakingChanged = { isSpeaking = it },
            onPartialText = { inputText = it },
            onFinalText = { spoken -> onFinalHolder.action(spoken) },
            onStatusMessage = { statusBanner = it },
            shouldAutoRestartLive = { isLiveMode && !isLiveMuted && !isThinking }
        )
    }

        DisposableEffect(Unit) {
        onDispose {
            voiceManager.release()
            NovaWakeWordService.setAppUsingMic(false)
        }
    }

    LaunchedEffect(isListening, isLiveMode, isSpeaking) {
        NovaWakeWordService.setAppUsingMic(isListening || isLiveMode || isSpeaking)
    }
    

    fun persistCurrentSession() {
        val title = messages.firstOrNull { it.role == "user" }?.content?.take(34)?.ifBlank { "New Chat" } ?: "New Chat"
        storage.saveSession(ChatSession(id = activeSessionId, title = title, messages = messages.toList()))
        sessions = storage.loadSessions()
    }

    fun stopAllVoiceAndJobs() {
        activeJob?.cancel()
        activeJob = null
        isThinking = false
        voiceManager.stopAll()
    }

    fun triggerKillSwitch() {
        NovaAgentState.triggerKillSwitch()
        killSwitchActive = true
        pendingAction = null
        stopAllVoiceAndJobs()
        statusBanner = "Kill Switch ON — automation & voice stopped."
    }

    fun submitPrompt(rawPrompt: String) {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || isThinking) return
        voiceManager.stopSpeakingAndPending()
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
                val (cleanReply, action) = NovaAgentEngine.extractActionFromReply(reply)
                val displayText = cleanReply.ifBlank { action?.summary ?: reply }
                messages.add(ChatMessage(role = "assistant", content = displayText))
                persistCurrentSession()
                voiceManager.speakReply(config, displayText)
                if (action != null) {
                    if (NovaAgentState.killSwitchActive) {
                        killSwitchActive = true
                        statusBanner = "Blocked by Kill Switch: ${action.summary}"
                    } else {
                        val resolvedAction = if (action.type == AgentActionType.OPEN_APP) {
                            val resolvedPkg = NovaAppPermissions.resolvePackageName(context, action.target)
                            if (resolvedPkg != null) action.copy(target = resolvedPkg) else action
                        } else action

                        if (NovaAppPermissions.isActionAutoAllowed(context, resolvedAction)) {
                            val exec = NovaAgentEngine.execute(context, resolvedAction)
                            exec.onSuccess { msg ->
                                statusBanner = msg
                                messages.add(ChatMessage(role = "assistant", content = "Done: $msg"))
                                persistCurrentSession()
                            }.onFailure { err ->
                                val errMsg = err.message ?: "Action failed."
                                statusBanner = errMsg
                                messages.add(ChatMessage(role = "assistant", content = "Action failed: $errMsg"))
                                persistCurrentSession()
                            }
                        } else {
                            pendingAction = resolvedAction
                        }
                    }
                }
            }.onFailure { err ->
                val errText = err.message ?: "Request failed."
                statusBanner = errText
                messages.add(ChatMessage(role = "assistant", content = "Error: $errText"))
                persistCurrentSession()
            }
        }
    }

        fun deleteSingleMessage(messageId: Long) {
        val idx = messages.indexOfFirst { it.id == messageId }
        if (idx == -1) return
        messages.removeAt(idx)
        if (messages.isEmpty()) {
            storage.deleteSession(activeSessionId)
            sessions = storage.loadSessions()
        } else {
            persistCurrentSession()
        }
        Toast.makeText(context, "Message deleted", Toast.LENGTH_SHORT).show()
    }

    fun saveEditedMessage(target: ChatMessage, newText: String, resend: Boolean) {
        val trimmed = newText.trim()
        if (trimmed.isEmpty()) return
        val idx = messages.indexOfFirst { it.id == target.id }
        if (idx == -1) return

        if (resend && target.role == "user") {
            stopAllVoiceAndJobs()
            while (messages.size > idx) {
                messages.removeAt(messages.lastIndex)
            }
            submitPrompt(trimmed)
        } else {
            messages[idx] = messages[idx].copy(content = trimmed)
            persistCurrentSession()
            Toast.makeText(context, "Message updated", Toast.LENGTH_SHORT).show()
        }
    }

    onFinalHolder.action = { spoken -> submitPrompt(spoken) }

    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) voiceManager.interruptAndListen(resetRetries = true) else {
            isLiveMode = false
            statusBanner = "Microphone permission is required for voice mode."
        }
    }

    fun requestMic(enterLive: Boolean = false, forceInterrupt: Boolean = false) {
        if (enterLive) {
            isLiveMode = true
            isLiveMuted = false
        }
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (forceInterrupt || enterLive) voiceManager.interruptAndListen(resetRetries = true)
        else voiceManager.toggleListening()
    }

    fun startNewChat() {
        stopAllVoiceAndJobs()
        menuMessageId = null
        editingMessage = null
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
                        menuMessageId = null
                        editingMessage = null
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
                                        isSpeaking -> "Speaking • ${config.voiceEngine.label}"
                                        config.apiKey.isBlank() -> "Tap settings to add API key"
                                        else -> "${config.model.ifBlank { "No model" }} • ${config.voiceEngine.label}"
                                    },
                                    color = TextMuted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            IconButton(onClick = { requestMic(enterLive = true, forceInterrupt = true) }) {
                                Icon(Icons.Rounded.GraphicEq, contentDescription = "Live Mode", tint = AccentViolet)
                            }
                            IconButton(onClick = {
                                val next = config.copy(speakerEnabled = !config.speakerEnabled)
                                config = next
                                storage.saveConfig(next)
                                if (!next.speakerEnabled) voiceManager.stopSpeakingAndPending()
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
                                    .clickable { if (showSend) submitPrompt(inputText) else requestMic() },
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
                        hasApiKey = config.apiKey.isNotBlank(),
                        onOrbClick = { requestMic(enterLive = true, forceInterrupt = true) },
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
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .combinedClickable(
                                        onClick = {},
                                        onLongClick = { menuMessageId = message.id }
                                    )
                            ) {
                                ChatBubble(message = message, assistantName = config.assistantName)
                                DropdownMenu(
                                    expanded = menuMessageId == message.id,
                                    onDismissRequest = { menuMessageId = null },
                                    modifier = Modifier.background(SurfaceDark)
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Copy", color = TextPrimary) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = AccentBlue)
                                        },
                                        onClick = {
                                            menuMessageId = null
                                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                            clipboard?.setPrimaryClip(ClipData.newPlainText("NOVA Message", message.content))
                                            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Edit", color = TextPrimary) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.Edit, contentDescription = null, tint = AccentViolet)
                                        },
                                        onClick = {
                                            menuMessageId = null
                                            editDraftText = message.content
                                            editingMessage = message
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = DangerRed) },
                                        leadingIcon = {
                                            Icon(Icons.Rounded.Delete, contentDescription = null, tint = DangerRed)
                                        },
                                        onClick = {
                                            menuMessageId = null
                                            deleteSingleMessage(message.id)
                                        }
                                    )
                                }
                            }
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

        val currentEdit = editingMessage
        if (currentEdit != null) {
            AlertDialog(
                onDismissRequest = { editingMessage = null },
                containerColor = SurfaceDark,
                titleContentColor = TextPrimary,
                textContentColor = TextPrimary,
                title = {
                    Text(
                        text = if (currentEdit.role == "user") "Edit Message" else "Edit Reply",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp
                    )
                },
                text = {
                    OutlinedTextField(
                        value = editDraftText,
                        onValueChange = { editDraftText = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 6,
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = BgDark,
                            unfocusedContainerColor = BgDark,
                            focusedBorderColor = AccentBlue,
                            unfocusedBorderColor = Color(0xFF262D3D),
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        )
                    )
                },
                dismissButton = {
                    TextButton(onClick = { editingMessage = null }) {
                        Text("Cancel", color = TextMuted)
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                val target = currentEdit
                                val updated = editDraftText
                                editingMessage = null
                                saveEditedMessage(target, updated, resend = false)
                            },
                            enabled = editDraftText.isNotBlank()
                        ) {
                            Text("Save", color = AccentBlue)
                        }
                        if (currentEdit.role == "user") {
                            Button(
                                onClick = {
                                    val target = currentEdit
                                    val updated = editDraftText
                                    editingMessage = null
                                    saveEditedMessage(target, updated, resend = true)
                                },
                                enabled = editDraftText.isNotBlank(),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Resend", color = Color.White)
                            }
                        }
                    }
                }
            )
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
                    requestMic(enterLive = true, forceInterrupt = true)
                },
                onToggleMute = {
                    isLiveMuted = !isLiveMuted
                    if (isLiveMuted) voiceManager.stopListeningOnly() else requestMic(enterLive = true, forceInterrupt = true)
                },
                onToggleSpeaker = {
                    val next = config.copy(speakerEnabled = !config.speakerEnabled)
                    config = next
                    storage.saveConfig(next)
                    if (!next.speakerEnabled) voiceManager.stopSpeakingAndPending()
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
                killSwitchActive = killSwitchActive,
                onTriggerKill = { triggerKillSwitch() },
                onResetKill = {
                    NovaAgentState.resetKillSwitch()
                    killSwitchActive = false
                    statusBanner = ""
                },
                onDismiss = { showSettings = false },
                onSave = { updated ->
                    config = updated
                    storage.saveConfig(updated)
                    statusBanner = ""
                    showSettings = false
                },
                onWipeKeys = {
                    config = config.copy(apiKey = "", elevenLabsApiKey = "")
                    statusBanner = "All saved API keys wiped."
                }
            )
        }

        pendingAction?.let { action ->
            NovaActionConfirmDialog(
                action = action,
                accessibilityConnected = NovaAccessibilityService.getInstance() != null,
                onConfirm = {
                    pendingAction = null
                    val exec = NovaAgentEngine.execute(context, action)
                    exec.onSuccess { msg ->
                        statusBanner = msg
                        messages.add(ChatMessage(role = "assistant", content = "Done: $msg"))
                        persistCurrentSession()
                    }.onFailure { err ->
                        val errMsg = err.message ?: "Action failed."
                        statusBanner = errMsg
                        messages.add(ChatMessage(role = "assistant", content = "Action failed: $errMsg"))
                        persistCurrentSession()
                    }
                },
                onCancel = {
                    pendingAction = null
                    statusBanner = "Action cancelled."
                },
                onOpenAccessibilitySettings = {
                    NovaAccessibilityService.openAccessibilitySettings(context)
                }
            )
        }
    }
}
 
