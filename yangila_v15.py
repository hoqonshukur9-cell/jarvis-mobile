import datetime
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parent

FILES = {}

FILES['tts_server/requirements.txt'] = r'''flask==3.1.0
gunicorn==23.0.0
edge-tts>=7.0.0
'''

FILES['tts_server/app.py'] = r'''import asyncio
import hashlib
from collections import OrderedDict
from flask import Flask, Response, jsonify, request
import edge_tts

app = Flask(__name__)

ALLOWED_VOICES = {
    "uz-UZ-SardorNeural",
    "uz-UZ-MadinaNeural",
}
DEFAULT_VOICE = "uz-UZ-SardorNeural"

# Tezkor xotira keshi (takroriy javoblar 10ms da qaytadi)
AUDIO_CACHE = OrderedDict()
MAX_CACHE_ITEMS = 100


async def _synthesize_bytes(text: str, voice: str, rate: str) -> bytes:
    communicate = edge_tts.Communicate(text=text, voice=voice, rate=rate)
    chunks = []
    async for chunk in communicate.stream():
        if chunk.get("type") == "audio":
            chunks.append(chunk["data"])
    return b"".join(chunks)


def synthesize_mp3(text: str, voice: str, rate: str = "+5%") -> bytes:
    key = hashlib.sha256(f"{voice}|{rate}|{text}".encode("utf-8")).hexdigest()
    cached = AUDIO_CACHE.get(key)
    if cached is not None:
        AUDIO_CACHE.move_to_end(key)
        return cached

    audio_bytes = asyncio.run(_synthesize_bytes(text, voice, rate))
    if len(audio_bytes) > 256:
        AUDIO_CACHE[key] = audio_bytes
        if len(AUDIO_CACHE) > MAX_CACHE_ITEMS:
            AUDIO_CACHE.popitem(last=False)
    return audio_bytes


@app.route("/", methods=["GET"])
@app.route("/health", methods=["GET"])
def health():
    return jsonify({
        "status": "ok",
        "service": "J.A.R.V.I.S. Uzbek Neural TTS",
        "voices": sorted(ALLOWED_VOICES),
        "cached": len(AUDIO_CACHE),
    })


@app.route("/tts", methods=["GET", "POST"])
def tts():
    if request.method == "POST":
        data = request.get_json(silent=True) or {}
        text = str(data.get("text", "")).strip()
        voice = str(data.get("voice", DEFAULT_VOICE)).strip()
        rate = str(data.get("rate", "+5%")).strip() or "+5%"
    else:
        text = str(request.args.get("text", "")).strip()
        voice = str(request.args.get("voice", DEFAULT_VOICE)).strip()
        rate = str(request.args.get("rate", "+5%")).strip() or "+5%"

    if not text:
        return jsonify({"error": "text bo'sh"}), 400
    if len(text) > 1000:
        text = text[:1000]
    if voice not in ALLOWED_VOICES:
        voice = DEFAULT_VOICE

    try:
        mp3 = synthesize_mp3(text, voice, rate)
        if not mp3:
            return jsonify({"error": "audio bo'sh qaytdi"}), 502
        return Response(mp3, mimetype="audio/mpeg")
    except Exception as exc:
        return jsonify({"error": str(exc)}), 500


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=10000)
'''

FILES['app/build.gradle.kts'] = r'''plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "uz.hoqonshukur.jarvis"
    compileSdk = 34

    defaultConfig {
        applicationId = "uz.hoqonshukur.jarvis"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.5-PRO-CloudVoice"
    }

    signingConfigs {
        getByName("debug") {
            val ks = file("jarvis-dev.jks")
            if (ks.exists()) {
                storeFile = ks
                storePassword = System.getenv("JARVIS_KS_PASS") ?: "jarvis2027"
                keyAlias = "jarvis"
                keyPassword = System.getenv("JARVIS_KS_PASS") ?: "jarvis2027"
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/core/JarvisPrefs.kt'] = r'''package uz.hoqonshukur.jarvis.core

