package com.nova.assistant

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.provider.Settings

/**
 * Focus Pomodoro + DND Guardian + Thermal/Low-Battery Monitor (Nova v15.0 Ultra).
 */
object FocusGuardianHelper {

    fun parseFocusMinutes(raw: String): Int {
        val m = Regex("(\\d{1,3})\\s*(?:min|mins|minute|minutes|m)\\b", RegexOption.IGNORE_CASE).find(raw)
        return (m?.groupValues?.get(1)?.toIntOrNull() ?: 25).coerceIn(5, 180)
    }

    fun startFocusSession(context: Context, minutes: Int = 25): String {
        val mins = minutes.coerceIn(5, 180)
        Prefs.setFocusModeActive(context, true)
        TimerManager.startTimer(context, mins * 60L, "Focus Session ($mins min)")

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return if (nm.isNotificationPolicyAccessGranted) {
            runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY) }
            "Focus Mode & DND ON kar diya hai ($mins minute Pomodoro timer active)."
        } else {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            "Pomodoro Focus timer ($mins min) start kar diya hai. Real DND block ke liye Notification Policy Access allow karo."
        }
    }

    fun stopFocusSession(context: Context): String {
        Prefs.setFocusModeActive(context, false)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.isNotificationPolicyAccessGranted) {
            runCatching { nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL) }
        }
        return "Focus Mode aur DND band kar diya hai."
    }

    fun readBatteryTemperatureC(context: Context): Float {
        val i = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1f
        val tenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
        return if (tenths > 0) tenths / 10f else -1f
    }

    fun checkThermalAndBatteryWarning(context: Context): String? {
        val tempC = readBatteryTemperatureC(context)
        if (tempC >= 44.0f) {
            return String.format(java.util.Locale.US, "Thermal alert: Phone temperature %.1f°C hai — heavy tasks pause karein.", tempC)
        }
        val bat = PhoneInfoHelper.battery(context)
        if (Prefs.lowBatteryAlert(context) && !bat.charging && bat.percent in 1..15) {
            return "Low battery alert: ${bat.percent}% battery bachi hai. Battery Saver switch kar sakte ho."
        }
        return null
    }
}
