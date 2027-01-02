package com.nova.ai

import android.accessibilityservice.AccessibilityService
import android.app.DownloadManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.Settings
import org.json.JSONObject
import java.util.Calendar

enum class AgentActionType {
    OPEN_APP,
    SET_ALARM,
    SET_TIMER,
    ADD_REMINDER,
    OPEN_SETTINGS,
    OPEN_DOWNLOADS,
    WEB_SEARCH,
    OPEN_URL,
    GLOBAL_BACK,
    GLOBAL_HOME,
    GLOBAL_RECENTS,
    GLOBAL_NOTIFICATIONS,
    TAP_TEXT,
    SCROLL_DOWN,
    SCROLL_UP,
    CALL_CONTACT,
    PLAY_MEDIA,
    SEND_WHATSAPP,
    READ_SCREEN,
    TYPE_TEXT
    
}

data class PendingAgentAction(
    val type: AgentActionType,
    val target: String = "",
    val message: String = "",
    val hour: Int = -1,
    val minute: Int = -1,
    val seconds: Int = 0,
    val summary: String = ""
)

object NovaAgentState {
    @Volatile
    var killSwitchActive: Boolean = false
        private set

    fun triggerKillSwitch() {
        killSwitchActive = true
    }

    fun resetKillSwitch() {
        killSwitchActive = false
    }
}

object NovaAgentEngine {
        const val AGENT_SYSTEM_PROMPT =
        "When the user explicitly asks to perform a phone action (open app, call someone, send a WhatsApp message, play a song/video on YouTube, set alarm/timer, add reminder, " +
        "open settings/downloads, web search, open website URL, press back/home/recents/notifications, " +
        "tap visible text, or scroll), reply briefly and append ONE tag at the very end:\n" +
        "[[NOVA_ACTION:{\"type\":\"OPEN_APP|CALL_CONTACT|SEND_WHATSAPP|PLAY_MEDIA|SET_ALARM|SET_TIMER|ADD_REMINDER|OPEN_SETTINGS|OPEN_DOWNLOADS|" +
        "WEB_SEARCH|OPEN_URL|GLOBAL_BACK|GLOBAL_HOME|GLOBAL_RECENTS|GLOBAL_NOTIFICATIONS|TAP_TEXT|SCROLL_DOWN|SCROLL_UP\"," +
        "\"target\":\"\",\"message\":\"\",\"hour\":-1,\"minute\":-1,\"seconds\":0,\"summary\":\"Short human summary\"}]]\n" +
        "For CALL_CONTACT put contact name or phone number in target. For SEND_WHATSAPP put contact name or phone number in target and the text in message. " +
        "For PLAY_MEDIA put song/video name in target. For OPEN_SETTINGS target use general, wifi, bluetooth, or accessibility. Never append this tag for normal chat." +
        "Never invent or guess messages or notifications. Always use OPEN_APP when asked to open any app. " +
        "When asked to read messages or see what is on WhatsApp/any app, use READ_SCREEN with the app name in target (e.g. target=\"WhatsApp\"). Use TYPE_TEXT with text in message to type into the active input box."
    
    fun extractActionFromReply(rawReply: String): Pair<String, PendingAgentAction?> {
        val startTag = "[[NOVA_ACTION:"
        val startIdx = rawReply.indexOf(startTag)
        if (startIdx == -1) return rawReply.trim() to null
        val endIdx = rawReply.indexOf("]]", startIdx + startTag.length)
        if (endIdx == -1) return rawReply.trim() to null

        val cleanText = (rawReply.substring(0, startIdx) + rawReply.substring(endIdx + 2)).trim()
        val jsonStr = rawReply.substring(startIdx + startTag.length, endIdx).trim()

        val parsed = try {
            val obj = JSONObject(jsonStr)
            val typeName = obj.optString("type").trim().uppercase()
            val type = AgentActionType.entries.firstOrNull { it.name == typeName } ?: return cleanText to null
            val target = obj.optString("target").trim()
            val message = obj.optString("message").trim()
            val hour = obj.optInt("hour", -1)
            val minute = obj.optInt("minute", -1)
            val seconds = obj.optInt("seconds", 0)
            val summary = obj.optString("summary").trim().ifBlank {
                "${type.name.replace('_', ' ')}${if (target.isNotBlank()) ": $target" else ""}"
            }
            PendingAgentAction(type, target, message, hour, minute, seconds, summary)
        } catch (_: Exception) {
            null
        }
        return cleanText to parsed
    }

