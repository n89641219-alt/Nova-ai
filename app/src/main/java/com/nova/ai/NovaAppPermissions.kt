package com.nova.ai

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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

data class InstalledAppInfo(
    val label: String,
    val packageName: String
)

object NovaAppPermissions {
    private const val PREFS_NAME = "nova_app_permissions"
    private const val KEY_ALLOW_ALL = "allow_all_apps"
    private const val KEY_ALLOWED_PKGS = "allowed_packages"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAllowAll(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ALLOW_ALL, false)

    fun setAllowAll(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ALLOW_ALL, enabled).apply()
    }

    fun getAllowedPackages(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_ALLOWED_PKGS, emptySet())?.toSet() ?: emptySet()

    fun setPackageAllowed(context: Context, packageName: String, allowed: Boolean) {
        val current = getAllowedPackages(context).toMutableSet()
        if (allowed) current.add(packageName) else current.remove(packageName)
        prefs(context).edit().putStringSet(KEY_ALLOWED_PKGS, current).apply()
    }

    fun getInstalledApps(context: Context): List<InstalledAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty().ifBlank { pkg }
                InstalledAppInfo(label = label, packageName = pkg)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    fun resolvePackageName(context: Context, target: String): String? {
        val clean = target.trim()
        if (clean.isBlank()) return null
        val pm = context.packageManager
        if (pm.getLaunchIntentForPackage(clean) != null) return clean

        val apps = getInstalledApps(context)
        val lower = clean.lowercase()
        val shortHint = lower.substringAfterLast('.')
        return apps.firstOrNull { it.label.equals(clean, ignoreCase = true) }?.packageName
            ?: apps.firstOrNull { it.label.lowercase().contains(lower) || it.label.lowercase().contains(shortHint) }?.packageName
            ?: apps.firstOrNull { it.packageName.lowercase().contains(lower) || it.packageName.lowercase().contains(shortHint) }?.packageName
    }

    fun isActionAutoAllowed(context: Context, action: PendingAgentAction): Boolean {
        if (isAllowAll(context)) return true
        if (action.type == AgentActionType.OPEN_APP) {
            val resolved = resolvePackageName(context, action.target) ?: action.target
            return resolved in getAllowedPackages(context)
        }
        return false
    }
}

@Composable
internal fun NovaAllowedAppsSection() {
    val context = LocalContext.current
    var showDialog by remember { mutableStateOf(false) }
    var allowAll by remember { mutableStateOf(NovaAppPermissions.isAllowAll(context)) }
    var allowedPkgs by remember { mutableStateOf(NovaAppPermissions.getAllowedPackages(context)) }

    OutlinedButton(
        onClick = {
            allowAll = NovaAppPermissions.isAllowAll(context)
            allowedPkgs = NovaAppPermissions.getAllowedPackages(context)
            showDialog = true
        },
        modifier = Modifier.fillMaxWidth()
    ) {
        val summary = if (allowAll) "All Apps Allowed" else "${allowedPkgs.size} Apps Allowed"
        Text("Manage Allowed Apps ($summary)")
    }

    if (showDialog) {
        var searchQuery by remember { mutableStateOf("") }
        val installedApps = remember { NovaAppPermissions.getInstalledApps(context) }
        val filtered = remember(searchQuery, installedApps) {
            if (searchQuery.isBlank()) installedApps
            else installedApps.filter {
                it.label.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
            }
        }

        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text("Allowed Apps & Auto-Run", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Allow All Apps & Actions", fontWeight = FontWeight.Medium, fontSize = 14.sp)
                            Text(
                                "Skip confirmation popup for all actions",
                                fontSize = 12.sp,
                                color = Color.Gray
                            )
                        }
                        Switch(
                            checked = allowAll,
                            onCheckedChange = { checked ->
                                allowAll = checked
                                NovaAppPermissions.setAllowAll(context, checked)
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider()
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search apps...") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        items(filtered, key = { it.packageName }) { app ->
                            val isAllowed = allowAll || app.packageName in allowedPkgs
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(app.packageName, fontSize = 11.sp, color = Color.Gray)
                                }
                                Switch(
                                    checked = isAllowed,
                                    enabled = !allowAll,
                                    onCheckedChange = { checked ->
                                        NovaAppPermissions.setPackageAllowed(context, app.packageName, checked)
                                        allowedPkgs = NovaAppPermissions.getAllowedPackages(context)
                                    }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showDialog = false }) {
                    Text("Done")
                }
            }
        )
    }
}
