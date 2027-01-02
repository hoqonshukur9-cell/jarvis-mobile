package uz.hoqonshukur.jarvis.core

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService

data class ContactMatch(
    val name: String,
    val phone: String
)

sealed class PendingCommAction(val createdAtMs: Long = System.currentTimeMillis()) {
    data class AwaitSmsBody(val targetName: String, val phone: String) : PendingCommAction()
    data class ConfirmSmsSend(val targetName: String, val phone: String, val body: String) : PendingCommAction()
    data class AwaitDictation(val dummy: Boolean = true) : PendingCommAction()
}

object CommSessionState {
    @Volatile
    var pending: PendingCommAction? = null

    fun getActive(): PendingCommAction? {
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

class CommunicationController(private val context: Context) {

    private val uzNumberWords = mapOf(
        "nol" to 0, "нол" to 0, "ноль" to 0,
        "bir" to 1, "бир" to 1,
        "ikki" to 2, "икки" to 2,
        "uch" to 3, "уч" to 3,
        "to'rt" to 4, "tort" to 4, "турт" to 4, "тўрт" to 4,
        "besh" to 5, "беш" to 5,
        "olti" to 6, "олти" to 6,
        "yetti" to 7, "етти" to 7,
        "sakkiz" to 8, "саккиз" to 8,
        "to'qqiz" to 9, "toqqiz" to 9, "туккиз" to 9, "тўққиз" to 9,
        "o'n" to 10, "on" to 10, "ун" to 10, "ўн" to 10,
        "yigirma" to 20, "йигирма" to 20,
        "o'ttiz" to 30, "ottiz" to 30, "уттиз" to 30, "ўттиз" to 30,
        "qirq" to 40, "кирк" to 40, "қирқ" to 40,
        "ellik" to 50, "эллик" to 50,
        "oltmish" to 60, "олтмиш" to 60,
        "yetmish" to 70, "етмиш" to 70,
        "sakson" to 80, "саксон" to 80,
        "to'qson" to 90, "toqson" to 90, "туксон" to 90, "тўқсон" to 90,
        "yuz" to 100, "юз" to 100
    )

    fun hasPerm(perm: String): Boolean {
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    fun formatUzbekPhone(raw: String): String? {
        val trimmed = raw.trim()
        if (Regex("""^\*[\d\*#]+#$""").matches(trimmed)) return trimmed
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        if (digits.length in 3..5) return digits

        return when {
            digits.length == 9 -> "+998$digits"
            digits.length == 10 && (digits.startsWith("8") || digits.startsWith("0")) ->
                "+998${digits.substring(1)}"
            digits.length == 12 && digits.startsWith("998") -> "+$digits"
            digits.length == 13 && digits.startsWith("0998") -> "+${digits.substring(1)}"
            digits.length in 7..15 -> {
                if (trimmed.startsWith("+")) "+$digits" else digits
            }
            else -> null
        }
    }

    fun prettyPhone(phone: String): String {
        val d = phone.filter { it.isDigit() }
        if (d.length == 12 && d.startsWith("998")) {
            return "+998 ${d.substring(3, 5)} ${d.substring(5, 8)} ${d.substring(8, 10)} ${d.substring(10, 12)}"
        }
        return phone
    }

    fun extractPhoneFromText(rawText: String): String? {
        val norm = rawText
            .replace("\u02BB", "'")
            .replace("\u02BC", "'")
            .replace("’", "'")
            .replace("‘", "'")
            .replace("`", "'")

        Regex("""\*[\d\*#]+#""").find(norm)?.let { return it.value }

        val converted = replaceUzbekNumberWords(norm)

        val candidateRegex = Regex("""\+?\d[\d\s\-()]{6,18}\d""")
        for (m in candidateRegex.findAll(converted)) {
            val formatted = formatUzbekPhone(m.value)
            if (formatted != null) return formatted
        }

        Regex("""\b(10[0-9]|10[0-9]{2}|11[0-9]{2})\b""").find(converted)?.let {
            return it.value
        }

        val allDigits = converted.filter { it.isDigit() }
        if (allDigits.length == 9 || (allDigits.length == 12 && allDigits.startsWith("998")) ||
            (allDigits.length == 10 && (allDigits.startsWith("8") || allDigits.startsWith("0")))
        ) {
            return formatUzbekPhone(allDigits)
        }
        return null
    }

    private fun replaceUzbekNumberWords(input: String): String {
        val tokens = input.lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            val clean = tokens[i].trim(',', '.', '!', '?')
            val v = uzNumberWords[clean]
            if (v == null) {
                out.add(tokens[i])
                i++
                continue
            }
            val seq = mutableListOf<Int>()
            while (i < tokens.size) {
                val tk = tokens[i].trim(',', '.', '!', '?')
                val num = uzNumberWords[tk] ?: break
                seq.add(num)
                i++
            }
            out.add(parseSpokenNumberSequence(seq))
        }
        return out.joinToString(" ")
    }

    private fun parseSpokenNumberSequence(nums: List<Int>): String {
        val sb = StringBuilder()
        var acc = -1
        for (n in nums) {
            when {
                n == 0 -> {
                    if (acc >= 0) {
                        sb.append(acc)
                        acc = -1
                    }
                    sb.append("0")
                }
                n == 100 -> {
                    acc = if (acc in 1..9) acc * 100 else {
                        if (acc >= 0) sb.append(acc)
                        100
                    }
                }
                n in 10..90 && n % 10 == 0 -> {
                    if (acc >= 100 && acc % 100 == 0) {
                        acc += n
                    } else {
                        if (acc >= 0) sb.append(acc)
                        acc = n
                    }
                }
                n in 1..9 -> {
                    if (acc >= 10 && acc % 10 == 0) {
                        acc += n
                    } else {
                        if (acc >= 0) sb.append(acc)
                        acc = n
                    }
                }
            }
        }
        if (acc >= 0) sb.append(acc)
        return sb.toString()
    }

    private fun cyrillicToLatin(src: String): String {
        val map = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'ғ' to "g'", 'д' to "d",
            'е' to "e", 'ё' to "yo", 'ж' to "j", 'з' to "z", 'и' to "i", 'й' to "y",
            'к' to "k", 'қ' to "q", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o",
            'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ў' to "o'",
            'ф' to "f", 'х' to "x", 'ҳ' to "h", 'ц' to "s", 'ч' to "ch", 'ш' to "sh",
            'щ' to "sh", 'ъ' to "", 'ы' to "i", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya"
        )
        val sb = StringBuilder()
        for (ch in src.lowercase()) {
            sb.append(map[ch] ?: ch)
        }
        return sb.toString()
    }

    private fun normalizeNameForSearch(raw: String): String {
        return FuzzyMatcher.normalizeInput(cyrillicToLatin(raw))
            .replace("'", "")
            .trim()
    }

    fun getAllContacts(): List<ContactMatch> {
        if (!hasPerm(Manifest.permission.READ_CONTACTS)) return emptyList()
        val list = mutableListOf<ContactMatch>()
        val seen = mutableSetOf<String>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        try {
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"
            )?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx)?.trim().orEmpty()
                    val num = cursor.getString(numIdx)?.trim().orEmpty()
                    if (name.isNotEmpty() && num.isNotEmpty()) {
                        val fmt = formatUzbekPhone(num) ?: num
                        val key = "${name.lowercase()}|$fmt"
                        if (seen.add(key)) {
                            list.add(ContactMatch(name, fmt))
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        return list
    }

    fun findContact(rawQuery: String): ContactMatch? {
        val cleaned = cleanContactQuery(rawQuery)
        if (cleaned.isBlank()) return null

        val contacts = getAllContacts()
        if (contacts.isEmpty()) return null

        val qNorm = normalizeNameForSearch(cleaned)
        val qTokens = qNorm.split(" ").filter { it.isNotEmpty() }.map { FuzzyMatcher.stripSuffix(it) }

        contacts.firstOrNull { normalizeNameForSearch(it.name) == qNorm }?.let { return it }

        contacts.firstOrNull { c ->
            val cn = normalizeNameForSearch(c.name)
            cn.contains(qNorm) || (qNorm.length >= 3 && qNorm.contains(cn) && cn.length >= 3)
        }?.let { return it }

        var best: ContactMatch? = null
        var bestScore = Int.MIN_VALUE

        for (c in contacts) {
            val cWords = normalizeNameForSearch(c.name).split(" ").filter { it.isNotEmpty() }
            var score = 0
            for (qt in qTokens) {
                if (qt.length < 2) continue
                for (cw in cWords) {
                    when {
                        cw == qt -> score += 100
                        cw.startsWith(qt) && qt.length >= 3 -> score += 80
                        qt.startsWith(cw) && cw.length >= 3 -> score += 70
                        FuzzyMatcher.isSimilar(qt, cw) -> score += 55 - FuzzyMatcher.levenshtein(qt, cw) * 10
                    }
                }
            }
            if (score > bestScore && score >= 40) {
                bestScore = score
                best = c
            }
        }
        return best
    }

    private fun cleanContactQuery(raw: String): String {
        var q = FuzzyMatcher.normalizeInput(raw)
        val removePhrases = listOf(
            "qo'ng'iroq qilib ber", "qongiroq qilib ber", "qo'ng'iroq qil", "qongiroq qil",
            "telefon qilib ber", "telefon qil", "tel qilib ber", "tel qil",
            "zvonok qil", "pozvoni", "chaqirib ber", "chaqir", "terib ber", "ter",
            "sms yuborib ber", "sms yubor", "sms jo'nat", "sms jonat", "sms yozib ber", "sms yoz",
            "xabar yubor", "xabar jo'nat", "xabar jonat", "xabar yoz",
            "habar yubor", "habar yoz", "soobsheniye yoz",
            "raqamini ayt", "raqami nima", "raqami qaysi", "raqamini top", "raqamini ber",
            "nomerini ayt", "nomeri nima", "nomerini top", "nomeri qaysi",
            "telefon raqami", "kontaktini top", "kontaktni top",
            "jarvis", "iroda", "shepim", "mening", "meni", "iltimos"
        )
        for (p in removePhrases) {
            q = q.replace(p, " ")
        }
        val stop = setOf("ga", "ka", "qa", "ni", "di", "ning", "sms", "xabar", "habar", "raqam", "nomer", "telefon", "tel", "qil", "ber", "yoz", "yubor", "ayt", "top", "nima")
        val tokens = q.split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in stop }
            .map { FuzzyMatcher.stripSuffix(it) }
            .filter { it.isNotEmpty() && it !in stop }
        return tokens.joinToString(" ").trim()
    }

    fun makeCall(rawCommand: String): Pair<String, String> {
        val phoneFromSpeech = extractPhoneFromText(rawCommand)
        if (phoneFromSpeech != null) {
            return placeCall(phoneFromSpeech, prettyPhone(phoneFromSpeech))
        }

        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlardan qidirish uchun Ruxsatlar bo'limidan Kontaktlar ruxsatini bering.")
        }

        val contact = findContact(rawCommand)
            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bu nomdagi kontakt topilmadi. Ismni aniqroq yoki telefon raqamini ayting.")

        return placeCall(contact.phone, contact.name)
    }

