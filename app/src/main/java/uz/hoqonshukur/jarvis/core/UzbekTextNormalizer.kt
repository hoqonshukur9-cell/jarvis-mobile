package uz.hoqonshukur.jarvis.core

object UzbekTextNormalizer {

    private val units = arrayOf(
        "", "bir", "ikki", "uch", "to\u02BBrt", "besh",
        "olti", "yetti", "sakkiz", "to\u02BBqqiz"
    )
    private val tens = arrayOf(
        "", "o\u02BBn", "yigirma", "o\u02BBttiz", "qirq", "ellik",
        "oltmish", "yetmish", "sakson", "to\u02BBqson"
    )

    fun numberToUzbek(number: Long): String {
        if (number == 0L) return "nol"
        if (number < 0L) return "minus ${numberToUzbek(-number)}"

        val parts = mutableListOf<String>()
        var n = number

        val millions = n / 1_000_000L
        if (millions > 0) {
            parts.add("${underThousand(millions.toInt())} million")
            n %= 1_000_000L
        }

        val thousands = n / 1_000L
        if (thousands > 0) {
            if (thousands == 1L && parts.isEmpty()) {
                parts.add("bir ming")
            } else {
                parts.add("${underThousand(thousands.toInt())} ming")
            }
            n %= 1_000L
        }

        if (n > 0) {
            parts.add(underThousand(n.toInt()))
        }
        return parts.joinToString(" ").trim()
    }

    private fun underThousand(num: Int): String {
        val parts = mutableListOf<String>()
        val h = num / 100
        val rem = num % 100
        if (h > 0) {
            if (h == 1) parts.add("yuz") else parts.add("${units[h]} yuz")
        }
        val t = rem / 10
        val u = rem % 10
        if (t > 0) parts.add(tens[t])
        if (u > 0) parts.add(units[u])
        return parts.joinToString(" ")
    }

    private fun readDigitGroup(group: String): String {
        val clean = group.filter { it.isDigit() }
        if (clean.isEmpty()) return ""
        val leadingZeros = clean.takeWhile { it == '0' }.length
        if (leadingZeros == clean.length) {
            return List(leadingZeros) { "nol" }.joinToString(" ")
        }
        val prefix = if (leadingZeros > 0) List(leadingZeros) { "nol" }.joinToString(" ") + " " else ""
        val rest = clean.drop(leadingZeros).toLongOrNull() ?: 0L
        return (prefix + numberToUzbek(rest)).trim()
    }

