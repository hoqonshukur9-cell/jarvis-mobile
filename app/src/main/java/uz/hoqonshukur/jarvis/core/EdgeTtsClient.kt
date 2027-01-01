package uz.hoqonshukur.jarvis.core

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class EdgeTtsClient(context: Context) {

    companion object {
        const val VOICE_JARVIS = "uz-UZ-SardorNeural"
        const val VOICE_IRODA = "uz-UZ-MadinaNeural"

        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val CHROMIUM_FULL_VERSION = "143.0.3650.75"
        private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
        private const val WSS_BASE =
            "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    }

    private val cacheDir = File(context.cacheDir, "jarvis_tts_cache").apply { mkdirs() }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var activeSocket: WebSocket? = null

    fun cancelActive() {
        try {
            activeSocket?.cancel()
        } catch (_: Exception) {
        }
        activeSocket = null
    }

    fun getCachedFile(text: String, voiceName: String): File? {
        val f = cacheFileFor(text, voiceName)
        return if (f.exists() && f.length() > 512) f else null
    }

    fun synthesize(
        text: String,
        voiceName: String,
        onSuccess: (File) -> Unit,
        onError: (String) -> Unit
    ) {
        val cached = getCachedFile(text, voiceName)
        if (cached != null) {
            onSuccess(cached)
            return
        }

        cancelActive()

        val connId = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.US)
        val reqId = UUID.randomUUID().toString().replace("-", "").lowercase(Locale.US)
        val secMsGec = generateSecMsGec()
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)

        val url = "$WSS_BASE?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&ConnectionId=$connId" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0"
            )
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val audioBuffer = ByteArrayOutputStream()
        val finished = AtomicBoolean(false)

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
                        val outBytes = audioBuffer.toByteArray()
                        webSocket.close(1000, "done")
                        if (outBytes.size > 512) {
                            try {
                                val target = cacheFileFor(text, voiceName)
                                target.writeBytes(outBytes)
                                pruneCache()
                                onSuccess(target)
                            } catch (e: Exception) {
                                onError("Keshga yozish xatosi: ${e.message}")
                            }
                        } else {
                            onError("Audio bo'sh keldi")
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (finished.compareAndSet(false, true)) {
                    val code = response?.code?.let { "HTTP $it " } ?: ""
                    onError("$code${t.message ?: "ulanish xatosi"}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (finished.compareAndSet(false, true)) {
                    val outBytes = audioBuffer.toByteArray()
                    if (outBytes.size > 512) {
                        try {
                            val target = cacheFileFor(text, voiceName)
                            target.writeBytes(outBytes)
                            pruneCache()
                            onSuccess(target)
                        } catch (e: Exception) {
                            onError("Yopilishda xato: ${e.message}")
                        }
                    } else {
                        onError("Ulanish yopildi ($code)")
                    }
                }
            }
        }

        activeSocket = client.newWebSocket(request, listener)
    }

    private fun generateSecMsGec(): String {
        val winEpoch = 11644473600L
        var ticks = (System.currentTimeMillis() / 1000L) + winEpoch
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
        return fmt.format(Date())
    }

    private fun escapeXml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun cacheFileFor(text: String, voiceName: String): File {
        val key = "$voiceName|$text"
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.US, it) }
            .take(24)
        return File(cacheDir, "$hash.mp3")
    }

    private fun pruneCache() {
        val files = cacheDir.listFiles() ?: return
        if (files.size > 40) {
            files.sortedBy { it.lastModified() }
                .take(files.size - 30)
                .forEach { it.delete() }
        }
    }
}
