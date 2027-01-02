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

sealed class PhoneParseResult {
    data class Valid(val phone: String) : PhoneParseResult()
    data class Incomplete(val digits: String) : PhoneParseResult()
    object None : PhoneParseResult()
}

sealed class PendingCommAction(val createdAtMs: Long = System.currentTimeMillis()) {
    data class AwaitSmsBody(val targetName: String, val phone: String) : PendingCommAction()
    data class ConfirmSmsSend(val targetName: String, val phone: String, val body: String) : PendingCommAction()
    data class AwaitDictation(val dummy: Boolean = true) : PendingCommAction()
}

object CommSessionState {
    @Volatile
    var pending: PendingCommAction? = null

    @Volatile
    var lastContactName: String? = null

    @Volatile
    var lastPhone: String? = null

    @Volatile
    var lastUpdatedAtMs: Long = 0L

    fun remember(name: String, phone: String) {
        lastContactName = name
        lastPhone = phone
        lastUpdatedAtMs = System.currentTimeMillis()
    }

    fun getLastContact(): ContactMatch? {
        val phone = lastPhone ?: return null
        if (System.currentTimeMillis() - lastUpdatedAtMs > 600_000L) {
            return null
        }
        return ContactMatch(lastContactName ?: phone, phone)
    }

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

    private val uzMobilePrefixes = setOf(
        "90", "91", "93", "94", "95", "97", "98", "99",
        "88", "77", "55", "50", "33", "20", "71", "74"
    )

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

    fun formatUzbekPhone(raw: String, allowForeignWithoutPlus: Boolean = false, hadLik: Boolean = false): String? {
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
            // Xalqaro raqam faqat aniq "+" bilan va "-lik/-li" siz kelganda (masalan: +7 981...)
            trimmed.startsWith("+") && !hadLik && digits.length in 10..15 -> "+$digits"
            // Rossiya mobil raqami 79... (11 xona)
            !hadLik && digits.length == 11 && digits.startsWith("79") -> "+$digits"
            // Kontakt kitobidan o'qilgan tayyor xalqaro raqamlar uchun
            allowForeignWithoutPlus && digits.length in 10..15 -> "+$digits"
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
        return when (val r = parsePhoneFromText(rawText)) {
            is PhoneParseResult.Valid -> r.phone
            else -> null
        }
    }

    fun parsePhoneFromText(rawText: String): PhoneParseResult {
        val norm = rawText
            .replace("\u02BB", "'")
            .replace("\u02BC", "'")
            .replace("’", "'")
            .replace("‘", "'")
            .replace("`", "'")

        // 1. USSD tekshiruvi (*100#)
        Regex("""\*[\d\*#]+#""").find(norm)?.let { return PhoneParseResult.Valid(it.value) }

        // 2. O'zbekcha so'z-raqamlarni raqamga o'tkazish
        val converted = replaceUzbekNumberWords(norm)

        // 3. Matndan raqam tokenlarini va ularga yopishgan "lik/li" belgisini ajratish
        val hasPlusPrefix = Regex("""\+\s*\d""").containsMatchIn(converted)
        val tokenRegex = Regex("""(\+?)(\d+)(lik|li|ga|ka|qa|ni|di|dan)?\b""", RegexOption.IGNORE_CASE)
        val rawTokens = mutableListOf<Pair<String, Boolean>>()
        val words = converted.split(Regex("""\s+""")).filter { it.isNotEmpty() }

        for (idx in words.indices) {
            val w = words[idx].trim(',', '.', '!', '?', ';', ':')
            val m = tokenRegex.find(w) ?: continue
            val digits = m.groupValues[2]
            val suffix = m.groupValues[3].lowercase()
            val nextWord = if (idx + 1 < words.size) words[idx + 1].lowercase().trim(',', '.', '!', '?') else ""
            val hasLik = suffix == "lik" || suffix == "li" || nextWord == "lik" || nextWord == "li"
            rawTokens.add(Pair(digits, hasLik))
        }

        if (rawTokens.isEmpty()) {
            return PhoneParseResult.None
        }

        // 4. Google STT o'zbekcha son xatolarini aqlli tuzatish:
        //    903lik -> 93, 2144 -> 244, 2 100 44 -> 244, 200 44 -> 244, 90 3 -> 93, 902 -> 92
        val repaired = repairUzbekSttTokens(rawTokens)
        val hadLikAnywhere = rawTokens.any { it.second }

        // 5. Qat'iy +998 formatlash (+93... kabi 10 xonali xato raqamga yo'l qo'ymaydi!)
        val withPlus = if (hasPlusPrefix) "+$repaired" else repaired
        val formatted = formatUzbekPhone(withPlus, allowForeignWithoutPlus = false, hadLik = hadLikAnywhere)
        if (formatted != null) {
            if (formatted.length in 3..5 && !Regex("""^(10\d|10\d\d|11\d\d)$""").matches(formatted)) {
                return PhoneParseResult.Incomplete(repaired)
            }
            return PhoneParseResult.Valid(formatted)
        }

        // 6. Chala (6-8 xonali) yoki ortiqcha (10+ xonali xato) raqam aniqlansa ogohlantirish
        if (repaired.length in 6..8) {
            val p2 = repaired.take(2)
            if (hadLikAnywhere || p2 in uzMobilePrefixes) {
                return PhoneParseResult.Incomplete(repaired)
            }
        }
        if (repaired.length >= 10) {
            return PhoneParseResult.Incomplete(repaired)
        }

        return PhoneParseResult.None
    }

