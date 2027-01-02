package uz.hoqonshukur.jarvis.core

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
    private val prewarmExecutor = Executors.newSingleThreadExecutor()

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val prewarmClient = OkHttpClient.Builder()
        .connectTimeout(35, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var lastPrewarmAtMs = 0L

    @Volatile
    private var cancelled = false

    fun prewarm(force: Boolean = false) {
        val baseUrl = prefs.ttsServerUrl
        if (baseUrl.isBlank()) return
        val now = System.currentTimeMillis()
        if (!force && now - lastPrewarmAtMs < 240_000L) return
        lastPrewarmAtMs = now
        prewarmExecutor.execute {
            val t0 = System.currentTimeMillis()
            try {
                val req = Request.Builder().url("$baseUrl/health").get().build()
                prewarmClient.newCall(req).execute().use { resp ->
                    val ms = System.currentTimeMillis() - t0
                    if (resp.isSuccessful) {
                        JarvisLogBus.post("[OVOZ] Render server uyg'oq (${ms}ms)")
                    } else {
                        JarvisLogBus.post("[OVOZ] Render /health HTTP ${resp.code}")
                    }
                }
            } catch (e: Exception) {
                lastPrewarmAtMs = 0L
                JarvisLogBus.post("[OVOZ] Render uyg'otish kutmoqda: ${e.message}")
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
