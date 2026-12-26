package com.nova.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat

object CallControlHelper {

    @SuppressLint("MissingPermission")
    fun answerIncomingCall(context: Context): String {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return "Call uthane ke liye Settings tab me 'Phone / Call Control' permission allow karo."
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            tm.acceptRingingCall()
            val appCtx = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed({
                if (!Prefs.autoSpeakerphoneCalls(appCtx)) return@postDelayed
                runCatching {
                    val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    am.mode = AudioManager.MODE_IN_CALL
                    if (Build.VERSION.SDK_INT >= 31) {
                        val speaker = am.availableCommunicationDevices.firstOrNull {
                            it.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        }
                        if (speaker != null) am.setCommunicationDevice(speaker)
                    }
                    @Suppress("DEPRECATION")
                    am.isSpeakerphoneOn = true
                }
            }, 700L)
            if (Prefs.autoSpeakerphoneCalls(context)) "Incoming call speaker par receive kar liya hai."
            else "Incoming call receive kar liya hai."
        } catch (e: Exception) {
            "Call receive nahi ho paya: ${e.message?.take(60)}"
        }
    }

    @SuppressLint("MissingPermission")
    fun rejectOrEndCall(context: Context): String {
        if (Build.VERSION.SDK_INT < 28) {
            return "Voice se call cut karna Android 9+ par supported hai."
        }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ANSWER_PHONE_CALLS) != PackageManager.PERMISSION_GRANTED) {
            return "Call cut karne ke liye Settings tab me 'Phone / Call Control' permission allow karo."
        }
        return try {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
            @Suppress("DEPRECATION")
            val ok = tm.endCall()
            if (ok) "Call disconnect kar diya hai." else "Abhi koi active ya ringing call nahi hai."
        } catch (e: Exception) {
            "Call disconnect nahi ho paya: ${e.message?.take(60)}"
        }
    }
}

/**
 * Announces incoming caller name aloud when phone rings (configurable: Off / Earbuds Only / Always).
 */
class CallerAnnounceReceiver : BroadcastReceiver() {

    companion object {
        @Volatile
        private var lastAnnouncedAtMs: Long = 0L

        @Volatile
        private var wasRinging: Boolean = false

        @Volatile
        private var sawOffhook: Boolean = false

        @Volatile
        private var pendingRingNumber: String = ""

        @Volatile
        private var pendingRingName: String = ""

        fun handleMissedCallVoice(context: Context, createCallbackReminder: Boolean): String {
            val missed = Prefs.lastMissedCaller(context)
                ?: return "Abhi koi recent missed call record nahi hua hai."
            val (name, num, atMs) = missed
            val who = name.ifBlank { num.ifBlank { "Unknown caller" } }
            val minsAgo = ((System.currentTimeMillis() - atMs) / 60_000L).coerceAtLeast(0L)
            return if (createCallbackReminder) {
                ReminderStore.add(context, "Call back $who", System.currentTimeMillis() + 15 * 60_000L)
                "$who ko 15 minute baad callback reminder set kar diya hai."
            } else {
                "Last missed call: $who ($minsAgo minute pehle). Callback reminder lagane ke liye bolo 'missed call callback reminder lagao'."
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return

        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER).orEmpty().trim()

        if (state == TelephonyManager.EXTRA_STATE_OFFHOOK) {
            sawOffhook = true
            wasRinging = false
            return
        }
        if (state == TelephonyManager.EXTRA_STATE_IDLE) {
            if (wasRinging && !sawOffhook) {
                Prefs.setLastMissedCaller(context, pendingRingName, pendingRingNumber, System.currentTimeMillis())
            }
            wasRinging = false
            sawOffhook = false
            return
        }

        if (state != TelephonyManager.EXTRA_STATE_RINGING) return
        wasRinging = true
        sawOffhook = false
        val callerName = if (number.isNotEmpty()) {
            Contacts.findNameByNumber(context, number) ?: "Unknown number"
        } else {
            "Kisi"
        }
        pendingRingNumber = number
        pendingRingName = callerName

        if (Prefs.privacyPaused(context)) return
        val mode = Prefs.callerAnnounceMode(context)
        if (mode == "off") return
        val hasHeadset = HeadsetAutoReceiver.isAudioHeadsetConnected(context)
        if ((Prefs.privateEarbudsMode(context) || mode == "headset") && !hasHeadset) return

        val now = System.currentTimeMillis()
        if (now - lastAnnouncedAtMs < 6000L) return
        lastAnnouncedAtMs = now

        val announcement = "$callerName ka call aa raha hai. Uthaun ya cut karun?"
        if (ListenService.running) {
            runCatching {
                context.startService(
                    Intent(context, ListenService::class.java)
                        .setAction(ListenService.ACTION_SPEAK_ALERT)
                        .putExtra("message", announcement)
                )
            }
        }
    }
}