    private fun readPhoneNumber(rawPhone: String): String {
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.length == 12 && digits.startsWith("998")) {
            val op = digits.substring(3, 5)
            val p1 = digits.substring(5, 8)
            val p2 = digits.substring(8, 10)
            val p3 = digits.substring(10, 12)
            return "plyus to\u02BBqqiz yuz to\u02BBqson sakkiz, ${readDigitGroup(op)}, ${readDigitGroup(p1)}, ${readDigitGroup(p2)}, ${readDigitGroup(p3)}"
        }
        if (digits.length == 9) {
            val op = digits.substring(0, 2)
            val p1 = digits.substring(2, 5)
            val p2 = digits.substring(5, 7)
            val p3 = digits.substring(7, 9)
            return "${readDigitGroup(op)}, ${readDigitGroup(p1)}, ${readDigitGroup(p2)}, ${readDigitGroup(p3)}"
        }
        return digits.map { ch -> numberToUzbek((ch - '0').toLong()) }.joinToString(" ")
    }

    fun normalizeUzbekLetters(input: String): String {
        var s = input
        // Barcha o' va g' ko'rinishlarini rasmiy Unicode oʻ va gʻ ga o'tkazish
        s = Regex("""([oOgG])['’`ʻʼ‘´]""").replace(s) { m ->
            "${m.groupValues[1]}\u02BB"
        }
        // So'z ichidagi tutuq belgisi (ma'lumot -> maʼlumot, sun'iy -> sunʼiy)
        s = Regex("""([a-zA-Z])['’`ʻʼ‘´]([a-zA-Z])""").replace(s) { m ->
            "${m.groupValues[1]}\u02BC${m.groupValues[2]}"
        }
        return s
    }

    fun prepareForEdgeTts(raw: String): String {
        var s = raw
            .replace("J.A.R.V.I.S.", "Jarvis", ignoreCase = true)
            .replace("JARVIS", "Jarvis", ignoreCase = true)
            .replace("Wi-Fi", "vay-fay", ignoreCase = true)
            .replace("WiFi", "vay-fay", ignoreCase = true)
            .replace("SMS", "es-em-es", ignoreCase = true)
            .replace("HUD", "xud", ignoreCase = true)

        // 1. Telefon raqami formati: +998 90 123 45 67 -> guruhlab o'qish (0 har doim "nol")
        s = Regex("""\+998[\s\-]?\d{2}[\s\-]?\d{3}[\s\-]?\d{2}[\s\-]?\d{2}""").replace(s) { m ->
            readPhoneNumber(m.value)
        }

        // 2. Soat formati: 13:18 -> oʻn uch oʻn sakkiz, 07:05 -> yetti nol besh, 07:00 -> yetti
        s = Regex("""\b(\d{1,2}):(\d{2})\b""").replace(s) { m ->
            val h = m.groupValues[1].toLongOrNull() ?: 0L
            val min = m.groupValues[2].toLongOrNull() ?: 0L
            val hWord = numberToUzbek(h)
            when {
                min == 0L -> hWord
                min < 10L -> "$hWord nol ${numberToUzbek(min)}"
                else -> "$hWord ${numberToUzbek(min)}"
            }
        }

        // 3. Foiz: 84% -> sakson toʻrt foiz
        s = Regex("""\b(\d{1,4})\s*%""").replace(s) { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 0L
            "${numberToUzbek(n)} foiz"
        }

        // 4. Uzun raqamlar (8..15 xona): hech qachon xom raqam yoki "o" qolmasin
        s = Regex("""\b\d{8,15}\b""").replace(s) { m ->
            readPhoneNumber(m.value)
        }

        // 5. Nol bilan boshlanuvchi raqamlar (05, 00, 060, 007 -> "nol besh", "nol nol", "nol oltmish")
        s = Regex("""\b(0\d+)\b""").replace(s) { m ->
            readDigitGroup(m.groupValues[1])
        }

        // 6. Qolgan barcha sonlar (shu jumladan alohida "0" -> "nol")
        s = Regex("""\b(\d{1,7})\b""").replace(s) { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 0L
            numberToUzbek(n)
        }

        // 7. Har qanday qolib ketgan alohida "0" belgisi -> "nol" (hech qachon "o" bo'lib o'qilmasin)
        s = s.replace("0", " nol ")

        return normalizeUzbekLetters(s).replace(Regex("""\s+"""), " ").trim()
    }

    fun prepareForOfflineRussianTts(raw: String): String {
        val uz = prepareForEdgeTts(raw).lowercase()
        val sb = StringBuilder()
        var i = 0
        while (i < uz.length) {
            val c = uz[i]
            val next = if (i + 1 < uz.length) uz[i + 1] else '\u0000'
            when {
                c == 'o' && next == '\u02BB' -> { sb.append('у'); i += 2 }
                c == 'g' && next == '\u02BB' -> { sb.append('г'); i += 2 }
                c == 's' && next == 'h' -> { sb.append('ш'); i += 2 }
                c == 'c' && next == 'h' -> { sb.append('ч'); i += 2 }
                c == 'n' && next == 'g' -> { sb.append("нг"); i += 2 }
                c == 'y' && next == 'a' -> { sb.append('я'); i += 2 }
                c == 'y' && next == 'o' -> { sb.append('ё'); i += 2 }
                c == 'y' && next == 'u' -> { sb.append('ю'); i += 2 }
                c == 'y' && next == 'e' -> { sb.append('е'); i += 2 }
                else -> {
                    when (c) {
                        'a' -> sb.append('а')
                        'b' -> sb.append('б')
                        'd' -> sb.append('д')
                        'e' -> sb.append('е')
                        'f' -> sb.append('ф')
                        'g' -> sb.append('г')
                        'h' -> sb.append('х')
                        'i' -> sb.append('и')
                        'j' -> sb.append("дж")
                        'k' -> sb.append('к')
                        'l' -> sb.append('л')
                        'm' -> sb.append('м')
                        'n' -> sb.append('н')
                        'o' -> sb.append('о')
                        'p' -> sb.append('п')
                        'q' -> sb.append('к')
                        'r' -> sb.append('р')
                        's' -> sb.append('с')
                        't' -> sb.append('т')
                        'u' -> sb.append('у')
                        'v' -> sb.append('в')
                        'x' -> sb.append('х')
                        'y' -> sb.append('й')
                        'z' -> sb.append('з')
                        '\u02BC', '\u02BB', '\'' -> { }
                        else -> sb.append(c)
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }
}
