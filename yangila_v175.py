import datetime
import pathlib
import re
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parent
APP_MAIN = ROOT / "app" / "src" / "main"
JAVA_BASE = APP_MAIN / "java" / "uz" / "hoqonshukur" / "jarvis"
BACKUP_DIR = ROOT / "_backups" / f"v1.7.5_{datetime.datetime.now().strftime('%Y%m%d_%H%M%S')}"

FORCE_STOP_CODE = '    // ==================== ILOVANI BUTUNLAY O\'CHIRISH (FORCE STOP + PiP KILL) ====================\n\n    fun forceStopApp(packageName: String, appLabel: String, onDone: (Boolean, String) -> Unit) {\n        // 1-qadam: Agar video/musiqa (masalan YouTube PiP) ketayotgan bo\'lsa, darhol to\'xtatish\n        try {\n            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager\n            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))\n            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))\n            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_STOP))\n            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_STOP))\n        } catch (_: Exception) {\n        }\n\n        // 2-qadam: Tizim Sozlamalarida aynan shu ilovaning App Info oynasini ochish\n        try {\n            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {\n                data = Uri.parse("package:$packageName")\n                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)\n            }\n            startActivity(intent)\n        } catch (e: Exception) {\n            onDone(false, "Shepim, $appLabel sozlamalarini ochib bo\'lmadi: ${e.message}")\n            return\n        }\n\n        waitForAppInfoAndForceStop(appLabel, attempt = 0, onDone = onDone)\n    }\n\n    private fun waitForAppInfoAndForceStop(\n        appLabel: String,\n        attempt: Int,\n        onDone: (Boolean, String) -> Unit\n    ) {\n        mainHandler.postDelayed({\n            val root = rootInActiveWindow\n            val pkg = root?.packageName?.toString().orEmpty()\n            if (!pkg.contains("settings")) {\n                if (attempt < 10) {\n                    waitForAppInfoAndForceStop(appLabel, attempt + 1, onDone)\n                } else {\n                    onDone(false, "Shepim, $appLabel ma\'lumot oynasi ochilmadi.")\n                }\n                return@postDelayed\n            }\n\n            val nodes = collectNodes(root)\n            val stopKeys = listOf(\n                "принудительно остановить", "остановить",\n                "force stop",\n                "majburiy to\'xtatish", "majburiy to\\u02BBxtatish", "majburiy to’xtatish",\n                "to\'xtatish", "to\\u02BBxtatish", "to’xtatish"\n            )\n            val forceBtn = nodes.firstOrNull { n ->\n                if (!n.isVisibleToUser) return@firstOrNull false\n                val t = (n.text?.toString() ?: "").lowercase().trim()\n                val d = (n.contentDescription?.toString() ?: "").lowercase().trim()\n                val vid = (n.viewIdResourceName ?: "").lowercase()\n                stopKeys.any { t == it || d == it || (t.length <= 28 && t.contains(it)) } ||\n                    vid.contains("force_stop") || vid.endsWith(":id/button3")\n            }\n\n            if (forceBtn == null) {\n                if (attempt < 8) {\n                    waitForAppInfoAndForceStop(appLabel, attempt + 1, onDone)\n                } else {\n                    goBack()\n                    onDone(false, "Shepim, $appLabel uchun majburiy to\'xtatish tugmasi topilmadi.")\n                }\n                return@postDelayed\n            }\n\n            // Tugma allaqachon o\'chiq (disabled) bo\'lsa -> ilova avvaldan to\'xtagan\n            var clickableTarget: AccessibilityNodeInfo? = forceBtn\n            var isBtnEnabled = forceBtn.isEnabled\n            var cur: AccessibilityNodeInfo? = forceBtn\n            while (cur != null) {\n                if (cur.isClickable) {\n                    clickableTarget = cur\n                    isBtnEnabled = cur.isEnabled && forceBtn.isEnabled\n                    break\n                }\n                cur = cur.parent\n            }\n\n            if (!isBtnEnabled) {\n                mainHandler.postDelayed({ goBack() }, 250)\n                onDone(true, "Shepim, $appLabel allaqachon butunlay o\'chirilgan.")\n                return@postDelayed\n            }\n\n            clickNodeOrParent(clickableTarget)\n            waitForForceStopConfirmDialog(appLabel, attempt = 0, onDone = onDone)\n        }, if (attempt == 0) 650L else 280L)\n    }\n\n    private fun waitForForceStopConfirmDialog(\n        appLabel: String,\n        attempt: Int,\n        onDone: (Boolean, String) -> Unit\n    ) {\n        mainHandler.postDelayed({\n            val root = rootInActiveWindow\n            val nodes = collectNodes(root)\n            val cancelKeys = listOf("отмена", "cancel", "bekor", "yo\'q")\n            val confirmKeys = listOf(\n                "ок", "ok", "остановить", "принудительно остановить",\n                "force stop", "to\'xtatish", "to\\u02BBxtatish", "to’xtatish",\n                "majburiy to\'xtatish", "ha", "yes"\n            )\n\n            // 1. Standart AlertDialog tasdiqlash tugmasi (android:id/button1)\n            val byId = nodes.firstOrNull { n ->\n                val vid = (n.viewIdResourceName ?: "").lowercase()\n                n.isVisibleToUser && n.isEnabled && (vid == "android:id/button1" || vid.endsWith(":id/button1"))\n            }\n\n            // 2. Dialog ichidagi matnli tugma (Button klassi yoki bosiladigan tugma)\n            val byText = if (byId == null) {\n                nodes.firstOrNull { n ->\n                    if (!n.isVisibleToUser || !n.isEnabled) return@firstOrNull false\n                    val cls = (n.className?.toString() ?: "").lowercase()\n                    val t = (n.text?.toString() ?: "").lowercase().trim()\n                    if (t.isBlank() || cancelKeys.any { t == it }) return@firstOrNull false\n                    val isBtnClass = cls.contains("button") || n.isClickable\n                    isBtnClass && confirmKeys.any { t == it }\n                }\n            } else null\n\n            val confirmBtn = byId ?: byText\n            if (confirmBtn != null) {\n                clickNodeOrParent(confirmBtn)\n                JarvisLogBus.post("[FORCE_STOP] $appLabel butunlay to\'xtatildi.")\n                mainHandler.postDelayed({\n                    goBack()\n                    onDone(true, "Xo\'p bo\'ladi shepim, $appLabel butunlay o\'chirildi.")\n                }, 420)\n            } else if (attempt < 5) {\n                waitForForceStopConfirmDialog(appLabel, attempt + 1, onDone)\n            } else {\n                goBack()\n                onDone(false, "Shepim, $appLabel ni tasdiqlash oynasi topilmadi.")\n            }\n        }, if (attempt == 0) 480L else 280L)\n    }\n'


