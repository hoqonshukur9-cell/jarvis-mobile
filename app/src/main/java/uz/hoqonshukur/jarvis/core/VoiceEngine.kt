package uz.hoqonshukur.jarvis.core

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
import java.util.concurrent.atomic.AtomicBoolean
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
    private val listenSeq = AtomicLong(0L)

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setLanguage(Locale("ru", "RU"))
                ttsReady = true
            }
        }
        prewarmServer()
    }

    fun prewarmServer(force: Boolean = false) {
        if (isNetworkAvailable()) {
            edgeTts.prewarm(force)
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

    private fun cleanupRecognizer() {
        try {
            recognizer?.setRecognitionListener(null)
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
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

        val sessionId = listenSeq.incrementAndGet()
        val delivered = AtomicBoolean(false)

        stopSpeaking()
        cleanupRecognizer()
        val rec = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = rec
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (listenSeq.get() == sessionId && !delivered.get()) onStart()
            }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}

            override fun onError(error: Int) {
                if (listenSeq.get() != sessionId || !delivered.compareAndSet(false, true)) return
                mainHandler.post { cleanupRecognizer() }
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
                // Samsung One UI da dublikat ghost ("dim"/"ildi") callbacklarni bloklash
                if (listenSeq.get() != sessionId || !delivered.compareAndSet(false, true)) return
                mainHandler.post { cleanupRecognizer() }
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
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1700L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1000L)
        }
        rec.startListening(intent)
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
