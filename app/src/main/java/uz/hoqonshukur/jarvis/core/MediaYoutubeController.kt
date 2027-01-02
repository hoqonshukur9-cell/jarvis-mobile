package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MediaYoutubeController(private val context: Context) {

    private val prefs = JarvisPrefs(context.applicationContext)
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class YtVideo(val videoId: String, val title: String)

    fun playYoutubeSongOrVideo(rawCommand: String): Pair<String, String> {
        val query = cleanYoutubeQuery(rawCommand)
        if (query.isBlank()) {
            return Pair("YT_EMPTY", "Shepim, YouTube da nima qo'yishni ayting. Masalan: Titanik qo'shig'ini qo'y yoki bir parcha so'zini ayting.")
        }

        ioExecutor.execute {
            val found = searchViaRender(query) ?: searchDirectlyOnYoutube(query)
            mainHandler.post {
                if (found != null) {
                    openVideoIdInYoutube(found.videoId)
                    val cleanTitle = found.title.take(65).ifBlank { query }
                    JarvisAsyncSpeaker.speak("Xo'p bo'ladi shepim, $cleanTitle qo'yilmoqda.", "YOUTUBE")
                } else {
                    openYoutubeSearchFallback(query)
                    JarvisAsyncSpeaker.speak("Shepim, YouTube da $query bo'yicha qidiruv ochildi.", "YOUTUBE")
                }
            }
        }
        return Pair("YT_SEARCH($query)", "Xo'p shepim, $query ni YouTube dan qidiryapman.")
    }

    private fun cleanYoutubeQuery(raw: String): String {
        var low = raw.trim()
            .replace("\u02BB", "'").replace("\u02BC", "'").replace("’", "'").replace("‘", "'")
            .lowercase()
        val removeList = listOf(
            "youtube dan", "youtubedan", "youtube da", "youtubeda", "youtube ga", "youtubega",
            "yutubdan", "yutubda", "yutubga", "yutub", "youtube", "ютубдан", "ютубда", "ютуб",
            "qo'shig'ini qo'yib ber", "qoshigini qoyib ber", "qo'shig'ini qo'y", "qoshigini qoy",
            "qo'shiqni qo'yib ber", "qoshiqni qoyib ber", "qo'shiqni qo'y", "qoshiqni qoy",
            "qo'shig'ini topib ber", "qoshigini topib ber", "qo'shiqni topib ber", "qoshiqni topib ber",
            "qo'shig'ini top", "qoshigini top", "qo'shig'ini", "qoshigini", "qo'shiqni", "qoshiqni",
            "ashulasini qo'y", "ashulani qo'y", "ashulasini top", "muzikasini qo'y", "muzikani qo'y",
            "klipini qo'y", "klipni qo'y", "videosini qo'y", "videoni qo'y",
            "qo'yib ber", "qoyib ber", "topib ber", "qidirib ber", "ijro et", "eshittir",
            "degan qo'shiqni", "degan qoshiqni", "degan qo'shiq", "degan qoshiq", "degan ashula",
            "qo'shiq", "qoshiq", "ashula", "muzika",
            "qo'y", "qoy", "qidir", "top", "jarvis", "iroda", "shepim", "iltimos"
        )
        for (p in removeList) {
            low = low.replace(p, " ")
        }
        return low.replace(Regex("""\s+"""), " ").trim()
    }

    private fun searchViaRender(query: String): YtVideo? {
        val baseUrl = prefs.ttsServerUrl
        if (baseUrl.isBlank()) return null
        return try {
            val enc = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder().url("$baseUrl/yt_search?q=$enc&song=1").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string().orEmpty()
                val obj = JSONObject(body)
                val vid = obj.optString("videoId", "").trim()
                val title = obj.optString("title", "").trim()
                if (vid.length == 11) YtVideo(vid, title) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun searchDirectlyOnYoutube(query: String): YtVideo? {
        val attempts = if (query.split(" ").size >= 3) {
            listOf(query, "$query qo'shiq", "$query song lyrics")
        } else {
            listOf(query)
        }
        for (q in attempts) {
            try {
                val enc = URLEncoder.encode(q, "UTF-8")
                val url = "https://www.youtube.com/results?search_query=$enc&hl=uz"
                val req = Request.Builder()
                    .url(url)
                    .header(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                    )
                    .header("Accept-Language", "uz-UZ,uz;q=0.9,ru;q=0.8,en;q=0.7")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val html = resp.body?.string().orEmpty()
                    val rx = Regex(""""videoRenderer":\{"videoId":"([a-zA-Z0-9_-]{11})".{0,700}?"title":\{"runs":\[\{"text":"([^"]+)"""")
                    val m = rx.find(html)
                    if (m != null) {
                        return YtVideo(m.groupValues[1], decodeJsonEscapes(m.groupValues[2]))
                    }
                    val rx2 = Regex(""""videoId":"([a-zA-Z0-9_-]{11})"""")
                    val m2 = rx2.find(html)
                    if (m2 != null) {
                        return YtVideo(m2.groupValues[1], query)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun decodeJsonEscapes(s: String): String {
        return try {
            JSONObject("{\"t\":\"$s\"}").optString("t", s)
        } catch (_: Exception) {
            s
        }
    }

    private fun openVideoIdInYoutube(videoId: String) {
        try {
            val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$videoId")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(appIntent)
        } catch (_: Exception) {
            try {
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$videoId")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(webIntent)
            } catch (_: Exception) {
            }
        }
    }

    private fun openYoutubeSearchFallback(query: String) {
        try {
            val intent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage("com.google.android.youtube")
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: Exception) {
            val enc = URLEncoder.encode(query, "UTF-8")
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://m.youtube.com/results?search_query=$enc")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(web)
        }
    }

    fun dispatchMediaKey(keyCode: Int, reply: String): Pair<String, String> {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            Pair("MEDIA_KEY($keyCode)", reply)
        } catch (e: Exception) {
            Pair("MEDIA_ERR", "Media boshqarishda xatolik: ${e.message}")
        }
    }

    fun skipYoutubeAd(): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, reklamani o'tkazish uchun Maxsus imkoniyatlar ruxsatini yoqing.")
        val ok = acc.clickSkipAd()
        return if (ok) {
            Pair("SKIP_AD", "Reklama o'tkazildi, shepim.")
        } else {
            Pair("SKIP_AD_NONE", "Shepim, ekranda o'tkazish tugmasi ko'rinmayapti.")
        }
    }

    fun swipeShort(next: Boolean): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, buning uchun Maxsus imkoniyatlar ruxsatini yoqing.")
        if (next) acc.swipeNextShort() else acc.swipePrevShort()
        return Pair(if (next) "SHORT_NEXT" else "SHORT_PREV", if (next) "Keyingisiga o'tildi, shepim." else "Oldingisiga qaytildi, shepim.")
    }

    fun likeCurrentPost(): Pair<String, String> {
        val acc = JarvisAccessibilityService.instance
            ?: return Pair("NEED_ACCESSIBILITY", "Shepim, layk bosish uchun Maxsus imkoniyatlar ruxsatini yoqing.")
        acc.clickLikeOrDoubleTap()
        return Pair("LIKE", "Layk bosildi, shepim.")
    }

    fun openInstagramProfile(rawCommand: String): Pair<String, String> {
        val q = rawCommand.lowercase()
            .replace("instagramda", "").replace("instagramdan", "").replace("instagram", "")
            .replace("insta", "").replace("profilini", "").replace("sahifasini", "")
            .replace("ochib ber", "").replace("och", "").replace("kir", "")
            .replace("ni", "").replace("di", "").replace("@", "")
            .trim()
            .replace(" ", "")
        if (q.isBlank()) {
            return Pair("INSTA_NO_USER", "Shepim, Instagramda qaysi nikni ochishni ayting.")
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/$q/")).apply {
                setPackage("com.instagram.android")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Pair("INSTA_PROFILE($q)", "Xo'p bo'ladi shepim, Instagramda $q profili ochildi.")
        } catch (_: Exception) {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/$q/")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(web)
            Pair("INSTA_WEB($q)", "Instagramda $q sahifasi brauzerda ochildi, shepim.")
        }
    }
}
