package uz.hoqonshukur.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import uz.hoqonshukur.jarvis.core.FuzzyMatcher
import uz.hoqonshukur.jarvis.core.JarvisLogBus
import kotlin.math.abs

data class OcrLine(
    val text: String,
    val box: Rect
) {
    val centerX: Int get() = box.centerX()
    val centerY: Int get() = box.centerY()
}

data class ParsedChatRow(
    val name: String,
    val preview: String,
    val unread: Boolean,
    val unreadCount: Int,
    val centerY: Int
)

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        var instance: JarvisAccessibilityService? = null
        var currentForegroundPackage: String = ""

        private val TELEGRAM_PKGS = listOf(
            "org.telegram.messenger",
            "org.telegram.messenger.web",
            "org.telegram.plus",
            "tw.nekomimi.nekogram",
            "org.thunderdog.challegram"
        )

        private val TG_UI_BLACKLIST = listOf(
            "hikoya joylash", "yangi hikoya", "add story", "my story", "история", "добавить историю",
            "yangi xabar", "new message", "новое сообщение", "написать",
            "qidirish", "qidiruv", "поиск", "search",
            "barchasi", "shaxsiy", "guruhlar", "kanallar", "o'qilmagan",
            "chatlar", "kontaktlar", "sozlamalar", "profil",
            "все чаты", "личные", "группы", "каналы", "чаты", "контакты", "настройки", "профиль",
            "глобальный поиск", "global search", "global qidiruv", "очистить", "tozalash",
            "boshqa amallar", "ulanmoqda", "telegram"
        )

        fun isTelegramForeground(): Boolean {
            return TELEGRAM_PKGS.any { currentForegroundPackage.startsWith(it) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ocrClient by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg != packageName && pkg != "com.android.systemui") {
                currentForegroundPackage = pkg
            }
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
    }

    fun goHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)

    fun goBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)

    fun pasteTextIntoFocusedField(text: String): Boolean {
        return try {
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            if (!focused.isEditable) return false
            val existing = focused.text?.toString().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) focused.hintText?.toString().orEmpty() else ""
            val base = if (existing.isNotBlank() && existing != hint) "$existing " else ""
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, base + text)
            }
            if (focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                true
            } else {
                focused.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun closeCurrentApp(deepClose: Boolean = true): Boolean {
        if (!deepClose) return goHome()

        performGlobalAction(GLOBAL_ACTION_RECENTS)

        mainHandler.postDelayed({
            val dm = resources.displayMetrics
            val w = dm.widthPixels.toFloat()
            val h = dm.heightPixels.toFloat()
            val brand = Build.MANUFACTURER.lowercase()
            val isXiaomiStyle = brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco")

            val path = Path()
            if (isXiaomiStyle) {
                path.moveTo(w * 0.28f, h * 0.45f)
                path.lineTo(w * 0.92f, h * 0.45f)
            } else {
                path.moveTo(w * 0.50f, h * 0.62f)
                path.lineTo(w * 0.50f, h * 0.12f)
            }

            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path, 0, 220))
                .build()
            dispatchGesture(gesture, null, null)

            mainHandler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_HOME)
            }, 350)
        }, 450)

        return true
    }

    // ==================== ILOVANI BUTUNLAY O'CHIRISH (FORCE STOP + PiP KILL) ====================

    fun forceStopApp(packageName: String, appLabel: String, onDone: (Boolean, String) -> Unit) {
        // 1-qadam: Agar video/musiqa (masalan YouTube PiP) ketayotgan bo'lsa, darhol to'xtatish
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_STOP))
        } catch (_: Exception) {
        }

        // 2-qadam: Tizim Sozlamalarida aynan shu ilovaning App Info oynasini ochish
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            startActivity(intent)
        } catch (e: Exception) {
            onDone(false, "Shepim, $appLabel sozlamalarini ochib bo'lmadi: ${e.message}")
            return
        }

        waitForAppInfoAndForceStop(appLabel, attempt = 0, onDone = onDone)
    }

    private fun waitForAppInfoAndForceStop(
        appLabel: String,
        attempt: Int,
        onDone: (Boolean, String) -> Unit
    ) {
        mainHandler.postDelayed({
            val root = rootInActiveWindow
            val pkg = root?.packageName?.toString().orEmpty()
            if (!pkg.contains("settings")) {
                if (attempt < 10) {
                    waitForAppInfoAndForceStop(appLabel, attempt + 1, onDone)
                } else {
                    onDone(false, "Shepim, $appLabel ma'lumot oynasi ochilmadi.")
                }
                return@postDelayed
            }

            val nodes = collectNodes(root)
            val stopKeys = listOf(
                "принудительно остановить", "остановить",
                "force stop",
                "majburiy to'xtatish", "majburiy to\u02BBxtatish", "majburiy to’xtatish",
                "to'xtatish", "to\u02BBxtatish", "to’xtatish"
            )
            val forceBtn = nodes.firstOrNull { n ->
                if (!n.isVisibleToUser) return@firstOrNull false
                val t = (n.text?.toString() ?: "").lowercase().trim()
                val d = (n.contentDescription?.toString() ?: "").lowercase().trim()
                val vid = (n.viewIdResourceName ?: "").lowercase()
                stopKeys.any { t == it || d == it || (t.length <= 28 && t.contains(it)) } ||
                    vid.contains("force_stop") || vid.endsWith(":id/button3")
            }

            if (forceBtn == null) {
                if (attempt < 8) {
                    waitForAppInfoAndForceStop(appLabel, attempt + 1, onDone)
                } else {
                    goBack()
                    onDone(false, "Shepim, $appLabel uchun majburiy to'xtatish tugmasi topilmadi.")
                }
                return@postDelayed
            }

            // Tugma allaqachon o'chiq (disabled) bo'lsa -> ilova avvaldan to'xtagan
            var clickableTarget: AccessibilityNodeInfo? = forceBtn
            var isBtnEnabled = forceBtn.isEnabled
            var cur: AccessibilityNodeInfo? = forceBtn
            while (cur != null) {
                if (cur.isClickable) {
                    clickableTarget = cur
                    isBtnEnabled = cur.isEnabled && forceBtn.isEnabled
                    break
                }
                cur = cur.parent
            }

            if (!isBtnEnabled) {
                mainHandler.postDelayed({ goBack() }, 250)
                onDone(true, "Shepim, $appLabel allaqachon butunlay o'chirilgan.")
                return@postDelayed
            }

            clickNodeOrParent(clickableTarget)
            waitForForceStopConfirmDialog(appLabel, attempt = 0, onDone = onDone)
        }, if (attempt == 0) 650L else 280L)
    }

    private fun waitForForceStopConfirmDialog(
        appLabel: String,
        attempt: Int,
        onDone: (Boolean, String) -> Unit
    ) {
        mainHandler.postDelayed({
            val root = rootInActiveWindow
            val nodes = collectNodes(root)
            val cancelKeys = listOf("отмена", "cancel", "bekor", "yo'q")
            val confirmKeys = listOf(
                "ок", "ok", "остановить", "принудительно остановить",
                "force stop", "to'xtatish", "to\u02BBxtatish", "to’xtatish",
                "majburiy to'xtatish", "ha", "yes"
            )

            // 1. Standart AlertDialog tasdiqlash tugmasi (android:id/button1)
            val byId = nodes.firstOrNull { n ->
                val vid = (n.viewIdResourceName ?: "").lowercase()
                n.isVisibleToUser && n.isEnabled && (vid == "android:id/button1" || vid.endsWith(":id/button1"))
            }

            // 2. Dialog ichidagi matnli tugma (Button klassi yoki bosiladigan tugma)
            val byText = if (byId == null) {
                nodes.firstOrNull { n ->
                    if (!n.isVisibleToUser || !n.isEnabled) return@firstOrNull false
                    val cls = (n.className?.toString() ?: "").lowercase()
                    val t = (n.text?.toString() ?: "").lowercase().trim()
                    if (t.isBlank() || cancelKeys.any { t == it }) return@firstOrNull false
                    val isBtnClass = cls.contains("button") || n.isClickable
                    isBtnClass && confirmKeys.any { t == it }
                }
            } else null

            val confirmBtn = byId ?: byText
            if (confirmBtn != null) {
                clickNodeOrParent(confirmBtn)
                JarvisLogBus.post("[FORCE_STOP] $appLabel butunlay to'xtatildi.")
                mainHandler.postDelayed({
                    goBack()
                    onDone(true, "Xo'p bo'ladi shepim, $appLabel butunlay o'chirildi.")
                }, 420)
            } else if (attempt < 5) {
                waitForForceStopConfirmDialog(appLabel, attempt + 1, onDone)
            } else {
                goBack()
                onDone(false, "Shepim, $appLabel ni tasdiqlash oynasi topilmadi.")
            }
        }, if (attempt == 0) 480L else 280L)
    }

    fun closeAllApps(): Boolean {
        performGlobalAction(GLOBAL_ACTION_RECENTS)
        mainHandler.postDelayed({
            val root = rootInActiveWindow
            val clicked = root?.let { clickCloseAllButton(it) } ?: false
            if (!clicked) {
                performGlobalAction(GLOBAL_ACTION_HOME)
            }
        }, 550)
        return true
    }

    private fun clickCloseAllButton(node: AccessibilityNodeInfo): Boolean {
        val text = (node.text?.toString() ?: "").lowercase()
        val desc = (node.contentDescription?.toString() ?: "").lowercase()
        val keywords = listOf("close all", "clear all", "закрыть все", "очистить", "hammasini yop", "tozalash")
        if (keywords.any { text.contains(it) || desc.contains(it) }) {
            if (clickNodeOrParent(node)) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickCloseAllButton(child)) return true
        }
        return false
    }

    // ==================== OFLAYN EKRAN OCR (ANDROID 11+ takeScreenshot + ML KIT) ====================

    private fun captureScreenOcr(onResult: (List<OcrLine>) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(emptyList())
            return
        }
        JarvisHudService.setOverlayVisible(false)
        mainHandler.postDelayed({
            try {
                takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshot: ScreenshotResult) {
                            JarvisHudService.setOverlayVisible(true)
                            val hwBuffer = screenshot.hardwareBuffer
                            val colorSpace = screenshot.colorSpace
                            var softBmp: Bitmap? = null
                            try {
                                val hwBmp = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace)
                                softBmp = hwBmp?.copy(Bitmap.Config.ARGB_8888, false)
                                hwBmp?.recycle()
                            } catch (e: Exception) {
                                JarvisLogBus.post("[OCR BMP XATO] ${e.message}")
                            } finally {
                                try { hwBuffer.close() } catch (_: Exception) {}
                            }

                            val bmp = softBmp
                            if (bmp == null) {
                                onResult(emptyList())
                                return
                            }

                            val inputImage = InputImage.fromBitmap(bmp, 0)
                            ocrClient.process(inputImage)
                                .addOnSuccessListener { visionText ->
                                    val lines = mutableListOf<OcrLine>()
                                    for (block in visionText.textBlocks) {
                                        for (line in block.lines) {
                                            val box = line.boundingBox ?: continue
                                            val txt = line.text.trim()
                                            if (txt.isNotEmpty()) {
                                                lines.add(OcrLine(txt, Rect(box)))
                                            }
                                        }
                                    }
                                    bmp.recycle()
                                    onResult(lines)
                                }
                                .addOnFailureListener { e ->
                                    bmp.recycle()
                                    JarvisLogBus.post("[OCR XATO] ${e.message}")
                                    onResult(emptyList())
                                }
                        }

                        override fun onFailure(errorCode: Int) {
                            JarvisHudService.setOverlayVisible(true)
                            JarvisLogBus.post("[OCR SCREENSHOT XATO] kod=$errorCode")
                            onResult(emptyList())
                        }
                    }
                )
            } catch (e: Exception) {
                JarvisHudService.setOverlayVisible(true)
                JarvisLogBus.post("[OCR EXCEPTION] ${e.message}")
                onResult(emptyList())
            }
        }, 120)
    }

    private fun parseChatRowsFromOcr(
        lines: List<OcrLine>,
        minYRatio: Float = 0.15f,
        maxYRatio: Float = 0.84f,
        cutoffYPx: Int? = null
    ): List<ParsedChatRow> {
        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val minY = (h * minYRatio).toInt()
        val maxY = minOf((h * maxYRatio).toInt(), cutoffYPx ?: h)
        val avatarX = (w * 0.18f).toInt()
        val rightColX = (w * 0.82f).toInt()
        val rowClusterGap = (h * 0.048f).toInt()

        val mainLines = mutableListOf<OcrLine>()
        val rightLines = mutableListOf<OcrLine>()

        for (ln in lines) {
            if (ln.centerY < minY || ln.centerY > maxY) continue
            val txt = ln.text.trim()
            if (txt.isEmpty()) continue
            // Chap tarafdagi avatar harflarini ("U", "OH", "B", "X", "AK") tashlab ketish
            if (ln.box.right <= avatarX + 25 && txt.length <= 3) continue
            if (ln.box.left >= rightColX) {
                rightLines.add(ln)
            } else {
                mainLines.add(ln)
            }
        }

        mainLines.sortWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })

        data class RawRow(var top: Int, var bottom: Int, val items: MutableList<OcrLine>)
        val clusters = mutableListOf<RawRow>()

        for (ln in mainLines) {
            val prev = clusters.lastOrNull()
            if (prev != null && (ln.box.top - prev.top) <= rowClusterGap && prev.items.size < 4) {
                prev.items.add(ln)
                prev.bottom = maxOf(prev.bottom, ln.box.bottom)
            } else {
                clusters.add(RawRow(ln.box.top, ln.box.bottom, mutableListOf(ln)))
            }
        }

        val out = mutableListOf<ParsedChatRow>()
        for (row in clusters) {
            val rowTop = row.top - 25
            val rowBottom = row.bottom + 35
            val rowMid = (row.top + row.bottom) / 2
            var unreadCount = 0

            for (rl in rightLines) {
                if (rl.centerY in rowTop..rowBottom) {
                    val t = rl.text.trim()
                    if (Regex("""^\d{1,3}$""").matches(t) && rl.centerY >= rowMid - 15) {
                        unreadCount = t.toIntOrNull() ?: 0
                    }
                }
            }

            val sortedItems = row.items.sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
            val mergedLines = mutableListOf<Pair<Int, String>>()
            val sameLineTol = (h * 0.015f).toInt()
            for (it in sortedItems) {
                val last = mergedLines.lastOrNull()
                if (last != null && abs(it.centerY - last.first) < sameLineTol) {
                    mergedLines[mergedLines.lastIndex] = Pair(last.first, "${last.second} ${it.text.trim()}")
                } else {
                    mergedLines.add(Pair(it.centerY, it.text.trim()))
                }
            }

            val rawName = mergedLines.firstOrNull()?.second?.trim().orEmpty()
            val rawPreview = mergedLines.drop(1).joinToString(" ") { it.second }.trim()
            if (rawName.isBlank() || isBlacklistedUiText(rawName)) continue

            val cleanPreview = formatLinksForSpeech(rawPreview)
            out.add(ParsedChatRow(rawName, cleanPreview, unreadCount > 0, unreadCount, rowMid))
        }
        return out
    }

    // ==================== TELEGRAM OYNA VA NODE YORDAMCHILARI ====================

    // MUHIM: Hech qachon JARVIS MainActivity yoki Samsung Launcherga qaytmaydi -> faqat Telegram bo'lsa qaytaradi!
    private fun getTelegramRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        val activePkg = active?.packageName?.toString().orEmpty()
        if (active != null && TELEGRAM_PKGS.any { activePkg.startsWith(it) }) {
            return active
        }
        try {
            for (win in windows) {
                val r = win.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (TELEGRAM_PKGS.any { pkg.startsWith(it) }) {
                    return r
                }
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun waitForTelegramReady(attempt: Int = 0, onReady: () -> Unit, onFail: () -> Unit) {
        if (getTelegramRoot() != null) {
            onReady()
            return
        }
        if (attempt >= 12) {
            onFail()
            return
        }
        mainHandler.postDelayed({
            waitForTelegramReady(attempt + 1, onReady, onFail)
        }, 350)
    }

    private fun collectNodes(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        if (root == null) return emptyList()
        val out = mutableListOf<AccessibilityNodeInfo>()
        fun dfs(n: AccessibilityNodeInfo) {
            out.add(n)
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                dfs(c)
            }
        }
        dfs(root)
        return out
    }

    private fun nodeCombinedText(node: AccessibilityNodeInfo): String {
        val parts = mutableListOf<String>()
        node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            c.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
            c.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        }
        return parts.distinct().joinToString(" | ")
    }

    private fun isBlacklistedUiText(raw: String): Boolean {
        val low = raw.lowercase().trim()
        if (low.length < 2) return true
        return TG_UI_BLACKLIST.any { low == it || (low.length <= it.length + 5 && low.startsWith(it)) }
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var cur = node
        while (cur != null) {
            if (cur.isClickable) {
                if (cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            cur = cur.parent
        }
        if (node != null) {
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.width() > 4 && r.height() > 4) {
                tapPoint(r.exactCenterX(), r.exactCenterY())
                return true
            }
        }
        return false
    }

    private fun tapPoint(x: Float, y: Float) {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 75))
            .build()
        dispatchGesture(g, null, null)
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findTelegramPackage(): String? {
        for (pkg in TELEGRAM_PKGS) {
            if (packageManager.getLaunchIntentForPackage(pkg) != null) return pkg
        }
        return null
    }

    private fun launchTelegram(): Boolean {
        val pkg = findTelegramPackage() ?: return false
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
        return true
    }

    private fun isTelegramMainListVisible(): Boolean {
        val tg = getTelegramRoot() ?: return false
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(tg)
        val mainKeys = listOf("barchasi", "shaxsiy", "guruhlar", "все чаты", "личные", "группы", "qidiruv", "поиск", "search")
        return nodes.any { n ->
            if (!n.isVisibleToUser || n.isEditable) return@any false
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.centerY() > h * 0.24f) return@any false
            val t = nodeCombinedText(n).lowercase()
            mainKeys.any { t.contains(it) }
        }
    }

    private fun findBottomEditable(useAnyActive: Boolean = false): AccessibilityNodeInfo? {
        val root = if (useAnyActive) rootInActiveWindow else getTelegramRoot()
        if (root == null) return null
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(root)
        return nodes.filter { it.isEditable && it.isVisibleToUser }
            .maxByOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.centerY() > h * 0.45f) r.centerY() + 10000 else r.centerY()
            }
    }

    private fun findTopEditable(): AccessibilityNodeInfo? {
        val tg = getTelegramRoot() ?: return null
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(tg)
        return nodes.filter { it.isEditable && it.isVisibleToUser }
            .firstOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                r.centerY() < h * 0.30f
            } ?: nodes.firstOrNull { it.isEditable && it.isVisibleToUser }
    }

    private fun clickSendButtonInChat(useAnyActive: Boolean = false): Boolean {
        val root = if (useAnyActive) rootInActiveWindow else (getTelegramRoot() ?: rootInActiveWindow)
        val h = resources.displayMetrics.heightPixels
        val w = resources.displayMetrics.widthPixels
        val nodes = collectNodes(root)
        val sendKeys = listOf("отправить", "send", "yuborish", "jo'natish")
        val byDesc = nodes.firstOrNull { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            val t = (n.text?.toString() ?: "").lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.centerY() > h * 0.45f && sendKeys.any { d.contains(it) || t == it }
        }
        if (byDesc != null && clickNodeOrParent(byDesc)) return true

        val editable = findBottomEditable(useAnyActive)
        if (editable != null) {
            val er = Rect()
            editable.getBoundsInScreen(er)
            val rightBtn = nodes.firstOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                n.isClickable && n.isVisibleToUser &&
                    r.left >= er.right - 20 &&
                    abs(r.centerY() - er.centerY()) < 120 &&
                    r.centerX() > w * 0.78f
            }
            if (rightBtn != null && clickNodeOrParent(rightBtn)) return true
            // Oxirgi zaxira: pastki o'ng yuborish tugmasiga to'g'ridan-to'g'ri bosish
            tapPoint(w * 0.92f, er.exactCenterY())
            return true
        }
        return false
    }

    private fun clickTelegramSearchButton(): Boolean {
        val dm = resources.displayMetrics
        val h = dm.heightPixels
        val w = dm.widthPixels
        val tg = getTelegramRoot()
        val nodes = collectNodes(tg)
        val searchKeys = listOf("qidiruv", "qidirish", "поиск", "search", "искать")
        val target = nodes.firstOrNull { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            val t = (n.text?.toString() ?: "").lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.centerY() < h * 0.18f && searchKeys.any { d.contains(it) || t.contains(it) }
        }
        if (target != null) {
            val r = Rect()
            target.getBoundsInScreen(r)
            if (r.width() > 4 && r.height() > 4) {
                tapPoint(r.exactCenterX(), r.exactCenterY())
                return true
            }
            if (clickNodeOrParent(target)) return true
        }
        // Aniq lupa koordinatasi (Telegram ActionBar yuqori o'ng tomoni)
        tapPoint(w * 0.80f, h * 0.068f)
        return true
    }

    private fun ensureOnTelegramMainList(onReady: () -> Unit) {
        if (isTelegramMainListVisible() && findTopEditable() == null && findBottomEditable() == null) {
            onReady()
            return
        }
        val inChatOrSearch = findBottomEditable() != null || findTopEditable() != null
        if (inChatOrSearch) {
            goBack()
            mainHandler.postDelayed({
                if (getTelegramRoot() != null && (findBottomEditable() != null || findTopEditable() != null)) {
                    goBack()
                    mainHandler.postDelayed({ onReady() }, 700)
                } else {
                    onReady()
                }
            }, 700)
        } else {
            onReady()
        }
    }

    // ==================== CHAT / WHATSAPP / TELEGRAM YUBORISH ====================

    fun sendMessageInCurrentChat(messageText: String, onDone: (Boolean, String) -> Unit) {
        mainHandler.post {
            val edit = findBottomEditable(useAnyActive = true)
            if (edit == null) {
                onDone(false, "Shepim, ekranda xabar yozish maydoni topilmadi.")
                return@post
            }
            setNodeText(edit, messageText)
            mainHandler.postDelayed({
                val sent = clickSendButtonInChat(useAnyActive = true)
                if (sent) {
                    onDone(true, "Xo'p bo'ladi shepim, xabar jo'natildi.")
                } else {
                    onDone(false, "Shepim, matn yozildi lekin yuborish tugmasi topilmadi.")
                }
            }, 450)
        }
    }

    fun clickWhatsAppSend(fallbackText: String, targetLabel: String, onDone: (Boolean, String) -> Unit) {
        mainHandler.postDelayed({
            val edit = findBottomEditable(useAnyActive = true)
            if (edit != null && edit.text.isNullOrBlank() && fallbackText.isNotBlank()) {
                setNodeText(edit, fallbackText)
            }
            mainHandler.postDelayed({
                val sent = clickSendButtonInChat(useAnyActive = true)
                if (sent) {
                    onDone(true, "Xo'p bo'ladi shepim, WhatsApp orqali $targetLabel ga xabar jo'natildi.")
                } else {
                    onDone(false, "Shepim, WhatsApp ochildi, yuborish tugmasini qo'lda bosib qo'ying.")
                }
            }, 600)
        }, 1800)
    }

    fun sendTelegramAfterDeepLink(messageText: String, targetLabel: String, onDone: (Boolean, String) -> Unit) {
        waitForTelegramReady(
            onReady = {
                mainHandler.postDelayed({
                    val edit = findBottomEditable()
                    if (edit == null) {
                        onDone(false, "Shepim, $targetLabel ning Telegram chati ochilmadi.")
                        return@postDelayed
                    }
                    setNodeText(edit, messageText)
                    mainHandler.postDelayed({
                        val sent = clickSendButtonInChat()
                        if (sent) {
                            MessengerInbox.lastActiveSender = targetLabel
                            MessengerInbox.lastActiveApp = "Telegram"
                            onDone(true, "Xo'p bo'ladi shepim, Telegramda $targetLabel ga xabar jo'natildi.")
                        } else {
                            onDone(false, "Shepim, matn yozildi, yuborish tugmasini bosib qo'ying.")
                        }
                    }, 500)
                }, 900)
            },
            onFail = { onDone(false, "Shepim, Telegram chati ochilmadi.") }
        )
    }

    // ==================== TELEGRAM QIDIRUV (OCR + GLOBAL SEARCH BLOKI) ====================

    fun openTelegramChatViaSearch(
        queries: List<String>,
        onOpened: (Boolean, String) -> Unit
    ) {
        if (!launchTelegram()) {
            onOpened(false, "Shepim, telefonda Telegram ilovasi topilmadi.")
            return
        }
        waitForTelegramReady(
            onReady = {
                mainHandler.postDelayed({
                    ensureOnTelegramMainList {
                        startTelegramSearchFlow(queries, 0, onOpened)
                    }
                }, 400)
            },
            onFail = { onOpened(false, "Shepim, Telegram ochilishi kechikdi, qayta urinib ko'ring.") }
        )
    }

    private fun startTelegramSearchFlow(
        queries: List<String>,
        index: Int,
        onOpened: (Boolean, String) -> Unit
    ) {
        if (index >= queries.size) {
            onOpened(false, "Shepim, shaxsiy chatlaringizda ${queries.firstOrNull() ?: "bu chat"} topilmadi.")
            return
        }
        val existingSearchBox = findTopEditable()
        if (existingSearchBox == null) {
            clickTelegramSearchButton()
            mainHandler.postDelayed({
                if (findTopEditable() == null) {
                    // 2-urinish: lupa koordinatasiga qayta bosish
                    val dm = resources.displayMetrics
                    tapPoint(dm.widthPixels * 0.80f, dm.heightPixels * 0.068f)
                    mainHandler.postDelayed({
                        typeAndPickTelegramSearch(queries, index, onOpened)
                    }, 750)
                } else {
                    typeAndPickTelegramSearch(queries, index, onOpened)
                }
            }, 750)
        } else {
            typeAndPickTelegramSearch(queries, index, onOpened)
        }
    }

    private fun typeAndPickTelegramSearch(
        queries: List<String>,
        index: Int,
        onOpened: (Boolean, String) -> Unit
    ) {
        val query = queries[index]
        val box = findTopEditable()
        if (box == null) {
            onOpened(false, "Shepim, Telegram qidiruv maydoni ochilmadi.")
            return
        }
        setNodeText(box, query)
        mainHandler.postDelayed({
            val dm = resources.displayMetrics
            val w = dm.widthPixels
            val h = dm.heightPixels
            val allowGlobal = query.startsWith("@")

            captureScreenOcr { ocrLines ->
                // 1. "Global qidiruv" / "Глобальный поиск" / "Xabarlar" chizig'ini topish -> begona kanallar bloklanadi!
                var cutoffY = (h * 0.86f).toInt()
                if (!allowGlobal) {
                    val dividerKeys = listOf(
                        "global qidiruv", "global search", "глобальный поиск",
                        "xabarlar", "сообщения", "messages"
                    )
                    for (ln in ocrLines) {
                        if (ln.box.top < h * 0.14f || ln.box.top >= cutoffY) continue
                        val t = ln.text.lowercase().trim()
                        if (t.length in 5..32 && dividerKeys.any { t == it || t.startsWith(it) }) {
                            cutoffY = ln.box.top
                        }
                    }
                }

                // 2. Faqat chiziqdan TEPADAGI o'z chatlaringiz/guruhlaringiz orasidan qidirish
                val rows = parseChatRowsFromOcr(ocrLines, minYRatio = 0.15f, maxYRatio = 0.85f, cutoffYPx = cutoffY)
                val matchedRow = rows.firstOrNull { row ->
                    FuzzyMatcher.isNameSimilar(query.removePrefix("@"), row.name) ||
                        queries.any { qv -> FuzzyMatcher.isNameSimilar(qv.removePrefix("@"), row.name) }
                }

                if (matchedRow != null) {
                    JarvisLogBus.post("[TG OCR TOPILDI] ${matchedRow.name} (y=${matchedRow.centerY})")
                    tapPoint(w * 0.45f, matchedRow.centerY.toFloat())
                    mainHandler.postDelayed({
                        onOpened(true, matchedRow.name)
                    }, 950)
                } else if (index + 1 < queries.size) {
                    startTelegramSearchFlow(queries, index + 1, onOpened)
                } else {
                    onOpened(false, "Shepim, shaxsiy chatlaringizda ${queries.firstOrNull() ?: query} nomli odam yoki guruh topilmadi.")
                }
            }
        }, 1150)
    }

    fun sendTelegramViaSearch(
        queries: List<String>,
        messageText: String,
        onDone: (Boolean, String) -> Unit
    ) {
        openTelegramChatViaSearch(queries) { ok, labelOrErr ->
            if (!ok) {
                onDone(false, labelOrErr)
                return@openTelegramChatViaSearch
            }
            val edit = findBottomEditable()
            if (edit == null) {
                onDone(false, "Shepim, $labelOrErr chati ochildi lekin yozish maydoni topilmadi.")
                return@openTelegramChatViaSearch
            }
            setNodeText(edit, messageText)
            mainHandler.postDelayed({
                val sent = clickSendButtonInChat()
                if (sent) {
                    MessengerInbox.lastActiveSender = labelOrErr
                    MessengerInbox.lastActiveApp = "Telegram"
                    onDone(true, "Xo'p bo'ladi shepim, Telegramda $labelOrErr ga \"$messageText\" deb yozib jo'natdim.")
                } else {
                    onDone(false, "Shepim, $labelOrErr ga matn yozildi, yuborish tugmasini bosing.")
                }
            }, 500)
        }
    }

    fun openAndReadTelegramChat(
        queries: List<String>,
        onDone: (String) -> Unit
    ) {
        openTelegramChatViaSearch(queries) { ok, labelOrErr ->
            if (!ok) {
                onDone(labelOrErr)
                return@openTelegramChatViaSearch
            }
            mainHandler.postDelayed({
                readOpenChatMessagesOcr(labelOrErr, isGroup = false, onDone = onDone)
            }, 900)
        }
    }

    // ==================== SHAXSIY / GURUHLAR PAPKALARIGA KIRISH VA OCR O'QISH ====================

    fun openTelegramFolderTab(
        folderType: String,   // "personal" yoki "groups"
        readRows: Boolean,
        onDone: (String) -> Unit
    ) {
        if (!launchTelegram()) {
            onDone("Shepim, telefonda Telegram ilovasi topilmadi.")
            return
        }
        waitForTelegramReady(
            onReady = {
                mainHandler.postDelayed({
                    ensureOnTelegramMainList {
                        selectFolderTabAndProcess(folderType, readRows, onDone)
                    }
                }, 400)
            },
            onFail = { onDone("Shepim, Telegram ochilmadi, qayta urinib ko'ring.") }
        )
    }

    private fun extractUnreadCountFromTab(tabText: String): Int? {
        val m = Regex("""(\d+)\s*(?:ta\s*)?(?:o'qilmagan|oqilmagan|непрочитан|unread)""", RegexOption.IGNORE_CASE).find(tabText)
        return m?.groupValues?.get(1)?.toIntOrNull()
    }

    private fun selectFolderTabAndProcess(
        folderType: String,
        readRows: Boolean,
        onDone: (String) -> Unit
    ) {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(getTelegramRoot())
        val tabKeys = if (folderType == "groups") {
            listOf("guruhlar", "guruxlar", "guruh", "группы", "groups")
        } else {
            listOf("shaxsiy", "shahsiy", "личные", "личка", "personal", "private")
        }
        val sectionName = if (folderType == "groups") "guruhlaringiz" else "shaxsiyingiz"

        val tab = nodes.firstOrNull { n ->
            val t = nodeCombinedText(n).lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.top > h * 0.06f && r.centerY() < h * 0.24f &&
                tabKeys.any { t.contains(it) }
        }
        val tabUnreadTotal = tab?.let { extractUnreadCountFromTab(nodeCombinedText(it)) }

        if (tab != null) {
            val r = Rect()
            tab.getBoundsInScreen(r)
            if (r.width() > 4 && r.height() > 4) {
                tapPoint(r.exactCenterX(), r.exactCenterY())
            } else {
                clickNodeOrParent(tab)
            }
            mainHandler.postDelayed({
                if (readRows) {
                    scanChatListRowsOcr(sectionName, tabUnreadTotal, onDone)
                } else {
                    onDone("Xo'p bo'ladi shepim, Telegramda $sectionName bo'limiga kirildi.")
                }
            }, 950)
        } else {
            if (readRows) {
                scanChatListRowsOcr(sectionName, tabUnreadTotal, onDone)
            } else {
                onDone("Xo'p bo'ladi shepim, Telegram ochildi.")
            }
        }
    }

    private fun scanChatListRowsOcr(sectionName: String, tabUnreadTotal: Int?, onDone: (String) -> Unit) {
        captureScreenOcr { ocrLines ->
            val rows = parseChatRowsFromOcr(ocrLines)
            val unreadRows = rows.filter { it.unread }

            if (unreadRows.isNotEmpty()) {
                val top = unreadRows.take(4)
                val first = top.first()
                MessengerInbox.lastActiveSender = first.name
                MessengerInbox.lastActiveApp = "Telegram"
                val desc = top.joinToString(". ") { r ->
                    if (r.preview.isNotBlank()) "${r.name} — ${r.preview}" else r.name
                }
                val countLabel = tabUnreadTotal ?: unreadRows.size
                onDone("Shepim, ${sectionName}da $countLabel ta o'qilmagan xabar bor: $desc.")
            } else if (rows.isNotEmpty()) {
                val top = rows.take(4)
                val first = top.first()
                MessengerInbox.lastActiveSender = first.name
                MessengerInbox.lastActiveApp = "Telegram"
                val desc = top.joinToString(". ") { r ->
                    if (r.preview.isNotBlank()) "${r.name} — ${r.preview}" else r.name
                }
                val prefix = if (tabUnreadTotal != null && tabUnreadTotal > 0) {
                    "Shepim, ${sectionName}da $tabUnreadTotal ta o'qilmagan xabar bor. Ekrandagi yuqori chatlar: "
                } else {
                    "Shepim, ${sectionName}dagi oxirgi chatlar: "
                }
                onDone("$prefix$desc.")
            } else {
                val countHint = if (tabUnreadTotal != null && tabUnreadTotal > 0) {
                    " ($tabUnreadTotal ta o'qilmagan bor)"
                } else ""
                onDone("Shepim, ${sectionName} bo'limi ochildi$countHint, lekin ekrandan matn o'qib bo'lmadi.")
            }
        }
    }

    // ==================== ANIQ GURUHNI TOPISH (AVVAL GURUHLAR OCR, BO'LMASA QIDIRUV OCR) ====================

    fun readTelegramGroupMessages(groupQueries: List<String>, onDone: (String) -> Unit) {
        if (!launchTelegram()) {
            onDone("Shepim, telefonda Telegram ilovasi topilmadi.")
            return
        }
        waitForTelegramReady(
            onReady = {
                mainHandler.postDelayed({
                    ensureOnTelegramMainList {
                        val h = resources.displayMetrics.heightPixels
                        val nodes = collectNodes(getTelegramRoot())
                        val tabKeys = listOf("guruhlar", "guruxlar", "guruh", "группы", "groups")
                        val tab = nodes.firstOrNull { n ->
                            val t = nodeCombinedText(n).lowercase()
                            val r = Rect()
                            n.getBoundsInScreen(r)
                            n.isVisibleToUser && r.top > h * 0.06f && r.centerY() < h * 0.24f &&
                                tabKeys.any { t.contains(it) }
                        }
                        if (tab != null) {
                            val r = Rect()
                            tab.getBoundsInScreen(r)
                            if (r.width() > 4 && r.height() > 4) tapPoint(r.exactCenterX(), r.exactCenterY())
                            else clickNodeOrParent(tab)
                            mainHandler.postDelayed({
                                findGroupInVisibleOcrOrSearch(groupQueries, onDone)
                            }, 900)
                        } else {
                            findGroupInVisibleOcrOrSearch(groupQueries, onDone)
                        }
                    }
                }, 400)
            },
            onFail = { onDone("Shepim, Telegram ochilmadi, qayta urinib ko'ring.") }
        )
    }

    private fun findGroupInVisibleOcrOrSearch(
        groupQueries: List<String>,
        onDone: (String) -> Unit
    ) {
        val w = resources.displayMetrics.widthPixels
        captureScreenOcr { ocrLines ->
            val rows = parseChatRowsFromOcr(ocrLines)
            val matched = rows.firstOrNull { row ->
                groupQueries.any { q -> FuzzyMatcher.isNameSimilar(q, row.name) }
            }
            if (matched != null) {
                JarvisLogBus.post("[TG GURUH OCR] Topildi: ${matched.name}")
                tapPoint(w * 0.45f, matched.centerY.toFloat())
                mainHandler.postDelayed({
                    readOpenChatMessagesOcr(matched.name, isGroup = true, onDone = onDone)
                }, 1050)
            } else {
                // Guruhlar ro'yxatida ekranda ko'rinmasa -> Qidiruv orqali topamiz
                startTelegramSearchFlow(groupQueries, 0) { ok, labelOrErr ->
                    if (!ok) {
                        onDone(labelOrErr)
                        return@startTelegramSearchFlow
                    }
                    mainHandler.postDelayed({
                        readOpenChatMessagesOcr(labelOrErr, isGroup = true, onDone = onDone)
                    }, 950)
                }
            }
        }
    }

    private fun readOpenChatMessagesOcr(chatLabel: String, isGroup: Boolean, onDone: (String) -> Unit) {
        MessengerInbox.lastActiveSender = chatLabel
        MessengerInbox.lastActiveApp = "Telegram"
        val kind = if (isGroup) "guruhi" else "chati"

        captureScreenOcr { ocrLines ->
            val dm = resources.displayMetrics
            val h = dm.heightPixels
            val minY = (h * 0.13f).toInt()
            val maxY = (h * 0.85f).toInt()

            val msgLines = ocrLines
                .filter { it.centerY in minY..maxY }
                .sortedWith(compareBy<OcrLine> { it.box.top }.thenBy { it.box.left })
                .map { it.text.trim() }
                .filter { t ->
                    t.length >= 2 &&
                        !Regex("""^\d{1,2}:\d{2}$""").matches(t) &&
                        !Regex("""^\d{1,2}-[a-zа-я']+$""", RegexOption.IGNORE_CASE).matches(t) &&
                        !isBlacklistedUiText(t)
                }

            if (msgLines.isEmpty()) {
                onDone("Shepim, $chatLabel $kind ochildi, lekin ekrandan xabar matni topilmadi.")
                return@captureScreenOcr
            }

            // Ovozli xabar borligini aniqlash (masalan: "0:15", "0:08", "Голосовое", "Ovozli")
            val hasVoice = msgLines.any { ln ->
                val low = ln.lowercase()
                low.contains("голосовое") || low.contains("ovozli") || low.contains("voice") ||
                    Regex("""^0:\d{2}$""").matches(ln)
            }

            val cleaned = msgLines.takeLast(8).map { ln ->
                formatLinksForSpeech(ln)
                    .replace(Regex("""\b\d{1,2}:\d{2}\b"""), "")
                    .replace(Regex("""\s+"""), " ")
                    .trim()
            }.filter { it.length >= 2 }.takeLast(5)

            val voiceHint = if (hasVoice) " Ovozli xabar ham bor, ochib eshittiraymi, shepim?" else ""
            onDone("Shepim, $chatLabel ${kind}dagi oxirgi xabarlar: ${cleaned.joinToString(". ")}.$voiceHint")
        }
    }

    private fun formatLinksForSpeech(s: String): String {
        return Regex("""https?://\S+""", RegexOption.IGNORE_CASE).replace(s) { m ->
            val u = m.value.lowercase()
            when {
                u.contains("instagram.com") -> "Instagram havolasi"
                u.contains("youtube.com") || u.contains("youtu.be") -> "YouTube havolasi"
                u.contains("t.me") -> "Telegram havolasi"
                else -> "havola"
            }
        }
    }

    fun playLatestVoiceMessageInOpenChat(onDone: (Boolean, String) -> Unit) {
        mainHandler.post {
            val dm = resources.displayMetrics
            val h = dm.heightPixels
            val nodes = collectNodes(getTelegramRoot())
            val voiceKeys = listOf("голосовое сообщение", "voice message", "ovozli xabar", "воспроизвести", "play voice", "аудиосообщение")

            val voiceNode = nodes.filter { n ->
                val d = (n.contentDescription?.toString() ?: "").lowercase()
                val t = (n.text?.toString() ?: "").lowercase()
                val r = Rect()
                n.getBoundsInScreen(r)
                n.isVisibleToUser && r.top > h * 0.12f && r.bottom < h * 0.88f &&
                    voiceKeys.any { d.contains(it) || t.contains(it) }
            }.maxByOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                r.bottom
            }

            if (voiceNode != null) {
                val r = Rect()
                voiceNode.getBoundsInScreen(r)
                val playX = r.left + minOf(r.width() * 0.16f, 95f)
                tapPoint(playX, r.exactCenterY())
                onDone(true, "Xo'p bo'ladi shepim, ovozli xabar qo'yildi.")
                return@post
            }

            // Zaxira: OCR orqali "0:12" kabi ovozli xabar vaqtini topib chap tarafidagi Play tugmasini bosish
            captureScreenOcr { lines ->
                val durLine = lines.filter { ln ->
                    ln.centerY in (h * 0.14f).toInt()..(h * 0.84f).toInt() &&
                        Regex("""^\d:\d{2}$""").matches(ln.text.trim())
                }.maxByOrNull { it.centerY }

                if (durLine != null) {
                    val playX = maxOf(60f, durLine.box.left - 80f)
                    tapPoint(playX, durLine.centerY.toFloat())
                    onDone(true, "Xo'p bo'ladi shepim, ovozli xabar qo'yildi.")
                } else {
                    onDone(false, "Shepim, hozirgi ochiq chatda ovozli xabar topilmadi.")
                }
            }
        }
    }

    fun clickSkipAd(): Boolean {
        val nodes = collectNodes(rootInActiveWindow)
        val keys = listOf("пропустить", "skip ad", "skip", "o'tkazib yuborish", "o'tkazish")
        val btn = nodes.firstOrNull { n ->
            val t = (n.text?.toString() ?: "").lowercase()
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            n.isVisibleToUser && keys.any { t.contains(it) || d.contains(it) }
        }
        return clickNodeOrParent(btn)
    }

    fun swipeNextShort() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val path = Path().apply {
            moveTo(x, dm.heightPixels * 0.76f)
            lineTo(x, dm.heightPixels * 0.22f)
        }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 220)).build(), null, null)
    }

    fun swipePrevShort() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val path = Path().apply {
            moveTo(x, dm.heightPixels * 0.24f)
            lineTo(x, dm.heightPixels * 0.78f)
        }
        dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 220)).build(), null, null)
    }

    fun clickLikeOrDoubleTap() {
        val nodes = collectNodes(rootInActiveWindow)
        val keys = listOf("нравится", "like", "yoqdi", "мне нравится")
        val likeBtn = nodes.firstOrNull { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            val t = (n.text?.toString() ?: "").lowercase()
            n.isVisibleToUser && keys.any { d.contains(it) || t == it }
        }
        if (likeBtn != null && clickNodeOrParent(likeBtn)) return

        val dm = resources.displayMetrics
        val cx = dm.widthPixels * 0.5f
        val cy = dm.heightPixels * 0.45f
        tapPoint(cx, cy)
        mainHandler.postDelayed({ tapPoint(cx, cy) }, 110)
    }
}