    fun execute(context: Context, action: PendingAgentAction): Result<String> {
        if (NovaAgentState.killSwitchActive) {
            return Result.failure(IllegalStateException("Kill switch active — action cancelled."))
        }
        return runCatching {
            when (action.type) {
                AgentActionType.OPEN_APP -> launchAppByName(context, action.target)
                AgentActionType.SET_ALARM -> setAlarm(context, action)
                AgentActionType.SET_TIMER -> setTimer(context, action)
                AgentActionType.ADD_REMINDER -> addReminder(context, action)
                AgentActionType.OPEN_SETTINGS -> openSettings(context, action.target)
                AgentActionType.SEND_WHATSAPP -> sendWhatsAppMessage(context, action.target, action.message)
                AgentActionType.READ_SCREEN -> readAppScreen(context, action.target)
                AgentActionType.TYPE_TEXT -> typeIntoFocusedField(action.message.ifBlank { action.target })
                AgentActionType.CALL_CONTACT -> callContactOrNumber(context, action.target)
                AgentActionType.PLAY_MEDIA -> playMedia(context, action.target)
                AgentActionType.OPEN_DOWNLOADS -> {
                 context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    "Opened Downloads."
                }
                AgentActionType.WEB_SEARCH -> {
                    val intent = Intent(Intent.ACTION_WEB_SEARCH)
                        .putExtra(SearchManager.QUERY, action.target.ifBlank { action.message })
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    "Searching: ${action.target.ifBlank { action.message }}"
                }
                AgentActionType.OPEN_URL -> openSafeUrl(context, action.target)
                AgentActionType.GLOBAL_BACK -> runGlobal(AccessibilityService.GLOBAL_ACTION_BACK, "Back pressed.")
                AgentActionType.GLOBAL_HOME -> runGlobal(AccessibilityService.GLOBAL_ACTION_HOME, "Home opened.")
                AgentActionType.GLOBAL_RECENTS -> runGlobal(AccessibilityService.GLOBAL_ACTION_RECENTS, "Recents opened.")
                AgentActionType.GLOBAL_NOTIFICATIONS -> runGlobal(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS, "Notifications opened.")
                AgentActionType.TAP_TEXT -> {
                    val svc = requireAccessibility()
                    if (svc.tapByText(action.target)) "Tapped '${action.target}'."
                    else error("Text '${action.target}' not found or not clickable.")
                }
                AgentActionType.SCROLL_DOWN -> {
                    if (requireAccessibility().scrollScreen(forward = true)) "Scrolled down."
                    else error("No scrollable area found.")
                }
                AgentActionType.SCROLL_UP -> {
                    if (requireAccessibility().scrollScreen(forward = false)) "Scrolled up."
                    else error("No scrollable area found.")
                }
            }
        }
    }

    private fun launchAppByName(context: Context, rawName: String): String {
        val query = rawName.trim().lowercase()
        if (query.isBlank()) error("App name missing.")
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, 0)
        val match = apps.firstOrNull { it.loadLabel(pm).toString().lowercase() == query }
            ?: apps.firstOrNull { it.loadLabel(pm).toString().lowercase().contains(query) }
            ?: apps.firstOrNull { it.activityInfo.packageName.lowercase().contains(query) }
            ?: error("App '$rawName' not found on device.")
        val launchIntent = pm.getLaunchIntentForPackage(match.activityInfo.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: error("Unable to launch '$rawName'.")
        context.startActivity(launchIntent)
        return "Opened ${match.loadLabel(pm)}."
    }

