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
        val retryableTags = setOf(
            "PHONE_INCOMPLETE", "PHONE_PARTIAL", "SAVE_NO_PHONE",
            "CONTACT_NOT_FOUND", "APP_NOT_FOUND", "PENDING_AI"
        )

        // Agar faol AwaitSmsBody / AwaitDictation kutayotgan bo'lsa, 1-variantni olamiz (takrorlanmasin)
        val activePending = CommSessionState.getActive()
        if (activePending is PendingCommAction.AwaitSmsBody || activePending is PendingCommAction.AwaitDictation) {
            val first = candidates.first()
            return Pair(first, process(first))
        }

        // Eng toza 9/12 xonali raqamli variantni oldindan sinash (Google STT 5 ta variant ichidan eng aniqini tanlash)
        val prioritized = candidates.sortedByDescending { cand ->
            when (comm.parsePhoneFromText(cand)) {
                is PhoneParseResult.Valid -> 2
                is PhoneParseResult.Incomplete -> 1
                PhoneParseResult.None -> 0
            }
        }

        val firstCand = prioritized.first()
        val firstRes = process(firstCand)
        if (firstRes.handled && firstRes.actionTag !in retryableTags) {
            return Pair(firstCand, firstRes)
        }

        var fallback: Pair<String, BrainResult> = Pair(firstCand, firstRes)
        for (alt in prioritized.drop(1)) {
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

    private fun normalizeSynonyms(raw: String): String {
        var s = FuzzyMatcher.normalizeInput(raw)
        val replacements = listOf(
            "telifon" to "telefon",
            "tilifon" to "telefon",
            "telfon" to "telefon",
            "kantakt" to "kontakt",
            "raqqmini" to "raqamini",
            "raqqam" to "raqam",
            "es em es" to "sms",
            "esemes" to "sms",
            "sabsheniya" to "xabar",
            "soobsheniye" to "xabar",
            "сообщение" to "xabar",
            "messaj" to "sms",
            "message" to "sms",
            "fahrenheit" to "sahranit",
            "farengeyt" to "sahranit",
            "shahrining" to "sahranit",
            "sahranat" to "sahranit",
            "sahranek" to "sahranit",
            "saxranit" to "sahranit",
            "soxranit" to "sahranit",
            "zahranit" to "sahranit",
            "сохранить" to "sahranit",
            "сохранит" to "sahranit",
            "sakla" to "saqla",
            "gongiroq" to "qongiroq",
            "qongiro" to "qongiroq",
            "zvanok" to "zvonok",
            "pazvani" to "pozvoni",
            "budelnik" to "budilnik",
            "budilnek" to "budilnik",
            "uyg'otkich" to "budilnik",
            "uygotkich" to "budilnik",
            "zaryadka" to "zaryad",
            "zaryat" to "zaryad",
            "batareka" to "batareya"
        )
        for ((from, to) in replacements) {
            if (s.contains(from)) {
                s = s.replace(from, to)
            }
        }
        return s
    }

    fun process(rawInput: String): BrainResult {
        val t0 = System.currentTimeMillis()
        var effectiveInput = rawInput.trim()

        // 0.0. Agar oldingi gapda raqam chala qolgan bo'lsa (ContinuePhone), yangi davomini qo'shib birlashtirish!
        val activePending = CommSessionState.getActive()
        if (activePending is PendingCommAction.ContinuePhone) {
            val normCheck = normalizeSynonyms(effectiveInput)
            val isCancel = listOf("bekor", "otmena", "to'xta", "toxta", "kerak emas", "kerakmas").any { normCheck.contains(it) }
            if (isCancel) {
                CommSessionState.clear()
                return BrainResult(true, "CANCELLED", "Xo'p bo'ladi shepim, bekor qilindi.", System.currentTimeMillis() - t0)
            }
            if (comm.hasDigitsOrNumberWords(effectiveInput)) {
                CommSessionState.clear()
                effectiveInput = "${activePending.partialDigits} $effectiveInput"
            } else {
                // Foydalanuvchi boshqa buyruq berdi -> chala raqam holatini tozalaymiz
                CommSessionState.clear()
            }
        }

        val text = normalizeSynonyms(effectiveInput)

        fun done(tag: String, reply: String, handled: Boolean = true): BrainResult {
            return BrainResult(handled, tag, reply, System.currentTimeMillis() - t0)
        }

        if (text.isBlank()) {
            return done("EMPTY", "Eshitmadim shepim, qayta ayting.", false)
        }

        // 0. Faol suhbat holati (2-bosqichli SMS matni / Diktovka)
        comm.handlePendingIfAny(effectiveInput)?.let { (tag, reply) ->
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

        // 2. Rejim almashinuvi (Iroda / J.A.R.V.I.S.)
        val modeSwitchWords = listOf("o't", "ot", "yoq", "rejim", "ayol", "erkak", "bo'l", "bol", "qayt", "ovoz")
        if ((FuzzyMatcher.matchesAnyWord(text, listOf("iroda", "eroda", "madina")) &&
                modeSwitchWords.any { text.contains(it) }) ||
            ((text.contains("ayol") || text.contains("qiz")) && (text.contains("ovoz") || text.contains("rejim")))
        ) {
            prefs.isIrodaMode = true
            return done("MODE_IRODA", "Xo'p bo'ladi shepim, men endi Iroda rejimida ishlayman.")
        }

        if ((FuzzyMatcher.matchesAnyWord(text, listOf("jarvis", "jarves", "jarviz", "charvis", "sardor")) &&
                modeSwitchWords.any { text.contains(it) }) ||
            (text.contains("erkak") && (text.contains("ovoz") || text.contains("rejim")))
        ) {
            prefs.isIrodaMode = false
            return done("MODE_JARVIS", "Xo'p bo'ladi shepim, Jarvis rejimi faollashdi.")
        }

        // 3. Fonar / Chiroq
        val torchTargets = listOf("fonar", "fanar", "panar", "chiroq", "chirog", "svet", "flesh", "flash", "fonarik", "fanarik", "yorug'lik")
        if (FuzzyMatcher.matchesAnyWord(text, torchTargets)) {
            val torchOff = listOf("o'chir", "ochir", "yop", "to'xtat", "toxtat", "chiqib ket", "o'ch")
            val isOff = torchOff.any { text.contains(it) }
            return if (isOff) {
                done("TORCH_OFF", sys.setFlashlight(false))
            } else {
                done("TORCH_ON", sys.setFlashlight(true))
            }
        }

        // 3.5. Ovozli aloqa: SMS, Kontakt saqlash, Diktovka, Raqam qidirish, Qo'ng'iroq
        val parsedPhone = comm.parsePhoneFromText(effectiveInput)
        val hasAnyPhone = parsedPhone != PhoneParseResult.None

        // SMS (eng birinchi tekshiriladi, chunki "salom deb sms yoz" da ham "deb" so'zi bor!)
        val isSmsSend = (text.contains("sms") || text.contains("смс") || text.contains("xabar") || text.contains("habar")) &&
            (text.contains("yoz") || text.contains("yubor") || text.contains("jo'nat") || text.contains("jonat") || text.contains("tashla") || text.contains("chiqar"))
        if (isSmsSend) {
            val (tag, reply) = comm.startSmsCommand(effectiveInput)
            return done(tag, reply, true)
        }

        // Kontakt saqlash: har qanday "saqla/sahranit" fe'li YOKI "kontakt... + deb/raqam" tuzilmasi
        val isCallOrLookupExplicit = text.contains("telefon qil") || text.contains("tel qil") ||
            text.contains("qo'ng'iroq") || text.contains("qongiroq") || text.contains("zvonok") || text.contains("pozvoni") ||
            text.contains("raqami nima") || text.contains("nomeri nima") || text.contains("raqamini ayt") || text.contains("nomerini ayt")
        val hasSaveVerb = text.contains("saqla") || text.contains("sahranit") ||
            text.contains("yozib qo'y") || text.contains("yozib qoy") || text.contains("yangi kontakt") ||
            text.contains("qo'sh") || text.contains("qosh") || text.contains("kirit") ||
            FuzzyMatcher.matchesAnyWord(text, listOf("sahranit", "saqla"))
        val hasContactWord = text.contains("kontakt")
        val hasSaveContext = hasContactWord || text.contains("raqam") || text.contains("nomer") || text.contains("deb") || hasAnyPhone
        val isSaveContact = !isCallOrLookupExplicit && (
            (hasSaveVerb && hasSaveContext) ||
            (hasContactWord && (hasAnyPhone || text.contains("deb"))) ||
            (hasAnyPhone && text.contains("deb") && !text.contains("och") && !text.contains("yop"))
        )
        if (isSaveContact) {
            val (tag, reply) = comm.saveContact(effectiveInput)
            return done(tag, reply, true)
        }

        // Diktovka
        val isDictation = text.startsWith("diktovka") || text.contains("diktovka") || text.contains("diktatsiya") ||
            text.contains("diktov") || text.startsWith("matn yoz") || text.startsWith("yozib ol") || text.contains("buferga ol")
        if (isDictation) {
            val (tag, reply) = comm.handleDictationCommand(effectiveInput)
            return done(tag, reply, true)
        }

        // Kontakt raqamini so'rash
        val isContactLookup = !hasAnyPhone &&
            (text.contains("raqami") || text.contains("raqamini") || text.contains("nomeri") || text.contains("nomerini")) &&
            (text.contains("nima") || text.contains("ayt") || text.contains("top") || text.contains("qaysi") ||
                text.contains("raqamini ber") || text.contains("nomerini ber"))
        if (isContactLookup) {
            val (tag, reply) = comm.lookupContact(effectiveInput)
            return done(tag, reply, true)
        }

        // Qo'ng'iroq qilish
        val isCallCmd = text.contains("qo'ng'iroq") || text.contains("qongiroq") ||
            text.contains("telefon qil") || text.contains("tel qil") || text.contains("zvonok") ||
            text.contains("pozvoni") || text.contains("gudok") || text.contains("chaqir") ||
            text.contains("bog'la") || text.contains("bogla") || text.contains("ulab ber") ||
            (text.contains("ter") && hasAnyPhone)
        val isJustOpenPhoneApp = (text.contains("telefon") || text.contains("qo'ng'iroq") || text.contains("qongiroq")) &&
            (text.contains("och") || text.contains("kir") || text.contains("yop")) &&
            !text.contains("qil") && !hasAnyPhone
        if (isCallCmd && !isJustOpenPhoneApp) {
            val (tag, reply) = comm.makeCall(effectiveInput)
            return done(tag, reply, true)
        }

        // 4. Batareya va Soat
        if (FuzzyMatcher.matchesAnyWord(text, listOf("zaryad", "batareya", "quvvat", "quvat", "foiz", "protsent"))) {
            return done("BATTERY", sys.getBatteryStatus())
        }
        val isTimeQuery = (text.contains("soat") && (text.contains("nech") || text.contains("bo'ldi") || text.contains("boldi") || text.contains("qancha"))) ||
            FuzzyMatcher.matchesAnyWord(text, listOf("vaqt"))
        if (isTimeQuery && !FuzzyMatcher.matchesAnyWord(text, listOf("budilnik"))) {
            return done("TIME", sys.getCurrentTime())
        }

        // 5. Budilnik
        if (FuzzyMatcher.matchesAnyWord(text, listOf("budilnik"))) {
            val match = Regex("""(\d{1,2})(?:[:.\s](\d{2}))?""").find(text)
            if (match != null) {
                val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                val m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                return done("ALARM($h:$m)", sys.setAlarm(h, m))
            }
            return done("ALARM", "Shepim, budilnikni soat nechaga qo'yishni ayting. Masalan, soat 7 ga budilnik qo'y.")
        }

        // 6. Ovoz boshqaruvi
        if (FuzzyMatcher.matchesAnyWord(text, listOf("ovoz", "tovush", "zvuk", "sado"))) {
            return when {
                text.contains("ko'tar") || text.contains("kotar") || text.contains("baland") || text.contains("oshir") || text.contains("ko'pay") ->
                    done("VOL_UP", sys.adjustVolume("up"))
                text.contains("pasayt") || text.contains("kamayt") || text.contains("past") || text.contains("sekin") ->
                    done("VOL_DOWN", sys.adjustVolume("down"))
                text.contains("o'chir") || text.contains("ochir") || text.contains("yop") || text.contains("jim") || text.contains("bez") ->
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

        // 9. Ilovalarni YOPISH
        val closeTriggers = listOf("yop", "o'chir", "ochir", "chiqib ket", "chiqib", "chiq", "to'xtat", "toxtat", "bekit")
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

        // 10. Ilovalarni OCHISH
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

        // 11. Agar foydalanuvchi telefon raqamini ayta turib pauzada uzilib qolgan bo'lsa ("903lik 2144")
        if (parsedPhone is PhoneParseResult.Incomplete && parsedPhone.digits.length in 2..8) {
            CommSessionState.pending = PendingCommAction.ContinuePhone(parsedPhone.digits)
            val rem = 9 - parsedPhone.digits.length
            return done(
                "PHONE_PARTIAL",
                "Shepim, ${comm.formatPartialDigits(parsedPhone.digits)} ni eshitdim. Qolgan $rem ta raqamni va nima qilishni ayting.",
                true
            )
        }

        return done(
            "PENDING_AI",
            "Shepim, bu buyruqni keyingi bosqichda (Gemini AI) ulaymiz. Hozircha qo'ng'iroq, kontakt, SMS, diktovka, ilova ochish, fonar yoki budilnikni sinab ko'ring.",
            false
        )
    }
}
