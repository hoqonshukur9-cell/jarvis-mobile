package uz.hoqonshukur.jarvis.core

import android.content.Context
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class TtsResult(
    val file: File,
    val engineLabel: String,
    val needsPitchAdjust: Boolean = false
)

class EdgeTtsClient(context: Context) {

    companion object {
        const val VOICE_JARVIS = "uz-UZ-SardorNeural"
        const val VOICE_IRODA = "uz-UZ-MadinaNeural"

        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val WSS_BASE =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"

        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"

        private val clockSkewSec = AtomicLong(0L)
    }

    private data class BingAuth(
        val host: String,
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val expiresAtMs: Long
    )

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, MutableList<Cookie>>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            val list = store.getOrPut(host) { mutableListOf() }
            synchronized(list) {
                for (c in cookies) {
                    list.removeAll { it.name == c.name }
                    list.add(c)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val now = System.currentTimeMillis()
            val out = mutableListOf<Cookie>()
            for ((host, list) in store) {
                if (url.host == host || url.host.endsWith(".$host")) {
                    synchronized(list) {
                        list.removeAll { it.expiresAt < now }
                        out.addAll(list)
                    }
                }
            }
            return out
        }
    }

    private val cacheDir = File(context.cacheDir, "jarvis_tts_cache_v2").apply { mkdirs() }
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val httpClient = OkHttpClient.Builder()
        .cookieJar(MemoryCookieJar())
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    private val wsClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var bingAuth: BingAuth? = null

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var cancelled = false

    fun prewarm() {
        ioExecutor.execute {
            try {
                fetchBingAuth(forceRefresh = false)
            } catch (_: Exception) {
            }
        }
    }

    fun cancelActive() {
        cancelled = true
        try {
            activeSocket?.cancel()
        } catch (_: Exception) {
        }
        activeSocket = null
    }

    fun getCachedResult(text: String, voiceName: String): TtsResult? {
        val neuralFile = cacheFileFor("neural", text, voiceName)
        if (neuralFile.exists() && neuralFile.length() > 512) {
            val name = if (voiceName == VOICE_IRODA) "Madina" else "Sardor"
            return TtsResult(neuralFile, "$name (kesh)", false)
        }
        val gFile = cacheFileFor("gtts", text, voiceName)
        if (gFile.exists() && gFile.length() > 512) {
            return TtsResult(gFile, "Google Oʻzbek (kesh)", true)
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

        cancelActive()
        cancelled = false

        val shortName = if (voiceName == VOICE_IRODA) "Madina" else "Sardor"

        ioExecutor.execute {
            if (cancelled) return@execute
            val errors = mutableListOf<String>()

            // 1-QATLAM: Bing Translator Neural HTTPS (Sardor / Madina — Sec-MS-GEC siz!)
            try {
                val mp3 = synthesizeViaBingHttps(text, voiceName)
                if (!cancelled && mp3 != null) {
                    val target = cacheFileFor("neural", text, voiceName)
                    target.writeBytes(mp3)
                    pruneCache()
                    onSuccess(TtsResult(target, "Bing Neural ($shortName)", false))
                    return@execute
                }
            } catch (e: Exception) {
                errors.add("Bing:${e.message}")
            }

            if (cancelled) return@execute

            // 2-QATLAM: Edge-TTS WebSocket (403 soat farqini avtomatik tuzatish bilan)
            try {
                val mp3 = synthesizeViaEdgeWsBlocking(text, voiceName, allowClockRetry = true)
                if (!cancelled && mp3 != null) {
                    val target = cacheFileFor("neural", text, voiceName)
                    target.writeBytes(mp3)
                    pruneCache()
                    onSuccess(TtsResult(target, "Edge Neural ($shortName)", false))
                    return@execute
                }
            } catch (e: Exception) {
                errors.add("Edge:${e.message}")
            }

            if (cancelled) return@execute

            // 3-QATLAM: Google Translate O'zbekcha TTS (tl=uz, 4G LTE da eng barqaror)
            try {
                val mp3 = synthesizeViaGoogleTranslate(text)
                if (!cancelled && mp3 != null) {
                    val target = cacheFileFor("gtts", text, voiceName)
                    target.writeBytes(mp3)
                    pruneCache()
                    onSuccess(TtsResult(target, "Google Oʻzbek", true))
                    return@execute
                }
            } catch (e: Exception) {
                errors.add("Google:${e.message}")
            }

            if (!cancelled) {
                onError(errors.joinToString(" | ").ifBlank { "Barcha onlayn serverlar javob bermadi" })
            }
        }
    }

    private fun fetchBingAuth(forceRefresh: Boolean): BingAuth {
        val current = bingAuth
        if (!forceRefresh && current != null && System.currentTimeMillis() < current.expiresAtMs) {
            return current
        }

        val req = Request.Builder()
            .url("https://www.bing.com/translator")
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}")
            }
            val html = resp.body?.string().orEmpty()
            val host = resp.request.url.host

