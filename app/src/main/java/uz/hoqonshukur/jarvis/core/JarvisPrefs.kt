package uz.hoqonshukur.jarvis.core

import android.content.Context

class JarvisPrefs(context: Context) {
    companion object {
        const val DEFAULT_TTS_SERVER_URL = "https://jarvis-tts-bjpk.onrender.com"
    }

    private val prefs = context.getSharedPreferences("jarvis_pro_prefs", Context.MODE_PRIVATE)

    var isIrodaMode: Boolean
        get() = prefs.getBoolean("iroda_mode", false)
        set(value) = prefs.edit().putBoolean("iroda_mode", value).apply()

    var ttsServerUrl: String
        get() {
            val saved = prefs.getString("tts_server_url", "")?.trim()?.trimEnd('/').orEmpty()
            return if (saved.isBlank()) DEFAULT_TTS_SERVER_URL else saved
        }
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
