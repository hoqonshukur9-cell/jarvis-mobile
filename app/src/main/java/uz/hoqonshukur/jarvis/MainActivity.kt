package uz.hoqonshukur.jarvis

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
import uz.hoqonshukur.jarvis.core.JarvisAsyncSpeaker
import uz.hoqonshukur.jarvis.core.JarvisLogBus
import uz.hoqonshukur.jarvis.core.JarvisPrefs
import uz.hoqonshukur.jarvis.core.OfflineFastBrain
import uz.hoqonshukur.jarvis.core.VoiceEngine
import uz.hoqonshukur.jarvis.service.JarvisAccessibilityService
import uz.hoqonshukur.jarvis.service.JarvisHudService
import uz.hoqonshukur.jarvis.service.MessengerInbox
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
        JarvisAsyncSpeaker.mainSpeaker = { msg -> runOnUiThread { voiceEngine.speak(msg) } }
        JarvisAsyncSpeaker.statusUpdater = { msg -> runOnUiThread { statusText.text = msg } }

        appendLog("[TIZIM] J.A.R.V.I.S. Mobile v1.7.5 PRO tayyor.")
        appendLog("[OVOZ] Render Neural TTS: ${prefs.ttsServerUrl} (uyg'otilmoqda...)")
        voiceEngine.prewarmServer(force = true)
    }

    override fun onResume() {
        super.onResume()
        reactorView.isIrodaMode = prefs.isIrodaMode
        JarvisHudService.syncMode(prefs.isIrodaMode)
        updateModeButton()
        refreshStatusBadges()
        voiceEngine.prewarmServer(force = false)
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
            text = "Muallif: Hoqon Shukur  •  v1.7.5 PRO (Telegram OCR • YouTube • ForceStop)"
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
            hint = "Sinash: telegramdan hamidulloga salom deb yozvor / titanik qo'shig'ini qo'y"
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
        val commOk = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
        val notifOk = MessengerInbox.isConnected
        val ttsOk = prefs.ttsServerUrl.isNotBlank()
        permBadge.text = "Mik:${if (micOk) "✓" else "✗"} • HUD:${if (overlayOk) "✓" else "✗"} • Acc:${if (accOk) "✓" else "✗"} • Tel:${if (commOk) "✓" else "✗"} • Notif:${if (notifOk) "✓" else "✗"} • Ovoz:${if (ttsOk) "✓" else "✗"}"
        permBadge.setTextColor(if (micOk && overlayOk && accOk && commOk && notifOk && ttsOk) Color.parseColor("#22C55E") else Color.parseColor("#FBBF24"))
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
            "1. Mikrofon, Telefon, Kontakt va SMS ruxsatlari",
            "2. Suzuvchi HUD (Boshqa ilovalar ustida)",
            "3. Maxsus imkoniyatlar (Ilovalarni yopish uchun)",
            "4. Sinov buyruqlari ro'yxati",
            "5. Ovoz serveri manzili (Render URL)",
            "6. Xabarlarni o'qish ruxsati (Notification Access)"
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
                    5 -> startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                }
            }
            .show()
    }

    private fun showTtsServerDialog() {
        val input = EditText(this).apply {
            hint = JarvisPrefs.DEFAULT_TTS_SERVER_URL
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
                voiceEngine.prewarmServer(force = true)
                appendLog("[OVOZ] Yangi server: ${prefs.ttsServerUrl}")
                voiceEngine.speak("Assalomu alaykum shepim! Sof o'zbekcha ovoz tizimi muvaffaqiyatli ulandi.")
            }
            .setNegativeButton("Bekor qilish", null)
            .show()
    }

    private fun showCommandsHelp() {
        val help = """
            • Telegram yozish: Telegramga kirib Hamidulloga ertaga ko'rishamiz deb yozvor
            • Telegram nik: Telegramda Azizbekni King_07 deb eslab qol
            • Shaxsiy xabarlar: Shaxsiyimga kimlar yozibdi? -> Unga ... deb yoz
            • Guruhlar: Ulfatlar guruhiga kimlar nimalar deb yozibdi?
            • Ovozli xabar: Ovozli xabarni och / eshittir (faqat buyruq bilan!)
            • WhatsApp: Vatsapdan 93 244 90 92 ga salom yoz
            • YouTube (matndan): U olis 18 yoshimda edi qo'shig'ini qo'y / Titanik qo'shig'ini qo'y
            • Media/Reels: To'xtat / Davom et / Keyingisi / Layk bos / Reklamani o'tkaz
            • Qo'ng'iroq, Kontakt saqlash, SMS, Diktovka, Ilovalar, Fonar, Budilnik
        """.trimIndent()
        AlertDialog.Builder(this)
            .setTitle("v1.7 PRO Buyruqlar")
            .setMessage(help)
            .setPositiveButton("Tushunarli", null)
            .show()
    }

    private fun requestBasicPermissions() {
        val needed = mutableListOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.CAMERA,
            Manifest.permission.CALL_PHONE,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.SEND_SMS
        )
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
        JarvisAsyncSpeaker.mainSpeaker = null
        JarvisAsyncSpeaker.statusUpdater = null
        voiceEngine.destroy()
    }
}