import android.content.Context

class JarvisPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_pro_prefs", Context.MODE_PRIVATE)

    var isIrodaMode: Boolean
        get() = prefs.getBoolean("iroda_mode", false)
        set(value) = prefs.edit().putBoolean("iroda_mode", value).apply()

    var ttsServerUrl: String
        get() = prefs.getString("tts_server_url", "")?.trim()?.trimEnd('/') ?: ""
        set(value) {
            var clean = value.trim().trimEnd('/')
            if (clean.isNotEmpty() && !clean.startsWith("http://") && !clean.startsWith("https://")) {
                clean = "https://$clean"
            }
            prefs.edit().putString("tts_server_url", clean).apply()
        }

    fun getAssistantName(): String = if (isIrodaMode) "Iroda" else "J.A.R.V.I.S."
}

object JarvisLogBus {
    private val logs = mutableListOf<String>()
    var listener: ((String) -> Unit)? = null

    fun post(entry: String) {
        synchronized(logs) {
            logs.add(entry)
            if (logs.size > 60) logs.removeAt(0)
        }
        listener?.invoke(entry)
    }

    fun getHistory(): List<String> = synchronized(logs) { logs.toList() }
}
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/core/EdgeTtsClient.kt'] = r'''package uz.hoqonshukur.jarvis.core

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

data class TtsResult(
    val file: File,
    val engineLabel: String,
    val needsPitchAdjust: Boolean = false
)

class EdgeTtsClient(context: Context) {

    companion object {
        const val VOICE_JARVIS = "uz-UZ-SardorNeural"
        const val VOICE_IRODA = "uz-UZ-MadinaNeural"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }

    private val prefs = JarvisPrefs(context.applicationContext)
    private val cacheDir = File(context.cacheDir, "jarvis_tts_cache_v3").apply { mkdirs() }
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var cancelled = false

    fun prewarm() {
        val baseUrl = prefs.ttsServerUrl
        if (baseUrl.isBlank()) return
        ioExecutor.execute {
            try {
                val req = Request.Builder().url("$baseUrl/health").get().build()
                httpClient.newCall(req).execute().use { _ -> }
            } catch (_: Exception) {
            }
        }
    }

    fun cancelActive() {
        cancelled = true
    }

    fun getCachedResult(text: String, voiceName: String): TtsResult? {
        val neuralFile = cacheFileFor(text, voiceName)
        if (neuralFile.exists() && neuralFile.length() > 512) {
            val name = if (voiceName == VOICE_IRODA) "Madina" else "Sardor"
            return TtsResult(neuralFile, "$name (kesh)", false)
        }
        return null
    }

