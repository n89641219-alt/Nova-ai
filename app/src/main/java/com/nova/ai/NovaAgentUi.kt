package com.nova.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal fun actionRequiresAccessibility(type: AgentActionType): Boolean = when (type) {
    AgentActionType.GLOBAL_BACK,
    AgentActionType.GLOBAL_HOME,
    AgentActionType.GLOBAL_RECENTS,
    AgentActionType.GLOBAL_NOTIFICATIONS,
    AgentActionType.TAP_TEXT,
    AgentActionType.SCROLL_DOWN,
    AgentActionType.SCROLL_UP -> true
    else -> false
}

@Composable
internal fun NovaKillSwitchBar(
    killSwitchActive: Boolean,
    onTriggerKill: () -> Unit,
    onResetKill: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clickable(enabled = !killSwitchActive) { onTriggerKill() },
        color = if (killSwitchActive) DangerRed.copy(alpha = 0.22f) else Color(0xFF1D1418),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, if (killSwitchActive) DangerRed else DangerRed.copy(alpha = 0.4f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (killSwitchActive) Icons.Rounded.Warning else Icons.Rounded.Stop,
                    contentDescription = "Kill Switch",
                    tint = DangerRed,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (killSwitchActive) "KILL SWITCH ON • Actions blocked" else "Kill Switch • Tap to stop automation",
                    color = if (killSwitchActive) TextPrimary else TextMuted,
                    fontSize = 12.sp,
                    fontWeight = if (killSwitchActive) FontWeight.SemiBold else FontWeight.Normal
                )
            }
            if (killSwitchActive) {
                TextButton(onClick = onResetKill) {
                    Text("Reset", color = AccentBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun NovaActionConfirmDialog(
    action: PendingAgentAction,
    accessibilityConnected: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit
) {
    val needsA11y = actionRequiresAccessibility(action.type)
    val blockedByA11y = needsA11y && !accessibilityConnected

    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = SurfaceDark,
        titleContentColor = TextPrimary,
        textContentColor = TextMuted,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Warning, contentDescription = null, tint = AccentBlue, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Confirm Phone Action", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(action.summary, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text("Type: ${action.type.name.replace('_', ' ')}", fontSize = 12.sp)
                if (action.target.isNotBlank()) Text("Target: ${action.target}", fontSize = 12.sp)
                if (action.message.isNotBlank()) Text("Note: ${action.message}", fontSize = 12.sp)
                if (action.hour in 0..23 && action.minute in 0..59) {
                    Text("Time: %02d:%02d".format(action.hour, action.minute), fontSize = 12.sp)
                }
                if (action.seconds > 0) Text("Duration: ${action.seconds}s", fontSize = 12.sp)
                if (blockedByA11y) {
                    Spacer(modifier = Modifier.size(4.dp))
                    Text(
                        text = "This action needs NOVA Accessibility Service enabled in Android Settings.",
                        color = DangerRed,
                        fontSize = 12.sp
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text("Cancel", color = TextMuted)
            }
        },
        confirmButton = {
            if (blockedByA11y) {
                Button(
                    onClick = {
                        onCancel()
                        onOpenAccessibilitySettings()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                ) {
                    Text("Open Settings", color = Color.White)
                }
            } else {
                Button(
                    onClick = onConfirm,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentBlue)
                ) {
                    Text("Confirm & Run", color = Color.White)
                }
            }
        }
    )
}

@Composable
internal fun NovaAccessibilitySettingsSection() {
    val context = LocalContext.current
    var refreshTick by remember { mutableStateOf(0) }
    val enabledInSettings = remember(refreshTick) { NovaAccessibilityService.isServiceEnabled(context) }
    val connected = remember(refreshTick) { NovaAccessibilityService.getInstance() != null }
    val ready = enabledInSettings && connected

    HorizontalDivider(color = Color(0xFF232938), modifier = Modifier.padding(vertical = 4.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("Agent & Permissions", color = AccentBlue, fontSize = 13.sp, fontWeight = FontWeight.Medium)
        IconButton(onClick = { refreshTick++ }, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh status", tint = TextMuted, modifier = Modifier.size(16.dp))
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = if (ready) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
            contentDescription = null,
            tint = if (ready) Color(0xFF22C55E) else TextMuted,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = when {
                ready -> "Accessibility: Connected"
                enabledInSettings -> "Accessibility: Enabled (tap refresh or toggle off/on)"
                else -> "Accessibility: OFF (app launch & alarms still work)"
            },
            color = if (ready) Color(0xFF22C55E) else TextMuted,
            fontSize = 12.sp
        )
    }

    OutlinedButton(
        onClick = { NovaAccessibilityService.openAccessibilitySettings(context) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(modifier = Modifier.width(8.dp))
        Text("Open Accessibility Settings")
    }
    Text(
        text = "Android 13+ sideloaded APK: App Info → ⋮ → Allow restricted settings, then enable NOVA.",
        color = TextMuted,
        fontSize = 11.sp
    )
}

