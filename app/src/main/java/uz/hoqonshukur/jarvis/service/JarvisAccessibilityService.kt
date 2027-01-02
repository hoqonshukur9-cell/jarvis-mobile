package uz.hoqonshukur.jarvis.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class JarvisAccessibilityService : AccessibilityService() {

    companion object {
        var instance: JarvisAccessibilityService? = null
        var currentForegroundPackage: String = ""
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
            if (node.isClickable) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return true
            }
            var parent = node.parent
            while (parent != null) {
                if (parent.isClickable) {
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    return true
                }
                parent = parent.parent
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickCloseAllButton(child)) return true
        }
        return false
    }
}
