package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService
import uz.hoqonshukur.jarvis.service.MessengerInbox
import java.net.URLEncoder

sealed class PendingMessengerAction(val createdAtMs: Long = System.currentTimeMillis()) {
    data class AwaitTelegramBody(val targetQueries: List<String>, val displayName: String, val phone: String?) : PendingMessengerAction()
    data class AwaitWhatsAppBody(val displayName: String, val phone: String) : PendingMessengerAction()
}

object MessengerSessionState {
    @Volatile
    var pending: PendingMessengerAction? = null

    fun getActive(): PendingMessengerAction? {
        val cur = pending ?: return null
        if (System.currentTimeMillis() - cur.createdAtMs > 90_000L) {
            pending = null
            return null
        }
        return cur
    }

    fun clear() {
        pending = null
    }
}

class MessengerController(
    private val context: Context,
    private val comm: CommunicationController
) {
    private val prefs = JarvisPrefs(context.applicationContext)

    fun handlePendingIfAny(rawInput: String): Pair<String, String>? {
        val pending = MessengerSessionState.getActive() ?: return null
        val norm = FuzzyMatcher.normalizeInput(rawInput)
        val cancelWords = listOf("bekor", "otmena", "to'xta", "toxta", "kerak emas", "kerakmas", "yuborma")
        if (cancelWords.any { norm.contains(it) }) {
            MessengerSessionState.clear()
            return Pair("CANCELLED", "Xo'p bo'ladi shepim, bekor qilindi.")
        }

        val body = rawInput.trim()
        if (body.isBlank()) {
            return Pair("MSG_WAIT", "Matn eshitilmadi shepim, xabar matnini qayta ayting.")
        }

        MessengerSessionState.clear()
        return when (pending) {
            is PendingMessengerAction.AwaitTelegramBody -> {
                executeTelegramSend(pending.targetQueries, pending.displayName, pending.phone, body)
            }
            is PendingMessengerAction.AwaitWhatsAppBody -> {
                executeWhatsAppSend(pending.phone, pending.displayName, body)
            }
        }
    }

    fun saveTelegramAliasCommand(rawCommand: String): Pair<String, String> {
        val clean = rawCommand.trim()
            .replace(Regex("""^(?:jarvis|iroda)?\s*(?:telegramda|telegramdan|telegramga|telegram|tgda|tg)?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
        val rx = Regex("""(.+?)\s+(?:ni|di|ning)?\s*([@\w.\-]+(?:\s+[@\w.\-]+)?)\s+deb\s+(?:eslab qol|saqla|yozib qoy|yozib qo'y|bog'la|bogla)""", RegexOption.IGNORE_CASE)
        val m = rx.find(clean)
        if (m == null) {
            return Pair("ALIAS_HELP", "Shepim, misol uchun: Telegramda Azizbekni King 07 deb eslab qol deng.")
        }
        val spoken = m.groupValues[1].trim().removeSuffix("ni").removeSuffix("di").trim()
        val nick = m.groupValues[2].trim().removePrefix("@")
        if (spoken.isBlank() || nick.isBlank()) {
            return Pair("ALIAS_HELP", "Shepim, ism va Telegram nikini aniq ayting.")
        }
        prefs.saveTelegramAlias(spoken, nick)
        JarvisLogBus.post("[TG NIK] $spoken -> $nick")
        return Pair("TG_ALIAS_SAVED", "Xo'p bo'ladi shepim, Telegramda $spoken ni $nick deb eslab qoldim.")
    }

    fun buildSearchVariants(rawTarget: String): List<String> {
        val base = rawTarget.trim()
        if (base.isBlank()) return emptyList()
        val variants = linkedSetOf<String>()
        prefs.resolveTelegramAlias(base)?.let { variants.add(it) }
        variants.add(base)

        if (base.lowercase().contains("h")) {
            variants.add(base.replace('h', 'x').replace('H', 'X'))
        }
        if (base.lowercase().contains("x")) {
            variants.add(base.replace('x', 'h').replace('X', 'H'))
        }

        val cyr = latinToCyrillicBasic(base)
        if (cyr.isNotBlank() && cyr != base) {
            variants.add(cyr)
        }
        return variants.toList()
    }

    private fun latinToCyrillicBasic(src: String): String {
        val s = src.lowercase()
            .replace("sh", "ш").replace("ch", "ч")
            .replace("o'", "ў").replace("g'", "ғ")
            .replace("ya", "я").replace("yo", "ё").replace("yu", "ю")
        val map = mapOf(
            'a' to 'а', 'b' to 'б', 'd' to 'д', 'e' to 'е', 'f' to 'ф', 'g' to 'г',
            'h' to 'х', 'i' to 'и', 'j' to 'ж', 'k' to 'к', 'l' to 'л', 'm' to 'м',
            'n' to 'н', 'o' to 'о', 'p' to 'п', 'q' to 'қ', 'r' to 'р', 's' to 'с',
            't' to 'т', 'u' to 'у', 'v' to 'в', 'x' to 'х', 'y' to 'й', 'z' to 'з'
        )
        val sb = StringBuilder()
        for (ch in s) sb.append(map[ch] ?: ch)
        return sb.toString()
    }

    fun handleTelegramSendCommand(rawCommand: String): Pair<String, String> {
        val (targetRaw, bodyText) = extractTargetAndBody(rawCommand)
        val explicitPhone = comm.extractPhoneFromText(targetRaw) ?: comm.extractPhoneFromText(rawCommand)

        val resolvedAlias = if (targetRaw.isNotBlank()) prefs.resolveTelegramAlias(targetRaw) else null
        val displayName = resolvedAlias ?: targetRaw.ifBlank {
            explicitPhone?.let { comm.prettyPhone(it) } ?: MessengerInbox.lastActiveSender.orEmpty()
        }

        if (displayName.isBlank()) {
            return Pair("TG_NO_TARGET", "Shepim, Telegramda kimga yozishni ayting. Masalan: Telegramdan Hamidulloga ertaga ko'rishamiz deb yozvor.")
        }

        val contactPhone = explicitPhone ?: comm.findContact(displayName)?.phone
        val variants = buildSearchVariants(displayName)

        if (bodyText.isBlank()) {
            MessengerSessionState.pending = PendingMessengerAction.AwaitTelegramBody(variants, displayName, contactPhone)
            return Pair("TG_WAIT_BODY", "Xo'p shepim, Telegramda $displayName ga nima deb yozay? Matnni ayting.")
        }

        return executeTelegramSend(variants, displayName, contactPhone, bodyText)
    }

    private fun executeTelegramSend(
        queries: List<String>,
        displayName: String,
        phone: String?,
        body: String
    ): Pair<String, String> {
        val replyable = MessengerInbox.findReplyableFor(displayName)
        if (replyable != null && replyable.appTag == "Telegram") {
            if (MessengerInbox.sendDirectReply(replyable, body)) {
                return Pair("TG_DIRECT_REPLY", "Xo'p bo'ladi shepim, Telegramda ${replyable.groupName ?: replyable.sender} ga javob jo'natildi.")
            }
        }

        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, Telegramga xabar yozish uchun Ruxsatlardan Maxsus imkoniyatlarni yoqing.")

        if (phone != null && displayName.any { it.isDigit() }) {
            val cleanDigits = phone.filter { it.isDigit() }
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$cleanDigits")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                acc.sendTelegramAfterDeepLink(body, displayName) { _, msg ->
                    JarvisAsyncSpeaker.speak(msg, "TELEGRAM")
                }
                return Pair("TG_PHONE_SEND", "Xo'p shepim, Telegramda $displayName chatini ochib yozyapman.")
            } catch (_: Exception) {
            }
        }

        acc.sendTelegramViaSearch(queries, body) { ok, msg ->
            if (!ok && phone != null) {
                val cleanDigits = phone.filter { it.isDigit() }
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$cleanDigits")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                    acc.sendTelegramAfterDeepLink(body, displayName) { _, msg2 ->
                        JarvisAsyncSpeaker.speak(msg2, "TELEGRAM")
                    }
                    return@sendTelegramViaSearch
                } catch (_: Exception) {
                }
            }
            JarvisAsyncSpeaker.speak(msg, "TELEGRAM")
        }
        return Pair("TG_SENDING($displayName)", "Xo'p shepim, Telegramda $displayName ni topib yozyapman.")
    }

    fun handleWhatsAppSendCommand(rawCommand: String): Pair<String, String> {
        val (targetRaw, bodyText) = extractTargetAndBody(rawCommand)
        val explicitPhone = comm.extractPhoneFromText(targetRaw) ?: comm.extractPhoneFromText(rawCommand)
        val contact = if (explicitPhone == null && targetRaw.isNotBlank()) comm.findContact(targetRaw) else null

        val targetPhone = explicitPhone ?: contact?.phone
        val displayName = contact?.name ?: explicitPhone?.let { comm.prettyPhone(it) } ?: targetRaw

        if (targetPhone == null) {
            return Pair("WA_NO_PHONE", "Shepim, WhatsApp uchun telefon raqami yoki kontakt nomini ayting.")
        }

        if (bodyText.isBlank()) {
            MessengerSessionState.pending = PendingMessengerAction.AwaitWhatsAppBody(displayName, targetPhone)
            return Pair("WA_WAIT_BODY", "Xo'p shepim, WhatsApp da $displayName ga nima deb yozay?")
        }

        return executeWhatsAppSend(targetPhone, displayName, bodyText)
    }

    private fun executeWhatsAppSend(phone: String, displayName: String, body: String): Pair<String, String> {
        val digits = phone.filter { it.isDigit() }
        return try {
            val encText = URLEncoder.encode(body, "UTF-8")
            val uri = Uri.parse("https://wa.me/$digits?text=$encText")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val acc = JarvisAccessibilityService.instance
            if (acc != null) {
                acc.clickWhatsAppSend(body, displayName) { _, msg ->
                    JarvisAsyncSpeaker.speak(msg, "WHATSAPP")
                }
                Pair("WA_SENDING", "Xo'p shepim, WhatsApp orqali $displayName ga yuboryapman.")
            } else {
                Pair("WA_OPENED", "Shepim, WhatsApp da $displayName chati matn bilan ochildi. Yuborish tugmasini bosing.")
            }
        } catch (e: Exception) {
            Pair("WA_ERR", "WhatsApp ochishda xatolik: ${e.message}")
        }
    }

    // "Shaxsiyga kir" / "Lichkamga kir" / "Shaxsiyimni och"
    fun handleOpenPersonalTab(): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, shaxsiy chatlarga kirish uchun Maxsus imkoniyatlarni yoqing.")
        acc.openTelegramFolderTab("personal", readRows = false) { msg ->
            JarvisAsyncSpeaker.speak(msg, "TG SHAXSIY")
        }
        return Pair("TG_OPEN_PERSONAL", "Xo'p shepim, shaxsiy chatlaringizga kiryapman.")
    }

    // "Guruhlarga kir" / "Guruhlarimga kir" / "Guruppalarimga kir"
    fun handleOpenGroupsTab(): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, guruhlarga kirish uchun Maxsus imkoniyatlarni yoqing.")
        acc.openTelegramFolderTab("groups", readRows = false) { msg ->
            JarvisAsyncSpeaker.speak(msg, "TG GURUHLAR")
        }
        return Pair("TG_OPEN_GROUPS", "Xo'p shepim, Telegram guruhlaringizga kiryapman.")
    }

    // "Shaxsiyimga kimlar yozibdi?" / "Lichkamga kim xabar jo'natgan?"
    fun handleReadPersonalMessages(rawCommand: String): Pair<String, String> {
        val low = rawCommand.lowercase()
        val forceOpenTelegram = low.contains("kirib") || low.contains("ochib") || low.contains("telegramga") || low.contains("telegramda")
        val personal = MessengerInbox.getPersonalMessages()

        if (!forceOpenTelegram && personal.isNotEmpty()) {
            val grouped = personal.groupBy { "${it.appTag}|${it.sender}" }.values.take(5)
            val parts = grouped.map { list ->
                val latest = list.first()
                if (latest.isVoice) {
                    "${latest.sender} (${latest.appTag}) ovozli xabar jo'natibdi"
                } else {
                    "${latest.sender} (${latest.appTag}): \"${latest.text.take(80)}\" deb yozibdi"
                }
            }
            val firstSender = grouped.first().first().sender
            MessengerInbox.lastActiveSender = firstSender
            val hasVoice = grouped.any { it.first().isVoice }
            val hint = if (hasVoice) " Ovozli xabarni eshitish uchun 'ovozli xabarni och' deng." else " Javob yozish uchun 'unga ... deb yoz' deng."
            return Pair("INBOX_PERSONAL", "Shepim, shaxsiyingizga yozganlar: ${parts.joinToString(". ")}.$hint")
        }

        val acc = JarvisAccessibilityService.instance
        if (acc != null) {
            acc.openTelegramFolderTab("personal", readRows = true) { summary ->
                JarvisAsyncSpeaker.speak(summary, "TG SHAXSIY")
            }
            return Pair("TG_READ_PERSONAL", "Xo'p shepim, Telegram shaxsiy chatlaringizni tekshiryapman.")
        }

        return if (!MessengerInbox.isConnected) {
            Pair("NEED_NOTIF_PERM", "Shepim, xabarlarni o'qish uchun Ruxsatlar bo'limidan 6-band — Xabarlarni o'qish ruxsatini yoqing.")
        } else {
            Pair("INBOX_EMPTY", "Shepim, hozircha yangi shaxsiy xabar kelmagan.")
        }
    }

    // "Guruhlarimga kimlar yozibdi?" (umumiy ro'yxat) YOKI "Guruhlarimga kirib Ulfatlar guruhida kimlar yozibdi?" (aniq guruh)
    fun handleReadGroupMessages(rawCommand: String): Pair<String, String> {
        val groupQuery = extractGroupName(rawCommand)
        val inboxMsgs = MessengerInbox.getGroupMessages(groupQuery)
        val forceOpen = rawCommand.lowercase().contains("kirib") || rawCommand.lowercase().contains("och") || rawCommand.lowercase().contains("telegram")

        // 1. Agar aniq guruh nomi aytilmagan bo'lsa ("guruhlarimga kimlar yozibdi?", "guruppamga kimlar yozibdi?")
        if (groupQuery.isBlank()) {
            if (!forceOpen && inboxMsgs.isNotEmpty()) {
                val grouped = inboxMsgs.groupBy { it.groupName ?: "Guruh" }.entries.take(4)
                val lines = grouped.map { (gName, list) ->
                    val latest = list.first()
                    if (latest.isVoice) "$gName guruhida ${latest.sender} ovozli xabar jo'natibdi"
                    else "$gName guruhida ${latest.sender}: \"${latest.text.take(70)}\" deb yozibdi"
                }
                return Pair("INBOX_GROUPS_ALL", "Shepim, guruhlaringizda: ${lines.joinToString(". ")}.")
            }
            val acc = JarvisAccessibilityService.instance
                ?: return Pair("NEED_ACCESSIBILITY", "Shepim, guruhlarni ko'rish uchun Maxsus imkoniyatlarni yoqing.")
            acc.openTelegramFolderTab("groups", readRows = true) { summary ->
                JarvisAsyncSpeaker.speak(summary, "TG GURUHLAR")
            }
            return Pair("TG_READ_GROUPS_LIST", "Xo'p shepim, Telegram guruhlaringizni tekshiryapman.")
        }

        // 2. Aniq guruh nomi aytilgan ("Ulfatlar guruhida kimlar yozibdi?")
        if (!forceOpen && inboxMsgs.isNotEmpty()) {
            val gName = inboxMsgs.first().groupName ?: groupQuery
            val latestFive = inboxMsgs.take(5).reversed()
            var hasVoice = false
            val lines = latestFive.map { m ->
                if (m.isVoice) {
                    hasVoice = true
                    "${m.sender} ovozli xabar jo'natibdi"
                } else {
                    "${m.sender} \"${m.text.take(80)}\" deb yozibdi"
                }
            }
            MessengerInbox.lastActiveSender = gName
            val voiceHint = if (hasVoice) " Ovozli xabarni ochib eshittiraymi?" else ""
            return Pair("INBOX_GROUP", "Shepim, $gName guruhida: ${lines.joinToString(". ")}.$voiceHint")
        }

        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, guruh xabarlarini o'qish uchun Maxsus imkoniyatlar yoki Xabarlar ruxsatini yoqing.")

        val variants = buildSearchVariants(groupQuery)
        acc.readTelegramGroupMessages(variants) { summary ->
            JarvisAsyncSpeaker.speak(summary, "TG GURUH")
        }
        return Pair("TG_READ_GROUP($groupQuery)", "Xo'p shepim, $groupQuery guruhini ochib oxirgi xabarlarni o'qiyapman.")
    }

    fun handleQuickReply(rawCommand: String): Pair<String, String> {
        val (targetRaw, bodyText) = extractTargetAndBody(rawCommand)
        val isPronoun = targetRaw.isBlank() || listOf("unga", "shunga", "ulaga", "ularga", "o'shanga", "oshanga", "oxirgi").any {
            targetRaw.lowercase().contains(it)
        }
        val targetName = if (isPronoun) MessengerInbox.lastActiveSender.orEmpty() else targetRaw

        if (targetName.isBlank()) {
            return Pair("REPLY_NO_TARGET", "Shepim, kimga javob yozishni ayting.")
        }
        if (bodyText.isBlank()) {
            val variants = buildSearchVariants(targetName)
            MessengerSessionState.pending = PendingMessengerAction.AwaitTelegramBody(variants, targetName, comm.findContact(targetName)?.phone)
            return Pair("REPLY_WAIT_BODY", "Xo'p shepim, $targetName ga nima deb javob yozay?")
        }

        val replyable = MessengerInbox.findReplyableFor(if (isPronoun) null else targetName)
        if (replyable != null && MessengerInbox.sendDirectReply(replyable, bodyText)) {
            return Pair("DIRECT_REPLY_SENT", "Xo'p bo'ladi shepim, ${replyable.groupName ?: replyable.sender} ga javob jo'natildi.")
        }

        return executeTelegramSend(buildSearchVariants(targetName), targetName, comm.findContact(targetName)?.phone, bodyText)
    }

    fun handlePlayVoiceMessage(): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, ovozli xabarni ochish uchun Maxsus imkoniyatlar ruxsatini yoqing.")
        acc.playLatestVoiceMessageInOpenChat { _, msg ->
            JarvisAsyncSpeaker.speak(msg, "VOICE MSG")
        }
        return Pair("PLAY_VOICE_MSG", "Xo'p shepim, ovozli xabarni ochyapman.")
    }

    fun handleSendInCurrentChat(rawCommand: String): Pair<String, String> {
        val body = rawCommand.trim()
            .replace(Regex("""^(?:jarvis|iroda)?\s*(?:yozib jo'nat|yozib jonat|yozib yubor|shu chatga yoz|chatga yoz)\s*[:,\-]?\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (body.isBlank()) {
            return Pair("CHAT_SEND_EMPTY", "Shepim, nima deb yozib jo'natishni ayting.")
        }
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
        acc.sendMessageInCurrentChat(body) { _, msg ->
            JarvisAsyncSpeaker.speak(msg, "CHAT")
        }
        return Pair("CHAT_SEND", "Xo'p shepim, yozib jo'natyapman.")
    }

    private fun extractGroupName(raw: String): String {
        var s = FuzzyMatcher.normalizeInput(raw)
        val normPairs = listOf(
            "guruppalarimga" to "guruhlarimga", "guruppalarga" to "guruhlarga", "guruppalarimda" to "guruhlarimda",
            "guruppamga" to "guruhimga", "guruppamda" to "guruhimda", "guruppaga" to "guruhiga", "guruppada" to "guruhida", "guruppa" to "guruh",
            "gruppalarimga" to "guruhlarimga", "gruppalarga" to "guruhlarga", "gruppamga" to "guruhimga", "gruppaga" to "guruhiga", "gruppada" to "guruhida", "gruppa" to "guruh",
            "guruxlarimga" to "guruhlarimga", "guruxlarga" to "guruhlarga", "guruximda" to "guruhimda", "guruximga" to "guruhimga", "guruxga" to "guruhga", "guruxda" to "guruhda", "gurux" to "guruh"
        )
        for ((from, to) in normPairs) s = s.replace(from, to)

        val remove = listOf(
            "telegramdagi", "telegramdan", "telegramga", "telegram", "tgda", "tg",
            "guruhlarimga kirib", "guruhlarga kirib", "guruhlarimga", "guruhlarimda", "guruhlarimdan", "guruhlarim",
            "guruhlarga", "guruhlarda", "guruhlardan", "guruhlarni", "guruhlar",
            "guruhimga", "guruhimda", "guruhimdan", "guruhim",
            "guruhiga", "guruhida", "guruhidan", "guruhini", "guruhga", "guruhda", "guruh",
            "deganiga", "deganida", "degani", "degan", "nomli",
            "kimlar yozibdi", "kimlar yozgan", "kim yozibdi", "kim yozgan",
            "nimalar deb yozibdi", "nima deb yozibdi", "nimalar yozibdi", "nima yozibdi",
            "nima gap", "nima yangilik", "o'qib ber", "oqib ber", "o'qi", "oqi",
            "aytib ber", "ayt", "topib ber", "top", "ko'rsat", "korsat",
            "xabarlarini", "xabarlarni", "habarlarni", "xabar", "habar", "smslarni", "sms",
            "jarvis", "iroda", "shepim", "kirib", "ochib", "kir", "och", "yozibdi", "yozgan", "kimlar", "kim"
        )
        for (p in remove) s = s.replace(p, " ")
        return s.split(Regex("""\s+""")).filter { it.length >= 2 }.joinToString(" ").trim()
    }

    private fun extractTargetAndBody(raw: String): Pair<String, String> {
        var s = raw.trim()
            .replace("\u02BB", "'").replace("\u02BC", "'").replace("’", "'").replace("‘", "'")
        s = s.replace(
            Regex("""^(?:jarvis|iroda)?\s*(?:telegramga kirib|telegramga|telegramdan|telegramda|telegram|tgdan|tgda|tg|vatsapga kirib|vatsapdan|vatsapda|vatsap|whatsappdan|whatsappda|whatsapp)?\s*""", RegexOption.IGNORE_CASE),
            ""
        ).trim()

        // "Uy deganiga ertaga ko'rishamiz" -> "Uyga ertaga ko'rishamiz" (matnga "deganiga" kirib qolmasin!)
        s = s.replace(Regex("""\b(?:deganiga|deganini|degani|degan|ismliga|ismli|nomliga|nomli)\b""", RegexOption.IGNORE_CASE), "ga")
        s = s.replace(Regex("""\s+ga\b""", RegexOption.IGNORE_CASE), "ga")
        s = s.replace(Regex("""\s+"""), " ").trim()

        val debPattern = Regex(
            """^(.+?)\s+(.+?)\s+deb\s+(?:telegram\s+|vatsap\s+|javob\s+|xabar\s+|sms\s+)?(?:yozvor|yozib yubor|yozib ber|yozib qo'y|yoz|yubor|jo'nat|jonat|tashla|ayt).*$""",
            RegexOption.IGNORE_CASE
        )
        debPattern.find(s)?.let { m ->
            val leftAll = m.groupValues[1].trim()
            val rightBody = m.groupValues[2].trim()
            val splitTarget = splitRecipientPrefix("$leftAll $rightBody")
            if (splitTarget != null) {
                return Pair(cleanTargetName(splitTarget.first), splitTarget.second.trim())
            }
            return Pair(cleanTargetName(leftAll), rightBody)
        }

        val afterVerb = Regex(
            """^(.*?)(?:telegramdan|telegramda|telegram|vatsapdan|vatsap|whatsapp|javob|xabar|habar)?\s*(?:yozvor|yozib yubor|yozib ber|yoz|yuborib ber|yubor|jo'natib ber|jo'nat|jonat|tashla)\s*[:,\-]?\s*(.*)$""",
            RegexOption.IGNORE_CASE
        )
        afterVerb.find(s)?.let { m ->
            val target = cleanTargetName(m.groupValues[1])
            val body = m.groupValues[2].removePrefix("deb").trim()
            if (target.isNotBlank() || body.isNotBlank()) {
                return Pair(target, body)
            }
        }

        return Pair(cleanTargetName(s), "")
    }

    private fun splitRecipientPrefix(phrase: String): Pair<String, String>? {
        val rx = Regex("""^((?:\+?\d[\d\s\-]{5,16}\d\s*(?:raqamiga|raqamga|ga)?)|(?:[a-zA-Zа-яА-ЯўқғҳЎҚҒҲ']+?(?:ga|ka|qa)))\s+(.+)$""", RegexOption.IGNORE_CASE)
        val m = rx.find(phrase.trim()) ?: return null
        return Pair(m.groupValues[1].trim(), m.groupValues[2].trim())
    }

    private fun cleanTargetName(raw: String): String {
        var q = FuzzyMatcher.normalizeInput(raw)
        val stripPhrases = listOf(
            "telegramga kirib", "telegramga", "telegramdan", "telegramda", "telegram",
            "vatsapga kirib", "vatsapga", "vatsapdan", "vatsapda", "vatsap", "whatsapp",
            "kirib ber", "kirib", "ochib", "raqamiga", "raqamga", "nomeriga", "nomerga",
            "deganiga", "deganini", "degani", "degan", "ismli", "nomli",
            "javob", "xabar", "habar", "sms", "jarvis", "iroda", "shepim", "iltimos"
        )
        for (p in stripPhrases) q = q.replace(p, " ")
        val stop = setOf("ga", "ka", "qa", "ni", "di", "deb", "yoz", "yozvor", "yubor", "jonat", "jo'nat", "ber", "qil")
        val tokens = q.split(Regex("""\s+"""))
            .filter { it.isNotEmpty() && it !in stop }
            .map { tk ->
                if (tk.any { it.isDigit() }) tk else FuzzyMatcher.stripSuffix(tk)
            }
            .filter { it.isNotEmpty() && it !in stop }
        return tokens.joinToString(" ").trim()
    }
}
