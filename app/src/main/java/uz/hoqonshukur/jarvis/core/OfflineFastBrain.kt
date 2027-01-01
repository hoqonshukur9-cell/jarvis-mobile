package uz.hoqonshukur.jarvis.core

import android.content.Context
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService

data class BrainResult(
    val handled: Boolean,
    val actionTag: String,
    val reply: String,
    val elapsedMs: Long
)

class OfflineFastBrain(private val context: Context) {

    private val prefs = JarvisPrefs(context)
    private val sys = SystemController(context)
    private val apps = AppController(context)

    fun process(rawInput: String): BrainResult {
        val t0 = System.currentTimeMillis()
        val text = rawInput.lowercase()
            .replace("ʻ", "'")
            .replace("’", "'")
            .replace("`", "'")
            .trim()

        fun done(tag: String, reply: String, handled: Boolean = true): BrainResult {
            return BrainResult(handled, tag, reply, System.currentTimeMillis() - t0)
        }

        if (text.contains("kim yaratgan") || text.contains("muallif") || text.contains("seni kim")) {
            val name = prefs.getAssistantName()
            return done("IDENTITY", "Men $name, Hoqon Shukur tomonidan yaratilganman, shepim.")
        }
        if (text.contains("isming nima") || text.contains("sen kimsan")) {
            val name = prefs.getAssistantName()
            return done("IDENTITY", "Mening ismim $name. Sizning shaxsiy sun'iy intellekt yordamchingizman, shepim.")
        }
        if (text == "salom" || text.startsWith("salom ") || text.contains("assalomu alaykum")) {
            return done("GREETING", "Va alaykum assalom shepim! Xizmatingizga tayyorman.")
        }

        if (text.contains("iroda") && (text.contains("o't") || text.contains("yoq") || text.contains("rejim"))) {
            prefs.isIrodaMode = true
            return done("MODE_IRODA", "Xo'p bo'ladi shepim, men endi Iroda rejimida ishlayman.")
        }
        if (text.contains("jarvis") && (text.contains("o't") || text.contains("qayt") || text.contains("erkak"))) {
            prefs.isIrodaMode = false
            return done("MODE_JARVIS", "Xo'p bo'ladi shepim, J.A.R.V.I.S. rejimi faollashdi.")
        }

        if (text.contains("fonar") || text.contains("chiroq")) {
            return if (text.contains("o'chir") || text.contains("ochir") || text.contains("to'xtat")) {
                done("TORCH_OFF", sys.setFlashlight(false))
            } else {
                done("TORCH_ON", sys.setFlashlight(true))
            }
        }

        if (text.contains("zaryad") || text.contains("batareya") || text.contains("quvvat")) {
            return done("BATTERY", sys.getBatteryStatus())
        }
        if ((text.contains("soat nechchi") || text.contains("soat necha") || text.contains("vaqt")) && !text.contains("budilnik")) {
            return done("TIME", sys.getCurrentTime())
        }

        if (text.contains("budilnik")) {
            val match = Regex("""(\d{1,2})(?:[:.\s](\d{2}))?""").find(text)
            if (match != null) {
                val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                return done("ALARM($h:$m)", sys.setAlarm(h, m))
            }
            return done("ALARM", "Shepim, budilnikni soat nechaga qo'yishni ayting. Masalan, soat 7 ga budilnik qo'y.")
        }

        if (text.contains("ovoz")) {
            return when {
                text.contains("ko'tar") || text.contains("baland") || text.contains("oshir") ->
                    done("VOL_UP", sys.adjustVolume("up"))
                text.contains("pasayt") || text.contains("kamayt") ->
                    done("VOL_DOWN", sys.adjustVolume("down"))
                text.contains("o'chir") || text.contains("ochir") ->
                    done("VOL_MUTE", sys.adjustVolume("mute"))
                else -> done("VOL", "Shepim, ovozni ko'taraymi yoki pasaytiraymi?")
            }
        }
        if (text.contains("wi-fi") || text.contains("wifi") || text.contains("vayfay")) {
            return done("WIFI", sys.openWifiPanel())
        }

        if (text.contains("hamma") && text.contains("yop")) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, ilovalarni yopish uchun Ruxsatlar bo'limidan Maxsus imkoniyatlarni yoqing.")
            acc.closeAllApps()
            return done("CLOSE_ALL", "Xo'p bo'ladi shepim, barcha ochiq ilovalar yopilmoqda.")
        }

        if (text.contains("bosh ekran") || text.contains("uyga chiq")) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
            acc.goHome()
            return done("HOME", "Bosh ekranga chiqildi, shepim.")
        }

        if (text.contains("orqaga")) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
            acc.goBack()
            return done("BACK", "Orqaga qaytildi, shepim.")
        }

        if (text.contains("yop")) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, ilovalarni yopish uchun Ruxsatlar bo'limidan Maxsus imkoniyatlarni yoqing.")
            val targetApp = apps.findApp(text)
            if (targetApp != null) {
                val fg = JarvisAccessibilityService.currentForegroundPackage
                if (fg.isNotEmpty() && fg != targetApp.packageName) {
                    return done("NOT_OPEN(${targetApp.label})", "Shepim, ${targetApp.label} hozir ekranda ochiq emas.")
                }
                acc.closeCurrentApp(true)
                return done("CLOSE_APP(${targetApp.label})", "Xo'p bo'ladi shepim, ${targetApp.label} yopildi.")
            } else {
                acc.closeCurrentApp(true)
                return done("CLOSE_CURRENT", "Xo'p bo'ladi shepim, joriy ilova yopildi.")
            }
        }

        if (text.contains("och") || text.contains("kir")) {
            val (ok, msg) = apps.openApp(text)
            return done(if (ok) "OPEN_APP" else "APP_NOT_FOUND", msg, true)
        }

        return done(
            "PENDING_AI",
            "Shepim, bu buyruqni keyingi bosqichda (qo'ng'iroq, SMS va Gemini AI) ulaymiz. Hozircha ilova ochish, yopish, fonar, zaryad yoki budilnikni sinab ko'ring.",
            false
        )
    }
}
