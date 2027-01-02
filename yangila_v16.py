import datetime
import pathlib
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parent
APP_MAIN = ROOT / "app" / "src" / "main"
JAVA_BASE = APP_MAIN / "java" / "uz" / "hoqonshukur" / "jarvis"
BACKUP_DIR = ROOT / "_backups" / f"v1.6_{datetime.datetime.now().strftime('%Y%m%d_%H%M%S')}"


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
            raise RuntimeError(f"{path.name} ichida kutilgan blok topilmadi:\n{old[:140]}")
        text = text.replace(old, new, 1)
    path.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {path.relative_to(ROOT)}")


def patch_manifest():
    manifest = APP_MAIN / "AndroidManifest.xml"
    text = manifest.read_text(encoding="utf-8")
    perms_to_add = [
        '    <uses-permission android:name="android.permission.CALL_PHONE" />',
        '    <uses-permission android:name="android.permission.READ_CONTACTS" />',
        '    <uses-permission android:name="android.permission.WRITE_CONTACTS" />',
        '    <uses-permission android:name="android.permission.SEND_SMS" />',
    ]
    missing = [p for p in perms_to_add if p.strip() not in text]
    anchor = '    <uses-permission android:name="com.android.alarm.permission.SET_ALARM" />'
    if missing:
        patch_exact(manifest, [(anchor, anchor + "\n" + "\n".join(missing))])
    else:
        print("[SKIP] AndroidManifest.xml ruxsatlari allaqachon bor.")

    text = manifest.read_text(encoding="utf-8")
    feature_tag = '    <uses-feature android:name="android.hardware.telephony" android:required="false" />'
    if "android.hardware.telephony" not in text:
        patch_exact(manifest, [("<queries>", feature_tag + "\n\n    <queries>")])


def patch_jarvis_prefs():
    prefs = JAVA_BASE / "core" / "JarvisPrefs.kt"
    patch_exact(
        prefs,
        [
            (
                'class JarvisPrefs(context: Context) {',
                'class JarvisPrefs(context: Context) {\n'
                '    companion object {\n'
                '        const val DEFAULT_TTS_SERVER_URL = "https://jarvis-tts-bjpk.onrender.com"\n'
                '    }\n',
            ),
            (
                '    var ttsServerUrl: String\n'
                '        get() = prefs.getString("tts_server_url", "")?.trim()?.trimEnd(\'/\') ?: ""',
                '    var ttsServerUrl: String\n'
                '        get() {\n'
                '            val saved = prefs.getString("tts_server_url", "")?.trim()?.trimEnd(\'/\').orEmpty()\n'
                '            return if (saved.isBlank()) DEFAULT_TTS_SERVER_URL else saved\n'
                '        }',
            ),
        ],
    )


def patch_edge_tts_client():
    client_path = JAVA_BASE / "core" / "EdgeTtsClient.kt"
    patch_exact(
        client_path,
        [
            (
                '    private val ioExecutor = Executors.newSingleThreadExecutor()\n',
                '    private val ioExecutor = Executors.newSingleThreadExecutor()\n'
                '    private val prewarmExecutor = Executors.newSingleThreadExecutor()\n',
            ),
            (
                '    private val httpClient = OkHttpClient.Builder()\n'
                '        .connectTimeout(12, TimeUnit.SECONDS)\n'
                '        .readTimeout(20, TimeUnit.SECONDS)\n'
                '        .writeTimeout(10, TimeUnit.SECONDS)\n'
                '        .build()',
                '    private val httpClient = OkHttpClient.Builder()\n'
                '        .connectTimeout(15, TimeUnit.SECONDS)\n'
                '        .readTimeout(25, TimeUnit.SECONDS)\n'
                '        .writeTimeout(10, TimeUnit.SECONDS)\n'
                '        .build()\n\n'
                '    private val prewarmClient = OkHttpClient.Builder()\n'
                '        .connectTimeout(35, TimeUnit.SECONDS)\n'
                '        .readTimeout(40, TimeUnit.SECONDS)\n'
                '        .writeTimeout(10, TimeUnit.SECONDS)\n'
                '        .build()\n\n'
                '    @Volatile\n'
                '    private var lastPrewarmAtMs = 0L',
            ),
            (
                '    fun prewarm() {\n'
                '        val baseUrl = prefs.ttsServerUrl\n'
                '        if (baseUrl.isBlank()) return\n'
                '        ioExecutor.execute {\n'
                '            try {\n'
                '                val req = Request.Builder().url("$baseUrl/health").get().build()\n'
                '                httpClient.newCall(req).execute().use { _ -> }\n'
                '            } catch (_: Exception) {\n'
                '            }\n'
                '        }\n'
                '    }',
                '    fun prewarm(force: Boolean = false) {\n'
                '        val baseUrl = prefs.ttsServerUrl\n'
                '        if (baseUrl.isBlank()) return\n'
                '        val now = System.currentTimeMillis()\n'
                '        if (!force && now - lastPrewarmAtMs < 240_000L) return\n'
                '        lastPrewarmAtMs = now\n'
                '        prewarmExecutor.execute {\n'
                '            val t0 = System.currentTimeMillis()\n'
                '            try {\n'
                '                val req = Request.Builder().url("$baseUrl/health").get().build()\n'
                '                prewarmClient.newCall(req).execute().use { resp ->\n'
                '                    val ms = System.currentTimeMillis() - t0\n'
                '                    if (resp.isSuccessful) {\n'
                '                        JarvisLogBus.post("[OVOZ] Render server uyg\'oq (${ms}ms)")\n'
                '                    } else {\n'
                '                        JarvisLogBus.post("[OVOZ] Render /health HTTP ${resp.code}")\n'
                '                    }\n'
                '                }\n'
                '            } catch (e: Exception) {\n'
                '                lastPrewarmAtMs = 0L\n'
                '                JarvisLogBus.post("[OVOZ] Render uyg\'otish kutmoqda: ${e.message}")\n'
                '            }\n'
                '        }\n'
                '    }',
            ),
        ],
    )


