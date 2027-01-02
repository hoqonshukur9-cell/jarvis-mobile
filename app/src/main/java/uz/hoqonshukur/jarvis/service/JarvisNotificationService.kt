package uz.hoqonshukur.jarvis.service

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import uz.hoqonshukur.jarvis.core.FuzzyMatcher
import uz.hoqonshukur.jarvis.core.JarvisLogBus

data class IncomingMessengerMsg(
    val id: String,
    val appTag: String,
    val packageName: String,
    val sender: String,
    val groupName: String?,
    val text: String,
    val isVoice: Boolean,
    val timestampMs: Long,
    val replyAction: Notification.Action?,
    val remoteInput: RemoteInput?
)

object MessengerInbox {
    private val messages = mutableListOf<IncomingMessengerMsg>()

    @Volatile
    var isConnected: Boolean = false

    @Volatile
    var lastActiveSender: String? = null

    @Volatile
    var lastActiveApp: String = "Telegram"

    fun add(msg: IncomingMessengerMsg) {
        synchronized(messages) {
            val dup = messages.any {
                it.packageName == msg.packageName &&
                    it.sender == msg.sender &&
                    it.groupName == msg.groupName &&
                    it.text == msg.text &&
                    kotlin.math.abs(it.timestampMs - msg.timestampMs) < 5000L
            }
            if (dup) return
            messages.add(0, msg)
            if (messages.size > 80) {
                messages.removeAt(messages.lastIndex)
            }
            lastActiveSender = msg.groupName ?: msg.sender
            lastActiveApp = msg.appTag
        }
    }

    fun getPersonalMessages(appFilter: String? = null, maxAgeMs: Long = 12 * 3600_000L): List<IncomingMessengerMsg> {
        val now = System.currentTimeMillis()
        return synchronized(messages) {
            messages.filter { m ->
                m.groupName == null &&
                    (now - m.timestampMs <= maxAgeMs) &&
                    (appFilter == null || m.appTag.equals(appFilter, ignoreCase = true))
            }
        }
    }

    fun getGroupMessages(groupQuery: String?, maxAgeMs: Long = 12 * 3600_000L): List<IncomingMessengerMsg> {
        val now = System.currentTimeMillis()
        return synchronized(messages) {
            messages.filter { m ->
                m.groupName != null &&
                    (now - m.timestampMs <= maxAgeMs) &&
                    (groupQuery.isNullOrBlank() || FuzzyMatcher.isNameSimilar(groupQuery, m.groupName))
            }
        }
    }

    fun findReplyableFor(query: String?): IncomingMessengerMsg? {
        return synchronized(messages) {
            if (query.isNullOrBlank()) {
                messages.firstOrNull { it.replyAction != null && it.remoteInput != null }
            } else {
                messages.firstOrNull { m ->
                    m.replyAction != null && m.remoteInput != null && (
                        FuzzyMatcher.isNameSimilar(query, m.sender) ||
                            (m.groupName != null && FuzzyMatcher.isNameSimilar(query, m.groupName))
                    )
                }
            }
        }
    }

    fun sendDirectReply(msg: IncomingMessengerMsg, replyText: String): Boolean {
        val action = msg.replyAction ?: return false
        val remoteInput = msg.remoteInput ?: return false
        val pendingIntent = action.actionIntent ?: return false
        val svc = JarvisNotificationService.instance ?: return false
        return try {
            val fillIn = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, replyText)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillIn, bundle)
            pendingIntent.send(svc, 0, fillIn)
            JarvisLogBus.post("[DIRECT REPLY] ${msg.appTag} -> ${msg.groupName ?: msg.sender}: $replyText")
            true
        } catch (e: Exception) {
            JarvisLogBus.post("[DIRECT REPLY XATO] ${e.message}")
            false
        }
    }
}

class JarvisNotificationService : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: JarvisNotificationService? = null

        private val TELEGRAM_PKGS = setOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.telegram.plus",
            "tw.nekomimi.nekogram",
            "org.thunderdog.challegram",
            "org.vidogram.messenger"
        )
        private val WHATSAPP_PKGS = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val INSTAGRAM_PKGS = setOf("com.instagram.android")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        MessengerInbox.isConnected = true
        syncActiveNotifications()
        JarvisLogBus.post("[NOTIF] Xabarlar kuzatuvchisi ulandi.")
    }

    fun syncActiveNotifications() {
        try {
            val list = activeNotifications ?: return
            for (sbn in list) {
                onNotificationPosted(sbn)
            }
        } catch (_: Exception) {
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        MessengerInbox.isConnected = false
        if (instance == this) instance = null
    }

    override fun onDestroy() {
        super.onDestroy()
        MessengerInbox.isConnected = false
        if (instance == this) instance = null
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        val appTag = when {
            pkg in TELEGRAM_PKGS -> "Telegram"
            pkg in WHATSAPP_PKGS -> "WhatsApp"
            pkg in INSTAGRAM_PKGS -> "Instagram"
            pkg.contains("messaging") || pkg.contains("mms") -> "SMS"
            else -> return
        }

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras ?: return
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val isGroupExtra = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)

        if (rawTitle.isBlank() || rawText.isBlank()) return
        val lowerText = rawText.lowercase()
        if (lowerText.contains("checking for new messages") || lowerText.contains("обновление")) return

        var sender = rawTitle
        var groupName: String? = null
        var body = rawText

        if (isGroupExtra || convTitle.isNotBlank()) {
            groupName = convTitle.ifBlank { rawTitle }
            val colonIdx = rawText.indexOf(": ")
            if (colonIdx in 1..40) {
                sender = rawText.substring(0, colonIdx).trim()
                body = rawText.substring(colonIdx + 2).trim()
            } else if (rawTitle.contains(": ")) {
                val parts = rawTitle.split(": ", limit = 2)
                groupName = parts[0].trim()
                sender = parts[1].trim()
            }
        } else if (rawTitle.contains(": ")) {
            val parts = rawTitle.split(": ", limit = 2)
            groupName = parts[0].trim()
            sender = parts[1].trim()
        } else if (rawTitle.contains(" @ ")) {
            val parts = rawTitle.split(" @ ", limit = 2)
            sender = parts[0].trim()
            groupName = parts[1].trim()
        }

        val voiceHints = listOf("голосовое сообщение", "voice message", "ovozli xabar", "аудиосообщение", "🎤")
        val isVoice = voiceHints.any { body.lowercase().contains(it) }

        var replyAction: Notification.Action? = null
        var remoteInput: RemoteInput? = null
        notif.actions?.forEach { act ->
            val ri = act.remoteInputs?.firstOrNull()
            if (ri != null && replyAction == null) {
                replyAction = act
                remoteInput = ri
            }
        }

        val msg = IncomingMessengerMsg(
            id = "${sbn.key}_${sbn.postTime}",
            appTag = appTag,
            packageName = pkg,
            sender = sender,
            groupName = groupName,
            text = body,
            isVoice = isVoice,
            timestampMs = sbn.postTime,
            replyAction = replyAction,
            remoteInput = remoteInput
        )
        MessengerInbox.add(msg)
    }
}