    fun synthesize(
        text: String,
        voiceName: String,
        onSuccess: (TtsResult) -> Unit,
        onError: (String) -> Unit
    ) {
        val cached = getCachedResult(text, voiceName)
        if (cached != null) {
            onSuccess(cached)
            return
        }

        val baseUrl = prefs.ttsServerUrl
        if (baseUrl.isBlank()) {
            onError("Render URL kiritilmagan (Ruxsatlar -> 5. Ovoz serveri)")
            return
        }

        cancelled = false
        val shortName = if (voiceName == VOICE_IRODA) "Madina" else "Sardor"

        ioExecutor.execute {
            if (cancelled) return@execute
            var lastErr = "Server javob bermadi"
            var resultBytes: ByteArray? = null

            for (attempt in 0..1) {
                if (cancelled) return@execute
                try {
                    val payload = JSONObject().apply {
                        put("text", text)
                        put("voice", voiceName)
                        put("rate", "+5%")
                    }.toString()

                    val req = Request.Builder()
                        .url("$baseUrl/tts")
                        .post(payload.toRequestBody(JSON_MEDIA))
                        .build()

                    var statusCode = 0
                    var audioBytes: ByteArray? = null
                    httpClient.newCall(req).execute().use { resp ->
                        statusCode = resp.code
                        if (resp.isSuccessful) {
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.size > 512) {
                                audioBytes = bytes
                            }
                        }
                    }

                    if (audioBytes != null) {
                        resultBytes = audioBytes
                        break
                    }
                    lastErr = "HTTP $statusCode"
                } catch (e: Exception) {
                    lastErr = e.message ?: "ulanish xatosi"
                }

                if (attempt == 0 && !cancelled) {
                    try {
                        Thread.sleep(700L)
                    } catch (_: InterruptedException) {
                    }
                }
            }

            if (cancelled) return@execute

            val finalBytes = resultBytes
            if (finalBytes != null) {
                try {
                    val target = cacheFileFor(text, voiceName)
                    target.writeBytes(finalBytes)
                    pruneCache()
                    onSuccess(TtsResult(target, "Render Neural ($shortName)", false))
                } catch (e: Exception) {
                    onError("Kesh xatosi: ${e.message}")
                }
            } else {
                onError(lastErr)
            }
        }
    }

    private fun cacheFileFor(text: String, voiceName: String): File {
        val key = "render|$voiceName|$text"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.US, it) }
            .take(24)
        return File(cacheDir, "rnd_$hash.mp3")
    }

    private fun pruneCache() {
        val files = cacheDir.listFiles() ?: return
        if (files.size > 60) {
            files.sortedBy { it.lastModified() }
                .take(files.size - 45)
                .forEach { it.delete() }
        }
    }
}
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/core/VoiceEngine.kt'] = r'''package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

class VoiceEngine(private val context: Context) {

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var recognizer: SpeechRecognizer? = null

