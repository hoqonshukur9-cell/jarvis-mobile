import datetime
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parent
APP_MAIN = ROOT / "app" / "src" / "main"
JAVA_BASE = APP_MAIN / "java" / "uz" / "hoqonshukur" / "jarvis"
BACKUP_DIR = ROOT / "_backups" / f"v1.6.1_{datetime.datetime.now().strftime('%Y%m%d_%H%M%S')}"


def backup_file(path: pathlib.Path):
    if path.exists():
        rel = path.relative_to(ROOT)
        dst = BACKUP_DIR / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, dst)


def write_file(path: pathlib.Path, content: str):
    backup_file(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content.strip() + "\n", encoding="utf-8")
    print(f"[OK] Yangilandi: {path.relative_to(ROOT)}")


def patch_exact(path: pathlib.Path, replacements: list[tuple[str, str]]):
    if not path.exists():
        raise FileNotFoundError(f"Fayl topilmadi: {path}")
    text = path.read_text(encoding="utf-8")
    backup_file(path)
    for old, new in replacements:
        if old not in text:
            raise RuntimeError(f"{path.name} ichida kutilgan blok topilmadi:\n{old[:160]}")
        text = text.replace(old, new, 1)
    path.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {path.relative_to(ROOT)}")


def patch_voice_engine():
    ve_path = JAVA_BASE / "core" / "VoiceEngine.kt"
    patch_exact(
        ve_path,
        [
            (
                'import java.util.concurrent.atomic.AtomicLong',
                'import java.util.concurrent.atomic.AtomicBoolean\nimport java.util.concurrent.atomic.AtomicLong',
            ),
            (
                '    private val speakSeq = AtomicLong(0L)',
                '    private val speakSeq = AtomicLong(0L)\n    private val listenSeq = AtomicLong(0L)',
            ),
            (
                '    fun startListening(\n'
                '        onStart: () -> Unit,\n'
                '        onResult: (List<String>) -> Unit,\n'
                '        onError: (String) -> Unit\n'
                '    ) {\n'
                '        if (!SpeechRecognizer.isRecognitionAvailable(context)) {\n'
                '            onError("Telefonda Google ovoz tanish xizmati topilmadi.")\n'
                '            return\n'
                '        }\n\n'
                '        stopSpeaking()\n'
                '        recognizer?.destroy()\n'
                '        recognizer = SpeechRecognizer.createSpeechRecognizer(context)\n'
                '        recognizer?.setRecognitionListener(object : RecognitionListener {\n'
                '            override fun onReadyForSpeech(params: Bundle?) = onStart()\n'
                '            override fun onBeginningOfSpeech() {}\n'
                '            override fun onRmsChanged(rmsdB: Float) {}\n'
                '            override fun onBufferReceived(buffer: ByteArray?) {}\n'
                '            override fun onEndOfSpeech() {}\n\n'
                '            override fun onError(error: Int) {\n'
                '                val msg = when (error) {\n'
                '                    SpeechRecognizer.ERROR_NO_MATCH -> "Ovoz aniq eshitilmadi, qayta ayting."\n'
                '                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hech narsa aytilmadi."\n'
                '                    SpeechRecognizer.ERROR_AUDIO -> "Mikrofon xatosi."\n'
                '                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon ruxsati berilmagan."\n'
                '                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->\n'
                '                        "Google ovoz tanish uchun internet kerak (yoki oflayn til paketini yuklang)."\n'
                '                    else -> "Ovoz xatosi (kod: $error)"\n'
                '                }\n'
                '                onError(msg)\n'
                '            }\n\n'
                '            override fun onResults(results: Bundle?) {\n'
                '                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)\n'
                '                    ?.map { it.trim() }\n'
                '                    ?.filter { it.isNotEmpty() }\n'
                '                    .orEmpty()\n'
                '                if (list.isNotEmpty()) {\n'
                '                    onResult(list)\n'
                '                } else {\n'
                '                    onError("Matn aniqlanmadi.")\n'
                '                }\n'
                '            }\n\n'
                '            override fun onPartialResults(partialResults: Bundle?) {}\n'
                '            override fun onEvent(eventType: Int, params: Bundle?) {}\n'
                '        })\n\n'
                '        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")\n'
                '            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)\n'
                '        }\n'
                '        recognizer?.startListening(intent)\n'
                '    }',
                '    private fun cleanupRecognizer() {\n'
                '        try {\n'
                '            recognizer?.setRecognitionListener(null)\n'
                '            recognizer?.cancel()\n'
                '            recognizer?.destroy()\n'
                '        } catch (_: Exception) {\n'
                '        }\n'
                '        recognizer = null\n'
                '    }\n\n'
                '    fun startListening(\n'
                '        onStart: () -> Unit,\n'
                '        onResult: (List<String>) -> Unit,\n'
                '        onError: (String) -> Unit\n'
                '    ) {\n'
                '        if (!SpeechRecognizer.isRecognitionAvailable(context)) {\n'
                '            onError("Telefonda Google ovoz tanish xizmati topilmadi.")\n'
                '            return\n'
                '        }\n\n'
                '        val sessionId = listenSeq.incrementAndGet()\n'
                '        val delivered = AtomicBoolean(false)\n\n'
                '        stopSpeaking()\n'
                '        cleanupRecognizer()\n'
                '        val rec = SpeechRecognizer.createSpeechRecognizer(context)\n'
                '        recognizer = rec\n'
                '        rec.setRecognitionListener(object : RecognitionListener {\n'
                '            override fun onReadyForSpeech(params: Bundle?) {\n'
                '                if (listenSeq.get() == sessionId && !delivered.get()) onStart()\n'
                '            }\n'
                '            override fun onBeginningOfSpeech() {}\n'
                '            override fun onRmsChanged(rmsdB: Float) {}\n'
                '            override fun onBufferReceived(buffer: ByteArray?) {}\n'
                '            override fun onEndOfSpeech() {}\n\n'
                '            override fun onError(error: Int) {\n'
                '                if (listenSeq.get() != sessionId || !delivered.compareAndSet(false, true)) return\n'
                '                mainHandler.post { cleanupRecognizer() }\n'
                '                val msg = when (error) {\n'
                '                    SpeechRecognizer.ERROR_NO_MATCH -> "Ovoz aniq eshitilmadi, qayta ayting."\n'
                '                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hech narsa aytilmadi."\n'
                '                    SpeechRecognizer.ERROR_AUDIO -> "Mikrofon xatosi."\n'
                '                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon ruxsati berilmagan."\n'
                '                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->\n'
                '                        "Google ovoz tanish uchun internet kerak (yoki oflayn til paketini yuklang)."\n'
                '                    else -> "Ovoz xatosi (kod: $error)"\n'
                '                }\n'
                '                onError(msg)\n'
                '            }\n\n'
                '            override fun onResults(results: Bundle?) {\n'
                '                // Samsung One UI da dublikat ghost ("dim"/"ildi") callbacklarni bloklash\n'
                '                if (listenSeq.get() != sessionId || !delivered.compareAndSet(false, true)) return\n'
                '                mainHandler.post { cleanupRecognizer() }\n'
                '                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)\n'
                '                    ?.map { it.trim() }\n'
                '                    ?.filter { it.isNotEmpty() }\n'
                '                    .orEmpty()\n'
                '                if (list.isNotEmpty()) {\n'
                '                    onResult(list)\n'
                '                } else {\n'
                '                    onError("Matn aniqlanmadi.")\n'
                '                }\n'
                '            }\n\n'
                '            override fun onPartialResults(partialResults: Bundle?) {}\n'
                '            override fun onEvent(eventType: Int, params: Bundle?) {}\n'
                '        })\n\n'
                '        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")\n'
                '            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")\n'
                '            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1700L)\n'
                '            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)\n'
                '        }\n'
                '        rec.startListening(intent)\n'
                '    }',
            ),
        ],
    )


