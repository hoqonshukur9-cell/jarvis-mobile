package uz.hoqonshukur.jarvis.core

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SystemController(private val context: Context) {

    fun setFlashlight(enable: Boolean): String {
        return try {
            val cm = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            var targetId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                if (hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    targetId = id
                    break
                }
            }
            if (targetId == null) {
                "Shepim, bu telefonda fonar topilmadi."
            } else {
                cm.setTorchMode(targetId, enable)
                if (enable) "Xo'p bo'ladi shepim, fonar yoqildi." else "Fonar o'chirildi, shepim."
            }
        } catch (e: Exception) {
            "Shepim, fonarni boshqarib bo'lmadi: ${e.message}"
        }
    }

    fun getBatteryStatus(): String {
        val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
        return if (charging) {
            "Shepim, telefon quvvati $level foiz va hozir zaryadlanmoqda."
        } else {
            "Shepim, telefon quvvati $level foiz qoldi."
        }
    }

    fun getCurrentTime(): String {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        return "Hozir soat ${fmt.format(Date())}, shepim."
    }

    fun setAlarm(hour: Int, minute: Int): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
                putExtra(AlarmClock.EXTRA_HOUR, hour)
                putExtra(AlarmClock.EXTRA_MINUTES, minute)
                putExtra(AlarmClock.EXTRA_MESSAGE, "J.A.R.V.I.S. budilnik")
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            val minStr = minute.toString().padStart(2, '0')
            "Xo'p bo'ladi shepim, soat $hour:$minStr ga budilnik qo'yildi."
        } catch (e: Exception) {
            "Shepim, budilnik o'rnatib bo'lmadi."
        }
    }

    fun adjustVolume(mode: String): String {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return when (mode) {
            "up" -> {
                repeat(2) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                }
                "Ovoz ko'tarildi, shepim."
            }
            "down" -> {
                repeat(2) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                }
                "Ovoz pasaytirildi, shepim."
            }
            else -> {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, AudioManager.FLAG_SHOW_UI)
                "Ovoz o'chirildi, shepim."
            }
        }
    }

    fun openWifiPanel(): String {
        return try {
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_WIFI
            } else {
                Settings.ACTION_WIFI_SETTINGS
            }
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            "Wi-Fi boshqaruv oynasi ochildi, shepim."
        } catch (e: Exception) {
            "Wi-Fi oynasini ochib bo'lmadi, shepim."
        }
    }

    fun openInternetPanel(): String {
        return try {
            val action = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Settings.Panel.ACTION_INTERNET_CONNECTIVITY
            } else {
                Settings.ACTION_WIRELESS_SETTINGS
            }
            val intent = Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            context.startActivity(intent)
            "Internet va Wi-Fi boshqaruv oynasi ochildi, shepim."
        } catch (e: Exception) {
            openWifiPanel()
        }
    }
}
