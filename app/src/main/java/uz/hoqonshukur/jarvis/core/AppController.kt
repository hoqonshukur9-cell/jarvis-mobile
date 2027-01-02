package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.content.Intent
import android.provider.Telephony

data class AppInfo(val label: String, val packageName: String)

class AppController(private val context: Context) {

    fun getInstalledApps(): List<AppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(intent, 0)
        return activities.mapNotNull { info ->
            val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
            val label = info.loadLabel(pm)?.toString()?.trim() ?: pkg
            AppInfo(label, pkg)
        }.distinctBy { it.packageName }
    }

    private fun cleanAppQuery(raw: String): String {
        var q = FuzzyMatcher.normalizeInput(raw)
        val phrasesToRemove = listOf(
            "ishga tushirib ber", "ishga tushir", "chiqib ket", "chiqib",
            "yopib qo'y", "yopib qoy", "yopib ber", "ochib ber", "kirib ber",
            "o'chirib qo'y", "ochirib qoy", "o'chirib ber", "ochirib ber",
            "o'chirib", "ochirib", "o'chir", "ochir",
            "yoqib ber", "yoqib", "to'xtat", "toxtat",
            "ko'rsat", "korsat", "boshla",
            "ilovasini", "ilovasidi", "ilovasidan", "ilovani", "ilovadi", "ilovadan", "ilovamni", "ilova",
            "dasturini", "dasturni", "dasturdi", "dasturdan", "dastur",
            "jarvis", "iroda", "shepim", "mening", "meni",
            "ochib", "yopib", "kirib"
        )
        for (p in phrasesToRemove) {
            q = q.replace(p, " ")
        }

        val stopWords = setOf(
            "och", "yop", "kir", "yoq", "yo'q", "chiq", "ket", "ber", "qil", "qoy", "qo'y", "bu", "shu",
            "butunlay", "butunley", "to'liq", "toliq", "umuman", "majburiy", "oxirigacha", "batamom", "polnostyu", "tugat"
        )
        val kept = q.split(Regex("""\s+"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in stopWords }
            .map { FuzzyMatcher.stripSuffix(it) }
            .filter { it.isNotEmpty() && it !in stopWords }

        return kept.joinToString(" ").trim()
    }

    fun findApp(rawCommand: String): AppInfo? {
        val query = cleanAppQuery(rawCommand)
        if (query.isBlank()) return null

        val apps = getInstalledApps()
        val queryTokens = query.split(" ").filter { it.isNotEmpty() }

        // SMS tekshiruvi
        val smsKeys = listOf("sms", "смс", "xabar", "habar", "сообщения", "сообщение")
        if (queryTokens.any { tok -> smsKeys.any { FuzzyMatcher.isSimilar(tok, it) } }) {
            val defaultSms = Telephony.Sms.getDefaultSmsPackage(context)
            if (!defaultSms.isNullOrBlank()) {
                apps.firstOrNull { it.packageName == defaultSms }?.let { return it }
                return AppInfo("SMS", defaultSms)
            }
        }

        // Mashhur ilovalar lug'ati (noto'g'ri eshitilgan so'zlarga chidamli)
        val aliases = mapOf(
            listOf("gemini", "gaminiy", "gamini", "jemini", "jeminiy", "gemeni", "google gaming", "гугл гемини", "гемини") to listOf("com.google.android.apps.bard", "gemini", "bard"),
            listOf("hemis", "xemis", "gemis", "хемис") to listOf("hemis"),
            listOf("telegram", "teligram", "telegrom", "телеграм", "tg") to listOf("telegram", "nekogram", "plus"),
            listOf("kalkulyator", "kalkulator", "kalkulatr", "калькулятор", "hisoblagich") to listOf("calc"),
            listOf("kontakt", "kantakt", "контакт", "raqam") to listOf("contacts"),
            listOf("telefon", "qo'ng'iroq", "qongiroq", "звонок", "вызов") to listOf("dialer", "telecom", "incallui"),
            listOf("kamera", "kamira", "камера") to listOf("camera"),
            listOf("sozlama", "nastroyka", "настройк", "settings") to listOf("com.android.settings"),
            listOf("youtube", "yutub", "yutube", "yutubey", "yutubni", "youtubeni", "ютуб") to listOf("youtube"),
            listOf("chrome", "xrom", "brauzer", "хром") to listOf("chrome", "browser"),
            listOf("galereya", "galeriya", "галерея", "rasm") to listOf("gallery", "photos"),
            listOf("soat", "часы", "budilnik") to listOf("clock", "deskclock"),
            listOf("instagram", "instagrom", "инстаграм", "insta") to listOf("instagram"),
            listOf("whatsapp", "vatsap", "vatsapp", "ватсап") to listOf("whatsapp"),
            listOf("play market", "playmarket", "market", "маркет") to listOf("com.android.vending"),
            listOf("xarita", "karta", "maps", "карта") to listOf("maps"),
            listOf("click", "klik", "клик") to listOf("click"),
            listOf("payme", "peymi", "paymi", "пейми") to listOf("payme"),
            listOf("uzum", "uzumbank", "узум") to listOf("uzum")
        )

        for ((keys, pkgHints) in aliases) {
            val matched = keys.any { key ->
                if (key.contains(" ")) query.contains(key)
                else queryTokens.any { FuzzyMatcher.isSimilar(it, key) }
            }
            if (matched) {
                for (hint in pkgHints) {
                    apps.firstOrNull {
                        it.packageName.lowercase().contains(hint) || it.label.lowercase().contains(hint)
                    }?.let { return it }
                }
            }
        }

        // 1. Aniq yoki qisman nom bo'yicha qidirish
        apps.firstOrNull { it.label.lowercase() == query }?.let { return it }
        apps.firstOrNull { it.label.lowercase().contains(query) }?.let { return it }
        apps.firstOrNull { query.contains(it.label.lowercase()) && it.label.length >= 3 }?.let { return it }

        // 2. Xato harflarni kechiruvchi (Fuzzy) qidiruv barcha o'rnatilgan ilovalar bo'yicha
        var bestApp: AppInfo? = null
        var bestDist = Int.MAX_VALUE
        for (app in apps) {
            val labelWords = app.label.lowercase().split(Regex("""[\s_\-.]+""")).filter { it.length >= 3 }
            for (qTok in queryTokens) {
                if (qTok.length < 4) continue
                for (lWord in labelWords) {
                    if (FuzzyMatcher.isSimilar(qTok, lWord)) {
                        val d = FuzzyMatcher.levenshtein(qTok, lWord)
                        if (d < bestDist) {
                            bestDist = d
                            bestApp = app
                        }
                    }
                }
            }
        }
        return bestApp
    }

    fun openApp(rawCommand: String): Pair<Boolean, String> {
        val app = findApp(rawCommand)
            ?: return Pair(false, "Shepim, bu nomdagi ilova telefoningizda topilmadi.")
        return try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
            if (launchIntent != null) {
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                Pair(true, "Xo'p bo'ladi shepim, ${app.label} ochildi.")
            } else {
                Pair(false, "Shepim, ${app.label} ilovasini ishga tushirib bo'lmadi.")
            }
        } catch (e: Exception) {
            Pair(false, "Ilovani ochishda xatolik: ${e.message}")
        }
    }
}
