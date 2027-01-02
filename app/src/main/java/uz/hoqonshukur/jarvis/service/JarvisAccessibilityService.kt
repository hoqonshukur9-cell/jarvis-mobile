package uz.hoqonshukur.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import uz.hoqonshukur.jarvis.core.FuzzyMatcher
import uz.hoqonshukur.jarvis.core.JarvisLogBus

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
    }

    private val mainHandler = Handler(Looper.getMainLooper())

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
            .addStroke(GestureDescription.StrokeDescription(p, 0, 70))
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

    private fun findBottomEditable(): AccessibilityNodeInfo? {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(rootInActiveWindow)
        return nodes.filter { it.isEditable && it.isVisibleToUser }
            .maxByOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.centerY() > h * 0.45f) r.centerY() + 10000 else r.centerY()
            }
    }

    private fun findTopEditable(): AccessibilityNodeInfo? {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(rootInActiveWindow)
        return nodes.filter { it.isEditable && it.isVisibleToUser }
            .firstOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                r.centerY() < h * 0.30f
            } ?: nodes.firstOrNull { it.isEditable && it.isVisibleToUser }
    }

    private fun clickSendButtonInChat(): Boolean {
        val h = resources.displayMetrics.heightPixels
        val w = resources.displayMetrics.widthPixels
        val nodes = collectNodes(rootInActiveWindow)
        val sendKeys = listOf("отправить", "send", "yuborish", "jo'natish")
        val byDesc = nodes.firstOrNull { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            val t = (n.text?.toString() ?: "").lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.centerY() > h * 0.45f && sendKeys.any { d.contains(it) || t == it }
        }
        if (byDesc != null && clickNodeOrParent(byDesc)) return true

        val editable = findBottomEditable()
        if (editable != null) {
            val er = Rect()
            editable.getBoundsInScreen(er)
            val rightBtn = nodes.firstOrNull { n ->
                val r = Rect()
                n.getBoundsInScreen(r)
                n.isClickable && n.isVisibleToUser &&
                    r.left >= er.right - 20 &&
                    kotlin.math.abs(r.centerY() - er.centerY()) < 120 &&
                    r.centerX() > w * 0.78f
            }
            if (rightBtn != null && clickNodeOrParent(rightBtn)) return true
        }
        return false
    }

    private fun clickTelegramSearchButton(): Boolean {
        val h = resources.displayMetrics.heightPixels
        val w = resources.displayMetrics.widthPixels
        val nodes = collectNodes(rootInActiveWindow)
        val searchKeys = listOf("поиск", "search", "qidiruv", "qidirish", "искать")
        val target = nodes.firstOrNull { n ->
            val d = (n.contentDescription?.toString() ?: "").lowercase()
            val t = (n.text?.toString() ?: "").lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.centerY() < h * 0.22f && searchKeys.any { d.contains(it) || t.contains(it) }
        }
        if (target != null) return clickNodeOrParent(target)

        val topRight = nodes.filter { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isClickable && n.isVisibleToUser && r.centerY() < h * 0.16f && r.centerX() > w * 0.75f
        }.maxByOrNull { n ->
            val r = Rect()
            n.getBoundsInScreen(r)
            r.centerX()
        }
        return clickNodeOrParent(topRight)
    }

    fun sendMessageInCurrentChat(messageText: String, onDone: (Boolean, String) -> Unit) {
        mainHandler.post {
            val edit = findBottomEditable()
            if (edit == null) {
                onDone(false, "Shepim, ekranda xabar yozish maydoni topilmadi.")
                return@post
            }
            setNodeText(edit, messageText)
            mainHandler.postDelayed({
                val sent = clickSendButtonInChat()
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
            val edit = findBottomEditable()
            if (edit != null && edit.text.isNullOrBlank() && fallbackText.isNotBlank()) {
                setNodeText(edit, fallbackText)
            }
            mainHandler.postDelayed({
                val sent = clickSendButtonInChat()
                if (sent) {
                    onDone(true, "Xo'p bo'ladi shepim, WhatsApp orqali $targetLabel ga xabar jo'natildi.")
                } else {
                    onDone(false, "Shepim, WhatsApp ochildi, yuborish tugmasini qo'lda bosib qo'ying.")
                }
            }, 600)
        }, 1800)
    }

    fun sendTelegramAfterDeepLink(messageText: String, targetLabel: String, onDone: (Boolean, String) -> Unit) {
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
        }, 1800)
    }

    fun openTelegramChatViaSearch(
        queries: List<String>,
        onOpened: (Boolean, String) -> Unit
    ) {
        if (!launchTelegram()) {
            onOpened(false, "Shepim, telefonda Telegram ilovasi topilmadi.")
            return
        }
        mainHandler.postDelayed({
            val inChat = findBottomEditable() != null
            if (inChat) {
                goBack()
                mainHandler.postDelayed({
                    startTelegramSearchFlow(queries, 0, onOpened)
                }, 650)
            } else {
                startTelegramSearchFlow(queries, 0, onOpened)
            }
        }, 1100)
    }

    private fun startTelegramSearchFlow(
        queries: List<String>,
        index: Int,
        onOpened: (Boolean, String) -> Unit
    ) {
        if (index >= queries.size) {
            onOpened(false, "Shepim, Telegram qidiruvida ${queries.firstOrNull() ?: "bu chat"} topilmadi.")
            return
        }
        val existingSearchBox = findTopEditable()
        if (existingSearchBox == null) {
            clickTelegramSearchButton()
            mainHandler.postDelayed({
                typeAndPickTelegramSearch(queries, index, onOpened)
            }, 700)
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
            val h = resources.displayMetrics.heightPixels
            val nodes = collectNodes(rootInActiveWindow)
            val candidates = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
            for (n in nodes) {
                if (!n.isVisibleToUser || n.isEditable) continue
                val r = Rect()
                n.getBoundsInScreen(r)
                if (r.top < h * 0.14f || r.bottom > h * 0.88f || r.height() < 55) continue
                val txt = nodeCombinedText(n)
                if (txt.length < 2) continue
                val low = txt.lowercase()
                if (low.startsWith("глобальный поиск") || low.startsWith("global search") || low == "очистить") continue
                if (n.isClickable || n.parent?.isClickable == true) {
                    candidates.add(Pair(n, txt))
                }
            }

            val matched = candidates.firstOrNull { (_, txt) ->
                FuzzyMatcher.isNameSimilar(query, txt) ||
                    queries.any { qv -> FuzzyMatcher.isNameSimilar(qv, txt) }
            }

            if (matched != null) {
                val label = matched.second.split(" | ").firstOrNull()?.take(40) ?: query
                clickNodeOrParent(matched.first)
                mainHandler.postDelayed({
                    onOpened(true, label)
                }, 900)
            } else if (index + 1 < queries.size) {
                startTelegramSearchFlow(queries, index + 1, onOpened)
            } else {
                onOpened(false, "Shepim, Telegramda $query nomli chat yoki guruh topilmadi.")
            }
        }, 1000)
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

    fun readTelegramPersonalUnread(onDone: (String) -> Unit) {
        if (!launchTelegram()) {
            onDone("Shepim, telefonda Telegram ilovasi topilmadi.")
            return
        }
        mainHandler.postDelayed({
            if (findBottomEditable() != null) {
                goBack()
                mainHandler.postDelayed({ selectShaxsiyTabAndRead(onDone) }, 650)
            } else {
                selectShaxsiyTabAndRead(onDone)
            }
        }, 1100)
    }

    private fun selectShaxsiyTabAndRead(onDone: (String) -> Unit) {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(rootInActiveWindow)
        val tabKeys = listOf("shaxsiy", "shahsiy", "личные", "личка", "personal", "private")
        val tab = nodes.firstOrNull { n ->
            val t = nodeCombinedText(n).lowercase()
            val r = Rect()
            n.getBoundsInScreen(r)
            n.isVisibleToUser && r.centerY() < h * 0.28f && tabKeys.any { t.contains(it) }
        }
        if (tab != null) {
            clickNodeOrParent(tab)
            mainHandler.postDelayed({ scanPersonalChatRows(onDone) }, 750)
        } else {
            scanPersonalChatRows(onDone)
        }
    }

    private fun scanPersonalChatRows(onDone: (String) -> Unit) {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(rootInActiveWindow)
        val unreadRows = mutableListOf<String>()
        val recentRows = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        for (n in nodes) {
            if (!n.isVisibleToUser || !n.isClickable) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < h * 0.16f || r.bottom > h * 0.92f || r.height() < 75) continue
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val combined = if (desc.length >= 4) desc else nodeCombinedText(n)
            if (combined.length < 4 || !seen.add(combined)) continue

            val low = combined.lowercase()
            val isUnread = low.contains("непрочитан") || low.contains("unread") ||
                low.contains("o'qilmagan") || Regex("""\b\d+\s*(?:новы|unread|сообщ)""").containsMatchIn(low)

            val cleaned = cleanTelegramRowPreview(combined)
            if (cleaned.isBlank()) continue
            if (isUnread) {
                unreadRows.add(cleaned)
            } else if (recentRows.size < 4) {
                recentRows.add(cleaned)
            }
        }

        if (unreadRows.isNotEmpty()) {
            val top = unreadRows.take(4)
            val firstName = top.first().substringBefore(":").substringBefore(",").trim()
            if (firstName.isNotBlank()) {
                MessengerInbox.lastActiveSender = firstName
                MessengerInbox.lastActiveApp = "Telegram"
            }
            onDone("Shepim, shaxsiyingizda ${unreadRows.size} ta o'qilmagan chat bor: ${top.joinToString(". ")}.")
        } else if (recentRows.isNotEmpty()) {
            val firstName = recentRows.first().substringBefore(":").substringBefore(",").trim()
            if (firstName.isNotBlank()) {
                MessengerInbox.lastActiveSender = firstName
                MessengerInbox.lastActiveApp = "Telegram"
            }
            onDone("Shepim, shaxsiyingizdagi oxirgi xabarlar: ${recentRows.take(3).joinToString(". ")}.")
        } else {
            onDone("Shepim, shaxsiy chatlarda o'qish uchun xabar topilmadi.")
        }
    }

    private fun cleanTelegramRowPreview(raw: String): String {
        val parts = raw.split(Regex("""[\n|,]+"""))
            .map { it.trim() }
            .filter { p ->
                p.isNotEmpty() &&
                    !Regex("""^\d{1,2}:\d{2}$""").matches(p) &&
                    !Regex("""^(?:вт|ср|чт|пт|сб|вс|пн|вчера|сегодня)$""", RegexOption.IGNORE_CASE).matches(p)
            }
        if (parts.isEmpty()) return ""
        val name = parts.first().take(30)
        val preview = parts.drop(1).firstOrNull()?.take(70).orEmpty()
        return if (preview.isNotBlank()) "$name: $preview" else name
    }

    fun readTelegramGroupMessages(groupQueries: List<String>, onDone: (String) -> Unit) {
        openTelegramChatViaSearch(groupQueries) { ok, labelOrErr ->
            if (!ok) {
                onDone(labelOrErr)
                return@openTelegramChatViaSearch
            }
            mainHandler.postDelayed({
                val summary = parseVisibleGroupMessages(labelOrErr)
                MessengerInbox.lastActiveSender = labelOrErr
                MessengerInbox.lastActiveApp = "Telegram"
                onDone(summary)
            }, 950)
        }
    }

    private fun parseVisibleGroupMessages(groupLabel: String): String {
        val h = resources.displayMetrics.heightPixels
        val nodes = collectNodes(rootInActiveWindow)
        val rawItems = mutableListOf<Pair<Int, String>>()
        val seen = mutableSetOf<String>()

        for (n in nodes) {
            if (!n.isVisibleToUser || n.isEditable) continue
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.top < h * 0.13f || r.bottom > h * 0.86f || r.height() < 40) continue
            val desc = n.contentDescription?.toString()?.trim().orEmpty()
            val txt = n.text?.toString()?.trim().orEmpty()
            val body = if (desc.length >= txt.length) desc else txt
            if (body.length < 3 || !seen.add(body)) continue
            if (Regex("""^\d{1,2}:\d{2}$""").matches(body)) continue
            if (Regex("""^\d{1,2}\s+[а-яa-z']+""", RegexOption.IGNORE_CASE).matches(body) && body.length < 16) continue
            rawItems.add(Pair(r.top, body))
        }

        val sorted = rawItems.sortedBy { it.first }.map { it.second }.takeLast(5)
        if (sorted.isEmpty()) {
            return "Shepim, $groupLabel guruhi ochildi, lekin ekrandan xabar matni o'qilmadi."
        }

        var hasVoice = false
        val sentences = mutableListOf<String>()
        for (item in sorted) {
            val low = item.lowercase()
            val isVoice = low.contains("голосовое сообщение") || low.contains("voice message") ||
                low.contains("ovozli xabar") || low.contains("аудиосообщение")
            val isReply = low.contains("в ответ") || low.contains("reply to") || low.contains("ответ на") || low.contains("javob")

            val cleaned = item
                .replace(Regex("""\b\d{1,2}:\d{2}\b"""), "")
                .replace("Прочитано", "", ignoreCase = true)
                .replace("Отправлено", "", ignoreCase = true)
                .replace("Получено", "", ignoreCase = true)
                .replace(Regex("""\s+"""), " ")
                .trim()
                .take(120)

            if (cleaned.isBlank()) continue
            if (isVoice) {
                hasVoice = true
                val author = cleaned.substringBefore(",").substringBefore(":").take(28).trim()
                if (author.isNotBlank() && !author.lowercase().contains("голосовое") && !author.lowercase().contains("voice")) {
                    sentences.add("$author ovozli xabar jo'natibdi")
                } else {
                    sentences.add("Ovozli xabar jo'natilibdi")
                }
            } else if (isReply) {
                sentences.add("Javob xabari: $cleaned")
            } else {
                sentences.add(cleaned)
            }
        }

        val voicePrompt = if (hasVoice) " Ovozli xabarni ochib eshittiraymi, shepim?" else ""
        return "Shepim, $groupLabel guruhidagi oxirgi xabarlar: ${sentences.joinToString(". ")}.$voicePrompt"
    }

    fun playLatestVoiceMessageInOpenChat(onDone: (Boolean, String) -> Unit) {
        mainHandler.post {
            val h = resources.displayMetrics.heightPixels
            val nodes = collectNodes(rootInActiveWindow)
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

            if (voiceNode == null) {
                onDone(false, "Shepim, hozirgi ochiq chatda ovozli xabar topilmadi.")
                return@post
            }

            val r = Rect()
            voiceNode.getBoundsInScreen(r)
            val playX = r.left + minOf(r.width() * 0.16f, 95f)
            val playY = r.exactCenterY()
            tapPoint(playX, playY)
            JarvisLogBus.post("[VOICE MSG] Ovozli xabar ochildi (${playX.toInt()}, ${playY.toInt()})")
            onDone(true, "Xo'p bo'ladi shepim, ovozli xabar qo'yildi.")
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