    private fun setAlarm(context: Context, action: PendingAgentAction): String {
        if (action.hour !in 0..23 || action.minute !in 0..59) error("Invalid alarm time.")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, action.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, action.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, action.message.ifBlank { "NOVA Alarm" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return "Alarm opened for %02d:%02d.".format(action.hour, action.minute)
    }

    private fun setTimer(context: Context, action: PendingAgentAction): String {
        if (action.seconds <= 0) error("Timer seconds must be greater than 0.")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, action.seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, action.message.ifBlank { "NOVA Timer" })
            .putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return "Timer opened for ${action.seconds}s."
    }

    private fun addReminder(context: Context, action: PendingAgentAction): String {
        val intent = Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.Events.TITLE, action.message.ifBlank { action.target.ifBlank { "NOVA Reminder" } })
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (action.hour in 0..23 && action.minute in 0..59) {
            val cal = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, action.hour)
                set(Calendar.MINUTE, action.minute)
                set(Calendar.SECOND, 0)
                if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
            }
            intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, cal.timeInMillis)
        }
        context.startActivity(intent)
        return "Reminder draft opened in Calendar."
    }

    private fun openSettings(context: Context, target: String): String {
        val screen = when (target.lowercase()) {
            "wifi", "wi-fi" -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
            "accessibility" -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        context.startActivity(Intent(screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened Settings."
    }

    private fun openSafeUrl(context: Context, rawUrl: String): String {
        val url = rawUrl.trim()
        if (!url.startsWith("https://") && !url.startsWith("http://")) {
            error("Only http/https links are allowed.")
        }
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return "Opened link."
    }

    private fun runGlobal(code: Int, successMsg: String): String {
        if (requireAccessibility().performSafeGlobal(code)) return successMsg
        error("Action stopped or failed.")
    }

    private fun requireAccessibility(): NovaAccessibilityService {
        return NovaAccessibilityService.getInstance()
            ?: error("Enable NOVA Accessibility Service in Android Settings first.")
    }
        private fun callContactOrNumber(context: Context, rawTarget: String): String {
        val clean = rawTarget.trim()
        if (clean.isBlank()) throw IllegalArgumentException("Contact name or phone number is missing.")

        val digitsOnly = clean.filter { it.isDigit() || it == '+' }
        val isPhoneNumber = digitsOnly.length >= 3 && clean.none { it.isLetter() }

        val phoneNumber = if (isPhoneNumber) {
            digitsOnly
        } else {
            val hasContactsPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CONTACTS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                throw IllegalStateException("Contacts permission required. App Info -> Permissions -> Contacts allow karo.")
            }
            var found: String? = null
            val cursor = context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$clean%"),
                null
            )
            cursor?.use {
                if (it.moveToFirst()) found = it.getString(0)
            }
            found ?: throw IllegalArgumentException("Contact '$clean' not found.")
        }

        val hasCallPerm = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.CALL_PHONE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

        val intentAction = if (hasCallPerm) Intent.ACTION_CALL else Intent.ACTION_DIAL
        val intent = Intent(intentAction, Uri.parse("tel:${Uri.encode(phoneNumber)}")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return if (hasCallPerm) "Calling $clean ($phoneNumber)." else "Opened dialer for $clean ($phoneNumber)."
    }

    private fun playMedia(context: Context, rawQuery: String): String {
        val query = rawQuery.trim()
        if (query.isBlank()) throw IllegalArgumentException("Song or video name is missing.")
        val playIntent = Intent(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
               android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (NovaAgentState.killSwitchActive) return@postDelayed
                val root = NovaAccessibilityService.getInstance()?.rootInActiveWindow ?: return@postDelayed
                val videoNode = findFirstYouTubeVideo(root)
                videoNode?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            }, 2500L)
                        
            putExtra(SearchManager.QUERY, query)
            setPackage("com.google.android.youtube")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(playIntent)
            "Playing '$query' on YouTube."
        } catch (_: Exception) {
            val fallback = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://www.youtube.com/results?search_query=${Uri.encode(query)}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
            "Searching '$query' on YouTube."
            }
        }
    
        private fun sendWhatsAppMessage(context: Context, rawTarget: String, rawMessage: String): String {
        val clean = rawTarget.trim()
        if (clean.isBlank()) throw IllegalArgumentException("Contact name or phone number is missing.")

        val digitsOnly = clean.filter { it.isDigit() || it == '+' }
        val isPhoneNumber = digitsOnly.length >= 3 && clean.none { it.isLetter() }

        val phoneNumber = if (isPhoneNumber) {
            digitsOnly
        } else {
            val hasContactsPerm = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.READ_CONTACTS
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasContactsPerm) {
                throw IllegalStateException("Contacts permission required.")
            }
            var found: String? = null
            val cursor = context.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
                arrayOf("%$clean%"),
                null
            )
            cursor?.use {
                if (it.moveToFirst()) found = it.getString(0)
            }
            found ?: throw IllegalArgumentException("Contact '$clean' not found.")
        }

        val pureDigits = phoneNumber.filter { it.isDigit() }
        val waNumber = if (pureDigits.length == 10) "91$pureDigits" else pureDigits
        val url = "https://api.whatsapp.com/send?phone=$waNumber&text=${Uri.encode(rawMessage.trim())}"

        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            setPackage("com.whatsapp")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: Exception) {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        fun tryClickSend(attempt: Int) {
            if (NovaAgentState.killSwitchActive || attempt > 6) return
            val root = NovaAccessibilityService.getInstance()?.rootInActiveWindow
            if (root != null) {
                val byId = root.findAccessibilityNodeInfosByViewId("com.whatsapp:id/send")
                    ?.firstOrNull { it.isClickable }
                val byDesc = findClickableByDesc(root, "send")
                val target = byId ?: byDesc
                if (target != null) {
                    target.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
                    return
                }
            }
            handler.postDelayed({ tryClickSend(attempt + 1) }, 1000L)
        }
        handler.postDelayed({ tryClickSend(1) }, 1500L)


            return "Sending WhatsApp message to $clean."
    }
            private fun findClickableByDesc(
        node: android.view.accessibility.AccessibilityNodeInfo,
        keyword: String
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString()?.lowercase() ?: ""
        if (desc == keyword && node.isClickable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findClickableByDesc(child, keyword)
            if (found != null) return found
        }
        return null
        
       }
                 private fun readAppScreen(context: Context, appName: String): String {
        if (appName.isNotBlank()) {
            launchAppByName(context, appName)
            Thread.sleep(2200L)
        }
        val root = requireAccessibility().rootInActiveWindow
            ?: error("Could not read current screen.")
        val texts = mutableListOf<String>()
        fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
            node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { texts.add(it) }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { collect(it) }
            }
        }
        collect(root)
        if (texts.isEmpty()) return "No readable text found on screen."
        return "Screen text: " + texts.distinct().take(25).joinToString(" | ")
    }

    private fun findFirstYouTubeVideo(
        node: android.view.accessibility.AccessibilityNodeInfo
    ): android.view.accessibility.AccessibilityNodeInfo? {
        val desc = node.contentDescription?.toString() ?: ""
        if (node.isClickable && desc.contains("ago", ignoreCase = true) && !desc.contains("Sponsored", ignoreCase = true)) {
            return node
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findFirstYouTubeVideo(child)
            if (found != null) return found
        }
        return null
    }

    private fun typeIntoFocusedField(text: String): String {
        if (text.isBlank()) error("Text to type is missing.")
        val root = requireAccessibility().rootInActiveWindow
            ?: error("No active window found.")
        val inputNode = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findEditableNode(root)
            ?: error("No text box found on screen.")
        val args = android.os.Bundle().apply {
            putCharSequence(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                text
            )
        }
        inputNode.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        return "Typed '$text'."
    }

    private fun findEditableNode(
        node: android.view.accessibility.AccessibilityNodeInfo
    ): android.view.accessibility.AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            val found = findEditableNode(child)
            if (found != null) return found
        }
        return null
    }
}
   
        
    


