package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.view.KeyEvent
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
    private val messenger = MessengerController(context, comm)
    private val media = MediaYoutubeController(context)

    fun processBest(candidates: List<String>): Pair<String, BrainResult> {
        if (candidates.isEmpty()) {
            return Pair("", process(""))
        }
        val retryableTags = setOf(
            "PHONE_INCOMPLETE", "PHONE_PARTIAL", "SAVE_NO_PHONE",
            "CONTACT_NOT_FOUND", "APP_NOT_FOUND", "PENDING_AI"
        )

        val activeComm = CommSessionState.getActive()
        val activeMsg = MessengerSessionState.getActive()
        if (activeComm is PendingCommAction.AwaitSmsBody ||
            activeComm is PendingCommAction.AwaitDictation ||
            activeMsg != null
        ) {
            val first = candidates.first()
            return Pair(first, process(first))
        }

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
        val phraseFixes = listOf(
            "es em es" to "sms",
            "s m s" to "sms",
            "bez zvuk" to "ovozni o'chir",
            "vay fay" to "wifi",
            "vay-fay" to "wifi",
            "wi-fi" to "wifi",
            "mobil internet" to "internet",
            "ekranni tozala" to "hamma ilovalarni yop",
            "uyga qayt" to "bosh ekran",
            "bosh ekranga" to "bosh ekran",
            "asosiy ekranga" to "bosh ekran",
            "olib tashla" to "yop",
            "o'chirib tashla" to "yop",
            "ochirib tashla" to "yop",
            "nusxa ol" to "diktovka",
            "kopiya qil" to "diktovka",
            "yozib yubor" to "yozvor",
            "yozib ber" to "yozvor",
            "yozib qoy" to "yozvor",
            "yozib qo'y" to "yozvor",
            "reklamani o'tkaz" to "skip_ad",
            "reklamani otkaz" to "skip_ad",
            "reklamadan o't" to "skip_ad",
            "reklamani yop" to "skip_ad",
            "ovozli xabar" to "ovozli_xabar",
            "ovozli habar" to "ovozli_xabar",
            "golosovoy" to "ovozli_xabar",
            "galasavoy" to "ovozli_xabar",
            "voyce" to "ovozli_xabar"
        )
        for ((from, to) in phraseFixes) {
            if (s.contains(from)) s = s.replace(from, to)
        }

        // O'zak darajasidagi sinonimlar (barcha qo'shimchalar bilan: shahsiyimni, lichkamni, guruppalarimga, guruxda...)
        val stemFixes = listOf(
            "shahsiy" to "shaxsiy",
            "lichka" to "shaxsiy",
            "guruppa" to "guruh",
            "gruppa" to "guruh",
            "gurux" to "guruh",
            "telegramm" to "telegram",
            "telegramim" to "telegram",
            "butunley" to "butunlay",
            "yutubey" to "youtube",
            "tocher" to "o'chir",
            "ocher" to "o'chir",
            "o'cher" to "o'chir",
            "teligram" to "telegram",
            "telegrom" to "telegram",
            "tiligram" to "telegram",
            "телеграм" to "telegram"
        )
        for ((from, to) in stemFixes) {
            if (s.contains(from)) s = s.replace(from, to)
        }

        val wordFixes = mapOf(
            "telifon" to "telefon", "tilifon" to "telefon", "telfon" to "telefon",
            "kantakt" to "kontakt", "kantaktlarimga" to "kontaktlarimga", "kantaktimga" to "kontaktimga",
            "raqqmini" to "raqamini", "raqqam" to "raqam", "raqamm" to "raqam",
            "esemes" to "sms", "smsni" to "sms", "sabsheniya" to "xabar", "soobsheniye" to "xabar",
            "сообщение" to "xabar", "messaj" to "sms", "message" to "sms", "otpravit" to "yubor",
            "teligram" to "telegram", "telegrom" to "telegram", "tiligram" to "telegram", "телеграм" to "telegram",
            "teligramga" to "telegramga", "teligramdan" to "telegramdan", "teligramda" to "telegramda",
            "vatsapp" to "vatsap", "ватсап" to "vatsap", "watsap" to "vatsap", "whatsapp" to "vatsap",
            "shahsiyimga" to "shaxsiyimga", "shahsiy" to "shaxsiy", "lichkamga" to "shaxsiyimga", "lichka" to "shaxsiy",
            "guruppaga" to "guruhiga", "guruppada" to "guruhida", "guruppa" to "guruh",
            "gruppaga" to "guruhiga", "gruppada" to "guruhida", "gruppa" to "guruh",
            "yutub" to "youtube", "yutubda" to "youtubeda", "yutubdan" to "youtubedan", "ютуб" to "youtube",
            "instagrom" to "instagram", "инстаграм" to "instagram", "rils" to "reels", "shorts" to "reels",
            "qoshiq" to "qo'shiq", "qoshigini" to "qo'shig'ini", "ashula" to "qo'shiq", "muzika" to "qo'shiq",
            "fahrenheit" to "sahranit", "farengeyt" to "sahranit", "shahrining" to "sahranit",
            "sahranat" to "sahranit", "sahranek" to "sahranit", "saxranit" to "sahranit",
            "saxranat" to "sahranit", "soxranit" to "sahranit", "zahranit" to "sahranit",
            "zapisat" to "sahranit", "сохранить" to "sahranit", "сохранит" to "sahranit",
            "sakla" to "saqla", "saqlab" to "saqla",
            "gongiroq" to "qongiroq", "qongiro" to "qongiroq", "zvanok" to "zvonok",
            "pazvani" to "pozvoni", "naberi" to "telefon qil",
            "budelnik" to "budilnik", "budilnek" to "budilnik", "uyg'otkich" to "budilnik", "uygotkich" to "budilnik",
            "zaryadka" to "zaryad", "zaryat" to "zaryad", "batareka" to "batareya", "batareyka" to "batareya",
            "intirnet" to "internet", "tarmoq" to "internet", "vayfay" to "wifi",
            "vremya" to "vaqt", "vspishka" to "fonar", "lampochka" to "fonar", "fanar" to "fonar", "panar" to "fonar",
            "zvuk" to "ovoz", "tovush" to "ovoz", "sado" to "ovoz", "ovozsiz" to "ovoz o'chir",
            "otkroy" to "och", "zapusti" to "och", "zakroy" to "yop", "bekit" to "yop",
            "domoy" to "bosh ekran", "nazad" to "orqaga", "ortga" to "orqaga",
            "diktatsiya" to "diktovka", "diktov" to "diktovka", "diktat" to "diktovka",
            "pauza" to "to'xtat"
        )
        val tokens = s.split(" ").map { tk -> wordFixes[tk] ?: tk }
        return tokens.joinToString(" ").replace(Regex("""\s+"""), " ").trim()
    }

    fun process(rawInput: String): BrainResult {
        val t0 = System.currentTimeMillis()
        var effectiveInput = rawInput.trim()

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

        messenger.handlePendingIfAny(effectiveInput)?.let { (tag, reply) ->
            return done(tag, reply, true)
        }
        comm.handlePendingIfAny(effectiveInput)?.let { (tag, reply) ->
            return done(tag, reply, true)
        }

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

        val torchTargets = listOf("fonar", "fonarik", "fanarik", "chiroq", "chirog", "svet", "flesh", "flash", "yorug'lik")
        if (FuzzyMatcher.matchesAnyWord(text, torchTargets)) {
            val torchOff = listOf("o'chir", "ochir", "yop", "to'xtat", "toxtat", "chiqib ket", "o'ch")
            val isOff = torchOff.any { text.contains(it) }
            return if (isOff) {
                done("TORCH_OFF", sys.setFlashlight(false))
            } else {
                done("TORCH_ON", sys.setFlashlight(true))
            }
        }

        // 3.2. MESSENJERLAR (TELEGRAM PRO / WHATSAPP / INBOX)
        if (text.contains("ovozli_xabar") &&
            (text.contains("och") || text.contains("eshit") || text.contains("qo'y") || text.contains("qoy") || text.contains("play"))
        ) {
            val (tag, reply) = messenger.handlePlayVoiceMessage()
            return done(tag, reply, true)
        }

        if (text.contains("eslab qol") && (text.contains("telegram") || text.contains("nik") || text.contains("deb"))) {
            val (tag, reply) = messenger.saveTelegramAliasCommand(effectiveInput)
            return done(tag, reply, true)
        }

        val hasReadQuestion = text.contains("kim") || text.contains("nima") || text.contains("o'qi") || text.contains("oqi") ||
            text.contains("ayt") || text.contains("keldi") || text.contains("yozibdi") || text.contains("yozgan") ||
            text.contains("yozdi") || text.contains("jo'natgan") || text.contains("jonatgan") ||
            text.contains("gap") || text.contains("yangilik")
        val hasOpenNav = text.contains("kir") || text.contains("och") || text.contains("o't") || text.contains("ot") ||
            text.contains("ko'rsat") || text.contains("korsat") || text.contains("top")
        val isWriteToTarget = Regex("""\bdeb\s+(?:telegram\s+|vatsap\s+|xabar\s+|sms\s+)?(?:yozvor|yozib|yoz|yubor|jo'nat|jonat|tashla)\b""").containsMatchIn(text)

        // 1. Shaxsiy (Lichka): O'qib berish (TG_READ_PERSONAL) yoki faqat kirish (TG_OPEN_PERSONAL)
        val isReadPersonal = (text.contains("shaxsiy") || text.contains("menga kim") || text.contains("kimlar yoz") || text.contains("oxirgi xabar")) &&
            (hasReadQuestion || text.contains("xabar")) &&
            !text.contains("guruh") && !isWriteToTarget
        if (isReadPersonal) {
            val (tag, reply) = messenger.handleReadPersonalMessages(effectiveInput)
            return done(tag, reply, true)
        }
        if (text.contains("shaxsiy") && hasOpenNav && !text.contains("guruh") && !text.contains("yop") && !isWriteToTarget) {
            val (tag, reply) = messenger.handleOpenPersonalTab()
            return done(tag, reply, true)
        }

        // 2. Guruhlar: Aniq guruh (TG_READ_SPECIFIC_GROUP), barcha guruhlar (TG_READ_GROUPS) yoki kirish (TG_OPEN_GROUPS)
        if (text.contains("guruh") && !isWriteToTarget && !(text.contains("yop") && !hasReadQuestion)) {
            val specificGroup = messenger.extractGroupName(effectiveInput)
            if (specificGroup.isNotBlank()) {
                if (hasReadQuestion || text.contains("xabar") || hasOpenNav) {
                    val (tag, reply) = messenger.handleReadGroupMessages(effectiveInput)
                    return done(tag, reply, true)
                }
            } else {
                if (hasReadQuestion || text.contains("xabar")) {
                    val (tag, reply) = messenger.handleReadGroupMessages(effectiveInput)
                    return done(tag, reply, true)
                }
                if (hasOpenNav) {
                    val (tag, reply) = messenger.handleOpenGroupsTab()
                    return done(tag, reply, true)
                }
            }
        }

        if (text.startsWith("yozib jo'nat") || text.startsWith("yozib jonat") || text.startsWith("shu chatga yoz") || text.startsWith("chatga yoz")) {
            val (tag, reply) = messenger.handleSendInCurrentChat(effectiveInput)
            return done(tag, reply, true)
        }

        val hasWriteVerb = text.contains("yozvor") || text.contains("yoz") || text.contains("yubor") ||
            text.contains("jo'nat") || text.contains("jonat") || text.contains("tashla")
        if (text.contains("telegram") && hasWriteVerb) {
            val (tag, reply) = messenger.handleTelegramSendCommand(effectiveInput)
            return done(tag, reply, true)
        }

        // "Telegramdan Boburjon G'aniyevni top" yoki Telegram ochiq paytda "Boburjon G'aniyevni top"
        val isTgFindPerson = ((text.contains("telegram") && text.contains("top")) ||
            (JarvisAccessibilityService.isTelegramForeground() && text.contains("top") && !text.contains("raqam"))) &&
            !text.contains("guruh") && !text.contains("shaxsiy") && !hasWriteVerb
        if (isTgFindPerson) {
            val (tag, reply) = messenger.handleOpenAndReadPerson(effectiveInput)
            return done(tag, reply, true)
        }

        if (text.contains("vatsap") && hasWriteVerb) {
            val (tag, reply) = messenger.handleWhatsAppSendCommand(effectiveInput)
            return done(tag, reply, true)
        }

        val isReplyCmd = (text.contains("javob yoz") || text.contains("javob yozvor") || text.contains("javob qaytar") ||
            ((text.startsWith("unga ") || text.startsWith("shunga ") || text.startsWith("ularga ")) && hasWriteVerb)) &&
            !text.contains("sms")
        if (isReplyCmd) {
            val (tag, reply) = messenger.handleQuickReply(effectiveInput)
            return done(tag, reply, true)
        }

        // 3.3. YOUTUBE / QO'SHIQ MATNI / REELS / INSTAGRAM
        if (text.contains("skip_ad")) {
            val (tag, reply) = media.skipYoutubeAd()
            return done(tag, reply, true)
        }
        if (text.contains("layk") || text.contains("like")) {
            val (tag, reply) = media.likeCurrentPost()
            return done(tag, reply, true)
        }
        if ((text.contains("reels") || text.contains("keyingisi") || text.contains("pastga sur")) &&
            (text.contains("keyingi") || text.contains("pastga") || text.contains("o'tkaz") || text.contains("otkaz"))
        ) {
            val (tag, reply) = media.swipeShort(next = true)
            return done(tag, reply, true)
        }
        if ((text.contains("reels") || text.contains("oldingisi") || text.contains("tepaga sur")) &&
            (text.contains("oldingi") || text.contains("tepaga"))
        ) {
            val (tag, reply) = media.swipeShort(next = false)
            return done(tag, reply, true)
        }
        if (text == "to'xtat" || text == "toxtat" || text == "videoni to'xtat" || text == "qo'shiqni to'xtat") {
            val (tag, reply) = media.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PAUSE, "To'xtatildi, shepim.")
            return done(tag, reply, true)
        }
        if (text == "davom et" || text == "davom ettir" || text == "play") {
            val (tag, reply) = media.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY, "Davom ettirilmoqda, shepim.")
            return done(tag, reply, true)
        }
        if (text.contains("keyingi video") || text.contains("keyingi qo'shiq")) {
            val (tag, reply) = media.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "Keyingisiga o'tildi, shepim.")
            return done(tag, reply, true)
        }
        if (text.contains("oldingi video") || text.contains("oldingi qo'shiq")) {
            val (tag, reply) = media.dispatchMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Oldingisiga qaytildi, shepim.")
            return done(tag, reply, true)
        }

        if ((text.contains("instagramda") || text.contains("instagramdan")) &&
            (text.contains("och") || text.contains("kir") || text.contains("profil"))
        ) {
            val (tag, reply) = media.openInstagramProfile(effectiveInput)
            return done(tag, reply, true)
        }

        val isYtPlay = (
            text.contains("qo'shiq") || text.contains("qo'shig'ini") || text.contains("klip") ||
                ((text.contains("youtube") || text.contains("video")) &&
                    (text.contains("qo'y") || text.contains("qoy") || text.contains("qidir") || text.contains("top") || text.contains("eshit")))
            ) && !text.contains("yop")
        if (isYtPlay) {
            val (tag, reply) = media.playYoutubeSongOrVideo(effectiveInput)
            return done(tag, reply, true)
        }

        // 3.5. TELEFON ALOQASI: SMS / KONTAKT / QO'NG'IROQ
        val parsedPhone = comm.parsePhoneFromText(effectiveInput)
        val hasAnyPhone = parsedPhone != PhoneParseResult.None

        val isSmsSend = (text.contains("sms") || text.contains("смс") || text.contains("xabar") || text.contains("habar")) &&
            (text.contains("yoz") || text.contains("yozvor") || text.contains("yubor") || text.contains("jo'nat") || text.contains("jonat") || text.contains("tashla") || text.contains("chiqar"))
        if (isSmsSend) {
            val (tag, reply) = comm.startSmsCommand(effectiveInput)
            return done(tag, reply, true)
        }

        val isCallOrLookupExplicit = text.contains("telefon qil") || text.contains("tel qil") ||
            text.contains("qo'ng'iroq") || text.contains("qongiroq") || text.contains("zvonok") || text.contains("pozvoni") ||
            text.contains("raqami nima") || text.contains("nomeri nima") || text.contains("raqamini ayt") || text.contains("nomerini ayt")
        val hasSaveVerb = text.contains("saqla") || text.contains("sahranit") ||
            text.contains("yangi kontakt") || text.contains("qo'sh") || text.contains("qosh") || text.contains("kirit") ||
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

        val isDictation = text.startsWith("diktovka") || text.contains("diktovka") ||
            text.startsWith("matn yoz") || text.startsWith("yozib ol") || text.contains("buferga ol")
        if (isDictation) {
            val (tag, reply) = comm.handleDictationCommand(effectiveInput)
            return done(tag, reply, true)
        }

        val isContactLookup = !hasAnyPhone &&
            (text.contains("raqami") || text.contains("raqamini") || text.contains("nomeri") || text.contains("nomerini")) &&
            (text.contains("nima") || text.contains("ayt") || text.contains("top") || text.contains("qaysi") ||
                text.contains("raqamini ber") || text.contains("nomerini ber"))
        if (isContactLookup) {
            val (tag, reply) = comm.lookupContact(effectiveInput)
            return done(tag, reply, true)
        }

        val isCallCmd = text.contains("qo'ng'iroq") || text.contains("qongiroq") ||
            text.contains("telefon qil") || text.contains("tel qil") || text.contains("zvonok") ||
            text.contains("pozvoni") || text.contains("gudok") || text.contains("chaqir") ||
            text.contains("bog'la") || text.contains("bogla") || text.contains("ulab ber") ||
            ((text.contains("ter") || text.contains("qil")) && parsedPhone is PhoneParseResult.Valid)
        val isJustOpenPhoneApp = (text.contains("telefon") || text.contains("qo'ng'iroq") || text.contains("qongiroq")) &&
            (text.contains("och") || text.contains("kir") || text.contains("yop")) &&
            !text.contains("qil") && !hasAnyPhone
        if (isCallCmd && !isJustOpenPhoneApp) {
            val (tag, reply) = comm.makeCall(effectiveInput)
            return done(tag, reply, true)
        }

        if (FuzzyMatcher.matchesAnyWord(text, listOf("zaryad", "batareya", "quvvat", "quvat", "foiz", "protsent"))) {
            return done("BATTERY", sys.getBatteryStatus())
        }
        val isTimeQuery = (text.contains("soat") && (text.contains("nech") || text.contains("bo'ldi") || text.contains("boldi") || text.contains("qancha") || text.contains("ayt"))) ||
            FuzzyMatcher.matchesAnyWord(text, listOf("vaqt"))
        if (isTimeQuery && !FuzzyMatcher.matchesAnyWord(text, listOf("budilnik"))) {
            return done("TIME", sys.getCurrentTime())
        }

        if (FuzzyMatcher.matchesAnyWord(text, listOf("budilnik"))) {
            val alarmText = comm.replaceUzbekNumberWords(text)
            val match = Regex("""(\d{1,2})(?:[:.\s](\d{2}))?""").find(alarmText)
            if (match != null) {
                val h = match.groupValues[1].toIntOrNull()?.coerceIn(0, 23) ?: 7
                var m = match.groupValues[2].toIntOrNull()?.coerceIn(0, 59) ?: 0
                if (m == 0 && (alarmText.contains("yarim") || alarmText.contains("yarm"))) {
                    m = 30
                }
                return done("ALARM($h:$m)", sys.setAlarm(h, m))
            }
            return done("ALARM", "Shepim, budilnikni soat nechaga qo'yishni ayting. Masalan, soat 7 ga budilnik qo'y.")
        }

        if (FuzzyMatcher.matchesAnyWord(text, listOf("ovoz"))) {
            return when {
                text.contains("ko'tar") || text.contains("kotar") || text.contains("baland") || text.contains("oshir") || text.contains("ko'pay") || text.contains("qo'sh") ->
                    done("VOL_UP", sys.adjustVolume("up"))
                text.contains("pasayt") || text.contains("kamayt") || text.contains("past") || text.contains("sekin") ->
                    done("VOL_DOWN", sys.adjustVolume("down"))
                text.contains("o'chir") || text.contains("ochir") || text.contains("yop") || text.contains("jim") || text.contains("bez") ->
                    done("VOL_MUTE", sys.adjustVolume("mute"))
                else -> done("VOL", "Shepim, ovozni ko'taraymi yoki pasaytiraymi?")
            }
        }

        if (FuzzyMatcher.matchesAnyWord(text, listOf("internet"))) {
            return done("INTERNET", sys.openInternetPanel())
        }
        if (FuzzyMatcher.matchesAnyWord(text, listOf("wifi"))) {
            return done("WIFI", sys.openWifiPanel())
        }

        val closeAllVerbs = listOf("yop", "o'chir", "ochir", "tozala", "chiq")
        if ((text.contains("hamma") || text.contains("barcha") || text.contains("vse")) && closeAllVerbs.any { text.contains(it) }) {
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

        if (FuzzyMatcher.matchesAnyWord(text, listOf("orqaga"))) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
            acc.goBack()
            return done("BACK", "Orqaga qaytildi, shepim.")
        }

        // 8.5. Ilovani BUTUNLAY o'chirish (masalan: "yutubni butunlay o'chir" / "butunlay yop" / STT "butunlay yoq")
        val forceCloseModifiers = listOf("butunlay", "to'liq", "toliq", "umuman", "majburiy", "oxirigacha", "polnostyu", "batamom")
        val forceCloseVerbs = listOf("yop", "o'chir", "ochir", "yoq", "yo'q", "to'xtat", "toxtat", "chiq", "tugat")
        if (forceCloseModifiers.any { text.contains(it) } && forceCloseVerbs.any { text.contains(it) }) {
            val acc = JarvisAccessibilityService.instance
                ?: return done("NEED_ACCESSIBILITY", "Shepim, ilovani butunlay o'chirish uchun Ruxsatlar bo'limidan Maxsus imkoniyatlarni yoqing.")
            val targetApp = apps.findApp(text)
            val pkgToKill: String
            val labelToKill: String
            if (targetApp != null) {
                pkgToKill = targetApp.packageName
                labelToKill = targetApp.label
            } else {
                val fg = JarvisAccessibilityService.currentForegroundPackage
                if (fg.isBlank() || fg == context.packageName) {
                    return done("FORCE_CLOSE_NO_APP", "Shepim, qaysi ilovani butunlay o'chirishni ayting. Masalan: YouTube ni butunlay o'chir.")
                }
                pkgToKill = fg
                labelToKill = apps.getInstalledApps().firstOrNull { it.packageName == fg }?.label ?: "Joriy ilova"
            }
            acc.forceStopApp(pkgToKill, labelToKill) { _, msg ->
                JarvisAsyncSpeaker.speak(msg, "FORCE_STOP")
            }
            return done("FORCE_CLOSE($labelToKill)", "Xo'p shepim, $labelToKill ni butunlay o'chiryapman.")
        }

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

        val explicitOpenRx = Regex("""\b(?:och|kir|ishga tushir|tushir|boshla|ko'rsat|korsat)""")
        val softOpen = listOf("yoq", "yo'q")

        if (explicitOpenRx.containsMatchIn(text)) {
            val (ok, msg) = apps.openApp(text)
            return done(if (ok) "OPEN_APP" else "APP_NOT_FOUND", msg, true)
        }

        if (softOpen.any { text.contains(it) }) {
            if (apps.findApp(text) != null) {
                val (ok, msg) = apps.openApp(text)
                return done(if (ok) "OPEN_APP" else "APP_NOT_FOUND", msg, true)
            }
        }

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
            "Shepim, bu buyruqni keyingi bosqichda (Gemini AI) ulaymiz. Hozircha Telegram, WhatsApp, YouTube, qo'ng'iroq, kontakt, SMS yoki ilovalarni sinab ko'ring.",
            false
        )
    }
}
