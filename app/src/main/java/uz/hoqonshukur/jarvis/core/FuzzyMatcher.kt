package uz.hoqonshukur.jarvis.core

import kotlin.math.min

object FuzzyMatcher {

    private val suffixes = listOf(
        "larimga", "larimni", "larimdi", "larimdan",
        "larga", "larni", "lardi", "lardan",
        "imga", "imni", "imdi", "imdan",
        "siga", "sini", "sidi", "sidan",
        "dan", "tan", "ga", "ka", "qa", "ni", "da", "ta", "di", "ti"
    )

    fun normalizeInput(raw: String): String {
        return raw.lowercase()
            .replace("\u02BB", "'")
            .replace("\u02BC", "'")
            .replace("’", "'")
            .replace("‘", "'")
            .replace("`", "'")
            .replace(Regex("""[^\p{L}\p{N}':\-\s]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun stripSuffix(word: String): String {
        var w = word.trim()
        for (s in suffixes) {
            if (w.length > s.length + 2 && w.endsWith(s)) {
                w = w.removeSuffix(s)
                break
            }
        }
        return w
    }

    fun tokens(text: String): List<String> {
        return normalizeInput(text)
            .split(" ")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(
                    min(curr[j - 1] + 1, prev[j] + 1),
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }

    fun isSimilar(word: String, target: String): Boolean {
        val w = word.replace("'", "")
        val t = target.replace("'", "")
        if (w.isEmpty() || t.isEmpty()) return false
        if (w == t) return true

        val stem = stripSuffix(w)
        if (stem == t) return true

        // Qisqa so'zlar (<=3 harf) uchun faqat aniq moslik
        if (t.length <= 3 || stem.length <= 3) {
            return stem == t
        }

        // Boshlanish mosligi (masalan: "kalkulyat" -> "kalkulyator", "fanar" -> "fanardi")
        if (stem.startsWith(t) && stem.length - t.length <= 3) return true
        if (t.startsWith(stem) && stem.length >= 4 && t.length - stem.length <= 3) return true

        val maxDist = when {
            t.length >= 7 -> 2
            else -> 1
        }
        return levenshtein(stem, t) <= maxDist || levenshtein(w, t) <= maxDist
    }

    fun matchesAnyWord(text: String, targets: List<String>): Boolean {
        val norm = normalizeInput(text)
        val wordList = tokens(norm)
        for (target in targets) {
            val t = target.lowercase().trim()
            if (t.contains(" ")) {
                if (norm.contains(t)) return true
            } else {
                if (wordList.any { isSimilar(it, t) }) return true
            }
        }
        return false
    }
}