def update_communication_controller():
    comm_path = JAVA_BASE / "core" / "CommunicationController.kt"
    code = 'package uz.hoqonshukur.jarvis.core\n\nimport android.Manifest\nimport android.content.ClipData\nimport android.content.ClipboardManager\nimport android.content.ContentProviderOperation\nimport android.content.Context\nimport android.content.Intent\nimport android.content.pm.PackageManager\nimport android.net.Uri\nimport android.os.Build\nimport android.provider.ContactsContract\nimport android.telephony.SmsManager\nimport androidx.core.content.ContextCompat\nimport uz.hoqonshukur.jarvis.service.JarvisAccessibilityService\n\ndata class ContactMatch(\n    val name: String,\n    val phone: String\n)\n\nsealed class PhoneParseResult {\n    data class Valid(val phone: String) : PhoneParseResult()\n    data class Incomplete(val digits: String) : PhoneParseResult()\n    object None : PhoneParseResult()\n}\n\nsealed class PendingCommAction(val createdAtMs: Long = System.currentTimeMillis()) {\n    data class AwaitSmsBody(val targetName: String, val phone: String) : PendingCommAction()\n    data class ConfirmSmsSend(val targetName: String, val phone: String, val body: String) : PendingCommAction()\n    data class AwaitDictation(val dummy: Boolean = true) : PendingCommAction()\n}\n\nobject CommSessionState {\n    @Volatile\n    var pending: PendingCommAction? = null\n\n    fun getActive(): PendingCommAction? {\n        val cur = pending ?: return null\n        if (System.currentTimeMillis() - cur.createdAtMs > 90_000L) {\n            pending = null\n            return null\n        }\n        return cur\n    }\n\n    fun clear() {\n        pending = null\n    }\n}\n\nclass CommunicationController(private val context: Context) {\n\n    private val uzMobilePrefixes = setOf(\n        "90", "91", "93", "94", "95", "97", "98", "99",\n        "88", "77", "55", "50", "33", "20", "71", "74"\n    )\n\n    private val uzNumberWords = mapOf(\n        "nol" to 0, "нол" to 0, "ноль" to 0,\n        "bir" to 1, "бир" to 1,\n        "ikki" to 2, "икки" to 2,\n        "uch" to 3, "уч" to 3,\n        "to\'rt" to 4, "tort" to 4, "турт" to 4, "тўрт" to 4,\n        "besh" to 5, "беш" to 5,\n        "olti" to 6, "олти" to 6,\n        "yetti" to 7, "етти" to 7,\n        "sakkiz" to 8, "саккиз" to 8,\n        "to\'qqiz" to 9, "toqqiz" to 9, "туккиз" to 9, "тўққиз" to 9,\n        "o\'n" to 10, "on" to 10, "ун" to 10, "ўн" to 10,\n        "yigirma" to 20, "йигирма" to 20,\n        "o\'ttiz" to 30, "ottiz" to 30, "уттиз" to 30, "ўттиз" to 30,\n        "qirq" to 40, "кирк" to 40, "қирқ" to 40,\n        "ellik" to 50, "эллик" to 50,\n        "oltmish" to 60, "олтмиш" to 60,\n        "yetmish" to 70, "етмиш" to 70,\n        "sakson" to 80, "саксон" to 80,\n        "to\'qson" to 90, "toqson" to 90, "туксон" to 90, "тўқсон" to 90,\n        "yuz" to 100, "юз" to 100\n    )\n\n    fun hasPerm(perm: String): Boolean {\n        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED\n    }\n\n    fun formatUzbekPhone(raw: String): String? {\n        val trimmed = raw.trim()\n        if (Regex("""^\\*[\\d\\*#]+#$""").matches(trimmed)) return trimmed\n        val digits = trimmed.filter { it.isDigit() }\n        if (digits.isEmpty()) return null\n        if (digits.length in 3..5) return digits\n\n        return when {\n            digits.length == 9 -> "+998$digits"\n            digits.length == 10 && (digits.startsWith("8") || digits.startsWith("0")) ->\n                "+998${digits.substring(1)}"\n            digits.length == 12 && digits.startsWith("998") -> "+$digits"\n            digits.length == 13 && digits.startsWith("0998") -> "+${digits.substring(1)}"\n            trimmed.startsWith("+") && digits.length in 10..15 -> "+$digits"\n            digits.length in 10..15 -> "+$digits"\n            else -> null\n        }\n    }\n\n    fun prettyPhone(phone: String): String {\n        val d = phone.filter { it.isDigit() }\n        if (d.length == 12 && d.startsWith("998")) {\n            return "+998 ${d.substring(3, 5)} ${d.substring(5, 8)} ${d.substring(8, 10)} ${d.substring(10, 12)}"\n        }\n        return phone\n    }\n\n    fun extractPhoneFromText(rawText: String): String? {\n        return when (val r = parsePhoneFromText(rawText)) {\n            is PhoneParseResult.Valid -> r.phone\n            else -> null\n        }\n    }\n\n    fun parsePhoneFromText(rawText: String): PhoneParseResult {\n        val norm = rawText\n            .replace("\\u02BB", "\'")\n            .replace("\\u02BC", "\'")\n            .replace("’", "\'")\n            .replace("‘", "\'")\n            .replace("`", "\'")\n\n        // 1. USSD tekshiruvi (*100#)\n        Regex("""\\*[\\d\\*#]+#""").find(norm)?.let { return PhoneParseResult.Valid(it.value) }\n\n        // 2. O\'zbekcha so\'z-raqamlarni raqamga o\'tkazish (masalan: to\'qson uchlik -> 93lik)\n        val converted = replaceUzbekNumberWords(norm)\n\n        // 3. Matndan barcha raqam tokenlarini va ularga yopishgan "lik/li" belgisini ajratish\n        val hasPlusPrefix = Regex("""\\+\\s*\\d""").containsMatchIn(converted)\n        val tokenRegex = Regex("""(\\+?)(\\d+)(lik|li|ga|ka|qa|ni|di|dan)?\\b""", RegexOption.IGNORE_CASE)\n        val rawTokens = mutableListOf<Pair<String, Boolean>>()\n        val words = converted.split(Regex("""\\s+""")).filter { it.isNotEmpty() }\n\n        for (idx in words.indices) {\n            val w = words[idx].trim(\',\', \'.\', \'!\', \'?\', \';\', \':\')\n            val m = tokenRegex.find(w) ?: continue\n            val digits = m.groupValues[2]\n            val suffix = m.groupValues[3].lowercase()\n            val nextWord = if (idx + 1 < words.size) words[idx + 1].lowercase().trim(\',\', \'.\', \'!\', \'?\') else ""\n            val hasLik = suffix == "lik" || suffix == "li" || nextWord == "lik" || nextWord == "li"\n            rawTokens.add(Pair(digits, hasLik))\n        }\n\n        if (rawTokens.isEmpty()) {\n            return PhoneParseResult.None\n        }\n\n        // 4. Google STT o\'zbekcha son xatolarini aqlli tuzatish:\n        //    903lik -> 93, 200 44 -> 244, 200 40 4 -> 244, 90 3 -> 93, 902 -> 92\n        val repaired = repairUzbekSttTokens(rawTokens)\n        val hadLikAnywhere = rawTokens.any { it.second }\n\n        // 5. To\'liq raqamni formatlash\n        val withPlus = if (hasPlusPrefix) "+$repaired" else repaired\n        val formatted = formatUzbekPhone(withPlus)\n        if (formatted != null) {\n            // Qisqa 3-4 xonali xizmat raqamlari faqat aniq xizmat kodi bo\'lsa (101, 102, 103, 104, 1050)\n            if (formatted.length in 3..5 && !Regex("""^(10\\d|10\\d\\d|11\\d\\d)$""").matches(formatted)) {\n                return PhoneParseResult.Incomplete(repaired)\n            }\n            return PhoneParseResult.Valid(formatted)\n        }\n\n        // 6. Chala (6-8 xonali) mobil raqam aniqlansa ogohlantirish\n        if (repaired.length in 6..8) {\n            val p2 = repaired.take(2)\n            if (hadLikAnywhere || p2 in uzMobilePrefixes) {\n                return PhoneParseResult.Incomplete(repaired)\n            }\n        }\n        if (repaired.length > 9 && repaired.length != 12) {\n            return PhoneParseResult.Incomplete(repaired)\n        }\n\n        return PhoneParseResult.None\n    }\n\n    private fun repairUzbekSttTokens(rawTokens: List<Pair<String, Boolean>>): String {\n        val tokens = mutableListOf<String>()\n        for ((d, hasLik) in rawTokens) {\n            // 0-qoida: "903lik" / "903 lik" / "909lik" / "808lik" -> har doim 2 xonali operator kodi!\n            val m = Regex("""^([2-9])0([1-9])$""").matchEntire(d)\n            if (hasLik && m != null) {\n                tokens.add(m.groupValues[1] + m.groupValues[2])\n            } else {\n                tokens.add(d)\n            }\n        }\n\n        fun totalLen(): Int = tokens.sumOf { it.length }\n        fun targetLen(): Int {\n            val joined = tokens.joinToString("")\n            return if (joined.startsWith("998") && joined.length >= 12) 12 else 9\n        }\n\n        // Agar raqam allaqachon aniq 9 (yoki 12) xonali bo\'lsa, tegmaymiz (masalan: 93 200 55 66)\n        if (totalLen() == targetLen()) {\n            return tokens.joinToString("")\n        }\n\n        // 1-qadam: Yopishgan yuzliklar: 20044 -> 244, 2005 -> 205\n        if (totalLen() > targetLen()) {\n            for (i in tokens.indices) {\n                val t = tokens[i]\n                val m5 = Regex("""^([1-9])00([1-9]\\d)$""").matchEntire(t)\n                val m4 = Regex("""^([1-9])00([1-9])$""").matchEntire(t)\n                if (m5 != null && totalLen() - 2 >= targetLen()) {\n                    tokens[i] = m5.groupValues[1] + m5.groupValues[2]\n                } else if (m4 != null && totalLen() - 1 >= targetLen()) {\n                    tokens[i] = m4.groupValues[1] + "0" + m4.groupValues[2]\n                }\n            }\n        }\n\n        // 2-qadam: Ajralgan yuzlik + o\'nlik + birlik: "200" "40" "4" -> "244"\n        var i = 0\n        while (i + 2 < tokens.size && totalLen() > targetLen()) {\n            val a = tokens[i]\n            val b = tokens[i + 1]\n            val c = tokens[i + 2]\n            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]0$""").matches(b) && Regex("""^[1-9]$""").matches(c)) {\n                tokens[i] = "${a[0]}${b[0]}$c"\n                tokens.removeAt(i + 2)\n                tokens.removeAt(i + 1)\n            } else {\n                i++\n            }\n        }\n\n        // 3-qadam: Ajralgan yuzlik + 2 xonali son: "200" "44" -> "244"\n        i = 0\n        while (i + 1 < tokens.size && totalLen() > targetLen()) {\n            val a = tokens[i]\n            val b = tokens[i + 1]\n            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]\\d$""").matches(b)) {\n                tokens[i] = "${a[0]}$b"\n                tokens.removeAt(i + 1)\n            } else {\n                i++\n            }\n        }\n\n        // 4-qadam: Ajralgan o\'nlik + birlik: "90" "3" -> "93", "90" "2" -> "92"\n        i = 0\n        while (i + 1 < tokens.size && totalLen() > targetLen()) {\n            val a = tokens[i]\n            val b = tokens[i + 1]\n            if (Regex("""^[2-9]0$""").matches(a) && Regex("""^[1-9]$""").matches(b)) {\n                tokens[i] = "${a[0]}$b"\n                tokens.removeAt(i + 1)\n            } else {\n                i++\n            }\n        }\n\n        // 5-qadam: Yopishgan o\'nlik+birlik: "903" -> "93", "902" -> "92"\n        if (totalLen() > targetLen()) {\n            for (idx in tokens.indices) {\n                if (totalLen() <= targetLen()) break\n                val m = Regex("""^([2-9])0([1-9])$""").matchEntire(tokens[idx])\n                if (m != null) {\n                    tokens[idx] = m.groupValues[1] + m.groupValues[2]\n                }\n            }\n        }\n\n        // 6-qadam: Ajralgan yuzlik + 1 xonali son: "200" "5" -> "205"\n        i = 0\n        while (i + 1 < tokens.size && totalLen() > targetLen()) {\n            val a = tokens[i]\n            val b = tokens[i + 1]\n            if (Regex("""^[1-9]00$""").matches(a) && Regex("""^[1-9]$""").matches(b)) {\n                tokens[i] = "${a[0]}0$b"\n                tokens.removeAt(i + 1)\n            } else {\n                i++\n            }\n        }\n\n        return tokens.joinToString("")\n    }\n\n    private fun lookupNumberWord(token: String): Pair<Int?, String> {\n        val clean = token.trim(\',\', \'.\', \'!\', \'?\')\n        uzNumberWords[clean]?.let { return Pair(it, "") }\n        val suffixes = listOf("lik", "li", "ga", "ka", "qa", "ni", "di", "dan")\n        for (suf in suffixes) {\n            if (clean.length > suf.length + 1 && clean.endsWith(suf)) {\n                val base = clean.removeSuffix(suf)\n                uzNumberWords[base]?.let { return Pair(it, if (suf == "lik" || suf == "li") "lik" else "") }\n            }\n        }\n        return Pair(null, "")\n    }\n\n    private fun replaceUzbekNumberWords(input: String): String {\n        val tokens = input.lowercase().split(Regex("""\\s+""")).filter { it.isNotEmpty() }\n        val out = mutableListOf<String>()\n        var i = 0\n        while (i < tokens.size) {\n            val (v, _) = lookupNumberWord(tokens[i])\n            if (v == null) {\n                out.add(tokens[i])\n                i++\n                continue\n            }\n            val seq = mutableListOf<Int>()\n            var trailingLik = ""\n            while (i < tokens.size) {\n                val (num, suf) = lookupNumberWord(tokens[i])\n                if (num == null) break\n                seq.add(num)\n                if (suf.isNotEmpty()) trailingLik = suf\n                i++\n                if (suf.isNotEmpty()) break\n            }\n            out.add(parseSpokenNumberSequence(seq) + trailingLik)\n        }\n        return out.joinToString(" ")\n    }\n\n    private fun parseSpokenNumberSequence(nums: List<Int>): String {\n        val sb = StringBuilder()\n        var acc = -1\n        for (n in nums) {\n            when {\n                n == 0 -> {\n                    if (acc >= 0) {\n                        sb.append(acc)\n                        acc = -1\n                    }\n                    sb.append("0")\n                }\n                n == 100 -> {\n                    acc = if (acc in 1..9) acc * 100 else {\n                        if (acc >= 0) sb.append(acc)\n                        100\n                    }\n                }\n                n in 10..90 && n % 10 == 0 -> {\n                    if (acc >= 100 && acc % 100 == 0) {\n                        acc += n\n                    } else {\n                        if (acc >= 0) sb.append(acc)\n                        acc = n\n                    }\n                }\n                n in 1..9 -> {\n                    if (acc >= 10 && acc % 10 == 0) {\n                        acc += n\n                    } else {\n                        if (acc >= 0) sb.append(acc)\n                        acc = n\n                    }\n                }\n            }\n        }\n        if (acc >= 0) sb.append(acc)\n        return sb.toString()\n    }\n\n    private fun cyrillicToLatin(src: String): String {\n        val map = mapOf(\n            \'а\' to "a", \'б\' to "b", \'в\' to "v", \'г\' to "g", \'ғ\' to "g\'", \'д\' to "d",\n            \'е\' to "e", \'ё\' to "yo", \'ж\' to "j", \'з\' to "z", \'и\' to "i", \'й\' to "y",\n            \'к\' to "k", \'қ\' to "q", \'л\' to "l", \'м\' to "m", \'н\' to "n", \'о\' to "o",\n            \'п\' to "p", \'р\' to "r", \'с\' to "s", \'т\' to "t", \'у\' to "u", \'ў\' to "o\'",\n            \'ф\' to "f", \'х\' to "x", \'ҳ\' to "h", \'ц\' to "s", \'ч\' to "ch", \'ш\' to "sh",\n            \'щ\' to "sh", \'ъ\' to "", \'ы\' to "i", \'ь\' to "", \'э\' to "e", \'ю\' to "yu", \'я\' to "ya"\n        )\n        val sb = StringBuilder()\n        for (ch in src.lowercase()) {\n            sb.append(map[ch] ?: ch)\n        }\n        return sb.toString()\n    }\n\n    private fun normalizeNameForSearch(raw: String): String {\n        return FuzzyMatcher.normalizeInput(cyrillicToLatin(raw))\n            .replace("\'", "")\n            .trim()\n    }\n\n    fun getAllContacts(): List<ContactMatch> {\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) return emptyList()\n        val list = mutableListOf<ContactMatch>()\n        val seen = mutableSetOf<String>()\n        val projection = arrayOf(\n            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,\n            ContactsContract.CommonDataKinds.Phone.NUMBER\n        )\n        try {\n            context.contentResolver.query(\n                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,\n                projection,\n                null,\n                null,\n                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"\n            )?.use { cursor ->\n                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)\n                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)\n                while (cursor.moveToNext()) {\n                    val name = cursor.getString(nameIdx)?.trim().orEmpty()\n                    val num = cursor.getString(numIdx)?.trim().orEmpty()\n                    if (name.isNotEmpty() && num.isNotEmpty()) {\n                        val fmt = formatUzbekPhone(num) ?: num\n                        val key = "${name.lowercase()}|$fmt"\n                        if (seen.add(key)) {\n                            list.add(ContactMatch(name, fmt))\n                        }\n                    }\n                }\n            }\n        } catch (_: Exception) {\n        }\n        return list\n    }\n\n    fun findContact(rawQuery: String): ContactMatch? {\n        val cleaned = cleanContactQuery(rawQuery)\n        if (cleaned.isBlank()) return null\n\n        val contacts = getAllContacts()\n        if (contacts.isEmpty()) return null\n\n        val qNorm = normalizeNameForSearch(cleaned)\n        val qTokens = qNorm.split(" ").filter { it.isNotEmpty() }.map { FuzzyMatcher.stripSuffix(it) }\n\n        contacts.firstOrNull { normalizeNameForSearch(it.name) == qNorm }?.let { return it }\n\n        contacts.firstOrNull { c ->\n            val cn = normalizeNameForSearch(c.name)\n            cn.contains(qNorm) || (qNorm.length >= 3 && qNorm.contains(cn) && cn.length >= 3)\n        }?.let { return it }\n\n        var best: ContactMatch? = null\n        var bestScore = Int.MIN_VALUE\n\n        for (c in contacts) {\n            val cWords = normalizeNameForSearch(c.name).split(" ").filter { it.isNotEmpty() }\n            var score = 0\n            for (qt in qTokens) {\n                if (qt.length < 2) continue\n                for (cw in cWords) {\n                    when {\n                        cw == qt -> score += 100\n                        cw.startsWith(qt) && qt.length >= 3 -> score += 80\n                        qt.startsWith(cw) && cw.length >= 3 -> score += 70\n                        FuzzyMatcher.isSimilar(qt, cw) -> score += 55 - FuzzyMatcher.levenshtein(qt, cw) * 10\n                    }\n                }\n            }\n            if (score > bestScore && score >= 40) {\n                bestScore = score\n                best = c\n            }\n        }\n        return best\n    }\n\n    private fun cleanContactQuery(raw: String): String {\n        var q = FuzzyMatcher.normalizeInput(raw)\n        val removePhrases = listOf(\n            "qo\'ng\'iroq qilib ber", "qongiroq qilib ber", "qo\'ng\'iroq qil", "qongiroq qil",\n            "telefon qilib ber", "telefon qil", "tel qilib ber", "tel qil",\n            "zvonok qil", "pozvoni", "chaqirib ber", "chaqir", "terib ber", "ter",\n            "sms yuborib ber", "sms yubor", "sms jo\'nat", "sms jonat", "sms yozib ber", "sms yoz",\n            "xabar yubor", "xabar jo\'nat", "xabar jonat", "xabar yoz",\n            "habar yubor", "habar yoz", "soobsheniye yoz",\n            "raqamini ayt", "raqami nima", "raqami qaysi", "raqamini top", "raqamini ber",\n            "nomerini ayt", "nomeri nima", "nomerini top", "nomeri qaysi",\n            "telefon raqami", "kontaktini top", "kontaktni top",\n            "jarvis", "iroda", "shepim", "mening", "meni", "iltimos"\n        )\n        for (p in removePhrases) {\n            q = q.replace(p, " ")\n        }\n        val stop = setOf("ga", "ka", "qa", "ni", "di", "ning", "sms", "xabar", "habar", "raqam", "nomer", "telefon", "tel", "qil", "qilib", "ber", "yoz", "yubor", "ayt", "top", "nima")\n        val tokens = q.split(Regex("""\\s+"""))\n            .map { it.trim() }\n            .filter { it.isNotEmpty() && it !in stop }\n            .map { FuzzyMatcher.stripSuffix(it) }\n            .filter { it.isNotEmpty() && it !in stop }\n        return tokens.joinToString(" ").trim()\n    }\n\n    fun makeCall(rawCommand: String): Pair<String, String> {\n        when (val parsed = parsePhoneFromText(rawCommand)) {\n            is PhoneParseResult.Valid -> return placeCall(parsed.phone, prettyPhone(parsed.phone))\n            is PhoneParseResult.Incomplete -> {\n                return Pair(\n                    "PHONE_INCOMPLETE",\n                    "Shepim, raqam to\'liq eshitilmadi (${parsed.digits.length} ta raqam: ${parsed.digits}). 9 ta raqamni to\'liq ayting."\n                )\n            }\n            PhoneParseResult.None -> {}\n        }\n\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlardan qidirish uchun Ruxsatlar bo\'limidan Kontaktlar ruxsatini bering.")\n        }\n\n        val contact = findContact(rawCommand)\n            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bu nomdagi kontakt topilmadi. Ismni aniqroq yoki telefon raqamini ayting.")\n\n        return placeCall(contact.phone, contact.name)\n    }\n\n    private fun placeCall(phone: String, displayName: String): Pair<String, String> {\n        return try {\n            val canDirectCall = hasPerm(Manifest.permission.CALL_PHONE)\n            val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL\n            val intent = Intent(action, Uri.parse("tel:${Uri.encode(phone)}")).apply {\n                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n            }\n            context.startActivity(intent)\n            if (canDirectCall) {\n                Pair("CALL($phone)", "Xo\'p bo\'ladi shepim, $displayName ga qo\'ng\'iroq qilinmoqda.")\n            } else {\n                Pair("DIAL($phone)", "Shepim, $displayName raqami terildi. To\'g\'ridan-to\'g\'ri qo\'ng\'iroq uchun Ruxsatlardan Telefon ruxsatini yoqing.")\n            }\n        } catch (e: Exception) {\n            Pair("CALL_ERR", "Shepim, qo\'ng\'iroq qilishda xatolik: ${e.message}")\n        }\n    }\n\n    fun lookupContact(rawCommand: String): Pair<String, String> {\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlarni ko\'rish uchun Kontaktlar ruxsatini bering.")\n        }\n        val contact = findContact(rawCommand)\n            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bunday kontakt telefoningizda topilmadi.")\n        val pretty = prettyPhone(contact.phone)\n        JarvisLogBus.post("[KONTAKT] ${contact.name} -> $pretty")\n        return Pair("CONTACT_INFO", "Shepim, ${contact.name} ning raqami: $pretty")\n    }\n\n    fun saveContact(rawCommand: String): Pair<String, String> {\n        val phone = when (val parsed = parsePhoneFromText(rawCommand)) {\n            is PhoneParseResult.Valid -> parsed.phone\n            is PhoneParseResult.Incomplete -> {\n                return Pair(\n                    "PHONE_INCOMPLETE",\n                    "Shepim, saqlash uchun raqam to\'liq eshitilmadi (${parsed.digits.length} ta raqam: ${parsed.digits}). 9 ta raqamni to\'liq ayting."\n                )\n            }\n            PhoneParseResult.None -> {\n                return Pair("SAVE_NO_PHONE", "Shepim, saqlash uchun telefon raqamini ayting. Masalan: 90 123 45 67 ni Azizbek deb saqla.")\n            }\n        }\n\n        // Ismni ajratish: barcha raqamlar, -lik/-ga qo\'shimchalari va saqlash so\'zlarini tozalash\n        val withoutNumbers = replaceUzbekNumberWords(rawCommand)\n            .replace(Regex("""\\+?\\d+(?:lik|li|ga|ka|qa|ni|di|dan)?\\b""", RegexOption.IGNORE_CASE), " ")\n            .replace(Regex("""\\+?\\d[\\d\\s\\-()]*"""), " ")\n\n        var nameRaw = FuzzyMatcher.normalizeInput(withoutNumbers)\n        val removePhrases = listOf(\n            "sahranit qilib ber", "saxranit qilib ber", "soxranit qilib ber", "sahranek qilib ber",\n            "sahranit qil", "saxranit qil", "soxranit qil", "sahranek qil", "сохранить qil",\n            "saqlab qo\'y", "saqlab qoy", "saqlab ber", "yozib qo\'y", "yozib qoy", "qo\'shib qo\'y", "qosh",\n            "kontaktimga", "kantaktimga", "kontaktlarga", "kantaktlarga", "kontaktga", "kantaktga",\n            "kontaktni", "kantaktni", "kontaktini", "yangi kontakt",\n            "raqamini", "raqamni", "raqamdi", "raqami", "nomerini", "nomerni", "nomerdi", "nomeri",\n            "deb saqla", "qilib saqla", "sifatida saqla", "qilib ber", "kiritib qo\'y", "kirit",\n            "sahranit", "saxranit", "soxranit", "sahranek", "saxranek", "soxranek", "сохранить", "сохранит",\n            "saqla", "jarvis", "iroda", "shepim"\n        )\n        for (p in removePhrases) {\n            nameRaw = nameRaw.replace(p, " ")\n        }\n        val stopWords = setOf(\n            "deb", "qilib", "qil", "ber", "kontakt", "kantakt", "raqam", "nomer",\n            "bu", "shu", "ni", "ga", "ka", "qa", "lik", "li", "mening", "meni", "iltimos", "telefon", "tel"\n        )\n        val contactName = nameRaw\n            .split(Regex("""\\s+"""))\n            .map { it.trim() }\n            .filter { tk ->\n                tk.length >= 2 &&\n                    tk !in stopWords &&\n                    !FuzzyMatcher.isSimilar(tk, "sahranit") &&\n                    !FuzzyMatcher.isSimilar(tk, "kontakt") &&\n                    !FuzzyMatcher.isSimilar(tk, "saqla")\n            }\n            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }\n            .trim()\n\n        if (contactName.isBlank()) {\n            return Pair("SAVE_NO_NAME", "Shepim, raqamni qanday ism bilan saqlashni ham ayting. Masalan: 90 123 45 67 ni Murod deb saqla.")\n        }\n\n        val pretty = prettyPhone(phone)\n        if (hasPerm(Manifest.permission.WRITE_CONTACTS)) {\n            return try {\n                val ops = ArrayList<ContentProviderOperation>()\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)\n                        .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)\n                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)\n                        .build()\n                )\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)\n                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)\n                        .withValue(\n                            ContactsContract.Data.MIMETYPE,\n                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE\n                        )\n                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contactName)\n                        .build()\n                )\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)\n                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)\n                        .withValue(\n                            ContactsContract.Data.MIMETYPE,\n                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE\n                        )\n                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)\n                        .withValue(\n                            ContactsContract.CommonDataKinds.Phone.TYPE,\n                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE\n                        )\n                        .build()\n                )\n                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)\n                JarvisLogBus.post("[KONTAKT] Saqlandi: $contactName ($pretty)")\n                Pair("SAVE_CONTACT", "Xo\'p bo\'ladi shepim, $contactName ($pretty) kontaktlarga saqlandi.")\n            } catch (e: Exception) {\n                Pair("SAVE_ERR", "Kontaktni saqlashda xatolik: ${e.message}")\n            }\n        } else {\n            return try {\n                val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {\n                    type = ContactsContract.RawContacts.CONTENT_TYPE\n                    putExtra(ContactsContract.Intents.Insert.NAME, contactName)\n                    putExtra(ContactsContract.Intents.Insert.PHONE, phone)\n                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n                }\n                context.startActivity(intent)\n                Pair("SAVE_CONTACT_UI", "Shepim, $contactName ($pretty) uchun kontakt oynasi ochildi. Saqlash tugmasini bosing.")\n            } catch (e: Exception) {\n                Pair("SAVE_ERR", "Kontakt oynasini ochib bo\'lmadi: ${e.message}")\n            }\n        }\n    }\n\n    fun startSmsCommand(rawCommand: String): Pair<String, String> {\n        val norm = rawCommand.trim()\n        val lower = FuzzyMatcher.normalizeInput(norm)\n\n        val splitRegex = Regex(\n            """(?:sms|смс|xabar|habar)\\s*(?:yozib ber|yoz|yuborib ber|yubor|jo\'natib ber|jo\'nat|jonat|tashla)\\s*(.*)""",\n            RegexOption.IGNORE_CASE\n        )\n        val match = splitRegex.find(lower)\n        val beforeTrigger = if (match != null) lower.substring(0, match.range.first).trim() else lower\n        var bodyText = match?.groupValues?.get(1)?.trim().orEmpty()\n        bodyText = bodyText.removePrefix("deb").removePrefix("matni").removePrefix(":").trim()\n\n        val phone = extractPhoneFromText(beforeTrigger) ?: extractPhoneFromText(norm)\n        var targetName = ""\n        var targetPhone = ""\n\n        if (phone != null) {\n            targetPhone = phone\n            targetName = prettyPhone(phone)\n        } else {\n            if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n                return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktga SMS yozish uchun Ruxsatlardan Kontaktlar ruxsatini bering.")\n            }\n            val contact = findContact(beforeTrigger.ifBlank { lower })\n                ?: return Pair("SMS_NO_TARGET", "Shepim, kimga SMS yuborishni ayting. Masalan: Azizbekka SMS yoz salom qalaysan.")\n            targetName = contact.name\n            targetPhone = contact.phone\n        }\n\n        if (bodyText.isBlank()) {\n            CommSessionState.pending = PendingCommAction.AwaitSmsBody(targetName, targetPhone)\n            return Pair(\n                "SMS_WAIT_BODY",\n                "Xo\'p shepim, $targetName ga nima deb SMS yozay? Matnni ayting."\n            )\n        }\n\n        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(targetName, targetPhone, bodyText)\n        return Pair(\n            "SMS_CONFIRM",\n            "Shepim, $targetName ga \\"$bodyText\\" deb SMS yuboraymi? Ha yoki yo\'q deng."\n        )\n    }\n\n    fun handlePendingIfAny(rawInput: String): Pair<String, String>? {\n        val pending = CommSessionState.getActive() ?: return null\n        val norm = FuzzyMatcher.normalizeInput(rawInput)\n\n        val cancelWords = listOf("bekor", "otmena", "to\'xta", "toxta", "kerak emas", "kerakmas", "yuborma")\n        if (cancelWords.any { norm.contains(it) }) {\n            CommSessionState.clear()\n            return Pair("CANCELLED", "Xo\'p bo\'ladi shepim, bekor qilindi.")\n        }\n\n        return when (pending) {\n            is PendingCommAction.AwaitSmsBody -> {\n                val body = rawInput.trim()\n                if (body.isBlank()) {\n                    Pair("SMS_WAIT_BODY", "Matn eshitilmadi shepim, SMS matnini qayta ayting.")\n                } else {\n                    CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, body)\n                    Pair(\n                        "SMS_CONFIRM",\n                        "Shepim, ${pending.targetName} ga \\"$body\\" deb SMS yuboraymi? Ha yoki yo\'q deng."\n                    )\n                }\n            }\n            is PendingCommAction.ConfirmSmsSend -> {\n                val yesWords = listOf("ha", "xa", "yubor", "jo\'nat", "jonat", "bo\'ldi", "boldi", "tasdiq", "ok", "mayli", "yaxshi", "да")\n                val noWords = listOf("yo\'q", "yoq", "нет", "bekor", "kerakmas")\n                when {\n                    noWords.any { norm == it || norm.contains(it) } -> {\n                        CommSessionState.clear()\n                        Pair("SMS_CANCEL", "Xo\'p shepim, SMS yuborilmadi.")\n                    }\n                    yesWords.any { norm == it || norm.contains(it) } -> {\n                        CommSessionState.clear()\n                        sendSmsNow(pending.phone, pending.targetName, pending.body)\n                    }\n                    else -> {\n                        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, rawInput.trim())\n                        Pair(\n                            "SMS_CONFIRM",\n                            "Yangi matn: \\"${rawInput.trim()}\\". ${pending.targetName} ga yuboraymi? Ha yoki yo\'q deng."\n                        )\n                    }\n                }\n            }\n            is PendingCommAction.AwaitDictation -> {\n                CommSessionState.clear()\n                performDictation(rawInput.trim())\n            }\n        }\n    }\n\n    private fun sendSmsNow(phone: String, targetName: String, body: String): Pair<String, String> {\n        return try {\n            if (hasPerm(Manifest.permission.SEND_SMS)) {\n                val smsManager: SmsManager = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {\n                    context.getSystemService(SmsManager::class.java)\n                } else {\n                    @Suppress("DEPRECATION")\n                    SmsManager.getDefault()\n                }) ?: run {\n                    @Suppress("DEPRECATION")\n                    SmsManager.getDefault()\n                }\n                val parts = smsManager.divideMessage(body)\n                if (parts.size > 1) {\n                    smsManager.sendMultipartTextMessage(phone, null, parts, null, null)\n                } else {\n                    smsManager.sendTextMessage(phone, null, body, null, null)\n                }\n                JarvisLogBus.post("[SMS] Yuborildi -> $targetName ($phone): $body")\n                Pair("SMS_SENT", "Xo\'p bo\'ladi shepim, $targetName ga SMS yuborildi.")\n            } else {\n                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}")).apply {\n                    putExtra("sms_body", body)\n                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n                }\n                context.startActivity(intent)\n                Pair("SMS_DRAFT", "Shepim, $targetName uchun SMS oynasi matn bilan ochildi. To\'g\'ridan-to\'g\'ri yuborish uchun SMS ruxsatini yoqing.")\n            }\n        } catch (e: Exception) {\n            Pair("SMS_ERR", "Shepim, SMS yuborishda xatolik: ${e.message}")\n        }\n    }\n\n    fun handleDictationCommand(rawCommand: String): Pair<String, String> {\n        val cleaned = rawCommand.trim()\n            .replace(\n                Regex("""^(?:jarvis|iroda)?\\s*(?:diktovka|diktatsiya|matn yoz|yozib ol|buferga ol)(?:\\s+boshla|\\s+qil)?\\s*[:,\\-]?\\s*""", RegexOption.IGNORE_CASE),\n                ""\n            ).trim()\n\n        if (cleaned.isBlank()) {\n            CommSessionState.pending = PendingCommAction.AwaitDictation()\n            return Pair("DICT_WAIT", "Tayyorman shepim, yozib olishim kerak bo\'lgan matnni ayting.")\n        }\n        return performDictation(cleaned)\n    }\n\n    private fun performDictation(text: String): Pair<String, String> {\n        return try {\n            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager\n            cb.setPrimaryClip(ClipData.newPlainText("JARVIS Diktovka", text))\n            val pasted = JarvisAccessibilityService.instance?.pasteTextIntoFocusedField(text) == true\n            JarvisLogBus.post("[DIKTOVKA] \\"$text\\" (joylandi=$pasted)")\n            if (pasted) {\n                Pair("DICT_PASTED", "Xo\'p bo\'ladi shepim, matn maydonga yozildi.")\n            } else {\n                Pair("DICT_COPIED", "Xo\'p bo\'ladi shepim, matn buferga nusxalandi.")\n            }\n        } catch (e: Exception) {\n            Pair("DICT_ERR", "Diktovka xatosi: ${e.message}")\n        }\n    }\n}\n'
    write_file(comm_path, code)

