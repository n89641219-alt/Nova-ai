@file:OptIn(ExperimentalMaterial3Api::class)

package com.nova.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Switch
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

@Composable
internal fun NovaSettingsSheet(
    initialConfig: NovaConfig,
    storage: NovaStorage,
    killSwitchActive: Boolean,
    onTriggerKill: () -> Unit,
    onResetKill: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (NovaConfig) -> Unit,
    onWipeKeys: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("API Keys", "Voice", "Persona", "Agent")

    var provider by remember { mutableStateOf(initialConfig.provider) }
    var apiKey by remember { mutableStateOf(initialConfig.apiKey) }
    var model by remember { mutableStateOf(initialConfig.model) }
    var baseUrl by remember { mutableStateOf(initialConfig.customBaseUrl) }
    var assistantName by remember { mutableStateOf(initialConfig.assistantName) }
    var personality by remember { mutableStateOf(initialConfig.personality) }
    var voiceStyle by remember { mutableStateOf(initialConfig.voiceStyle) }
    var voiceEngine by remember { mutableStateOf(initialConfig.voiceEngine) }
    var elevenKey by remember { mutableStateOf(initialConfig.elevenLabsApiKey) }
    var elevenVoiceId by remember { mutableStateOf(initialConfig.elevenLabsVoiceId) }
    var elevenModelId by remember { mutableStateOf(initialConfig.elevenLabsModelId) }

    var revealKey by remember { mutableStateOf(false) }
    var revealElevenKey by remember { mutableStateOf(false) }
    var fetchedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var isFetching by remember { mutableStateOf(false) }
    var fetchStatus by remember { mutableStateOf("") }
    var confirmWipe by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceDark,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("NOVA Settings", fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close", tint = TextMuted)
                }
            }

            // Section Tabs
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(tabs.indices.toList()) { idx ->
                    FilterChip(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        label = {
                            Text(
                                text = tabs[idx],
                                fontWeight = if (selectedTab == idx) FontWeight.SemiBold else FontWeight.Normal
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AccentBlue.copy(alpha = 0.25f),
                            selectedLabelColor = TextPrimary
                        )
                    )
                }
            }

            HorizontalDivider(color = Color(0xFF232938))

            // Scrollable Tab Content
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    // TAB 0: AI PROVIDERS & API KEYS
                    0 -> {
                        Text("AI Provider (BYOK)", color = AccentBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(AiProvider.entries) { item ->
                                FilterChip(
                                    selected = provider == item,
                                    onClick = {
                                        provider = item
                                        apiKey = storage.loadKeyForProvider(item)
                                        model = storage.loadModelForProvider(item)
                                        baseUrl = storage.loadBaseUrlForProvider(item)
                                        fetchedModels = emptyList()
                                        fetchStatus = ""
                                    },
                                    label = { Text(item.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AccentBlue.copy(alpha = 0.25f),
                                        selectedLabelColor = TextPrimary
                                    )
                                )
                            }
                        }

                        OutlinedTextField(
                            value = apiKey,
                            onValueChange = { apiKey = it },
                            label = { Text("${provider.label} API Key (Encrypted)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                Text(
                                    text = if (revealKey) "Hide" else "Show",
                                    color = AccentBlue,
                                    fontSize = 12.sp,
                                    modifier = Modifier.clickable { revealKey = !revealKey }.padding(end = 12.dp)
                                )
                            }
                        )

                        if (provider == AiProvider.INFERWAY || provider == AiProvider.CUSTOM) {
                            OutlinedTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                label = { Text("Custom Base URL (e.g. https://.../v1)") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                            OutlinedButton(
                                onClick = {
                                    isFetching = true
                                    fetchStatus = ""
                                    scope.launch {
                                        val res = AiClient.fetchAvailableModels(baseUrl, apiKey)
                                        isFetching = false
                                        res.onSuccess { list ->
                                            fetchedModels = list
                                            if (model.isBlank() && list.isNotEmpty()) model = list.first()
                                            fetchStatus = "${list.size} models loaded — tap a chip below."
                                        }.onFailure { err ->
                                            fetchStatus = err.message ?: "Failed to load models."
                                        }
                                    }
                                },
                                enabled = !isFetching,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (isFetching) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AccentBlue)
                                else Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(if (isFetching) "Fetching Models..." else "Fetch Models")
                            }
                            if (fetchStatus.isNotBlank()) {
                                Text(fetchStatus, color = if (fetchedModels.isNotEmpty()) AccentBlue else DangerRed, fontSize = 12.sp)
                            }
                            if (fetchedModels.isNotEmpty()) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(fetchedModels.take(40)) { m ->
                                        FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m, fontSize = 12.sp) })
                                    }
                                }
                            }
                        } else if (provider == AiProvider.GEMINI) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("gemini-3.5-flash-lite", "gemini-3.8-flash")) { preset ->
                                    FilterChip(selected = model == preset, onClick = { model = preset }, label = { Text(preset, fontSize = 12.sp) })
                                }
                            }
                        }

                        OutlinedTextField(
                            value = model,
                            onValueChange = { model = it },
                            label = { Text("Model ID") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                    }

                    // TAB 1: VOICE & ELEVENLABS
                    1 -> {
                        Text("Voice Engine", color = AccentViolet, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(VoiceEngine.entries) { engine ->
                                FilterChip(
                                    selected = voiceEngine == engine,
                                    onClick = { voiceEngine = engine },
                                    label = { Text(engine.label) },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = AccentViolet.copy(alpha = 0.25f),
                                        selectedLabelColor = TextPrimary
                                    )
                                )
                            }
                        }

                        if (voiceEngine == VoiceEngine.ELEVENLABS) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xFF1A1F2E))
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text("ElevenLabs Custom Configuration", color = AccentViolet, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                OutlinedTextField(
                                    value = elevenKey,
                                    onValueChange = { elevenKey = it },
                                    label = { Text("ElevenLabs API Key (Encrypted)") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                    visualTransformation = if (revealElevenKey) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        Text(
                                            text = if (revealElevenKey) "Hide" else "Show",
                                            color = AccentViolet,
                                            fontSize = 12.sp,
                                            modifier = Modifier.clickable { revealElevenKey = !revealElevenKey }.padding(end = 12.dp)
                                        )
                                    }
                                )
                                OutlinedTextField(
                                    value = elevenVoiceId,
                                    onValueChange = { elevenVoiceId = it },
                                    label = { Text("Custom Voice ID") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                OutlinedTextField(
                                    value = elevenModelId,
                                    onValueChange = { elevenModelId = it },
                                    label = { Text("ElevenLabs Model ID") },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true
                                )
                                Text(
                                    text = "Auto-fallback: Android TTS will play automatically if ElevenLabs fails or quota runs out.",
                                    color = TextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        } else {
                            Text("Android TTS Voice Style", color = TextMuted, fontSize = 12.sp)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(listOf("Neutral", "Male", "Female")) { style ->
                                    FilterChip(
                                        selected = voiceStyle == style,
                                        onClick = { voiceStyle = style },
                                        label = { Text(style) },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = AccentViolet.copy(alpha = 0.25f),
                                            selectedLabelColor = TextPrimary
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // TAB 2: PERSONA
                    2 -> {
                        Text("Assistant Persona", color = AccentBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        OutlinedTextField(
                            value = assistantName,
                            onValueChange = { assistantName = it },
                            label = { Text("Assistant Name") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = personality,
                            onValueChange = { personality = it },
                            label = { Text("Personality & Tone") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                            maxLines = 5
                        )
                    }

                    // TAB 3: AGENT & SECURITY
                    3 -> {
                        NovaWakeWordSettingsSection(assistantName = assistantName)
                        NovaAccessibilitySettingsSection()
                        NovaAllowedAppsSection()
                        NovaKillSwitchBar(
                            killSwitchActive = killSwitchActive,
                            onTriggerKill = onTriggerKill,
                            onResetKill = onResetKill
                        )
                        HorizontalDivider(color = Color(0xFF232938), modifier = Modifier.padding(vertical = 4.dp))
                        TextButton(
                            onClick = {
                                if (!confirmWipe) confirmWipe = true
                                else {
                                    storage.wipeAllKeys()
                                    apiKey = ""
                                    elevenKey = ""
                                    confirmWipe = false
                                    fetchStatus = "All saved API keys wiped."
                                    onWipeKeys()
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.DeleteForever, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (confirmWipe) "Tap again to confirm wiping all keys" else "Wipe All Saved Keys",
                                color = DangerRed,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }

            // Save Button (always visible)
            Button(
                onClick = {
                    onSave(
                        initialConfig.copy(
                            provider = provider,
                            apiKey = apiKey,
                            model = model,
                            customBaseUrl = baseUrl,
                            assistantName = assistantName,
                            personality = personality,
                            voiceStyle = voiceStyle,
                            voiceEngine = voiceEngine,
                            elevenLabsApiKey = elevenKey,
                            elevenLabsVoiceId = elevenVoiceId,
                            elevenLabsModelId = elevenModelId
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
            ) {
                Text("Save Settings", fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}
  @Composable
private fun NovaWakeWordSettingsSection(assistantName: String) {
    val context = LocalContext.current
    var wakeEnabled by remember { mutableStateOf(NovaWakeWordService.isRunning) }

    fun tryStartService() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
            Toast.makeText(context, "Allow 'Display over other apps' first, then turn ON again.", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}")
            )
            context.startActivity(intent)
            return
        }
        NovaWakeWordService.start(context)
        wakeEnabled = true
        Toast.makeText(context, "Wake listener started", Toast.LENGTH_SHORT).show()
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        tryStartService()
    }

    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                tryStartService()
            }
        } else {
            Toast.makeText(context, "Mic permission required for wake word.", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF1A1F2E))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = "Background \"${assistantName.ifBlank { "NOVA" }}\" Wake",
                    color = TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Kisi bhi app mein bolo ya screen off voice reply ke liye.",
                    color = TextMuted,
                    fontSize = 11.sp
                )
            }
            Switch(
                checked = wakeEnabled,
                onCheckedChange = { turnOn ->
                    if (!turnOn) {
                        NovaWakeWordService.stop(context)
                        wakeEnabled = false
                    } else {
                        val hasMic = ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.RECORD_AUDIO
                        ) == PackageManager.PERMISSION_GRANTED
                        if (!hasMic) {
                            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            tryStartService()
                        }
                    }
                }
            )
        }
        Text(
            text = "Tip: Phone Settings → App Info → Battery → Unrestricted rakho taaki Android background listener pause na kare.",
            color = TextMuted,
            fontSize = 10.sp
        )
    }
}
                                  
