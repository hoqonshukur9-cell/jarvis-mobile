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

    fun normalizeUzbekLetters(input: String): String {
        var s = input
        // o', g' (barcha apostrof turlarini rasmiy oʻ va gʻ ga o'tkazish)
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

        // Soat formati: 12:47 -> oʻn ikki qirq yetti, 07:05 -> yetti nol besh, 07:00 -> yetti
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

        // Foiz: 84% -> sakson toʻrt foiz
        s = Regex("""\b(\d{1,4})\s*%""").replace(s) { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 0L
            "${numberToUzbek(n)} foiz"
        }

        // Qolgan butun sonlar
        s = Regex("""\b(\d{1,7})\b""").replace(s) { m ->
            val n = m.groupValues[1].toLongOrNull() ?: 0L
            numberToUzbek(n)
        }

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
                        '\u02BC', '\u02BB', '\'' -> { /* o'tkazib yuborish */ }
                        else -> sb.append(c)
                    }
                    i++
                }
            }
        }
        return sb.toString()
    }
}