def patch_offline_fast_brain():
    brain_path = JAVA_BASE / "core" / "OfflineFastBrain.kt"
    patch_exact(
        brain_path,
        [
            (
                '    fun processBest(candidates: List<String>): Pair<String, BrainResult> {\n'
                '        if (candidates.isEmpty()) {\n'
                '            return Pair("", process(""))\n'
                '        }\n'
                '        val firstRes = process(candidates.first())\n'
                '        if (firstRes.handled) return Pair(candidates.first(), firstRes)\n\n'
                '        for (alt in candidates.drop(1)) {\n'
                '            val altRes = process(alt)\n'
                '            if (altRes.handled) return Pair(alt, altRes)\n'
                '        }\n'
                '        return Pair(candidates.first(), firstRes)\n'
                '    }',
                '    fun processBest(candidates: List<String>): Pair<String, BrainResult> {\n'
                '        if (candidates.isEmpty()) {\n'
                '            return Pair("", process(""))\n'
                '        }\n'
                '        val retryableTags = setOf("PHONE_INCOMPLETE", "SAVE_NO_PHONE", "CONTACT_NOT_FOUND", "APP_NOT_FOUND")\n'
                '        val firstRes = process(candidates.first())\n'
                '        if (firstRes.handled && firstRes.actionTag !in retryableTags) {\n'
                '            return Pair(candidates.first(), firstRes)\n'
                '        }\n\n'
                '        var fallback: Pair<String, BrainResult> = Pair(candidates.first(), firstRes)\n'
                '        for (alt in candidates.drop(1)) {\n'
                '            val altRes = process(alt)\n'
                '            if (altRes.handled && altRes.actionTag !in retryableTags) {\n'
                '                return Pair(alt, altRes)\n'
                '            }\n'
                '            if (altRes.handled && !fallback.second.handled) {\n'
                '                fallback = Pair(alt, altRes)\n'
                '            }\n'
                '        }\n'
                '        return fallback\n'
                '    }',
            ),
            (
                '        // 3.5. Ovozli aloqa: Kontakt saqlash, SMS, Diktovka, Raqam qidirish, Qo\'ng\'iroq\n'
                '        val isSaveContact = (text.contains("saqla") || text.contains("yozib qo\'y") || text.contains("yozib qoy") || text.contains("yangi kontakt")) &&\n'
                '            (text.contains("kontakt") || text.contains("raqam") || text.contains("nomer") || text.contains("deb") || comm.extractPhoneFromText(rawInput) != null)\n'
                '        if (isSaveContact) {\n'
                '            val (tag, reply) = comm.saveContact(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val isSmsSend = (text.contains("sms") || text.contains("смс") || text.contains("xabar") || text.contains("habar")) &&\n'
                '            (text.contains("yoz") || text.contains("yubor") || text.contains("jo\'nat") || text.contains("jonat") || text.contains("tashla"))\n'
                '        if (isSmsSend) {\n'
                '            val (tag, reply) = comm.startSmsCommand(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val isDictation = text.startsWith("diktovka") || text.contains("diktovka") || text.contains("diktatsiya") ||\n'
                '            text.startsWith("matn yoz") || text.startsWith("yozib ol") || text.contains("buferga ol")\n'
                '        if (isDictation) {\n'
                '            val (tag, reply) = comm.handleDictationCommand(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val isContactLookup = (text.contains("raqami") || text.contains("raqamini") || text.contains("nomeri") || text.contains("nomerini")) &&\n'
                '            (text.contains("nima") || text.contains("ayt") || text.contains("top") || text.contains("qaysi") || text.contains("ber"))\n'
                '        if (isContactLookup) {\n'
                '            val (tag, reply) = comm.lookupContact(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }',
                '        // 3.5. Ovozli aloqa: Kontakt saqlash, SMS, Diktovka, Raqam qidirish, Qo\'ng\'iroq\n'
                '        val hasSaveVerb = text.contains("saqla") || text.contains("sahran") || text.contains("saxran") || text.contains("soxran") ||\n'
                '            text.contains("сохран") || text.contains("yozib qo\'y") || text.contains("yozib qoy") || text.contains("yangi kontakt") ||\n'
                '            text.contains("qo\'sh") || text.contains("qosh") || text.contains("kirit") ||\n'
                '            FuzzyMatcher.matchesAnyWord(text, listOf("sahranit", "saqla", "saxranit", "soxranit"))\n'
                '        val hasSaveContext = text.contains("kontakt") || text.contains("kantakt") || text.contains("raqam") ||\n'
                '            text.contains("nomer") || text.contains("deb") || comm.parsePhoneFromText(rawInput) != PhoneParseResult.None\n'
                '        val isSaveContact = (hasSaveVerb && hasSaveContext) ||\n'
                '            ((text.contains("kontaktimga") || text.contains("kantaktimga") || text.contains("kontaktga")) &&\n'
                '                (comm.parsePhoneFromText(rawInput) != PhoneParseResult.None || text.contains("deb")))\n'
                '        if (isSaveContact) {\n'
                '            val (tag, reply) = comm.saveContact(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val isSmsSend = (text.contains("sms") || text.contains("смс") || text.contains("xabar") || text.contains("habar")) &&\n'
                '            (text.contains("yoz") || text.contains("yubor") || text.contains("jo\'nat") || text.contains("jonat") || text.contains("tashla"))\n'
                '        if (isSmsSend) {\n'
                '            val (tag, reply) = comm.startSmsCommand(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val isDictation = text.startsWith("diktovka") || text.contains("diktovka") || text.contains("diktatsiya") ||\n'
                '            text.startsWith("matn yoz") || text.startsWith("yozib ol") || text.contains("buferga ol")\n'
                '        if (isDictation) {\n'
                '            val (tag, reply) = comm.handleDictationCommand(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        val hasPhoneInSpeech = comm.parsePhoneFromText(rawInput) != PhoneParseResult.None\n'
                '        val isContactLookup = !hasPhoneInSpeech &&\n'
                '            (text.contains("raqami") || text.contains("raqamini") || text.contains("nomeri") || text.contains("nomerini")) &&\n'
                '            (text.contains("nima") || text.contains("ayt") || text.contains("top") || text.contains("qaysi") ||\n'
                '                text.contains("raqamini ber") || text.contains("nomerini ber"))\n'
                '        if (isContactLookup) {\n'
                '            val (tag, reply) = comm.lookupContact(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }',
            ),
        ],
    )


