package uz.hoqonshukur.jarvis.core

import kotlin.math.min

object FuzzyMatcher {

    private val suffixes = listOf(
        "larimga", "larimni", "larimdi", "larimdan",
        "larga", "larni", "lardi", "lardan",
        "imga", "imni", "imdi", "imdan",
        "siga", "sini", "sidi", "sidan",
        "dagi", "ning", "dan", "tan", "ga", "ka", "qa", "ni", "da", "ta", "di", "ti"
    )

    fun cyrillicToLatin(src: String): String {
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

    fun normalizeInput(raw: String): String {
        return raw.lowercase()
            .replace("\u02BB", "'")
            .replace("\u02BC", "'")
            .replace("’", "'")
            .replace("‘", "'")
            .replace("`", "'")
            .replace(Regex("""[^\p{L}\p{N}':@\-\s_]"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun phoneticNormalize(raw: String): String {
        return normalizeInput(cyrillicToLatin(raw))
            .replace("'", "")
            .replace("kh", "h")
            .replace("x", "h")
            .replace("q", "k")
            .replace("f", "p")
            .replace("v", "w")
            .replace(Regex("""(.)\1+"""), "$1")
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

        if (t.length <= 3 || stem.length <= 3) {
            return stem == t
        }

        if (stem.startsWith(t) && stem.length - t.length <= 3) return true
        if (t.startsWith(stem) && stem.length >= 4 && t.length - stem.length <= 3) return true

        val maxDist = if (t.length >= 7) 2 else 1
        return levenshtein(stem, t) <= maxDist || levenshtein(w, t) <= maxDist
    }

    fun isNameSimilar(query: String, candidate: String): Boolean {
        val q = phoneticNormalize(query)
        val c = phoneticNormalize(candidate)
        if (q.isBlank() || c.isBlank()) return false
        if (q == c || c.contains(q) || (q.length >= 3 && q.contains(c) && c.length >= 3)) return true

        val qWords = q.split(" ").filter { it.length >= 2 }.map { stripSuffix(it) }
        val cWords = c.split(" ").filter { it.length >= 2 }
        if (qWords.isEmpty() || cWords.isEmpty()) return false

        var matched = 0
        for (qw in qWords) {
            val hit = cWords.any { cw ->
                cw == qw ||
                    (qw.length >= 3 && cw.startsWith(qw)) ||
                    (cw.length >= 3 && qw.startsWith(cw)) ||
                    (qw.length >= 4 && cw.length >= 4 && levenshtein(qw, cw) <= if (cw.length >= 7) 2 else 1)
            }
            if (hit) matched++
        }
        return matched > 0 && matched >= min(qWords.size, 2)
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