def patch_voice_engine():
    ve_path = JAVA_BASE / "core" / "VoiceEngine.kt"
    patch_exact(
        ve_path,
        [
            (
                '    fun prewarmServer() {\n'
                '        if (isNetworkAvailable()) {\n'
                '            edgeTts.prewarm()\n'
                '        }\n'
                '    }',
                '    fun prewarmServer(force: Boolean = false) {\n'
                '        if (isNetworkAvailable()) {\n'
                '            edgeTts.prewarm(force)\n'
                '        }\n'
                '    }',
            )
        ],
    )


def patch_uzbek_normalizer():
    norm_path = JAVA_BASE / "core" / "UzbekTextNormalizer.kt"
    phone_helper = """
    private fun readDigitGroup(group: String): String {
        val clean = group.filter { it.isDigit() }
        if (clean.isEmpty()) return ""
        val leadingZeros = clean.takeWhile { it == '0' }.length
        if (leadingZeros == clean.length) {
            return List(leadingZeros) { "nol" }.joinToString(" ")
        }
        val prefix = if (leadingZeros > 0) List(leadingZeros) { "nol" }.joinToString(" ") + " " else ""
        val rest = clean.drop(leadingZeros).toLongOrNull() ?: 0L
        return (prefix + numberToUzbek(rest)).trim()
    }

    private fun readPhoneNumber(rawPhone: String): String {
        val digits = rawPhone.filter { it.isDigit() }
        if (digits.length == 12 && digits.startsWith("998")) {
            val op = digits.substring(3, 5)
            val p1 = digits.substring(5, 8)
            val p2 = digits.substring(8, 10)
            val p3 = digits.substring(10, 12)
            return "plyus to\\u02BBqqiz yuz to\\u02BBqson sakkiz, ${readDigitGroup(op)}, ${readDigitGroup(p1)}, ${readDigitGroup(p2)}, ${readDigitGroup(p3)}"
        }
        if (digits.length == 9) {
            val op = digits.substring(0, 2)
            val p1 = digits.substring(2, 5)
            val p2 = digits.substring(5, 7)
            val p3 = digits.substring(7, 9)
            return "${readDigitGroup(op)}, ${readDigitGroup(p1)}, ${readDigitGroup(p2)}, ${readDigitGroup(p3)}"
        }
        return digits.map { ch -> numberToUzbek((ch - '0').toLong()) }.joinToString(" ")
    }
"""
    patch_exact(
        norm_path,
        [
            (
                '        // Soat formati: 13:18 -> oʻn uch oʻn sakkiz, 07:05 -> yetti nol besh, 07:00 -> yetti',
                '        // Telefon raqami formati: +998 90 123 45 67 -> guruhlab o\'qish\n'
                '        s = Regex("""\\+998[\\s\\-]?\\d{2}[\\s\\-]?\\d{3}[\\s\\-]?\\d{2}[\\s\\-]?\\d{2}""").replace(s) { m ->\n'
                '            readPhoneNumber(m.value)\n'
                '        }\n\n'
                '        // Soat formati: 13:18 -> oʻn uch oʻn sakkiz, 07:05 -> yetti nol besh, 07:00 -> yetti',
            ),
            (
                '    fun normalizeUzbekLetters(input: String): String {',
                '    ' + phone_helper.strip() + "\n\n    fun normalizeUzbekLetters(input: String): String {",
            ),
        ],
    )


def patch_accessibility_service():
    acc_path = JAVA_BASE / "service" / "JarvisAccessibilityService.kt"
    patch_exact(
        acc_path,
        [
            (
                'import android.os.Build',
                'import android.os.Build\nimport android.os.Bundle',
            ),
            (
                '    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)',
                '    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)\n\n'
                '    fun pasteTextIntoFocusedField(text: String): Boolean {\n'
                '        return try {\n'
                '            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false\n'
                '            if (!focused.isEditable) return false\n'
                '            val existing = focused.text?.toString().orEmpty()\n'
                '            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focused.hintText?.toString().orEmpty() else ""\n'
                '            val base = if (existing.isNotBlank() && existing != hint) "$existing " else ""\n'
                '            val args = Bundle().apply {\n'
                '                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, base + text)\n'
                '            }\n'
                '            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {\n'
                '                true\n'
                '            } else {\n'
                '                focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)\n'
                '            }\n'
                '        } catch (_: Exception) {\n'
                '            false\n'
                '        }\n'
                '    }',
            ),
        ],
    )


