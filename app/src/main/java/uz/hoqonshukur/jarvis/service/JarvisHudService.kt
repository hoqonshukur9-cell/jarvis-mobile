package uz.hoqonshukur.jarvis.service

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
import android.view.View
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import uz.hoqonshukur.jarvis.MainActivity
import uz.hoqonshukur.jarvis.core.JarvisAsyncSpeaker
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

        fun setOverlayVisible(visible: Boolean) {
            activeInstance?.updateOverlayVisibility(visible)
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

        JarvisAsyncSpeaker.hudSpeaker = { msg -> mainHandler.post { voiceEngine.speak(msg) } }
        startForegroundNotification()
        showFloatingReactor()
    }

    private fun updateOverlayVisibility(visible: Boolean) {
        mainHandler.post {
            if (::reactorView.isInitialized) {
                reactorView.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            }
        }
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
            .setContentTitle("J.A.R.V.I.S. v1.7.5 faol (Muallif: Hoqon Shukur)")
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
        voiceEngine.prewarmServer(force = false)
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
        JarvisAsyncSpeaker.hudSpeaker = null
        voiceEngine.destroy()
        JarvisLogBus.post("[HUD] Suzuvchi reaktor to'xtatildi.")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