    private fun placeCall(phone: String, displayName: String): Pair<String, String> {
        return try {
            val canDirectCall = hasPerm(Manifest.permission.CALL_PHONE)
            val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
            val intent = Intent(action, Uri.parse("tel:${Uri.encode(phone)}")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            if (canDirectCall) {
                Pair("CALL($phone)", "Xo'p bo'ladi shepim, $displayName ga qo'ng'iroq qilinmoqda.")
            } else {
                Pair("DIAL($phone)", "Shepim, $displayName raqami terildi. To'g'ridan-to'g'ri qo'ng'iroq uchun Ruxsatlardan Telefon ruxsatini yoqing.")
            }
        } catch (e: Exception) {
            Pair("CALL_ERR", "Shepim, qo'ng'iroq qilishda xatolik: ${e.message}")
        }
    }

    fun lookupContact(rawCommand: String): Pair<String, String> {
        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlarni ko'rish uchun Kontaktlar ruxsatini bering.")
        }
        val contact = findContact(rawCommand)
            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bunday kontakt telefoningizda topilmadi.")
        val pretty = prettyPhone(contact.phone)
        JarvisLogBus.post("[KONTAKT] ${contact.name} -> $pretty")
        return Pair("CONTACT_INFO", "Shepim, ${contact.name} ning raqami: $pretty")
    }