def backup_file(path: pathlib.Path):
    if path.exists():
        rel = path.relative_to(ROOT)
        dst = BACKUP_DIR / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(path, dst)


def patch_app_controller():
    app_ctrl = JAVA_BASE / "core" / "AppController.kt"
    text = app_ctrl.read_text(encoding="utf-8")
    backup_file(app_ctrl)

    if '"butunlay"' not in text:
        anchor = 'val stopWords = setOf("och", "yop", "kir", "yoq", "yo\'q", "chiq", "ket", "ber", "qil", "qoy", "qo\'y", "bu", "shu")'
        if anchor not in text:
            raise RuntimeError("AppController.kt ichida stopWords topilmadi")
        replacement = (
            'val stopWords = setOf(\n'
            '            "och", "yop", "kir", "yoq", "yo\'q", "chiq", "ket", "ber", "qil", "qoy", "qo\'y", "bu", "shu",\n'
            '            "butunlay", "butunley", "to\'liq", "toliq", "umuman", "majburiy", "oxirigacha", "batamom", "polnostyu", "tugat"\n'
            '        )'
        )
        text = text.replace(anchor, replacement, 1)

    if '"yutubey"' not in text:
        yt_anchor = 'listOf("youtube", "yutub", "yutube", "ютуб") to listOf("youtube"),'
        if yt_anchor in text:
            text = text.replace(
                yt_anchor,
                'listOf("youtube", "yutub", "yutube", "yutubey", "yutubni", "youtubeni", "ютуб") to listOf("youtube"),',
                1,
            )

    app_ctrl.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {app_ctrl.relative_to(ROOT)}")