def create_communication_controller():
    comm_path = JAVA_BASE / "core" / "CommunicationController.kt"
    code = 'package uz.hoqonshukur.jarvis.core\n\nimport android.Manifest\nimport android.content.ClipData\nimport android.content.ClipboardManager\nimport android.content.ContentProviderOperation\nimport android.content.Context\nimport android.content.Intent\nimport android.content.pm.PackageManager\nimport android.net.Uri\nimport android.os.Build\nimport android.provider.ContactsContract\nimport android.telephony.SmsManager\nimport androidx.core.content.ContextCompat\nimport uz.hoqonshukur.jarvis.service.JarvisAccessibilityService\n\ndata class ContactMatch(\n    val name: String,\n    val phone: String\n)\n\nsealed class PendingCommAction(val createdAtMs: Long = System.currentTimeMillis()) {\n    data class AwaitSmsBody(val targetName: String, val phone: String) : PendingCommAction()\n    data class ConfirmSmsSend(val targetName: String, val phone: String, val body: String) : PendingCommAction()\n    data class AwaitDictation(val dummy: Boolean = true) : PendingCommAction()\n}\n\nobject CommSessionState {\n    @Volatile\n    var pending: PendingCommAction? = null\n\n    fun getActive(): PendingCommAction? {\n        val cur = pending ?: return null\n        if (System.currentTimeMillis() - cur.createdAtMs > 90_000L) {\n            pending = null\n            return null\n        }\n        return cur\n    }\n\n    fun clear() {\n        pending = null\n    }\n}\n\nclass CommunicationController(private val context: Context) {\n\n    private val uzNumberWords = mapOf(\n        "nol" to 0, "нол" to 0, "ноль" to 0,\n        "bir" to 1, "бир" to 1,\n        "ikki" to 2, "икки" to 2,\n        "uch" to 3, "уч" to 3,\n        "to\'rt" to 4, "tort" to 4, "турт" to 4, "тўрт" to 4,\n        "besh" to 5, "беш" to 5,\n        "olti" to 6, "олти" to 6,\n        "yetti" to 7, "етти" to 7,\n        "sakkiz" to 8, "саккиз" to 8,\n        "to\'qqiz" to 9, "toqqiz" to 9, "туккиз" to 9, "тўққиз" to 9,\n        "o\'n" to 10, "on" to 10, "ун" to 10, "ўн" to 10,\n        "yigirma" to 20, "йигирма" to 20,\n        "o\'ttiz" to 30, "ottiz" to 30, "уттиз" to 30, "ўттиз" to 30,\n        "qirq" to 40, "кирк" to 40, "қирқ" to 40,\n        "ellik" to 50, "эллик" to 50,\n        "oltmish" to 60, "олтмиш" to 60,\n        "yetmish" to 70, "етмиш" to 70,\n        "sakson" to 80, "саксон" to 80,\n        "to\'qson" to 90, "toqson" to 90, "туксон" to 90, "тўқсон" to 90,\n        "yuz" to 100, "юз" to 100\n    )\n\n    fun hasPerm(perm: String): Boolean {\n        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED\n    }\n\n    fun formatUzbekPhone(raw: String): String? {\n        val trimmed = raw.trim()\n        if (Regex("""^\\*[\\d\\*#]+#$""").matches(trimmed)) return trimmed\n        val digits = trimmed.filter { it.isDigit() }\n        if (digits.isEmpty()) return null\n        if (digits.length in 3..5) return digits\n\n        return when {\n            digits.length == 9 -> "+998$digits"\n            digits.length == 10 && (digits.startsWith("8") || digits.startsWith("0")) ->\n                "+998${digits.substring(1)}"\n            digits.length == 12 && digits.startsWith("998") -> "+$digits"\n            digits.length == 13 && digits.startsWith("0998") -> "+${digits.substring(1)}"\n            digits.length in 7..15 -> {\n                if (trimmed.startsWith("+")) "+$digits" else digits\n            }\n            else -> null\n        }\n    }\n\n    fun prettyPhone(phone: String): String {\n        val d = phone.filter { it.isDigit() }\n        if (d.length == 12 && d.startsWith("998")) {\n            return "+998 ${d.substring(3, 5)} ${d.substring(5, 8)} ${d.substring(8, 10)} ${d.substring(10, 12)}"\n        }\n        return phone\n    }\n\n    fun extractPhoneFromText(rawText: String): String? {\n        val norm = rawText\n            .replace("\\u02BB", "\'")\n            .replace("\\u02BC", "\'")\n            .replace("’", "\'")\n            .replace("‘", "\'")\n            .replace("`", "\'")\n\n        Regex("""\\*[\\d\\*#]+#""").find(norm)?.let { return it.value }\n\n        val converted = replaceUzbekNumberWords(norm)\n\n        val candidateRegex = Regex("""\\+?\\d[\\d\\s\\-()]{6,18}\\d""")\n        for (m in candidateRegex.findAll(converted)) {\n            val formatted = formatUzbekPhone(m.value)\n            if (formatted != null) return formatted\n        }\n\n        Regex("""\\b(10[0-9]|10[0-9]{2}|11[0-9]{2})\\b""").find(converted)?.let {\n            return it.value\n        }\n\n        val allDigits = converted.filter { it.isDigit() }\n        if (allDigits.length == 9 || (allDigits.length == 12 && allDigits.startsWith("998")) ||\n            (allDigits.length == 10 && (allDigits.startsWith("8") || allDigits.startsWith("0")))\n        ) {\n            return formatUzbekPhone(allDigits)\n        }\n        return null\n    }\n\n    private fun replaceUzbekNumberWords(input: String): String {\n        val tokens = input.lowercase().split(Regex("""\\s+""")).filter { it.isNotEmpty() }\n        val out = mutableListOf<String>()\n        var i = 0\n        while (i < tokens.size) {\n            val clean = tokens[i].trim(\',\', \'.\', \'!\', \'?\')\n            val v = uzNumberWords[clean]\n            if (v == null) {\n                out.add(tokens[i])\n                i++\n                continue\n            }\n            val seq = mutableListOf<Int>()\n            while (i < tokens.size) {\n                val tk = tokens[i].trim(\',\', \'.\', \'!\', \'?\')\n                val num = uzNumberWords[tk] ?: break\n                seq.add(num)\n                i++\n            }\n            out.add(parseSpokenNumberSequence(seq))\n        }\n        return out.joinToString(" ")\n    }\n\n    private fun parseSpokenNumberSequence(nums: List<Int>): String {\n        val sb = StringBuilder()\n        var acc = -1\n        for (n in nums) {\n            when {\n                n == 0 -> {\n                    if (acc >= 0) {\n                        sb.append(acc)\n                        acc = -1\n                    }\n                    sb.append("0")\n                }\n                n == 100 -> {\n                    acc = if (acc in 1..9) acc * 100 else {\n                        if (acc >= 0) sb.append(acc)\n                        100\n                    }\n                }\n                n in 10..90 && n % 10 == 0 -> {\n                    if (acc >= 100 && acc % 100 == 0) {\n                        acc += n\n                    } else {\n                        if (acc >= 0) sb.append(acc)\n                        acc = n\n                    }\n                }\n                n in 1..9 -> {\n                    if (acc >= 10 && acc % 10 == 0) {\n                        acc += n\n                    } else {\n                        if (acc >= 0) sb.append(acc)\n                        acc = n\n                    }\n                }\n            }\n        }\n        if (acc >= 0) sb.append(acc)\n        return sb.toString()\n    }\n\n    private fun cyrillicToLatin(src: String): String {\n        val map = mapOf(\n            \'а\' to "a", \'б\' to "b", \'в\' to "v", \'г\' to "g", \'ғ\' to "g\'", \'д\' to "d",\n            \'е\' to "e", \'ё\' to "yo", \'ж\' to "j", \'з\' to "z", \'и\' to "i", \'й\' to "y",\n            \'к\' to "k", \'қ\' to "q", \'л\' to "l", \'м\' to "m", \'н\' to "n", \'о\' to "o",\n            \'п\' to "p", \'р\' to "r", \'с\' to "s", \'т\' to "t", \'у\' to "u", \'ў\' to "o\'",\n            \'ф\' to "f", \'х\' to "x", \'ҳ\' to "h", \'ц\' to "s", \'ч\' to "ch", \'ш\' to "sh",\n            \'щ\' to "sh", \'ъ\' to "", \'ы\' to "i", \'ь\' to "", \'э\' to "e", \'ю\' to "yu", \'я\' to "ya"\n        )\n        val sb = StringBuilder()\n        for (ch in src.lowercase()) {\n            sb.append(map[ch] ?: ch)\n        }\n        return sb.toString()\n    }\n\n    private fun normalizeNameForSearch(raw: String): String {\n        return FuzzyMatcher.normalizeInput(cyrillicToLatin(raw))\n            .replace("\'", "")\n            .trim()\n    }\n\n    fun getAllContacts(): List<ContactMatch> {\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) return emptyList()\n        val list = mutableListOf<ContactMatch>()\n        val seen = mutableSetOf<String>()\n        val projection = arrayOf(\n            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,\n            ContactsContract.CommonDataKinds.Phone.NUMBER\n        )\n        try {\n            context.contentResolver.query(\n                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,\n                projection,\n                null,\n                null,\n                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC"\n            )?.use { cursor ->\n                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)\n                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)\n                while (cursor.moveToNext()) {\n                    val name = cursor.getString(nameIdx)?.trim().orEmpty()\n                    val num = cursor.getString(numIdx)?.trim().orEmpty()\n                    if (name.isNotEmpty() && num.isNotEmpty()) {\n                        val fmt = formatUzbekPhone(num) ?: num\n                        val key = "${name.lowercase()}|$fmt"\n                        if (seen.add(key)) {\n                            list.add(ContactMatch(name, fmt))\n                        }\n                    }\n                }\n            }\n        } catch (_: Exception) {\n        }\n        return list\n    }\n\n    fun findContact(rawQuery: String): ContactMatch? {\n        val cleaned = cleanContactQuery(rawQuery)\n        if (cleaned.isBlank()) return null\n\n        val contacts = getAllContacts()\n        if (contacts.isEmpty()) return null\n\n        val qNorm = normalizeNameForSearch(cleaned)\n        val qTokens = qNorm.split(" ").filter { it.isNotEmpty() }.map { FuzzyMatcher.stripSuffix(it) }\n\n        contacts.firstOrNull { normalizeNameForSearch(it.name) == qNorm }?.let { return it }\n\n        contacts.firstOrNull { c ->\n            val cn = normalizeNameForSearch(c.name)\n            cn.contains(qNorm) || (qNorm.length >= 3 && qNorm.contains(cn) && cn.length >= 3)\n        }?.let { return it }\n\n        var best: ContactMatch? = null\n        var bestScore = Int.MIN_VALUE\n\n        for (c in contacts) {\n            val cWords = normalizeNameForSearch(c.name).split(" ").filter { it.isNotEmpty() }\n            var score = 0\n            for (qt in qTokens) {\n                if (qt.length < 2) continue\n                for (cw in cWords) {\n                    when {\n                        cw == qt -> score += 100\n                        cw.startsWith(qt) && qt.length >= 3 -> score += 80\n                        qt.startsWith(cw) && cw.length >= 3 -> score += 70\n                        FuzzyMatcher.isSimilar(qt, cw) -> score += 55 - FuzzyMatcher.levenshtein(qt, cw) * 10\n                    }\n                }\n            }\n            if (score > bestScore && score >= 40) {\n                bestScore = score\n                best = c\n            }\n        }\n        return best\n    }\n\n    private fun cleanContactQuery(raw: String): String {\n        var q = FuzzyMatcher.normalizeInput(raw)\n        val removePhrases = listOf(\n            "qo\'ng\'iroq qilib ber", "qongiroq qilib ber", "qo\'ng\'iroq qil", "qongiroq qil",\n            "telefon qilib ber", "telefon qil", "tel qilib ber", "tel qil",\n            "zvonok qil", "pozvoni", "chaqirib ber", "chaqir", "terib ber", "ter",\n            "sms yuborib ber", "sms yubor", "sms jo\'nat", "sms jonat", "sms yozib ber", "sms yoz",\n            "xabar yubor", "xabar jo\'nat", "xabar jonat", "xabar yoz",\n            "habar yubor", "habar yoz", "soobsheniye yoz",\n            "raqamini ayt", "raqami nima", "raqami qaysi", "raqamini top", "raqamini ber",\n            "nomerini ayt", "nomeri nima", "nomerini top", "nomeri qaysi",\n            "telefon raqami", "kontaktini top", "kontaktni top",\n            "jarvis", "iroda", "shepim", "mening", "meni", "iltimos"\n        )\n        for (p in removePhrases) {\n            q = q.replace(p, " ")\n        }\n        val stop = setOf("ga", "ka", "qa", "ni", "di", "ning", "sms", "xabar", "habar", "raqam", "nomer", "telefon", "tel", "qil", "ber", "yoz", "yubor", "ayt", "top", "nima")\n        val tokens = q.split(Regex("""\\s+"""))\n            .map { it.trim() }\n            .filter { it.isNotEmpty() && it !in stop }\n            .map { FuzzyMatcher.stripSuffix(it) }\n            .filter { it.isNotEmpty() && it !in stop }\n        return tokens.joinToString(" ").trim()\n    }\n\n    fun makeCall(rawCommand: String): Pair<String, String> {\n        val phoneFromSpeech = extractPhoneFromText(rawCommand)\n        if (phoneFromSpeech != null) {\n            return placeCall(phoneFromSpeech, prettyPhone(phoneFromSpeech))\n        }\n\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlardan qidirish uchun Ruxsatlar bo\'limidan Kontaktlar ruxsatini bering.")\n        }\n\n        val contact = findContact(rawCommand)\n            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bu nomdagi kontakt topilmadi. Ismni aniqroq yoki telefon raqamini ayting.")\n\n        return placeCall(contact.phone, contact.name)\n    }\n\n    private fun placeCall(phone: String, displayName: String): Pair<String, String> {\n        return try {\n            val canDirectCall = hasPerm(Manifest.permission.CALL_PHONE)\n            val action = if (canDirectCall) Intent.ACTION_CALL else Intent.ACTION_DIAL\n            val intent = Intent(action, Uri.parse("tel:${Uri.encode(phone)}")).apply {\n                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n            }\n            context.startActivity(intent)\n            if (canDirectCall) {\n                Pair("CALL($phone)", "Xo\'p bo\'ladi shepim, $displayName ga qo\'ng\'iroq qilinmoqda.")\n            } else {\n                Pair("DIAL($phone)", "Shepim, $displayName raqami terildi. To\'g\'ridan-to\'g\'ri qo\'ng\'iroq uchun Ruxsatlardan Telefon ruxsatini yoqing.")\n            }\n        } catch (e: Exception) {\n            Pair("CALL_ERR", "Shepim, qo\'ng\'iroq qilishda xatolik: ${e.message}")\n        }\n    }\n\n    fun lookupContact(rawCommand: String): Pair<String, String> {\n        if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n            return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktlarni ko\'rish uchun Kontaktlar ruxsatini bering.")\n        }\n        val contact = findContact(rawCommand)\n            ?: return Pair("CONTACT_NOT_FOUND", "Shepim, bunday kontakt telefoningizda topilmadi.")\n        val pretty = prettyPhone(contact.phone)\n        JarvisLogBus.post("[KONTAKT] ${contact.name} -> $pretty")\n        return Pair("CONTACT_INFO", "Shepim, ${contact.name} ning raqami: $pretty")\n    }\n\n    fun saveContact(rawCommand: String): Pair<String, String> {\n        val phone = extractPhoneFromText(rawCommand)\n            ?: return Pair("SAVE_NO_PHONE", "Shepim, saqlash uchun telefon raqamini ayting. Masalan: 90 123 45 67 ni Azizbek deb saqla.")\n\n        val withoutNumbers = replaceUzbekNumberWords(rawCommand)\n            .replace(Regex("""\\+?\\d[\\d\\s\\-()]*"""), " ")\n        var nameRaw = FuzzyMatcher.normalizeInput(withoutNumbers)\n        val removeWords = listOf(\n            "kontaktga saqla", "kontaktni saqla", "kontakt saqla", "yangi kontakt",\n            "raqamni saqla", "raqam saqla", "nomerni saqla", "nomer saqla",\n            "deb saqla", "qilib saqla", "sifatida saqla", "saqlab qo\'y", "saqlab qoy", "saqla",\n            "qo\'shib qo\'y", "qosh", "yozib qo\'y", "yozib qoy", "deb", "kontakt", "raqam", "nomer",\n            "jarvis", "iroda", "shepim", "bu", "shu", "ni", "ga"\n        )\n        for (w in removeWords) {\n            nameRaw = nameRaw.replace(w, " ")\n        }\n        val contactName = nameRaw\n            .split(Regex("""\\s+"""))\n            .filter { it.length >= 2 }\n            .joinToString(" ") { it.replaceFirstChar { c -> c.uppercaseChar() } }\n            .trim()\n\n        if (contactName.isBlank()) {\n            return Pair("SAVE_NO_NAME", "Shepim, raqamni qanday ism bilan saqlashni ham ayting. Masalan: 90 123 45 67 ni Azizbek deb saqla.")\n        }\n\n        val pretty = prettyPhone(phone)\n        if (hasPerm(Manifest.permission.WRITE_CONTACTS)) {\n            return try {\n                val ops = ArrayList<ContentProviderOperation>()\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)\n                        .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)\n                        .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)\n                        .build()\n                )\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)\n                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)\n                        .withValue(\n                            ContactsContract.Data.MIMETYPE,\n                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE\n                        )\n                        .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, contactName)\n                        .build()\n                )\n                ops.add(\n                    ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)\n                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)\n                        .withValue(\n                            ContactsContract.Data.MIMETYPE,\n                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE\n                        )\n                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone)\n                        .withValue(\n                            ContactsContract.CommonDataKinds.Phone.TYPE,\n                            ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE\n                        )\n                        .build()\n                )\n                context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)\n                JarvisLogBus.post("[KONTAKT] Saqlandi: $contactName ($pretty)")\n                Pair("SAVE_CONTACT", "Xo\'p bo\'ladi shepim, $contactName ($pretty) kontaktlarga saqlandi.")\n            } catch (e: Exception) {\n                Pair("SAVE_ERR", "Kontaktni saqlashda xatolik: ${e.message}")\n            }\n        } else {\n            return try {\n                val intent = Intent(ContactsContract.Intents.Insert.ACTION).apply {\n                    type = ContactsContract.RawContacts.CONTENT_TYPE\n                    putExtra(ContactsContract.Intents.Insert.NAME, contactName)\n                    putExtra(ContactsContract.Intents.Insert.PHONE, phone)\n                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n                }\n                context.startActivity(intent)\n                Pair("SAVE_CONTACT_UI", "Shepim, $contactName ($pretty) uchun kontakt oynasi ochildi. Saqlash tugmasini bosing.")\n            } catch (e: Exception) {\n                Pair("SAVE_ERR", "Kontakt oynasini ochib bo\'lmadi: ${e.message}")\n            }\n        }\n    }\n\n    fun startSmsCommand(rawCommand: String): Pair<String, String> {\n        val norm = rawCommand.trim()\n        val lower = FuzzyMatcher.normalizeInput(norm)\n\n        val splitRegex = Regex(\n            """(?:sms|смс|xabar|habar)\\s*(?:yozib ber|yoz|yuborib ber|yubor|jo\'natib ber|jo\'nat|jonat|tashla)\\s*(.*)""",\n            RegexOption.IGNORE_CASE\n        )\n        val match = splitRegex.find(lower)\n        val beforeTrigger = if (match != null) lower.substring(0, match.range.first).trim() else lower\n        var bodyText = match?.groupValues?.get(1)?.trim().orEmpty()\n        bodyText = bodyText.removePrefix("deb").removePrefix("matni").removePrefix(":").trim()\n\n        val phone = extractPhoneFromText(beforeTrigger) ?: extractPhoneFromText(norm)\n        var targetName = ""\n        var targetPhone = ""\n\n        if (phone != null) {\n            targetPhone = phone\n            targetName = prettyPhone(phone)\n        } else {\n            if (!hasPerm(Manifest.permission.READ_CONTACTS)) {\n                return Pair("NEED_CONTACTS_PERM", "Shepim, kontaktga SMS yozish uchun Ruxsatlardan Kontaktlar ruxsatini bering.")\n            }\n            val contact = findContact(beforeTrigger.ifBlank { lower })\n                ?: return Pair("SMS_NO_TARGET", "Shepim, kimga SMS yuborishni ayting. Masalan: Azizbekka SMS yoz salom qalaysan.")\n            targetName = contact.name\n            targetPhone = contact.phone\n        }\n\n        if (bodyText.isBlank()) {\n            CommSessionState.pending = PendingCommAction.AwaitSmsBody(targetName, targetPhone)\n            return Pair(\n                "SMS_WAIT_BODY",\n                "Xo\'p shepim, $targetName ga nima deb SMS yozay? Matnni ayting."\n            )\n        }\n\n        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(targetName, targetPhone, bodyText)\n        return Pair(\n            "SMS_CONFIRM",\n            "Shepim, $targetName ga \\"$bodyText\\" deb SMS yuboraymi? Ha yoki yo\'q deng."\n        )\n    }\n\n    fun handlePendingIfAny(rawInput: String): Pair<String, String>? {\n        val pending = CommSessionState.getActive() ?: return null\n        val norm = FuzzyMatcher.normalizeInput(rawInput)\n\n        val cancelWords = listOf("bekor", "otmena", "to\'xta", "toxta", "kerak emas", "kerakmas", "yuborma")\n        if (cancelWords.any { norm.contains(it) }) {\n            CommSessionState.clear()\n            return Pair("CANCELLED", "Xo\'p bo\'ladi shepim, bekor qilindi.")\n        }\n\n        return when (pending) {\n            is PendingCommAction.AwaitSmsBody -> {\n                val body = rawInput.trim()\n                if (body.isBlank()) {\n                    Pair("SMS_WAIT_BODY", "Matn eshitilmadi shepim, SMS matnini qayta ayting.")\n                } else {\n                    CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, body)\n                    Pair(\n                        "SMS_CONFIRM",\n                        "Shepim, ${pending.targetName} ga \\"$body\\" deb SMS yuboraymi? Ha yoki yo\'q deng."\n                    )\n                }\n            }\n            is PendingCommAction.ConfirmSmsSend -> {\n                val yesWords = listOf("ha", "xa", "yubor", "jo\'nat", "jonat", "bo\'ldi", "boldi", "tasdiq", "ok", "mayli", "yaxshi", "да")\n                val noWords = listOf("yo\'q", "yoq", "нет", "bekor", "kerakmas")\n                when {\n                    noWords.any { norm == it || norm.contains(it) } -> {\n                        CommSessionState.clear()\n                        Pair("SMS_CANCEL", "Xo\'p shepim, SMS yuborilmadi.")\n                    }\n                    yesWords.any { norm == it || norm.contains(it) } -> {\n                        CommSessionState.clear()\n                        sendSmsNow(pending.phone, pending.targetName, pending.body)\n                    }\n                    else -> {\n                        CommSessionState.pending = PendingCommAction.ConfirmSmsSend(pending.targetName, pending.phone, rawInput.trim())\n                        Pair(\n                            "SMS_CONFIRM",\n                            "Yangi matn: \\"${rawInput.trim()}\\". ${pending.targetName} ga yuboraymi? Ha yoki yo\'q deng."\n                        )\n                    }\n                }\n            }\n            is PendingCommAction.AwaitDictation -> {\n                CommSessionState.clear()\n                performDictation(rawInput.trim())\n            }\n        }\n    }\n\n    private fun sendSmsNow(phone: String, targetName: String, body: String): Pair<String, String> {\n        return try {\n            if (hasPerm(Manifest.permission.SEND_SMS)) {\n                val smsManager: SmsManager = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {\n                    context.getSystemService(SmsManager::class.java)\n                } else {\n                    @Suppress("DEPRECATION")\n                    SmsManager.getDefault()\n                }) ?: run {\n                    @Suppress("DEPRECATION")\n                    SmsManager.getDefault()\n                }\n                val parts = smsManager.divideMessage(body)\n                if (parts.size > 1) {\n                    smsManager.sendMultipartTextMessage(phone, null, parts, null, null)\n                } else {\n                    smsManager.sendTextMessage(phone, null, body, null, null)\n                }\n                JarvisLogBus.post("[SMS] Yuborildi -> $targetName ($phone): $body")\n                Pair("SMS_SENT", "Xo\'p bo\'ladi shepim, $targetName ga SMS yuborildi.")\n            } else {\n                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(phone)}")).apply {\n                    putExtra("sms_body", body)\n                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)\n                }\n                context.startActivity(intent)\n                Pair("SMS_DRAFT", "Shepim, $targetName uchun SMS oynasi matn bilan ochildi. To\'g\'ridan-to\'g\'ri yuborish uchun SMS ruxsatini yoqing.")\n            }\n        } catch (e: Exception) {\n            Pair("SMS_ERR", "Shepim, SMS yuborishda xatolik: ${e.message}")\n        }\n    }\n\n    fun handleDictationCommand(rawCommand: String): Pair<String, String> {\n        val cleaned = rawCommand.trim()\n            .replace(\n                Regex("""^(?:jarvis|iroda)?\\s*(?:diktovka|diktatsiya|matn yoz|yozib ol|buferga ol)(?:\\s+boshla|\\s+qil)?\\s*[:,\\-]?\\s*""", RegexOption.IGNORE_CASE),\n                ""\n            ).trim()\n\n        if (cleaned.isBlank()) {\n            CommSessionState.pending = PendingCommAction.AwaitDictation()\n            return Pair("DICT_WAIT", "Tayyorman shepim, yozib olishim kerak bo\'lgan matnni ayting.")\n        }\n        return performDictation(cleaned)\n    }\n\n    private fun performDictation(text: String): Pair<String, String> {\n        return try {\n            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager\n            cb.setPrimaryClip(ClipData.newPlainText("JARVIS Diktovka", text))\n            val pasted = JarvisAccessibilityService.instance?.pasteTextIntoFocusedField(text) == true\n            JarvisLogBus.post("[DIKTOVKA] \\"$text\\" (joylandi=$pasted)")\n            if (pasted) {\n                Pair("DICT_PASTED", "Xo\'p bo\'ladi shepim, matn maydonga yozildi.")\n            } else {\n                Pair("DICT_COPIED", "Xo\'p bo\'ladi shepim, matn buferga nusxalandi.")\n            }\n        } catch (e: Exception) {\n            Pair("DICT_ERR", "Diktovka xatosi: ${e.message}")\n        }\n    }\n}\n'
    write_file(comm_path, code)