            val ig = Regex("IG\\s*:\\s*\"([A-Za-z0-9]+)\"").find(html)?.groupValues?.get(1)
                ?: throw IllegalStateException("IG topilmadi")

            val helperMatch = Regex("params_AbusePreventionHelper\\s*=\\s*\\[(\\d+)\\s*,\\s*\"([^\"]+)\"").find(html)
                ?: throw IllegalStateException("Token topilmadi")

            val key = helperMatch.groupValues[1]
            val token = helperMatch.groupValues[2]
            val iid = Regex("data-iid=\"([^\"]+)\"").find(html)?.groupValues?.get(1) ?: "translator.5028"

            val fresh = BingAuth(
                host = host,
                ig = ig,
                iid = iid,
                key = key,
                token = token,
                expiresAtMs = System.currentTimeMillis() + 5 * 60 * 1000L
            )
            bingAuth = fresh
            return fresh
        }
    }

    private fun synthesizeViaBingHttps(text: String, voiceName: String): ByteArray? {
        val gender = if (voiceName == VOICE_IRODA) "Female" else "Male"
        val escaped = escapeXml(text)
        val ssml = "<speak version='1.0' xml:lang='uz-UZ'>" +
            "<voice xml:lang='uz-UZ' xml:gender='$gender' name='$voiceName'>" +
            "<prosody rate='+4.00%'>$escaped</prosody>" +
            "</voice></speak>"

        for (attempt in 0..1) {
            val auth = fetchBingAuth(forceRefresh = attempt > 0)
            val postUrl = "https://${auth.host}/tfettts?isVertical=1&&IG=${auth.ig}&IID=${auth.iid}.1"

            val body = FormBody.Builder()
                .add("ssml", ssml)
                .add("token", auth.token)
                .add("key", auth.key)
                .build()

            val req = Request.Builder()
                .url(postUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Referer", "https://${auth.host}/translator")
                .header("Origin", "https://${auth.host}")
                .post(body)
                .build()

            var shouldRetry = false
            var lastCode = 0
            httpClient.newCall(req).execute().use { resp ->
                lastCode = resp.code
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (isValidAudio(bytes, resp.header("Content-Type"))) {
                        return bytes
                    }
                }
                if (attempt == 0 && (resp.code == 401 || resp.code == 403 || resp.code == 429)) {
                    bingAuth = null
                    shouldRetry = true
                }
            }
            if (shouldRetry) continue
            throw IllegalStateException("POST HTTP $lastCode")
        }
        return null
    }

    private fun synthesizeViaEdgeWsBlocking(
        text: String,
        voiceName: String,
        allowClockRetry: Boolean
    ): ByteArray? {
        val connId = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.US)
        val reqId = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.US)
        val secMsGec = generateSecMsGec()
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)

        val url = "$WSS_BASE?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$connId"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header("User-Agent", BROWSER_UA)
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val audioBuffer = ByteArrayOutputStream()
        val doneLatch = java.util.concurrent.CountDownLatch(1)
        val finished = AtomicBoolean(false)
        var failMsg: String? = null
        var failCode = 0
        var serverDateHeader: String? = null

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ts = utcTimestamp()
                val configMsg =
                    "X-Timestamp:$ts\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}\r\n"
                webSocket.send(configMsg)

                val escaped = escapeXml(text)
                val ssml =
                    "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='uz-UZ'>" +
                    "<voice name='$voiceName'>" +
                    "<prosody pitch='+0Hz' rate='+5%' volume='+0%'>$escaped</prosody>" +
                    "</voice></speak>"

                val ssmlMsg =
                    "X-RequestId:$reqId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:${ts}Z\r\n" +
                    "Path:ssml\r\n\r\n" +
                    ssml
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.size <= 2) return
                val headerLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                val audioStart = 2 + headerLen
                if (audioStart >= data.size) return
                val header = String(data, 2, headerLen, Charsets.UTF_8)
                if (header.contains("Path:audio")) {
                    audioBuffer.write(data, audioStart, data.size - audioStart)
                }
            }

            override fun onMessage(webSocket: WebSocket, textMsg: String) {
                if (textMsg.contains("Path:turn.end")) {
                    if (finished.compareAndSet(false, true)) {
                        webSocket.close(1000, "done")
                        doneLatch.countDown()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (finished.compareAndSet(false, true)) {
                    failCode = response?.code ?: 0
                    serverDateHeader = response?.header("Date")
                    failMsg = "HTTP $failCode ${t.message ?: "xato"}"
                    doneLatch.countDown()
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (finished.compareAndSet(false, true)) {
                    doneLatch.countDown()
                }
            }
        }

        activeSocket = wsClient.newWebSocket(request, listener)
        doneLatch.await(8, TimeUnit.SECONDS)

        val outBytes = audioBuffer.toByteArray()
        if (outBytes.size > 512) {
            return outBytes
        }

        // 403 bo'lsa va server Date sarlavhasini bergan bo'lsa soat farqini tuzatib 1 marta qayta urinish
        if (failCode == 403 && allowClockRetry && !serverDateHeader.isNullOrBlank()) {
            val synced = syncClockFromHeader(serverDateHeader!!)
            if (synced) {
                return synthesizeViaEdgeWsBlocking(text, voiceName, allowClockRetry = false)
            }
        }

        throw IllegalStateException(failMsg ?: "Audio bo'sh")
    }

    private fun synthesizeViaGoogleTranslate(text: String): ByteArray? {
        val clipped = if (text.length > 190) text.take(190) else text
        val q = URLEncoder.encode(clipped, "UTF-8")
        val urls = listOf(
            "https://translate.googleapis.com/translate_tts?ie=UTF-8&client=gtx&tl=uz&q=$q",
            "https://translate.google.com/translate_tts?ie=UTF-8&client=tw-ob&tl=uz&q=$q"
        )
        var lastCode = 0
        for (url in urls) {
            val req = Request.Builder()
                .url(url)
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; SM-A235F) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                )
                .header("Referer", "https://translate.google.com/")
                .build()

            httpClient.newCall(req).execute().use { resp ->
                lastCode = resp.code
                if (resp.isSuccessful) {
                    val bytes = resp.body?.bytes()
                    if (isValidAudio(bytes, resp.header("Content-Type"))) {
                        return bytes
                    }
                }
            }
        }
        throw IllegalStateException("HTTP $lastCode")
    }

    private fun isValidAudio(bytes: ByteArray?, contentType: String?): Boolean {
        if (bytes == null || bytes.size <= 512) return false
        val ct = contentType?.lowercase().orEmpty()
        if (ct.contains("text/html")) return false
        val head = String(bytes, 0, minOf(32, bytes.size), Charsets.UTF_8).trimStart().lowercase()
        if (head.startsWith("<!doctype") || head.startsWith("<html")) return false
        return true
    }

    private fun syncClockFromHeader(dateHeader: String): Boolean {
        return try {
            val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("GMT")
            val serverDate = fmt.parse(dateHeader) ?: return false
            val skew = (serverDate.time - System.currentTimeMillis()) / 1000L
            clockSkewSec.set(skew)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun generateSecMsGec(): String {
        val winEpoch = 11644473600L
        var ticks = (System.currentTimeMillis() / 1000L) + clockSkewSec.get() + winEpoch
        ticks -= ticks % 300L
        ticks *= 10_000_000L
        val raw = "$ticks$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(Locale.US, it) }
    }

    private fun utcTimestamp(): String {
        val fmt = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US
        )
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val adjusted = Date(System.currentTimeMillis() + clockSkewSec.get() * 1000L)
        return fmt.format(adjusted)
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun cacheFileFor(prefix: String, text: String, voiceName: String): File {
        val key = "$prefix|$voiceName|$text"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.US, it) }
            .take(24)
        return File(cacheDir, "${prefix}_$hash.mp3")
    }

    private fun pruneCache() {
        val files = cacheDir.listFiles() ?: return
        if (files.size > 50) {
            files.sortedBy { it.lastModified() }
                .take(files.size - 35)
                .forEach { it.delete() }
        }
    }
}