def patch_accessibility_service():
    acc_path = JAVA_BASE / "service" / "JarvisAccessibilityService.kt"
    text = acc_path.read_text(encoding="utf-8")
    backup_file(acc_path)

    needed_imports = [
        "import android.content.Context",
        "import android.media.AudioManager",
        "import android.net.Uri",
        "import android.provider.Settings",
        "import android.view.KeyEvent",
    ]
    anchor_imp = "import android.content.Intent"
    if anchor_imp not in text:
        raise RuntimeError("JarvisAccessibilityService.kt ichida Intent importi topilmadi")
    missing_imps = [imp for imp in needed_imports if imp not in text]
    if missing_imps:
        text = text.replace(anchor_imp, anchor_imp + "\n" + "\n".join(missing_imps), 1)

    if "fun forceStopApp(" not in text:
        anchor_fn = "    fun closeAllApps(): Boolean {"
        if anchor_fn not in text:
            raise RuntimeError("JarvisAccessibilityService.kt ichida closeAllApps() topilmadi")
        text = text.replace(anchor_fn, FORCE_STOP_CODE.lstrip("\n") + "\n" + anchor_fn, 1)

    acc_path.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {acc_path.relative_to(ROOT)}")


def patch_offline_fast_brain():
    brain_path = JAVA_BASE / "core" / "OfflineFastBrain.kt"
    text = brain_path.read_text(encoding="utf-8")
    backup_file(brain_path)

    if '"butunley" to "butunlay"' not in text:
        anchor_stem = '            "teligram" to "telegram",'
        if anchor_stem not in text:
            raise RuntimeError("OfflineFastBrain.kt ichida stemFixes topilmadi")
        text = text.replace(
            anchor_stem,
            '            "butunley" to "butunlay",\n'
            '            "yutubey" to "youtube",\n'
            '            "tocher" to "o\'chir",\n'
            '            "ocher" to "o\'chir",\n'
            '            "o\'cher" to "o\'chir",\n'
            + anchor_stem,
            1,
        )

    if "FORCE_CLOSE(" not in text:
        close_anchor = '        val closeTriggers = listOf("yop", "o\'chir", "ochir", "chiqib ket", "chiqib", "chiq", "to\'xtat", "toxtat")'
        if close_anchor not in text:
            raise RuntimeError("OfflineFastBrain.kt ichida closeTriggers topilmadi")
        force_block = (
            '        // 8.5. Ilovani BUTUNLAY o\'chirish (masalan: "yutubni butunlay o\'chir" / "butunlay yop" / STT "butunlay yoq")\n'
            '        val forceCloseModifiers = listOf("butunlay", "to\'liq", "toliq", "umuman", "majburiy", "oxirigacha", "polnostyu", "batamom")\n'
            '        val forceCloseVerbs = listOf("yop", "o\'chir", "ochir", "yoq", "yo\'q", "to\'xtat", "toxtat", "chiq", "tugat")\n'
            '        if (forceCloseModifiers.any { text.contains(it) } && forceCloseVerbs.any { text.contains(it) }) {\n'
            '            val acc = JarvisAccessibilityService.instance\n'
            '                ?: return done("NEED_ACCESSIBILITY", "Shepim, ilovani butunlay o\'chirish uchun Ruxsatlar bo\'limidan Maxsus imkoniyatlarni yoqing.")\n'
            '            val targetApp = apps.findApp(text)\n'
            '            val pkgToKill: String\n'
            '            val labelToKill: String\n'
            '            if (targetApp != null) {\n'
            '                pkgToKill = targetApp.packageName\n'
            '                labelToKill = targetApp.label\n'
            '            } else {\n'
            '                val fg = JarvisAccessibilityService.currentForegroundPackage\n'
            '                if (fg.isBlank() || fg == context.packageName) {\n'
            '                    return done("FORCE_CLOSE_NO_APP", "Shepim, qaysi ilovani butunlay o\'chirishni ayting. Masalan: YouTube ni butunlay o\'chir.")\n'
            '                }\n'
            '                pkgToKill = fg\n'
            '                labelToKill = apps.getInstalledApps().firstOrNull { it.packageName == fg }?.label ?: "Joriy ilova"\n'
            '            }\n'
            '            acc.forceStopApp(pkgToKill, labelToKill) { _, msg ->\n'
            '                JarvisAsyncSpeaker.speak(msg, "FORCE_STOP")\n'
            '            }\n'
            '            return done("FORCE_CLOSE($labelToKill)", "Xo\'p shepim, $labelToKill ni butunlay o\'chiryapman.")\n'
            '        }\n\n'
        )
        text = text.replace(close_anchor, force_block + close_anchor, 1)

    old_open = (
        '        val explicitOpen = listOf("och", "kir", "ishga tushir", "tushir", "boshla", "ko\'rsat", "korsat")\n'
        '        val softOpen = listOf("yoq", "yo\'q")\n\n'
        '        if (explicitOpen.any { text.contains(it) }) {'
    )
    new_open = (
        '        val explicitOpenRx = Regex("""\\b(?:och|kir|ishga tushir|tushir|boshla|ko\'rsat|korsat)""")\n'
        '        val softOpen = listOf("yoq", "yo\'q")\n\n'
        '        if (explicitOpenRx.containsMatchIn(text)) {'
    )
    if old_open in text:
        text = text.replace(old_open, new_open, 1)

    brain_path.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {brain_path.relative_to(ROOT)}")