def patch_offline_fast_brain():
    brain_path = JAVA_BASE / "core" / "OfflineFastBrain.kt"
    patch_exact(
        brain_path,
        [
            (
                '    private val sys = SystemController(context)\n'
                '    private val apps = AppController(context)',
                '    private val sys = SystemController(context)\n'
                '    private val apps = AppController(context)\n'
                '    private val comm = CommunicationController(context)',
            ),
            (
                '        if (text.isBlank()) {\n'
                '            return done("EMPTY", "Eshitmadim shepim, qayta ayting.", false)\n'
                '        }\n',
                '        if (text.isBlank()) {\n'
                '            return done("EMPTY", "Eshitmadim shepim, qayta ayting.", false)\n'
                '        }\n\n'
                '        // 0. Faol suhbat holati (2 bosqichli SMS / Tasdiqlash / Diktovka)\n'
                '        comm.handlePendingIfAny(rawInput)?.let { (tag, reply) ->\n'
                '            return done(tag, reply, true)\n'
                '        }\n',
            ),
            (
                '        // 4. Batareya va Soat',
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
                '        }\n\n'
                '        val isCallCmd = text.contains("qo\'ng\'iroq qil") || text.contains("qongiroq qil") || text.contains("qo\'ng\'iroq") || text.contains("qongiroq") ||\n'
                '            text.contains("telefon qil") || text.contains("tel qil") || text.contains("zvonok") || text.contains("pozvoni") ||\n'
                '            (text.contains("ter") && comm.extractPhoneFromText(rawInput) != null)\n'
                '        val isJustOpenPhoneApp = (text.contains("telefon") || text.contains("qo\'ng\'iroq")) &&\n'
                '            (text.contains("och") || text.contains("kir") || text.contains("yop")) &&\n'
                '            !text.contains("qil") && comm.extractPhoneFromText(rawInput) == null\n'
                '        if (isCallCmd && !isJustOpenPhoneApp) {\n'
                '            val (tag, reply) = comm.makeCall(rawInput)\n'
                '            return done(tag, reply, true)\n'
                '        }\n\n'
                '        // 4. Batareya va Soat',
            ),
            (
                '            "Shepim, bu buyruqni keyingi bosqichda (qo\'ng\'iroq, SMS va Gemini AI) ulaymiz. Hozircha ilova ochish, yopish, fonar, zaryad yoki budilnikni sinab ko\'ring.",',
                '            "Shepim, bu buyruqni keyingi bosqichda (Gemini AI) ulaymiz. Hozircha qo\'ng\'iroq, kontakt, SMS, diktovka, ilova ochish, fonar yoki budilnikni sinab ko\'ring.",',
            ),
        ],
    )