    private val prefs = JarvisPrefs(context)
    private val edgeTts = EdgeTtsClient(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val speakSeq = AtomicLong(0L)

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("ru", "RU"))
                ttsReady = true
            }
        }
        prewarmServer()
    }

    fun prewarmServer() {
        if (isNetworkAvailable()) {
            edgeTts.prewarm()
        }
    }

    fun speak(text: String) {
        if (text.isBlank()) return
        val mySeq = speakSeq.incrementAndGet()
        stopAudioOnly()

        val isIroda = prefs.isIrodaMode
        val voiceName = if (isIroda) EdgeTtsClient.VOICE_IRODA else EdgeTtsClient.VOICE_JARVIS
        val cleanUzbek = UzbekTextNormalizer.prepareForEdgeTts(text)

        // 1. Keshda tayyor bo'lsa darhol ijro etish (hatto oflaynda ham)
        val cached = edgeTts.getCachedResult(cleanUzbek, voiceName)
        if (cached != null) {
            playMp3(cached.file, mySeq, isIroda, cached.needsPitchAdjust)
            return
        }

        // 2. Internet yoniq bo'lsa Render.com sof o'zbekcha Neural TTS (Sardor / Madina)
        if (isNetworkAvailable()) {
            edgeTts.synthesize(
                text = cleanUzbek,
                voiceName = voiceName,
                onSuccess = { res ->
                    if (speakSeq.get() == mySeq) {
                        JarvisLogBus.post("[TTS] Sof ovoz: ${res.engineLabel}")
                        playMp3(res.file, mySeq, isIroda, res.needsPitchAdjust)
                    }
                },
                onError = { err ->
                    if (speakSeq.get() == mySeq) {
                        JarvisLogBus.post("[TTS] $err -> oflayn zaxira")
                        speakOffline(text, isIroda)
                    }
                }
            )
        } else {
            JarvisLogBus.post("[TTS] Internet yo'q -> oflayn zaxira")
            speakOffline(text, isIroda)
        }
    }

    private fun playMp3(file: File, seq: Long, isIroda: Boolean, adjustPitch: Boolean) {
        mainHandler.post {
            if (speakSeq.get() != seq) return@post
            try {
                releasePlayer()
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    setOnCompletionListener { releasePlayer() }
                    setOnErrorListener { _, _, _ ->
                        releasePlayer()
                        true
                    }
                    prepare()
                    if (adjustPitch && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val params = PlaybackParams().apply {
                                pitch = if (isIroda) 1.06f else 0.84f
                                speed = 1.04f
                            }
                            playbackParams = params
                        } catch (_: Exception) {
                        }
                    }
                    start()
                }
                mediaPlayer = mp
            } catch (e: Exception) {
                JarvisLogBus.post("[TTS] MP3 xatosi: ${e.message}")
            }
        }
    }

    private fun speakOffline(rawText: String, isIroda: Boolean) {
        mainHandler.post {
            if (!ttsReady) return@post
            val offlineText = UzbekTextNormalizer.prepareForOfflineRussianTts(rawText)
            selectOfflineVoice(isIroda)
            val pitch = if (isIroda) 1.24f else 0.76f
            val rate = if (isIroda) 1.05f else 0.98f
            tts?.setPitch(pitch)
            tts?.setSpeechRate(rate)
            tts?.speak(offlineText, TextToSpeech.QUEUE_FLUSH, null, "jarvis_${System.currentTimeMillis()}")
        }
    }

    private fun selectOfflineVoice(isIroda: Boolean) {
        try {
            val voices = tts?.voices
                ?.filter { it.locale.language == "ru" && !it.isNetworkConnectionRequired }
                ?.sortedBy { it.name }
                ?: return
            if (voices.isEmpty()) return

            val preferred = if (isIroda) {
                voices.firstOrNull { v ->
                    val n = v.name.lowercase()
                    n.contains("female") || n.contains("ruf") || n.contains("ruc")
                } ?: voices.first()
            } else {
                voices.firstOrNull { v ->
                    val n = v.name.lowercase()
                    n.contains("male") || n.contains("rud") || n.contains("rur")
                } ?: voices.last()
            }
            tts?.voice = preferred
        } catch (_: Exception) {
        }
    }

    private fun isNetworkAvailable(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            false
        }
    }

    private fun releasePlayer() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    private fun stopAudioOnly() {
        edgeTts.cancelActive()
        mainHandler.post {
            releasePlayer()
            tts?.stop()
        }
    }

    fun stopSpeaking() {
        speakSeq.incrementAndGet()
        stopAudioOnly()
    }

    fun startListening(
        onStart: () -> Unit,
        onResult: (List<String>) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onError("Telefonda Google ovoz tanish xizmati topilmadi.")
            return
        }

        stopSpeaking()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer?.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = onStart()
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Ovoz aniq eshitilmadi, qayta ayting."
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hech narsa aytilmadi."
                    SpeechRecognizer.ERROR_AUDIO -> "Mikrofon xatosi."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mikrofon ruxsati berilmagan."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        "Google ovoz tanish uchun internet kerak (yoki oflayn til paketini yuklang)."
                    else -> "Ovoz xatosi (kod: $error)"
                }
                onError(msg)
            }

            override fun onResults(results: Bundle?) {
                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    .orEmpty()
                if (list.isNotEmpty()) {
                    onResult(list)
                } else {
                    onError("Matn aniqlanmadi.")
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "uz-UZ")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800L)
        }
        recognizer?.startListening(intent)
    }

    fun destroy() {
        stopSpeaking()
        recognizer?.destroy()
        recognizer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }
}
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/core/AppController.kt'] = r'''package uz.hoqonshukur.jarvis.core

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

        val stopWords = setOf("och", "yop", "kir", "yoq", "yo'q", "chiq", "ket", "ber", "qil", "qoy", "qo'y", "bu", "shu")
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
            listOf("youtube", "yutub", "yutube", "ютуб") to listOf("youtube"),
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
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/service/JarvisHudService.kt'] = r'''package uz.hoqonshukur.jarvis.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import uz.hoqonshukur.jarvis.MainActivity
import uz.hoqonshukur.jarvis.core.JarvisLogBus
import uz.hoqonshukur.jarvis.core.JarvisPrefs
import uz.hoqonshukur.jarvis.core.OfflineFastBrain
import uz.hoqonshukur.jarvis.core.VoiceEngine
import uz.hoqonshukur.jarvis.ui.ArcReactorView
import kotlin.math.abs

