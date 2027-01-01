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
        var q = raw.lowercase()
            .replace("jarvis", "")
            .replace("iroda", "")
            .replace("ilovasini", "")
            .replace("ilovasidi", "")
            .replace("ilovani", "")
            .replace("ilovadi", "")
            .replace("ilovamni", "")
            .replace("dasturini", "")
            .replace("dasturni", "")
            .replace("ochib ber", "")
            .replace("yopib ber", "")
            .replace("kirib ber", "")
            .replace("ochib", "")
            .replace("yopib", "")
            .replace("kirib", "")
            .replace("och", "")
            .replace("yop", "")
            .replace("kir", "")
            .replace("mening", "")
            .replace("meni", "")
            .trim()

        val suffixes = listOf(
            "larimga", "larimni", "larimdi", "larga", "larni", "lardi",
            "imga", "imni", "imdi", "siga", "sini", "sidi",
            "dan", "ga", "ka", "qa", "ni", "da", "di", "ti"
        )
        for (s in suffixes) {
            if (q.length > s.length + 2 && q.endsWith(s)) {
                q = q.removeSuffix(s).trim()
                break
            }
        }
        return q
    }

    fun findApp(rawCommand: String): AppInfo? {
        val query = cleanAppQuery(rawCommand)
        if (query.isBlank()) return null

        val apps = getInstalledApps()

        if (query in listOf("sms", "смс", "xabar", "habar", "сообщения", "сообщение")) {
            val defaultSms = Telephony.Sms.getDefaultSmsPackage(context)
            if (!defaultSms.isNullOrBlank()) {
                apps.firstOrNull { it.packageName == defaultSms }?.let { return it }
                return AppInfo("SMS", defaultSms)
            }
        }

        val aliases = mapOf(
            listOf("telegram", "телеграм", "tg") to listOf("telegram", "nekogram", "plus"),
            listOf("kalkulyator", "калькулятор", "hisoblagich") to listOf("calc"),
            listOf("kontakt", "kantakt", "контакт", "raqam") to listOf("contacts"),
            listOf("telefon", "qo'ng'iroq", "звонок", "вызов") to listOf("dialer", "telecom", "incallui"),
            listOf("kamera", "камера") to listOf("camera"),
            listOf("sozlama", "настройк", "settings") to listOf("com.android.settings"),
            listOf("youtube", "yutub", "ютуб") to listOf("youtube"),
            listOf("chrome", "xrom", "brauzer", "хром") to listOf("chrome", "browser"),
            listOf("galereya", "галерея", "rasm") to listOf("gallery", "photos"),
            listOf("soat", "часы", "budilnik") to listOf("clock", "deskclock"),
            listOf("instagram", "инстаграм", "insta") to listOf("instagram"),
            listOf("whatsapp", "vatsap", "ватсап") to listOf("whatsapp")
        )

        for ((keys, pkgHints) in aliases) {
            if (keys.any { query.contains(it) }) {
                for (hint in pkgHints) {
                    apps.firstOrNull { it.packageName.lowercase().contains(hint) }?.let { return it }
                }
            }
        }

        apps.firstOrNull { it.label.lowercase() == query }?.let { return it }
        apps.firstOrNull { it.label.lowercase().contains(query) }?.let { return it }
        apps.firstOrNull { query.contains(it.label.lowercase()) && it.label.length >= 3 }?.let { return it }

        return null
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