def patch_main_activity():
    main_path = JAVA_BASE / "MainActivity.kt"
    patch_exact(
        main_path,
        [
            (
                '        appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.5 PRO tayyor.")\n'
                '        val url = prefs.ttsServerUrl\n'
                '        if (url.isBlank()) {\n'
                '            appendLog("[OVOZ] Render URL kiritilmagan -> Ruxsatlar -> 5. Ovoz serveri")\n'
                '        } else {\n'
                '            appendLog("[OVOZ] Render Neural TTS ulangan: $url")\n'
                '        }',
                '        appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.6 PRO tayyor.")\n'
                '        appendLog("[OVOZ] Render Neural TTS: ${prefs.ttsServerUrl} (uyg\'otilmoqda...)")\n'
                '        voiceEngine.prewarmServer(force = true)',
            ),
            (
                '    override fun onResume() {\n'
                '        super.onResume()\n'
                '        reactorView.isIrodaMode = prefs.isIrodaMode\n'
                '        JarvisHudService.syncMode(prefs.isIrodaMode)\n'
                '        updateModeButton()\n'
                '        refreshStatusBadges()\n'
                '    }',
                '    override fun onResume() {\n'
                '        super.onResume()\n'
                '        reactorView.isIrodaMode = prefs.isIrodaMode\n'
                '        JarvisHudService.syncMode(prefs.isIrodaMode)\n'
                '        updateModeButton()\n'
                '        refreshStatusBadges()\n'
                '        voiceEngine.prewarmServer(force = false)\n'
                '    }',
            ),
            (
                '            text = "Muallif: Hoqon Shukur  •  v1.5 PRO (Render Sof Oʻzbekcha)"',
                '            text = "Muallif: Hoqon Shukur  •  v1.6 PRO (Aloqa • SMS • Ovoz)"',
            ),
            (
                '            hint = "Sinash: gemini och / soat nechchi bo\'ldi..."',
                '            hint = "Sinash: 90 123 45 67 ga tel qil / Azizbekka SMS yoz..."',
            ),
            (
                '        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED\n'
                '        val overlayOk = Settings.canDrawOverlays(this)\n'
                '        val accOk = JarvisAccessibilityService.instance != null\n'
                '        val ttsOk = prefs.ttsServerUrl.isNotBlank()\n'
                '        permBadge.text = "Mik:${if (micOk) "✓" else "✗"} • HUD:${if (overlayOk) "✓" else "✗"} • Acc:${if (accOk) "✓" else "✗"} • Ovoz:${if (ttsOk) "✓" else "✗"}"\n'
                '        permBadge.setTextColor(if (micOk && overlayOk && accOk && ttsOk) Color.parseColor("#22C55E") else Color.parseColor("#FBBF24"))',
                '        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED\n'
                '        val overlayOk = Settings.canDrawOverlays(this)\n'
                '        val accOk = JarvisAccessibilityService.instance != null\n'
                '        val commOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&\n'
                '            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&\n'
                '            ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED\n'
                '        val ttsOk = prefs.ttsServerUrl.isNotBlank()\n'
                '        permBadge.text = "Mik:${if (micOk) "✓" else "✗"} • HUD:${if (overlayOk) "✓" else "✗"} • Acc:${if (accOk) "✓" else "✗"} • Tel:${if (commOk) "✓" else "✗"} • Ovoz:${if (ttsOk) "✓" else "✗"}"\n'
                '        permBadge.setTextColor(if (micOk && overlayOk && accOk && commOk && ttsOk) Color.parseColor("#22C55E") else Color.parseColor("#FBBF24"))',
            ),
            (
                '            "1. Mikrofon va Kamera ruxsati",',
                '            "1. Mikrofon, Telefon, Kontakt va SMS ruxsatlari",',
            ),
            (
                '            hint = "https://jarvis-tts.onrender.com"',
                '            hint = JarvisPrefs.DEFAULT_TTS_SERVER_URL',
            ),
            (
                '                voiceEngine.prewarmServer()',
                '                voiceEngine.prewarmServer(force = true)',
            ),
            (
                '        val help = """\n'
                '            • Ilova ochish: Telegramdi / Gemini / Hemis och\n'
                '            • Ilova yopish: Telegramdi yop / o\'chir / chiqib ket\n'
                '            • Hamma ilovalarni yop / Bosh ekranga chiq\n'
                '            • Fonar: Fanardi och / yoq / yop / o\'chir\n'
                '            • Internetni yoq / Wi-Fi\n'
                '            • Zaryadim qancha qoldi? / Soat nechchi bo\'ldi?\n'
                '            • Soat 7:30 ga budilnik qo\'y\n'
                '            • Ovozni ko\'tar / pasaytir / o\'chir\n'
                '            • Iroda rejimiga o\'t / Jarvis rejimiga o\'t\n'
                '            • Seni kim yaratgan?\n'
                '        """.trimIndent()\n'
                '        AlertDialog.Builder(this)\n'
                '            .setTitle("v1.5 PRO Buyruqlar")',
                '        val help = """\n'
                '            • Qo\'ng\'iroq: 90 123 45 67 ga tel qil / Azizbekka qo\'ng\'iroq qil\n'
                '            • Kontakt saqlash: 90 123 45 67 ni Azizbek deb saqla\n'
                '            • Raqam so\'rash: Azizbekning raqami nima?\n'
                '            • SMS: Azizbekka SMS yoz salom qalaysan (yoki faqat: Azizbekka SMS yoz)\n'
                '            • Diktovka: Diktovka salom hammaga (buferga / faol maydonga yozadi)\n'
                '            • Ilova ochish/yopish: Telegramdi / Gemini / Hemis och | yop\n'
                '            • Fonar: Fanardi och / yop | Internet / Wi-Fi\n'
                '            • Zaryad / Soat / Budilnik / Ovoz\n'
                '            • Iroda rejimiga o\'t / Jarvis rejimiga o\'t\n'
                '        """.trimIndent()\n'
                '        AlertDialog.Builder(this)\n'
                '            .setTitle("v1.6 PRO Buyruqlar")',
            ),
            (
                '    private fun requestBasicPermissions() {\n'
                '        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)\n'
                '        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {\n'
                '            needed.add(Manifest.permission.POST_NOTIFICATIONS)\n'
                '        }\n'
                '        ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)\n'
                '    }',
                '    private fun requestBasicPermissions() {\n'
                '        val needed = mutableListOf(\n'
                '            Manifest.permission.RECORD_AUDIO,\n'
                '            Manifest.permission.CAMERA,\n'
                '            Manifest.permission.CALL_PHONE,\n'
                '            Manifest.permission.READ_CONTACTS,\n'
                '            Manifest.permission.WRITE_CONTACTS,\n'
                '            Manifest.permission.SEND_SMS\n'
                '        )\n'
                '        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {\n'
                '            needed.add(Manifest.permission.POST_NOTIFICATIONS)\n'
                '        }\n'
                '        ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)\n'
                '    }',
            ),
        ],
    )