def patch_versions():
    main_path = JAVA_BASE / "MainActivity.kt"
    text = main_path.read_text(encoding="utf-8")
    backup_file(main_path)
    text = re.sub(r'J\.A\.R\.V\.I\.S\. Mobile v1\.7(?:\.\d+)? PRO tayyor\.', 'J.A.R.V.I.S. Mobile v1.7.5 PRO tayyor.', text)
    text = re.sub(r'v1\.7(?:\.\d+)? PRO \([^"]+\)', 'v1.7.5 PRO (Telegram OCR • YouTube • ForceStop)', text)
    main_path.write_text(text, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {main_path.relative_to(ROOT)}")

    hud_path = JAVA_BASE / "service" / "JarvisHudService.kt"
    htext = hud_path.read_text(encoding="utf-8")
    backup_file(hud_path)
    htext = re.sub(r'J\.A\.R\.V\.I\.S\. v1\.7(?:\.\d+)? faol \(Muallif: Hoqon Shukur\)', 'J.A.R.V.I.S. v1.7.5 faol (Muallif: Hoqon Shukur)', htext)
    hud_path.write_text(htext, encoding="utf-8")
    print(f"[PATCH] Yangilandi: {hud_path.relative_to(ROOT)}")


def main():
    print("=== J.A.R.V.I.S. Mobile v1.7.5 Patch (Ilovani butunlay o'chirish) ===")
    print(f"Zaxira papkasi: {BACKUP_DIR.relative_to(ROOT)}")
    patch_app_controller()
    patch_accessibility_service()
    patch_offline_fast_brain()
    patch_versions()
    print("\n[TAYYOR] v1.7.5 PRO muvaffaqiyatli qo'llandi! (keystore va signing o'zgarmadi)")


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"\n[XATO] {exc}", file=sys.stderr)
        sys.exit(1)
