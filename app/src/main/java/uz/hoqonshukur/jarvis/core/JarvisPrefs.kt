package uz.hoqonshukur.jarvis.core

import android.content.Context
import org.json.JSONObject

class JarvisPrefs(context: Context) {
    companion object {
        const val DEFAULT_TTS_SERVER_URL = "https://jarvis-tts-bjpk.onrender.com"
        private const val KEY_TG_ALIASES = "tg_aliases_json"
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

    fun saveTelegramAlias(spokenName: String, realHandleOrNick: String) {
        val key = FuzzyMatcher.phoneticNormalize(spokenName)
        val value = realHandleOrNick.trim()
        if (key.isBlank() || value.isBlank()) return
        val map = getTelegramAliasMap().toMutableMap()
        map[key] = value
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        prefs.edit().putString(KEY_TG_ALIASES, obj.toString()).apply()
    }

    fun getTelegramAliasMap(): Map<String, String> {
        val raw = prefs.getString(KEY_TG_ALIASES, "") ?: ""
        if (raw.isBlank()) return emptyMap()
        val out = linkedMapOf<String, String>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "").trim()
                if (k.isNotBlank() && v.isNotBlank()) out[k] = v
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun resolveTelegramAlias(rawName: String): String? {
        val map = getTelegramAliasMap()
        if (map.isEmpty()) return null
        val norm = FuzzyMatcher.phoneticNormalize(rawName)
        if (norm.isBlank()) return null
        map[norm]?.let { return it }
        for ((k, v) in map) {
            if (FuzzyMatcher.isNameSimilar(norm, k)) return v
        }
        return null
    }
}

object JarvisLogBus {
    private val logs = mutableListOf<String>()
    var listener: ((String) -> Unit)? = null

    fun post(entry: String) {
        synchronized(logs) {
            logs.add(entry)
            if (logs.size > 80) logs.removeAt(0)
        }
        listener?.invoke(entry)
    }

    fun getHistory(): List<String> = synchronized(logs) { logs.toList() }
}

object JarvisAsyncSpeaker {
    @Volatile
    var mainSpeaker: ((String) -> Unit)? = null

    @Volatile
    var hudSpeaker: ((String) -> Unit)? = null

    @Volatile
    var statusUpdater: ((String) -> Unit)? = null

    fun speak(message: String, logTag: String = "ASYNC") {
        if (message.isBlank()) return
        JarvisLogBus.post("[$logTag] $message")
        statusUpdater?.invoke(message)
        val speaker = hudSpeaker ?: mainSpeaker
        speaker?.invoke(message)
    }
}
