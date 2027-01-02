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
    private val comm = CommunicationController(context)

    fun processBest(candidates: List<String>): Pair<String, BrainResult> {
        if (candidates.isEmpty()) {
            return Pair("", process(""))
        }
        val retryableTags = setOf("PHONE_INCOMPLETE", "SAVE_NO_PHONE", "CONTACT_NOT_FOUND", "APP_NOT_FOUND")
        val firstRes = process(candidates.first())
        if (firstRes.handled && firstRes.actionTag !in retryableTags) {
            return Pair(candidates.first(), firstRes)
        }

        var fallback: Pair<String, BrainResult> = Pair(candidates.first(), firstRes)
        for (alt in candidates.drop(1)) {
            val altRes = process(alt)
            if (altRes.handled && altRes.actionTag !in retryableTags) {
                return Pair(alt, altRes)
            }
            if (altRes.handled && !fallback.second.handled) {
                fallback = Pair(alt, altRes)
            }
        }
        return fallback
    }

    fun process(rawInput: String): BrainResult {
        val t0 = System.currentTimeMillis()
        val text = FuzzyMatcher.normalizeInput(rawInput)

        fun done(tag: String, reply: String, handled: Boolean = true): BrainResult {
            return BrainResult(handled, tag, reply, System.currentTimeMillis() - t0)
        }

        if (text.isBlank()) {
            return done("EMPTY", "Eshitmadim shepim, qayta ayting.", false)
        }

        // 0. Faol suhbat holati (2 bosqichli SMS / Tasdiqlash / Diktovka)
        comm.handlePendingIfAny(rawInput)?.let { (tag, reply) ->
            return done(tag, reply, true)
        }

        // 1. Shaxsiyat va salomlashuv
        if (text.contains("kim yaratgan") || text.contains("muallif") || text.contains("seni kim") || text.contains("kim yasagan")) {
            val name = prefs.getAssistantName()
            return done("IDENTITY", "Men $name, Hoqon Shukur tomonidan yaratilganman, shepim.")
        }
        if (text.contains("isming nima") || text.contains("sen kimsan") || text.contains("ismin nima")) {
            val name = prefs.getAssistantName()
            return done("IDENTITY", "Mening ismim $name. Sizning shaxsiy sun'iy intellekt yordamchingizman, shepim.")
        }
        if (text == "salom" || text.startsWith("salom ") || text.contains("assalomu") || text.contains("asalomu")) {
            return done("GREETING", "Va alaykum assalom shepim! Xizmatingizga tayyorman.")
        }

        // 2. Rejim almashinuvi (Iroda / J.A.R.V.I.S.) - xato harflarga chidamli
        val modeSwitchWords = listOf("o't", "ot", "yoq", "rejim", "ayol", "erkak", "bo'l", "bol", "qayt", "ovoz")
        if ((FuzzyMatcher.matchesAnyWord(text, listOf("iroda", "eroda")) &&
                modeSwitchWords.any { text.contains(it) }) ||
            (text.contains("ayol") && (text.contains("ovoz") || text.contains("rejim")))
        ) {
            prefs.isIrodaMode = true
            return done("MODE_IRODA", "Xo'p bo'ladi shepim, men endi Iroda rejimida ishlayman.")
        }

        if ((FuzzyMatcher.matchesAnyWord(text, listOf("jarvis", "jarves", "jarviz")) &&
                modeSwitchWords.any { text.contains(it) }) ||
            (text.contains("erkak") && (text.contains("ovoz") || text.contains("rejim")))
        ) {
            prefs.isIrodaMode = false
            return done("MODE_JARVIS", "Xo'p bo'ladi shepim, Jarvis rejimi faollashdi.")
        }

        // 3. Fonar / Chiroq (ilovalardan OLDIN, xato harflar va och/yoq/yop/o'chir/chiqib ket bilan!)
        val torchTargets = listOf("fonar", "fanar", "panar", "chiroq", "chirog", "svet", "flesh", "flash", "fonarik", "fanarik")
        if (FuzzyMatcher.matchesAnyWord(text, torchTargets)) {
            val torchOff = listOf("o'chir", "ochir", "yop", "to'xtat", "toxtat", "chiqib ket")
            val isOff = torchOff.any { text.contains(it) } || Regex("""\bo'ch\b""").containsMatchIn(text)
            return if (isOff) {
                done("TORCH_OFF", sys.setFlashlight(false))
            } else {
                done("TORCH_ON", sys.setFlashlight(true))
            }
        }

        // 3.5. Ovozli aloqa: Kontakt saqlash, SMS, Diktovka, Raqam qidirish, Qo'ng'iroq
        val hasSaveVerb = text.contains("saqla") || text.contains("sahran") || text.contains("saxran") || text.contains("soxran") ||
            text.contains("сохран") || text.contains("yozib qo'y") || text.contains("yozib qoy") || text.contains("yangi kontakt") ||
            text.contains("qo'sh") || text.contains("qosh") || text.contains("kirit") ||
            FuzzyMatcher.matchesAnyWord(text, listOf("sahranit", "saqla", "saxranit", "soxranit"))
        val hasSaveContext = text.contains("kontakt") || text.contains("kantakt") || text.contains("raqam") ||
            text.contains("nomer") || text.contains("deb") || comm.parsePhoneFromText(rawInput) != PhoneParseResult.None
        val isSaveContact = (hasSaveVerb && hasSaveContext) ||
            ((text.contains("kontaktimga") || text.contains("kantaktimga") || text.contains("kontaktga")) &&
                (comm.parsePhoneFromText(rawInput) != PhoneParseResult.None || text.contains("deb")))
        if (isSaveContact) {
            val (tag, reply) = comm.saveContact(rawInput)
            return done(tag, reply, true)
        }

        val isSmsSend = (text.contains("sms") || text.contains("смс") || text.contains("xabar") || text.contains("habar")) &&
            (text.contains("yoz") || text.contains("yubor") || text.contains("jo'nat") || text.contains("jonat") || text.contains("tashla"))
        if (isSmsSend) {
            val (tag, reply) = comm.startSmsCommand(rawInput)
            return done(tag, reply, true)
        }

        val isDictation = text.startsWith("diktovka") || text.contains("diktovka") || text.contains("diktatsiya") ||
            text.startsWith("matn yoz") || text.startsWith("yozib ol") || text.contains("buferga ol")
        if (isDictation) {
            val (tag, reply) = comm.handleDictationCommand(rawInput)
            return done(tag, reply, true)
        }

        val hasPhoneInSpeech = comm.parsePhoneFromText(rawInput) != PhoneParseResult.None
        val isContactLookup = !hasPhoneInSpeech &&
            (text.contains("raqami") || text.contains("raqamini") || text.contains("nomeri") || text.contains("nomerini")) &&
            (text.contains("nima") || text.contains("ayt") || text.contains("top") || text.contains("qaysi") ||
                text.contains("raqamini ber") || text.contains("nomerini ber"))
        if (isContactLookup) {
            val (tag, reply) = comm.lookupContact(rawInput)
            return done(tag, reply, true)
        }

        val isCallCmd = text.contains("qo'ng'iroq qil") || text.contains("qongiroq qil") || text.contains("qo'ng'iroq") || text.contains("qongiroq") ||
            text.contains("telefon qil") || text.contains("tel qil") || text.contains("zvonok") || text.contains("pozvoni") ||
            (text.contains("ter") && comm.extractPhoneFromText(rawInput) != null)
        val isJustOpenPhoneApp = (text.contains("telefon") || text.contains("qo'ng'iroq")) &&
            (text.contains("och") || text.contains("kir") || text.contains("yop")) &&
            !text.contains("qil") && comm.extractPhoneFromText(rawInput) == null
        if (isCallCmd && !isJustOpenPhoneApp) {
            val (tag, reply) = comm.makeCall(rawInput)
            return done(tag, reply, true)
        }

        // 4. Batareya va Soat
        if (FuzzyMatcher.matchesAnyWord(text, listOf("zaryad", "zaryat", "batareya", "batareka", "quvvat", "quvat"))) {
            return done("BATTERY", sys.getBatteryStatus())
        }
        val isTimeQuery = (text.contains("soat") && (text.contains("nech") || text.contains("bo'ldi") || text.contains("boldi") || text.contains("qancha"))) ||
            FuzzyMatcher.matchesAnyWord(text, listOf("vaqt"))
        if (isTimeQuery && !FuzzyMatcher.matchesAnyWord(text, listOf("budilnik"))) {
            return done("TIME", sys.getCurrentTime())
        }

        // 5. Budilnik
        if (FuzzyMatcher.matchesAnyWord(text, listOf("budilnik", "budilnek"))) {
            val match = Regex("""(\d{1,2})(?:[:.\s](\d{2}))?""").find(text)
            if (match != null) {
                val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                return done("ALARM($h:$m)", sys.setAlarm(h, m))
            }
            return done("ALARM", "Shepim, budilnikni soat nechaga qo'yishni ayting. Masalan, soat 7 ga budilnik qo'y.")
        }

        // 6. Ovoz boshqaruvi
        if (FuzzyMatcher.matchesAnyWord(text, listOf("ovoz", "tovush", "zvuk"))) {
            return when {
                text.contains("ko'tar") || text.contains("kotar") || text.contains("baland") || text.contains("oshir") || text.contains("ko'pay") ->
                    done("VOL_UP", sys.adjustVolume("up"))
                text.contains("pasayt") || text.contains("kamayt") || text.contains("past") ->
                    done("VOL_DOWN", sys.adjustVolume("down"))
                text.contains("o'chir") || text.contains("ochir") || text.contains("yop") || text.contains("jim") ->
                    done("VOL_MUTE", sys.adjustVolume("mute"))
                else -> done("VOL", "Shepim, ovozni ko'taraymi yoki pasaytiraymi?")
            }
        }

        // 7. Internet va Wi-Fi
        if (FuzzyMatcher.matchesAnyWord(text, listOf("internet", "intirnet"))) {
            return done("INTERNET", sys.openInternetPanel())
        }
        if (text.contains("wi-fi") || text.contains("vay fay") ||
            FuzzyMatcher.matchesAnyWord(text, listOf("wifi", "vayfay"))
        ) {
            return done("WIFI", sys.openWifiPanel())
        }

        // 8. Navigatsiya va Barcha ilovalarni yopish
        val closeAllVerbs = listOf("yop", "o'chir", "ochir", "tozala", "chiq")
        if ((text.contains("hamma") || text.contains("barcha")) && closeAllVerbs.any { text.contains(it) }) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, ilovalarni yopish uchun Ruxsatlar bo'limidan Maxsus imkoniyatlarni yoqing.")
            acc.closeAllApps()
            return done("CLOSE_ALL", "Xo'p bo'ladi shepim, barcha ochiq ilovalar yopilmoqda.")
        }

        if (text.contains("bosh ekran") || text.contains("uyga chiq") || text.contains("asosiy ekran")) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
            acc.goHome()
            return done("HOME", "Bosh ekranga chiqildi, shepim.")
        }

        if (FuzzyMatcher.matchesAnyWord(text, listOf("orqaga", "ortga"))) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
            acc.goBack()
            return done("BACK", "Orqaga qaytildi, shepim.")
        }

        // 9. Ilovalarni YOPISH (yop, o'chir, ochir, chiqib ket, chiq, to'xtat)
        val closeTriggers = listOf("yop", "o'chir", "ochir", "chiqib ket", "chiqib", "chiq", "to'xtat", "toxtat")
        if (closeTriggers.any { text.contains(it) }) {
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

        // 10. Ilovalarni OCHISH (och, yoq, kir, ishga tushir, boshla, ko'rsat)
        val explicitOpen = listOf("och", "kir", "ishga tushir", "tushir", "boshla", "ko'rsat", "korsat")
        val softOpen = listOf("yoq", "yo'q")

        if (explicitOpen.any { text.contains(it) }) {
            val (ok, msg) = apps.openApp(text)
            return done(if (ok) "OPEN_APP" else "APP_NOT_FOUND", msg, true)
        }

        if (softOpen.any { text.contains(it) }) {
            if (apps.findApp(text) != null) {
                val (ok, msg) = apps.openApp(text)
                return done(if (ok) "OPEN_APP" else "APP_NOT_FOUND", msg, true)
            }
        }

        return done(
            "PENDING_AI",
            "Shepim, bu buyruqni keyingi bosqichda (Gemini AI) ulaymiz. Hozircha qo'ng'iroq, kontakt, SMS, diktovka, ilova ochish, fonar yoki budilnikni sinab ko'ring.",
            false
        )
    }
}