class JarvisHudService : Service() {

    companion object {
        var isRunning = false
        @Volatile
        private var activeInstance: JarvisHudService? = null

        fun syncMode(isIroda: Boolean) {
            activeInstance?.updateReactorMode(isIroda)
        }
    }

    private lateinit var windowManager: WindowManager
    private lateinit var reactorView: ArcReactorView
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var brain: OfflineFastBrain
    private lateinit var prefs: JarvisPrefs
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        activeInstance = this
        prefs = JarvisPrefs(this)
        voiceEngine = VoiceEngine(this)
        brain = OfflineFastBrain(this)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        startForegroundNotification()
        showFloatingReactor()
    }

    private fun updateReactorMode(isIroda: Boolean) {
        mainHandler.post {
            if (::reactorView.isInitialized) {
                reactorView.isIrodaMode = isIroda
            }
        }
    }

    private fun startForegroundNotification() {
        val channelId = "jarvis_hud_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "J.A.R.V.I.S. HUD", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }

        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("J.A.R.V.I.S. v1.5 faol (Muallif: Hoqon Shukur)")
            .setContentText("Reaktorni qisqa bosing va ovozli buyruq bering, shepim.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(101, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notification)
        }
    }

    private fun showFloatingReactor() {
        val density = resources.displayMetrics.density
        val sizePx = (74 * density).toInt()
        val tapSlop = 14f * density

        reactorView = ArcReactorView(this).apply {
            isIrodaMode = prefs.isIrodaMode
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 320
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var downTime = 0L

        reactorView.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    downTime = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchX).toInt()
                    params.y = startY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(reactorView, params)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = abs(event.rawX - touchX)
                    val dy = abs(event.rawY - touchY)
                    if (dx < tapSlop && dy < tapSlop && System.currentTimeMillis() - downTime < 450) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        listenFromHud()
                    }
                    true
                }
                else -> false
            }
        }

        windowManager.addView(reactorView, params)
        JarvisLogBus.post("[HUD] Suzuvchi reaktor ishga tushdi.")
    }

    private fun listenFromHud() {
        reactorView.isIrodaMode = prefs.isIrodaMode
        voiceEngine.startListening(
            onStart = {
                reactorView.isActive = true
                JarvisLogBus.post("[HUD] Eshityapman, shepim...")
            },
            onResult = { candidates ->
                reactorView.isActive = false
                val (spoken, res) = brain.processBest(candidates)
                reactorView.isIrodaMode = prefs.isIrodaMode
                JarvisLogBus.post("[OVOZ] \"$spoken\" -> [${res.actionTag}] (${res.elapsedMs}ms)")
                voiceEngine.speak(res.reply)
            },
            onError = { err ->
                reactorView.isActive = false
                JarvisLogBus.post("[HUD XATO] $err")
            }
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        if (activeInstance == this) activeInstance = null
        try {
            windowManager.removeView(reactorView)
        } catch (_: Exception) {}
        voiceEngine.destroy()
        JarvisLogBus.post("[HUD] Suzuvchi reaktor to'xtatildi.")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
'''

FILES['app/src/main/java/uz/hoqonshukur/jarvis/MainActivity.kt'] = r'''package uz.hoqonshukur.jarvis

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import uz.hoqonshukur.jarvis.core.JarvisLogBus
import uz.hoqonshukur.jarvis.core.JarvisPrefs
import uz.hoqonshukur.jarvis.core.OfflineFastBrain
import uz.hoqonshukur.jarvis.core.VoiceEngine
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService
import uz.hoqonshukur.jarvis.service.JarvisHudService
import uz.hoqonshukur.jarvis.ui.ArcReactorView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: JarvisPrefs
    private lateinit var voiceEngine: VoiceEngine
    private lateinit var brain: OfflineFastBrain

    private lateinit var reactorView: ArcReactorView
    private lateinit var statusText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var modeBtn: Button
    private lateinit var hudBtn: Button
    private lateinit var permBadge: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = JarvisPrefs(this)
        voiceEngine = VoiceEngine(this)
        brain = OfflineFastBrain(this)

        buildUi()
        requestBasicPermissions()

        JarvisLogBus.listener = { entry ->
            runOnUiThread { appendLog(entry) }
        }

        appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.5 PRO tayyor.")
        val url = prefs.ttsServerUrl
        if (url.isBlank()) {
            appendLog("[OVOZ] Render URL kiritilmagan -> Ruxsatlar -> 5. Ovoz serveri")
        } else {
            appendLog("[OVOZ] Render Neural TTS ulangan: $url")
        }
    }

    override fun onResume() {
        super.onResume()
        reactorView.isIrodaMode = prefs.isIrodaMode
        JarvisHudService.syncMode(prefs.isIrodaMode)
        updateModeButton()
        refreshStatusBadges()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun makeCardBg(borderColor: Int, fillColor: Int = Color.parseColor("#0C1829")): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), borderColor)
        }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#050B14"))
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }

        val title = TextView(this).apply {
            text = "J.A.R.V.I.S. MOBILE PRO"
            textSize = 21f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#00F0FF"))
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Muallif: Hoqon Shukur  •  v1.5 PRO (Render Sof Oʻzbekcha)"
            textSize = 12f
            setTextColor(Color.parseColor("#7AA2C7"))
            gravity = Gravity.CENTER
            setPadding(0, dp(2), 0, dp(8))
        }

        permBadge = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = makeCardBg(Color.parseColor("#1D3B58"))
        }

        reactorView = ArcReactorView(this).apply {
            isIrodaMode = prefs.isIrodaMode
            setOnClickListener { startVoiceCommand() }
        }
        val reactorParams = LinearLayout.LayoutParams(dp(190), dp(190)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
            bottomMargin = dp(6)
        }

        statusText = TextView(this).apply {
            text = "Reaktorni bosing va buyruq bering, shepim"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }

        val logTitle = TextView(this).apply {
            text = "▸ JONLI MIYA LOGI (REAL-TIME)"
            textSize = 11f
            setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#00F0FF"))
            setPadding(dp(4), dp(4), 0, dp(4))
        }

        logText = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.parseColor("#8CF7FF"))
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        logScroll = ScrollView(this).apply {
            background = makeCardBg(Color.parseColor("#164E63"), Color.parseColor("#07111F"))
            addView(logText)
        }
        val logParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        )

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(8))
        }
        val inputBox = EditText(this).apply {
            hint = "Sinash: gemini och / soat nechchi bo'ldi..."
            setHintTextColor(Color.parseColor("#4B6B88"))
            setTextColor(Color.WHITE)
            textSize = 13.5f
            background = makeCardBg(Color.parseColor("#1D4E78"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isSingleLine = true
        }
        val sendBtn = Button(this).apply {
            text = "Bajar"
            setTextColor(Color.parseColor("#050B14"))
            background = makeCardBg(Color.parseColor("#00F0FF"), Color.parseColor("#00F0FF"))
            setOnClickListener {
                val cmd = inputBox.text.toString().trim()
                if (cmd.isNotEmpty()) {
                    inputBox.setText("")
                    executeCandidates(listOf(cmd))
                }
            }
        }
        inputRow.addView(inputBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        inputRow.addView(sendBtn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8)
        })

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        modeBtn = Button(this).apply {
            textSize = 11.5f
            setTextColor(Color.WHITE)
            background = makeCardBg(Color.parseColor("#00F0FF"))
            setOnClickListener {
                prefs.isIrodaMode = !prefs.isIrodaMode
                reactorView.isIrodaMode = prefs.isIrodaMode
                JarvisHudService.syncMode(prefs.isIrodaMode)
                updateModeButton()
                val msg = if (prefs.isIrodaMode) "Iroda rejimi yoqildi, shepim." else "Jarvis rejimi yoqildi, shepim."
                appendLog("[REJIM] ${prefs.getAssistantName()}")
                voiceEngine.speak(msg)
            }
        }

        hudBtn = Button(this).apply {
            textSize = 11.5f
            setTextColor(Color.WHITE)
            background = makeCardBg(Color.parseColor("#00F0FF"))
            setOnClickListener { toggleFloatingHud() }
        }

        val permBtn = Button(this).apply {
            text = "Ruxsatlar"
            textSize = 11.5f
            setTextColor(Color.WHITE)
            background = makeCardBg(Color.parseColor("#F59E0B"))
            setOnClickListener { showPermissionsDialog() }
        }

        val btnLp = LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            leftMargin = dp(4)
            rightMargin = dp(4)
        }
        btnRow.addView(modeBtn, btnLp)
        btnRow.addView(hudBtn, btnLp)
        btnRow.addView(permBtn, btnLp)

        root.addView(title)
        root.addView(subtitle)
        root.addView(permBadge)
        root.addView(reactorView, reactorParams)
        root.addView(statusText)
        root.addView(logTitle)
        root.addView(logScroll, logParams)
        root.addView(inputRow)
        root.addView(btnRow)

        setContentView(root)
        updateModeButton()
        refreshStatusBadges()
    }

    private fun updateModeButton() {
        modeBtn.text = if (prefs.isIrodaMode) "IRODA" else "JARVIS"
        val color = if (prefs.isIrodaMode) Color.parseColor("#E040FB") else Color.parseColor("#00F0FF")
        modeBtn.background = makeCardBg(color)
    }

    private fun refreshStatusBadges() {
        val micOk = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = JarvisAccessibilityService.instance != null
        val ttsOk = prefs.ttsServerUrl.isNotBlank()
        permBadge.text = "Mik:${if (micOk) "✓" else "✗"} • HUD:${if (overlayOk) "✓" else "✗"} • Acc:${if (accOk) "✓" else "✗"} • Ovoz:${if (ttsOk) "✓" else "✗"}"
        permBadge.setTextColor(if (micOk && overlayOk && accOk && ttsOk) Color.parseColor("#22C55E") else Color.parseColor("#FBBF24"))
        hudBtn.text = if (JarvisHudService.isRunning) "HUD O'chir" else "HUD Yoq"
    }

    private fun startVoiceCommand() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestBasicPermissions()
            return
        }
        voiceEngine.startListening(
            onStart = {
                reactorView.isActive = true
                statusText.text = "Eshityapman, shepim..."
            },
            onResult = { candidates ->
                reactorView.isActive = false
                executeCandidates(candidates)
            },
            onError = { err ->
                reactorView.isActive = false
                statusText.text = err
                appendLog("[XATO] $err")
            }
        )
    }

    private fun executeCandidates(candidates: List<String>) {
        val (spoken, res) = brain.processBest(candidates)
        reactorView.isIrodaMode = prefs.isIrodaMode
        JarvisHudService.syncMode(prefs.isIrodaMode)
        updateModeButton()
        statusText.text = res.reply
        appendLog("[OVOZ] \"$spoken\" -> [${res.actionTag}] (${res.elapsedMs}ms)")
        voiceEngine.speak(res.reply)
    }

    private fun toggleFloatingHud() {
        if (JarvisHudService.isRunning) {
            stopService(Intent(this, JarvisHudService::class.java))
            hudBtn.text = "HUD Yoq"
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Avval 'Boshqa ilovalar ustida ko'rsatish' ruxsatini yoqing", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val intent = Intent(this, JarvisHudService::class.java)
        ContextCompat.startForegroundService(this, intent)
        hudBtn.text = "HUD O'chir"
    }

    private fun showPermissionsDialog() {
        val items = arrayOf(
            "1. Mikrofon va Kamera ruxsati",
            "2. Suzuvchi HUD (Boshqa ilovalar ustida)",
            "3. Maxsus imkoniyatlar (Ilovalarni yopish uchun)",
            "4. Sinov buyruqlari ro'yxati",
            "5. Ovoz serveri manzili (Render URL)"
        )
        AlertDialog.Builder(this)
            .setTitle("J.A.R.V.I.S. Sozlash")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> requestBasicPermissions()
                    1 -> startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    2 -> startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    3 -> showCommandsHelp()
                    4 -> showTtsServerDialog()
                }
            }
            .show()
    }

    private fun showTtsServerDialog() {
        val input = EditText(this).apply {
            hint = "https://jarvis-tts.onrender.com"
            setText(prefs.ttsServerUrl)
            isSingleLine = true
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Sof O'zbekcha Ovoz Serveri (Render)")
            .setMessage("Render.com da ochilgan TTS server manzilini kiriting:")
            .setView(input)
            .setPositiveButton("Saqlash va Sinash") { _, _ ->
                prefs.ttsServerUrl = input.text.toString()
                refreshStatusBadges()
                voiceEngine.prewarmServer()
                appendLog("[OVOZ] Yangi server: ${prefs.ttsServerUrl}")
                voiceEngine.speak("Assalomu alaykum shepim! Sof o'zbekcha ovoz tizimi muvaffaqiyatli ulandi.")
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun showCommandsHelp() {
        val help = """
            • Ilova ochish: Telegramdi / Gemini / Hemis och
            • Ilova yopish: Telegramdi yop / o'chir / chiqib ket
            • Hamma ilovalarni yop / Bosh ekranga chiq
            • Fonar: Fanardi och / yoq / yop / o'chir
            • Internetni yoq / Wi-Fi
            • Zaryadim qancha qoldi? / Soat nechchi bo'ldi?
            • Soat 7:30 ga budilnik qo'y
            • Ovozni ko'tar / pasaytir / o'chir
            • Iroda rejimiga o't / Jarvis rejimiga o't
            • Seni kim yaratgan?
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("v1.5 PRO Buyruqlar")
            .setMessage(help)
            .setPositiveButton("Tushunarli", null)
            .show()
    }

    private fun requestBasicPermissions() {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
    }

    private fun appendLog(line: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        logText.append("$time $line\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        JarvisLogBus.listener = null
        voiceEngine.destroy()
    }
}
'''



def validate_braces(path: Path, text: str) -> None:
    if path.suffix != ".kt":
        return
    depth = 0
    i = 0
    n = len(text)
    while i < n:
        ch = text[i]
        nxt = text[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            end = text.find("\n", i)
            i = n if end == -1 else end + 1
            continue
        if ch == "/" and nxt == "*":
            end = text.find("*/", i + 2)
            i = n if end == -1 else end + 2
            continue
        if text[i:i + 3] == '"""':
            end = text.find('"""', i + 3)
            i = n if end == -1 else end + 3
            continue
        if ch == '"':
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        if ch == "'":
            i += 1
            while i < n:
                if text[i] == "\\":
                    i += 2
                    continue
                if text[i] == "'":
                    i += 1
                    break
                i += 1
            continue
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth < 0:
                raise ValueError(f"Qavs xatosi: {path.name}")
        i += 1
    if depth != 0:
        raise ValueError(f"Yopilmagan qavs ({depth}): {path.name}")


def main():
    ts = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    backup_dir = ROOT / "_backups" / f"v1.5_{ts}"
    backup_dir.mkdir(parents=True, exist_ok=True)

    print(f"[BACKUP] Eski fayllar saqlanmoqda: {backup_dir}")
    for rel_path, content in FILES.items():
        target = ROOT / rel_path
        validate_braces(target, content)
        if target.exists():
            b_path = backup_dir / rel_path
            b_path.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(target, b_path)
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(content, encoding="utf-8")
        print(f"  [OK] {rel_path}")

    print("\n[TAYYOR] v1.5 PRO (Render Neural TTS + Gemini/HEMIS) qo'llandi!")
    print("Endi '2_YANGILASH_YUKLASH.bat' ni ishga tushiring va 'v1.5' deb yozing.")


if __name__ == "__main__":
    main()
    input("\nChiqish uchun Enter bosing...")