def patch_versions():
    main_path = JAVA_BASE / "MainActivity.kt"
    patch_exact(
        main_path,
        [
            (
                'appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.6 PRO tayyor.")',
                'appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.6.1 PRO tayyor.")',
            ),
            (
                'text = "Muallif: Hoqon Shukur  •  v1.6 PRO (Aloqa • SMS • Ovoz)"',
                'text = "Muallif: Hoqon Shukur  •  v1.6.1 PRO (Aloqa • SMS • Ovoz)"',
            ),
        ],
    )
    hud_path = JAVA_BASE / "service" / "JarvisHudService.kt"
    patch_exact(
        hud_path,
        [
            (
                '.setContentTitle("J.A.R.V.I.S. v1.6 faol (Muallif: Hoqon Shukur)")',
                '.setContentTitle("J.A.R.V.I.S. v1.6.1 faol (Muallif: Hoqon Shukur)")',
            ),
        ],
    )


def main():
    print("=== J.A.R.V.I.S. Mobile v1.6.1 Hotfix Patch ===")
    print(f"Zaxira papkasi: {BACKUP_DIR.relative_to(ROOT)}")
    patch_voice_engine()
    update_communication_controller()
    patch_offline_fast_brain()
    patch_versions()
    print("\n[TAYYOR] v1.6.1 muvaffaqiyatli qo'llandi! (keystore va signing o'zgarmadi)")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"\n[XATO] {exc}", file=sys.stderr)
        sys.exit(1)