def patch_hud_service():
    hud_path = JAVA_BASE / "service" / "JarvisHudService.kt"
    patch_exact(
        hud_path,
        [
            (
                '            .setContentTitle("J.A.R.V.I.S. v1.5 faol (Muallif: Hoqon Shukur)")',
                '            .setContentTitle("J.A.R.V.I.S. v1.6 faol (Muallif: Hoqon Shukur)")',
            ),
            (
                '    private fun listenFromHud() {\n'
                '        reactorView.isIrodaMode = prefs.isIrodaMode',
                '    private fun listenFromHud() {\n'
                '        reactorView.isIrodaMode = prefs.isIrodaMode\n'
                '        voiceEngine.prewarmServer(force = false)',
            ),
        ],
    )


def main():
    print(f"=== J.A.R.V.I.S. Mobile v1.6 Patch ===")
    print(f"Zaxira papkasi: {BACKUP_DIR.relative_to(ROOT)}")
    patch_manifest()
    patch_jarvis_prefs()
    patch_edge_tts_client()
    patch_voice_engine()
    patch_uzbek_normalizer()
    patch_accessibility_service()
    create_communication_controller()
    patch_offline_fast_brain()
    patch_main_activity()
    patch_hud_service()
    print("\n[TAYYOR] v1.6 muvaffaqiyatli qo'llandi! (keystore va signing o'zgarmadi)")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"\n[XATO] {exc}", file=sys.stderr)
        sys.exit(1)