    fun saveContact(rawCommand: String): Pair<String, String> {
        val phone = extractPhoneFromText(rawCommand)
            ?: return Pair("SAVE_NO_PHONE", "Shepim, saqlash uchun telefon raqamini ayting. Masalan: 90 123 45 67 ni Azizbek deb saqla.")

        val withoutNumbers = replaceUzbekNumberWords(rawCommand)
            .replace(Regex("""\+?\d[\d\s\-()]*"""), " ")
        var nameRaw = FuzzyMatcher.normalizeInput(withoutNumbers)
        val removeWords = listOf(
            "kontaktga saqla", "kontaktni saqla", "kontakt saqla", "yangi kontakt",
            "raqamni saqla", "raqam saqla", "nomerni saqla", "nomer saqla",
            "deb saqla", "qilib saqla", "sifatida saqla", "saqlab qo'y", "saqlab qoy", "saqla",
            "qo'shib qo'y", "qosh", "yozib qo'y", "yozib qoy", "deb", "kontakt", "raqam", "nomer",
            "jarvis", "iroda", "shepim", "bu", "shu", "ni", "ga"
        )
        for (w in removeWords) {
            nameRaw = nameRaw.replace(w, " ")
        }
        val contactName = nameRaw
            .split(Regex("""\s+"""))
            .filter { it.length >= 2 }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            .trim()

        if (contactName.isBlank()) {
            return Pair("SAVE_NO_NAME", "Shepim, raqamni qanday ism bilan saqlashni ham ayting. Masalan: 90 123 45 67 ni Azizbek deb saqla.")
        }

        val pretty = prettyPhone(phone)
        if (hasPerm(Manifest.permission.WRITE_CONTACTS)) {
            return try {
                val ops = ArrayList<ContentProviderOperation>()
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                        .build()
                )
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contactName)
                        .build()
                )
                ops.add(
                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(
                            ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE
                        )
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)
                        .withValue(
                            ContactsContract.CommonDataKinds.Phone.TYPE,
                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                        )
                        .build()
                )
                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                JarvisLogBus.post("[KONTAKT] Saqlandi: $contactName ($pretty)")
                Pair("SAVE_CONTACT", "Xo'p bo'ladi shepim, $contactName ($pretty) kontaktlarga saqlandi.")
            } catch (e: Exception) {
                Pair("SAVE_ERR", "Kontaktni saqlashda xatolik: ${e.message}")
            }
        } else {
            return try {
                val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {
                    type = ContactsContract.RawContacts.CONTENT_TYPE
                    putExtra(ContactsContract.Intents.Insert.NAME, contactName)
                    putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                Pair("SAVE_CONTACT_UI", "Shepim, $contactName ($pretty) uchun kontakt oynasi ochildi. Saqlash tugmasini bosing.")
            } catch (e: Exception) {
                Pair("SAVE_ERR", "Kontakt oynasini ochib bo'lmadi: ${e.message}")
            }
        }
    }

    fun startSmsCommand(rawCommand: String): Pair<String, String> {
        val norm = rawCommand.trim()
        val lower = FuzzyMatcher.normalizeInput(norm)

        val splitRegex = Regex(
            """(?:sms|смс|xabar|habar)\s*(?:yozib ber|yoz|yuborib ber|yubor|jo'natib ber|jo'nat|jonat|tashla)\s*(.*)""",
            RegexOption.IGNORE_CASE
        )
        val match = splitRegex.find(lower)
        val beforeTrigger = if (match != null) lower.substring(0, match.range.first).trim() else lower
        var bodyText = match?.groupValues?.get(1)?.trim().orEmpty()
        bodyText = bodyText.removePrefix("deb").removePrefix("matni").removePrefix(":").trim()

        val phone = extractPhoneFromText(beforeTrigger) ?: extractPhoneFromText(norm)
        var targetName = ""
        var targetPhone = ""

        if (phone != null) {
            targetPhone = phone
            targetName = prettyPhone(phone)
        } else {
            if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
                return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktga SMS yozish uchun Ruxsatlardan Kontaktlar ruxsatini bering.")
            }
            val contact = findContact(beforeTrigger.ifBlank { lower })
                ?: return Pair("SMS_NO_TARGET", "Shepim, kimga SMS yuborishni ayting. Masalan: Azizbekka SMS yoz salom qalaysan.")
            targetName = contact.name
            targetPhone = contact.phone
        }

        if (bodyText.isBlank()) {
            CommSessionState.pending = PendingCommAction.AwaitSmsBody(targetName, targetPhone)
            return Pair(
                "SMS_WAIT_BODY",
                "Xo'p shepim, $targetName ga nima deb SMS yozay? Matnni ayting."
            )
        }

        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(targetName, targetPhone, bodyText)
        return Pair(
            "SMS_CONFIRM",
            "Shepim, $targetName ga \"$bodyText\" deb SMS yuboraymi? Ha yoki yo'q deng."
        )
    }

    fun handlePendingIfAny(rawInput: String): Pair<String, String>? {
        val pending = CommSessionState.getActive() ?: return null
        val norm = FuzzyMatcher.normalizeInput(rawInput)

        val cancelWords = listOf("bekor", "otmena", "to'xta", "toxta", "kerak emas", "kerakmas", "yuborma")
        if (cancelWords.any { norm.contains(it) }) {
            CommSessionState.clear()
            return Pair("CANCELLED", "Xo'p bo'ladi shepim, bekor qilindi.")
        }

        return when (pending) {
            is PendingCommAction.AwaitSmsBody -> {
                val body = rawInput.trim()
                if (body.isBlank()) {
                    Pair("SMS_WAIT_BODY", "Matn eshitilmadi shepim, SMS matnini qayta ayting.")
                } else {
                    CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, body)
                    Pair(
                        "SMS_CONFIRM",
                        "Shepim, ${pending.targetName} ga \"$body\" deb SMS yuboraymi? Ha yoki yo'q deng."
                    )
                }
            }
            is PendingCommAction.ConfirmSmsSend -> {
                val yesWords = listOf("ha", "xa", "yubor", "jo'nat", "jonat", "bo'ldi", "boldi", "tasdiq", "ok", "mayli", "yaxshi", "да")
                val noWords = listOf("yo'q", "yoq", "нет", "bekor", "kerakmas")
                when {
                    noWords.any { norm == it || norm.contains(it) } -> {
                        CommSessionState.clear()
                        Pair("SMS_CANCEL", "Xo'p shepim, SMS yuborilmadi.")
                    }
                    yesWords.any { norm == it || norm.contains(it) } -> {
                        CommSessionState.clear()
                        sendSmsNow(pending.phone, pending.targetName, pending.body)
                    }
                    else -> {
                        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, rawInput.trim())
                        Pair(
                            "SMS_CONFIRM",
                            "Yangi matn: \"${rawInput.trim()}\". ${pending.targetName} ga yuboraymi? Ha yoki yo'q deng."
                        )
                    }
                }
            }
            is PendingCommAction.AwaitDictation -> {
                CommSessionState.clear()
                performDictation(rawInput.trim())
            }
        }
    }

    private fun sendSmsNow(phone: String, targetName: String, body: String): Pair<String, String> {
        return try {
            if (hasPerm(Manifest.permission.SEND_SMS)) {
                val smsManager: SmsManager = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }) ?: run {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                }
                val parts = smsManager.divideMessage(body)
                if (parts.size > 1) {
                    smsManager.sendMultipartTextMessage(phone, null, parts, null, null)
                } else {
                    smsManager.sendTextMessage(phone, null, body, null, null)
                }
                JarvisLogBus.post("[SMS] Yuborildi -> $targetName ($phone): $body")
                Pair("SMS_SENT", "Xo'p bo'ladi shepim, $targetName ga SMS yuborildi.")
            } else {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}")).apply {
                    putExtra("sms_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                Pair("SMS_DRAFT", "Shepim, $targetName uchun SMS oynasi matn bilan ochildi. To'g'ridan-to'g'ri yuborish uchun SMS ruxsatini yoqing.")
            }
        } catch (e: Exception) {
            Pair("SMS_ERR", "Shepim, SMS yuborishda xatolik: ${e.message}")
        }
    }

    fun handleDictationCommand(rawCommand: String): Pair<String, String> {
        val cleaned = rawCommand.trim()
            .replace(
                Regex("""^(?:jarvis|iroda)?\s*(?:diktovka|diktatsiya|matn yoz|yozib ol|buferga ol)(?:\s+boshla|\s+qil)?\s*[:,\-]?\s*""", RegexOption.IGNORE_CASE),
                ""
            ).trim()

        if (cleaned.isBlank()) {
            CommSessionState.pending = PendingCommAction.AwaitDictation()
            return Pair("DICT_WAIT", "Tayyorman shepim, yozib olishim kerak bo'lgan matnni ayting.")
        }
        return performDictation(cleaned)
    }

    private fun performDictation(text: String): Pair<String, String> {
        return try {
            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cb.setPrimaryClip(ClipData.newPlainText("JARVIS Diktovka", text))
            val pasted = JarvisAccessibilityService.instance?.pasteTextIntoFocusedField(text) == true
            JarvisLogBus.post("[DIKTOVKA] \"$text\" (joylandi=$pasted)")
            if (pasted) {
                Pair("DICT_PASTED", "Xo'p bo'ladi shepim, matn maydonga yozildi.")
            } else {
                Pair("DICT_COPIED", "Xo'p bo'ladi shepim, matn buferga nusxalandi.")
            }
        } catch (e: Exception) {
            Pair("DICT_ERR", "Diktovka xatosi: ${e.message}")
        }
    }
}