    private fun repairUzbekSttTokens(rawTokens: List<Pair<String, Boolean>>): String {
        val tokens = mutableListOf<String>()
        for ((d, hasLik) in rawTokens) {
            // 0-qoida: "903lik" / "909lik" / "808lik" -> 2 xonali operator kodi
            val m = Regex("""^([2-9])0([1-9])$""").matchEntire(d)
            if (hasLik && m != null) {
                tokens.add(m.groupValues[1] + m.groupValues[2])
            } else {
                tokens.add(d)
            }
        }

        fun totalLen(): Int = tokens.sumOf { it.length }
        fun targetLen(): Int {
            val joined = tokens.joinToString("")
            return if (joined.startsWith("998") && joined.length >= 12) 12 else 9
        }

        // Allaqachon aniq 9 (yoki 12) xonali bo'lsa, tegmaymiz
        if (totalLen() == targetLen()) {
            return tokens.joinToString("")
        }

        // 1-qadam: "2" "100" -> "200" (ikki yuz -> 2 100)
        var i = 0
        while (i + 1 < tokens.size && totalLen() > targetLen()) {
            if (Regex("""^[1-9]$""").matches(tokens[i]) && tokens[i + 1] == "100") {
                tokens[i] = "${tokens[i]}00"
                tokens.removeAt(i + 1)
            } else {
                i++
            }
        }

        // 2-qadam: Yopishgan yuzliklar: 20044 -> 244, 2005 -> 205
        if (totalLen() > targetLen()) {
            for (idx in tokens.indices) {
                val t = tokens[idx]
                val m5 = Regex("""^([1-9])00([1-9]\d)$""").matchEntire(t)
                val m4 = Regex("""^([1-9])00([1-9])$""").matchEntire(t)
                if (m5 != null && totalLen() - 2 >= targetLen()) {
                    tokens[idx] = m5.groupValues[1] + m5.groupValues[2]
                } else if (m4 != null && totalLen() - 1 >= targetLen()) {
                    tokens[idx] = m4.groupValues[1] + "0" + m4.groupValues[2]
                }
            }
        }

        // 3-qadam: Ajralgan yuzlik + o'nlik + birlik: "200" "40" "4" -> "244"
        i = 0
        while (i + 2 < tokens.size && totalLen() > targetLen()) {
            val a = tokens[i]
            val b = tokens[i + 1]
            val c = tokens[i + 2]
            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]0$""").matches(b) && Regex("""^[1-9]$""").matches(c)) {
                tokens[i] = "${a[0]}${b[0]}$c"
                tokens.removeAt(i + 2)
                tokens.removeAt(i + 1)
            } else {
                i++
            }
        }

        // 4-qadam: Ajralgan yuzlik + 2 xonali son: "200" "44" -> "244"
        i = 0
        while (i + 1 < tokens.size && totalLen() > targetLen()) {
            val a = tokens[i]
            val b = tokens[i + 1]
            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]\d$""").matches(b)) {
                tokens[i] = "${a[0]}$b"
                tokens.removeAt(i + 1)
            } else {
                i++
            }
        }

        // 5-qadam: Ajralgan o'nlik + birlik: "90" "3" -> "93", "90" "2" -> "92"
        i = 0
        while (i + 1 < tokens.size && totalLen() > targetLen()) {
            val a = tokens[i]
            val b = tokens[i + 1]
            if (Regex("""^[2-9]0$""").matches(a) && Regex("""^[1-9]$""").matches(b)) {
                tokens[i] = "${a[0]}$b"
                tokens.removeAt(i + 1)
            } else {
                i++
            }
        }

        // 6-qadam: Yopishgan o'nlik+birlik: "903" -> "93", "902" -> "92"
        if (totalLen() > targetLen()) {
            for (idx in tokens.indices) {
                if (totalLen() <= targetLen()) break
                val m = Regex("""^([2-9])0([1-9])$""").matchEntire(tokens[idx])
                if (m != null) {
                    tokens[idx] = m.groupValues[1] + m.groupValues[2]
                }
            }
        }

        // 7-qadam: Ajralgan yuzlik + 1 xonali son: "200" "5" -> "205"
        i = 0
        while (i + 1 < tokens.size && totalLen() > targetLen()) {
            val a = tokens[i]
            val b = tokens[i + 1]
            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]$""").matches(b)) {
                tokens[i] = "${a[0]}0$b"
                tokens.removeAt(i + 1)
            } else {
                i++
            }
        }

        // 8-qadam: Google STT "ikki yuz qirq to'rt" -> "2144" xatosi ([1-9]1XX -> [1-9]XX)
        // Avval operator kodidan keyingi 3 xonali blok o'rnini (pos 2 yoki 5) tuzatish
        if (totalLen() > targetLen()) {
            var pos = 0
            for (idx in tokens.indices) {
                if (totalLen() <= targetLen()) break
                val m = Regex("""^([1-9])1(\d{2})$""").matchEntire(tokens[idx])
                if (m != null && (pos == 2 || pos == 5)) {
                    tokens[idx] = m.groupValues[1] + m.groupValues[2]
                }
                pos += tokens[idx].length
            }
        }

        // Hali ham ortiqcha bo'lsa istalgan [1-9]1XX blokni tuzatish
        if (totalLen() > targetLen()) {
            for (idx in tokens.indices) {
                if (totalLen() <= targetLen()) break
                val m = Regex("""^([1-9])1(\d{2})$""").matchEntire(tokens[idx])
                if (m != null) {
                    tokens[idx] = m.groupValues[1] + m.groupValues[2]
                }
            }
        }

        // 9-qadam: 5 xonali birlashgan blok ichida [2-9]0[1-9] (masalan: 90902 -> 9092)
        if (totalLen() > targetLen()) {
            for (idx in tokens.indices) {
                if (totalLen() <= targetLen()) break
                val t = tokens[idx]
                val mLeft = Regex("""^([2-9])0([1-9])(\d{2})$""").matchEntire(t)
                val mRight = Regex("""^(\d{2})([2-9])0([1-9])$""").matchEntire(t)
                if (mLeft != null) {
                    tokens[idx] = mLeft.groupValues[1] + mLeft.groupValues[2] + mLeft.groupValues[3]
                } else if (mRight != null) {
                    tokens[idx] = mRight.groupValues[1] + mRight.groupValues[2] + mRight.groupValues[3]
                }
            }
        }

        return tokens.joinToString("")
    }

    private fun lookupNumberWord(token: String): Pair<Int?, String> {
        val clean = token.trim(',', '.', '!', '?')
        uzNumberWords[clean]?.let { return Pair(it, "") }
        val suffixes = listOf("lik", "li", "ga", "ka", "qa", "ni", "di", "dan")
        for (suf in suffixes) {
            if (clean.length > suf.length + 1 && clean.endsWith(suf)) {
                val base = clean.removeSuffix(suf)
                uzNumberWords[base]?.let { return Pair(it, if (suf == "lik" || suf == "li") "lik" else "") }
            }
        }
        return Pair(null, "")
    }

    private fun replaceUzbekNumberWords(input: String): String {
        val tokens = input.lowercase().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        val out = mutableListOf<String>()
        var i = 0
        while (i < tokens.size) {
            val (v, _) = lookupNumberWord(tokens[i])
            if (v == null) {
                out.add(tokens[i])
                i++
                continue
            }
            val seq = mutableListOf<Int>()
            var trailingLik = ""
            while (i < tokens.size) {
                val (num, suf) = lookupNumberWord(tokens[i])
                if (num == null) break
                seq.add(num)
                if (suf.isNotEmpty()) trailingLik = suf
                i++
                if (suf.isNotEmpty()) break
            }
            out.add(parseSpokenNumberSequence(seq) + trailingLik)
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

    private fun isReferencingLastNumber(rawCommand: String): Boolean {
        val norm = FuzzyMatcher.normalizeInput(rawCommand)
        val refs = listOf(
            "shu raqam", "o'sha raqam", "osha raqam", "oxirgi raqam", "saqlangan raqam",
            "shu nomer", "o'sha nomer", "osha nomer", "oxirgi nomer",
            "shu kontakt", "o'sha kontakt", "osha kontakt", "oxirgi kontakt",
            "shunga", "unga", "o'shanga", "oshanga"
        )
        return refs.any { norm.contains(it) }
    }

    private fun isValidUzbekPhone(phone: String): Boolean {
        val d = phone.filter { it.isDigit() }
        return d.length == 12 && d.startsWith("998")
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
                        val fmt = formatUzbekPhone(num, allowForeignWithoutPlus = true) ?: num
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

        // 1. Aniq moslik (+998 raqamga ustuvorlik beriladi)
        val exactMatches = contacts.filter { normalizeNameForSearch(it.name) == qNorm }
        if (exactMatches.isNotEmpty()) {
            return exactMatches.firstOrNull { isValidUzbekPhone(it.phone) } ?: exactMatches.first()
        }

        // 2. Qisman moslik (+998 raqamga ustuvorlik beriladi)
        val partialMatches = contacts.filter { c ->
            val cn = normalizeNameForSearch(c.name)
            cn.contains(qNorm) || (qNorm.length >= 3 && qNorm.contains(cn) && cn.length >= 3)
        }
        if (partialMatches.isNotEmpty()) {
            return partialMatches.firstOrNull { isValidUzbekPhone(it.phone) } ?: partialMatches.first()
        }

        // 3. Tokenlar bo'yicha Fuzzy + Kirill/Lotin qidiruv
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
            if (score >= 40) {
                if (isValidUzbekPhone(c.phone)) score += 15
                if (score > bestScore) {
                    bestScore = score
                    best = c
                }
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
            "deganiga", "deganini", "degani", "degan", "ismli", "nomli",
            "jarvis", "iroda", "shepim", "mening", "meni", "iltimos"
        )
        for (p in removePhrases) {
            q = q.replace(p, " ")
        }
        val stop = setOf(
            "ga", "ka", "qa", "ni", "di", "ning",
            "sms", "xabar", "habar", "raqam", "raqamga", "nomer", "nomerga",
            "kontakt", "kontaktga", "kantakt", "kantaktga", "telefon", "tel",
            "qil", "qilib", "ber", "yoz", "yubor", "ayt", "top", "nima",
            "endi", "shu", "o'sha", "osha", "hozir", "mana", "bu", "unga", "shunga", "bunga"
        )
        val tokens = q.split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in stop }
            .map { FuzzyMatcher.stripSuffix(it) }
            .filter { it.isNotEmpty() && it !in stop }
        return tokens.joinToString(" ").trim()
    }

    fun makeCall(rawCommand: String): Pair<String, String> {
        // 0. "Endi shu raqamga telefon qilib ber" -> oxirgi saqlangan/ishlatilgan raqam
        if (isReferencingLastNumber(rawCommand)) {
            val last = CommSessionState.getLastContact()
                ?: return Pair("NO_LAST_PHONE", "Shepim, oxirgi saqlangan yoki ishlatilgan raqam yo'q. Ism yoki raqamni ayting.")
            return placeCall(last.phone, last.name)
        }

        when (val parsed = parsePhoneFromText(rawCommand)) {
            is PhoneParseResult.Valid -> return placeCall(parsed.phone, prettyPhone(parsed.phone))
            is PhoneParseResult.Incomplete -> {
                return Pair(
                    "PHONE_INCOMPLETE",
                    "Shepim, raqam to'g'ri eshitilmadi (${parsed.digits.length} ta raqam: ${parsed.digits}). 9 ta raqamni dona-dona ayting."
                )
            }
            PhoneParseResult.None -> {}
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
            CommSessionState.remember(displayName, phone)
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
        CommSessionState.remember(contact.name, contact.phone)
        val pretty = prettyPhone(contact.phone)
        JarvisLogBus.post("[KONTAKT] ${contact.name} -> $pretty")
        return Pair("CONTACT_INFO", "Shepim, ${contact.name} ning raqami: $pretty")
    }

    fun saveContact(rawCommand: String): Pair<String, String> {
        val phone = when (val parsed = parsePhoneFromText(rawCommand)) {
            is PhoneParseResult.Valid -> parsed.phone
            is PhoneParseResult.Incomplete -> {
                return Pair(
                    "PHONE_INCOMPLETE",
                    "Shepim, saqlash uchun raqam to'g'ri eshitilmadi (${parsed.digits.length} ta raqam: ${parsed.digits}). 9 ta raqamni aniq ayting."
                )
            }
            PhoneParseResult.None -> {
                return Pair("SAVE_NO_PHONE", "Shepim, saqlash uchun telefon raqamini ayting. Masalan: 93 244 90 92 ni Murodjon deb saqla.")
            }
        }

        val withoutNumbers = replaceUzbekNumberWords(rawCommand)
            .replace(Regex("""\+?\d+(?:lik|li|ga|ka|qa|ni|di|dan)?\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\+?\d[\d\s\-()]*"""), " ")

        var nameRaw = FuzzyMatcher.normalizeInput(withoutNumbers)
        val removePhrases = listOf(
            "sahranit qilib ber", "sahranat qilib ber", "saxranit qilib ber", "soxranit qilib ber", "sahranek qilib ber",
            "sahranit qil", "sahranat qil", "saxranit qil", "soxranit qil", "sahranek qil", "сохранить qil",
            "saqlab qo'y", "saqlab qoy", "saqlab ber", "yozib qo'y", "yozib qoy", "qo'shib qo'y", "qosh",
            "kontaktlarimga", "kantaktlarimga", "kontaktimga", "kantaktimga",
            "kontaktlarga", "kantaktlarga", "kontaktga", "kantaktga",
            "kontaktni", "kantaktni", "kontaktini", "yangi kontakt",
            "raqamini", "raqamni", "raqamdi", "raqami", "nomerini", "nomerni", "nomerdi", "nomeri",
            "deb saqla", "qilib saqla", "sifatida saqla", "qilib ber", "kiritib qo'y", "kirit",
            "sahranit", "sahranat", "saxranit", "saxranat", "soxranit", "sahranek", "saxranek", "soxranek", "сохранить", "сохранит",
            "saqla", "jarvis", "iroda", "shepim"
        )
        for (p in removePhrases) {
            nameRaw = nameRaw.replace(p, " ")
        }
        val stopWords = setOf(
            "deb", "qilib", "qil", "ber", "kontakt", "kantakt", "raqam", "nomer",
            "bu", "shu", "ni", "ga", "ka", "qa", "lik", "li", "mening", "meni", "iltimos", "telefon", "tel"
        )
        val contactName = nameRaw
            .split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { tk ->
                tk.length >= 2 &&
                    tk !in stopWords &&
                    !FuzzyMatcher.isSimilar(tk, "sahranit") &&
                    !FuzzyMatcher.isSimilar(tk, "kontakt") &&
                    !FuzzyMatcher.isSimilar(tk, "saqla")
            }
            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }
            .trim()

        if (contactName.isBlank()) {
            return Pair("SAVE_NO_NAME", "Shepim, raqamni qanday ism bilan saqlashni ham ayting. Masalan: 93 244 90 92 ni Murodjon deb saqla.")
        }

        val pretty = prettyPhone(phone)
        CommSessionState.remember(contactName, phone)

        // Dublikat tekshiruvi: xuddi shu ism va raqam allaqachon saqlangan bo'lsa takror yozmaymiz
        val existing = getAllContacts().firstOrNull {
            normalizeNameForSearch(it.name) == normalizeNameForSearch(contactName) &&
                it.phone.filter { ch -> ch.isDigit() } == phone.filter { ch -> ch.isDigit() }
        }
        if (existing != null) {
            JarvisLogBus.post("[KONTAKT] Allaqachon bor: $contactName ($pretty)")
            return Pair("SAVE_EXISTS", "Shepim, $contactName ($pretty) kontaktlaringizda allaqachon mavjud.")
        }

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

        var targetName = ""
        var targetPhone = ""

        if (isReferencingLastNumber(beforeTrigger.ifBlank { lower })) {
            val last = CommSessionState.getLastContact()
                ?: return Pair("NO_LAST_PHONE", "Shepim, oxirgi saqlangan yoki ishlatilgan raqam yo'q. Kimga SMS yozishni ayting.")
            targetName = last.name
            targetPhone = last.phone
        } else {
            val phone = extractPhoneFromText(beforeTrigger) ?: extractPhoneFromText(norm)
            if (phone != null) {
                targetPhone = phone
                targetName = prettyPhone(phone)
            } else {
                if (!hasPerm(Manifest.permission.READ_CONTACTS)) {
                    return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktga SMS yozish uchun Ruxsatlardan Kontaktlar ruxsatini bering.")
                }
                val contact = findContact(beforeTrigger.ifBlank { lower })
                    ?: return Pair("SMS_NO_TARGET", "Shepim, kimga SMS yuborishni ayting. Masalan: Murodjonga SMS yoz salom qalaysan.")
                targetName = contact.name
                targetPhone = contact.phone
            }
        }

        CommSessionState.remember(targetName, targetPhone)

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
            CommSessionState.remember(targetName, phone)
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
