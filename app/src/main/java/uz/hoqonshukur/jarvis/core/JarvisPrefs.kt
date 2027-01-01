package uz.hoqonshukur.jarvis.core

import android.content.Context

class JarvisPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_pro_prefs", Context.MODE_PRIVATE)

    var isIrodaMode: Boolean
        get() = prefs.getBoolean("iroda_mode", false)
        set(value) = prefs.edit().putBoolean("iroda_mode", value).apply()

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
