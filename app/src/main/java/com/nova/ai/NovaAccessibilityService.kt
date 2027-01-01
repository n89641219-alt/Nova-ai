package com.nova.ai

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.lang.ref.WeakReference

class NovaAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceRef = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Scoped on-demand mode: no background logging or auto-triggers.
    }

    override fun onInterrupt() {
        NovaAgentState.triggerKillSwitch()
    }

    override fun onDestroy() {
        if (serviceRef?.get() === this) serviceRef = null
        super.onDestroy()
    }

    fun performSafeGlobal(actionCode: Int): Boolean {
        if (NovaAgentState.killSwitchActive) return false
        return performGlobalAction(actionCode)
    }

    fun tapByText(target: String): Boolean {
        if (NovaAgentState.killSwitchActive || target.isBlank()) return false
        val root = rootInActiveWindow ?: return false
        val matches = root.findAccessibilityNodeInfosByText(target)
        for (node in matches) {
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (NovaAgentState.killSwitchActive) return false
                if (current.isClickable) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        return false
    }

    fun scrollScreen(forward: Boolean): Boolean {
        if (NovaAgentState.killSwitchActive) return false
        val root = rootInActiveWindow ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        val action = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        while (queue.isNotEmpty() && visited < 80) {
            if (NovaAgentState.killSwitchActive) return false
            val node = queue.removeFirst()
            visited++
            if (node.isScrollable && node.performAction(action)) return true
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    companion object {
        @Volatile
        private var serviceRef: WeakReference<NovaAccessibilityService>? = null

        fun getInstance(): NovaAccessibilityService? = serviceRef?.get()

        fun isServiceEnabled(context: Context): Boolean {
            val full = "${context.packageName}/${NovaAccessibilityService::class.java.name}"
            val shortName = "${context.packageName}/.${NovaAccessibilityService::class.java.simpleName}"
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any {
                it.equals(full, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
            }
        }

        fun openAccessibilitySettings(context: Context) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }
}
