package com.nova.assistant

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.bluetooth.BluetoothDevice
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.speech.RecognitionListener as AndroidRecListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener as VoskListener
import org.vosk.android.SpeechService
import java.util.Locale
import kotlin.concurrent.thread

/**
 * Nova v7.0 Reliable Background Microphone Foreground Service:
 *
 * - Multi-Phrase Wake Detection:
 *     Single AudioRecord running ONNX (`hey_nova.onnx`) + VAD-gated constrained Vosk
 *     for genuine "Hey Nova", "Hi Nova", and "Okay Nova" detection.
 * - Safe Lifecycle Strategy:
 *     Uses START_STICKY ONLY when Wake is enabled and Privacy Mode is OFF (so OS recreation restores listening),
 *     and START_NOT_STICKY + immediate teardown when Wake is OFF or Privacy Mode is ON.
 * - Microphone Conflict & Permission Protection:
 *     Detects mic permission revocation and external mic conflicts (AudioRecordingCallback), pausing cleanly
 *     and recovering automatically when the mic becomes available again.
 * - Conversational Flow:
 *     Wake phrase -> chime + short voice response ("Yes, I'm listening." / "Ji, sun raha hoon.") ->
 *     automatic speech recognition -> Multi-Agent execution -> strict mic-mute TTS reply ->
 *     follow-up session (15s/30s/40s) -> automatic return to wake listening.
 * - Interruptible TTS:
 *     ACTION_INTERRUPT_AND_LISTEN immediately stops current speech and starts listening.
 */
class ListenService : Service(), VoskListener {

    companion object {
        const val ACTION_LISTEN_NOW = "com.nova.assistant.LISTEN_NOW"
        const val ACTION_INTERRUPT_AND_LISTEN = "com.nova.assistant.INTERRUPT_AND_LISTEN"
        const val ACTION_START_LIVE_CONTROL = "com.nova.assistant.START_LIVE_CONTROL"
        const val ACTION_STOP_LIVE_CONTROL = "com.nova.assistant.STOP_LIVE_CONTROL"
        const val ACTION_PAUSE_LIVE_CONTROL = "com.nova.assistant.PAUSE_LIVE_CONTROL"
        const val ACTION_STOP_SERVICE = "com.nova.assistant.STOP"
        const val ACTION_STOP_AGENT = "com.nova.assistant.STOP_AGENT"
        const val ACTION_SPEAK_ALERT = "com.nova.assistant.SPEAK_ALERT"
        const val ACTION_ASK_AND_LISTEN = "com.nova.assistant.ASK_AND_LISTEN"
        const val ACTION_APPLY_SETTINGS = "com.nova.assistant.APPLY_SETTINGS"

        const val CH_LISTEN = "nova_listen"
        const val CH_RESULT = "nova_result"
        const val NOTIF_ID = 1
        const val RESULT_ID = 2

        @Volatile
        var running = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var wakeEngine: OpenWakeWordEngine? = null
    private var voskModel: Model? = null
    private var voskCommandService: SpeechService? = null
    private var bargeInService: SpeechService? = null
    private var headsetReceiver: HeadsetAutoReceiver? = null
    private var androidSr: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private var focusRequest: AudioFocusRequest? = null
    private var pillView: View? = null
    private var pillText: TextView? = null

    private lateinit var index: AppIndex
    private lateinit var parser: CommandParser

    @Volatile private var inCommandSession = false
    private var androidSrRetryCount = 0
    @Volatile private var userSpeaking = false
    @Volatile private var isProcessingCommand = false
    @Volatile private var isSpeakingReply = false
    @Volatile private var micConflictPaused = false
    @Volatile private var activeSpeechId: String? = null
    @Volatile private var afterSpeechAction: (() -> Unit)? = null
    @Volatile private var activeStreamToken: Long = 0L
    @Volatile private var activeStreamEnded: Boolean = true
    private val pendingStreamUtterances = java.util.concurrent.atomic.AtomicInteger(0)
    private var streamTimeoutRunnable: Runnable? = null

    private var sessionEndAt = 0L
    private var lastWakeTriggerAt = 0L
    @Volatile private var wakeArmedAt = 0L
    private var errorRetryCount = 0
    private var lowBatteryAlerted = false
    private var thermalAlertedAtMs = 0L
    @Volatile private var wasAutopilotPausedMic = false

    private fun isMicSuppressedByAutopilotOrSpeech(): Boolean =
        NovaAccessibility.agentRunning ||
            NovaState.autopilotActive ||
            isSpeakingReply

    private val resumeAfterAutopilotRunnable = Runnable {
        if (!running || isProcessingCommand || isMicSuppressedByAutopilotOrSpeech()) return@Runnable
        if (inCommandSession && ((NovaState.liveControlActive && !NovaState.liveControlPaused) || Prefs.continuousMode(this))) {
            resetSessionTimer()
            startCommandRecognizer()
        } else if (!inCommandSession && Prefs.wake(this) && !Prefs.privacyPaused(this)) {
            enterWakeMode()
        }
    }

    private val autopilotStateListener: () -> Unit = {
        val suppressed = NovaAccessibility.agentRunning || NovaState.autopilotActive || isSpeakingReply
        if (suppressed) {
            if (NovaAccessibility.agentRunning || NovaState.autopilotActive) {
                wasAutopilotPausedMic = true
            }
            main.removeCallbacks(resumeAfterAutopilotRunnable)
            main.post {
                if (running && isMicSuppressedByAutopilotOrSpeech()) {
                    stopAllRecognizers()
                    if (NovaAccessibility.agentRunning || NovaState.autopilotActive) {
                        updateNotification("Autopilot active — mic paused")
                    }
                }
            }
        } else if (wasAutopilotPausedMic) {
            wasAutopilotPausedMic = false
            main.removeCallbacks(resumeAfterAutopilotRunnable)
            main.postDelayed(resumeAfterAutopilotRunnable, 650L)
        }
    }

    private val sessionTickRunnable = object : Runnable {
        override fun run() {
            if (!running || !inCommandSession) return
            if (NovaAccessibility.agentRunning || NovaState.autopilotActive) {
                main.postDelayed(this, 600L)
                return
            }
            val leftMs = sessionEndAt - SystemClock.elapsedRealtime()
            if (leftMs <= 0L) {
                if (userSpeaking || isProcessingCommand || isSpeakingReply) {
                    main.postDelayed(this, 600L)
                    return
                }
                endCommandSession(announce = false)
                return
            }
            val sec = ((leftMs + 999L) / 1000L).toInt()
            NovaState.update(remainingSec = sec)
            updateNotification("Listening (${sec}s) — Speak or say 'Stop'")
            main.postDelayed(this, 1000L)
        }
    }

    @Volatile private var accessibilitySeenActive = false
    @Volatile private var lastWatchdogAlertMs = 0L

    // Background Wake + Accessibility Service Watchdog: auto-recovers or alerts if OriginOS kills services
    private val wakeWatchdogRunnable = object : Runnable {
        override fun run() {
            if (!running || !Prefs.wake(this@ListenService) || Prefs.privacyPaused(this@ListenService)) return
            val accAlive = NovaAccessibility.instance != null
            if (accAlive) accessibilitySeenActive = true

            val now = System.currentTimeMillis()
            if (Prefs.serviceWatchdogEnabled(this@ListenService) &&
                accessibilitySeenActive && !accAlive && now - lastWatchdogAlertMs > 10 * 60_000L
            ) {
                lastWatchdogAlertMs = now
                val alert = "Alert: OriginOS ne Nova Accessibility band kar di hai. Settings mein re-enable karein."
                showResultNotification("Service Watchdog", alert, null)
                if (!inCommandSession && !isSpeakingReply && !isProcessingCommand) {
                    speakAndThen(alert) { if (running) enterWakeMode() }
                }
            }

            if (!inCommandSession && !isProcessingCommand && !isMicSuppressedByAutopilotOrSpeech()) {
                acquireWakeLock()
                val eng = wakeEngine
                if (eng != null && (eng.isNeuralReady() || eng.isMultiPhraseReady())) {
                    if (micConflictPaused || !eng.isActivelyRecording()) {
                        micConflictPaused = false
                        enterWakeMode()
                    }
                } else if (eng == null && now - lastWatchdogAlertMs > 10 * 60_000L) {
                    lastWatchdogAlertMs = now
                    showResultNotification("Wake Watchdog", "Wake-word engine restarted automatically.", null)
                    loadEnginesAndStart()
                }
            }
            main.postDelayed(this, 20_000L)
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!Prefs.lowBatteryAlert(context)) return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
            if (tempTenths >= 445 && running && !inCommandSession && !isProcessingCommand && !isSpeakingReply &&
                System.currentTimeMillis() - thermalAlertedAtMs > 10 * 60_000L
            ) {
                thermalAlertedAtMs = System.currentTimeMillis()
                val tempC = tempTenths / 10f
                speakAndThen("Thermal alert: phone ka temperature $tempC degree Celsius par pahunch gaya hai.") {
                    if (running) enterWakeMode()
                }
                return
            }
            if (charging || pct > 20) {
                lowBatteryAlerted = false
            } else if (running && Prefs.wake(context) && !Prefs.privacyPaused(context) &&
                pct <= 15 && !lowBatteryAlerted && !inCommandSession && !isProcessingCommand && !isSpeakingReply
            ) {
                lowBatteryAlerted = true
                speakAndThen("Battery low alert: phone battery sirf $pct percent bachi hai.") {
                    if (running) enterWakeMode()
                }
            }
        }
    }

    // Detects external microphone usage (calls, camera, voice notes) to avoid mic conflict crash-loops
    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
            if (!running || configs == null) return
            val mySession = wakeEngine?.audioSessionId() ?: -1
            val externalActive = if (Build.VERSION.SDK_INT >= 29 && mySession > 0) {
                configs.any { cfg -> cfg.clientAudioSessionId == mySession && cfg.isClientSilenced }
            } else false

            if (externalActive && !micConflictPaused && !inCommandSession) {
                micConflictPaused = true
                wakeEngine?.stop()
                recordFailure("Microphone busy by another app (paused safely)")
                NovaState.update(
                    mode = ListenMode.MIC_CONFLICT,
                    status = "Mic busy by another app — will auto-resume when free",
                    micActive = false
                )
                updateNotification("Mic busy — auto-checking to resume")
                // Safety probe in case OEM OS does not emit a follow-up AudioRecordingCallback
                main.postDelayed({
                    if (running && micConflictPaused && Prefs.wake(this@ListenService) &&
                        !Prefs.privacyPaused(this@ListenService) && !inCommandSession
                    ) {
                        micConflictPaused = false
                        enterWakeMode()
                    }
                }, 4500L)
            } else if (!externalActive && micConflictPaused) {
                micConflictPaused = false
                main.postDelayed({
                    if (running && Prefs.wake(this@ListenService) && !Prefs.privacyPaused(this@ListenService) && !inCommandSession) {
                        enterWakeMode()
                    }
                }, 1200L)
            }

        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
        index = AppIndex(this)
        parser = CommandParser(index)
        index.refresh(force = true)

        initTts()
        runCatching {
            ContextCompat.registerReceiver(
                this,
                batteryReceiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        NovaState.headsetConnected = HeadsetAutoReceiver.isAudioHeadsetConnected(this)
        headsetReceiver = HeadsetAutoReceiver().also { hr ->
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_HEADSET_PLUG)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            runCatching {
                ContextCompat.registerReceiver(this, hr, f, ContextCompat.RECEIVER_EXPORTED)
            }
        }
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.registerAudioRecordingCallback(recordingCallback, main)
        }
        NovaState.addListener(autopilotStateListener)
    }

    private fun initTts() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                applyTtsSettings()
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onError(id: String?) = handleUtteranceComplete(id)
                    override fun onDone(id: String?) = handleUtteranceComplete(id)
                })
            }
        }
    }

    private fun applyTtsSettings() {
        val engine = tts ?: return
        val langPref = Prefs.replyLanguage(this)
        engine.language = if (langPref == "english") Locale("en", "IN") else Locale("hi", "IN")
        engine.setSpeechRate(Prefs.ttsSpeed(this))
        val savedVoice = Prefs.ttsVoice(this)
        if (savedVoice.isNotEmpty()) {
            val match = engine.voices?.firstOrNull { it.name == savedVoice }
            if (match != null) engine.voice = match
        }
        wakeEngine?.setThreshold(Prefs.wakeThreshold(this))
        wakeEngine?.setPowerMode(Prefs.powerMode(this))
        wakeEngine?.setStrictVerify(Prefs.strictWakeVerify(this))
        wakeEngine?.setNoiseCancellationEnabled(Prefs.noiseCancellationEnabled(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        // 1) Explicit user stop
        if (action == ACTION_STOP_SERVICE) {
            Prefs.setWake(this, false)
            recordFailure("Stopped by user")
            shutdownImmediately()
            return START_NOT_STICKY
        }

        // 2) Never run if Privacy Mode is ON, or Wake is OFF (except explicit one-shot / live control / interactive ask)
        val allowManual = action == ACTION_LISTEN_NOW ||
            action == ACTION_INTERRUPT_AND_LISTEN ||
            action == ACTION_START_LIVE_CONTROL ||
            action == ACTION_PAUSE_LIVE_CONTROL ||
            action == ACTION_STOP_LIVE_CONTROL ||
            action == ACTION_ASK_AND_LISTEN
        if (Prefs.privacyPaused(this) || (!Prefs.wake(this) && !allowManual)) {
            shutdownImmediately()
            return START_NOT_STICKY
        }

        // 3) Verify microphone permission hasn't been revoked
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Prefs.setWake(this, false)
            recordFailure("Microphone permission revoked — allow Mic in App Settings")
            shutdownImmediately()
            return START_NOT_STICKY
        }

        when (action) {
            ACTION_STOP_AGENT -> {
                invalidateActiveStream()
                AiRouter.cancelActiveRequest()
                MacroStore.cancelActiveWorkflow()
                NovaOrchestrator.clearActiveTask()
                NovaAccessibility.instance?.stopAgent()
                tts?.stop()
                isSpeakingReply = false
                if (inCommandSession) endCommandSession(announce = false)
                return stickyMode()
            }
            ACTION_APPLY_SETTINGS -> {
                applyTtsSettings()
                return stickyMode()
            }
            ACTION_SPEAK_ALERT -> {
                val msg = intent.getStringExtra("message").orEmpty()
                if (msg.isNotBlank() && running && !isProcessingCommand) {
                    stopAllRecognizers()
                    speakAndThen(msg) {
                        if (!running || isMicSuppressedByAutopilotOrSpeech()) return@speakAndThen
                        if (inCommandSession) continueSessionOrSleep()
                        else if (Prefs.wake(this) && !Prefs.privacyPaused(this)) enterWakeMode()
                    }
                }
                return stickyMode()
            }
        }

        if (!foregroundStarted) {
            try {
                ServiceCompat.startForeground(
                    this, NOTIF_ID, buildNotification("Nova v${BuildConfig.VERSION_NAME} initializing wake engines..."),
                    if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
                )
                foregroundStarted = true
            } catch (e: Exception) {
                recordFailure("Foreground mic service blocked by Android: ${e.message}")
                shutdownImmediately()
                return START_NOT_STICKY
            }
            running = true
            NovaState.serviceStartedAtMs = System.currentTimeMillis()
            NovaState.batteryAtStartPct = PhoneInfoHelper.battery(this).percent
            Prefs.setLastServiceFailure(this, "")
            NovaState.lastErrorReason = ""
            acquireWakeLock()
            loadEnginesAndStart()
        }

        if (action == ACTION_ASK_AND_LISTEN) {
            val promptMsg = intent.getStringExtra("message").orEmpty().trim()
            main.post {
                if (!running) return@post
                stopAllRecognizers()
                inCommandSession = true
                isProcessingCommand = false
                isSpeakingReply = false
                requestAudioDucking()
                resetSessionTimer()
                if (promptMsg.isNotBlank()) {
                    showOverlayPill(promptMsg)
                    speakAndThen(promptMsg, cooldownMs = 580L) {
                        if (running && inCommandSession && !isProcessingCommand && !isMicSuppressedByAutopilotOrSpeech()) {
                            releaseAudioDucking()
                            resetSessionTimer()
                            startCommandRecognizer()
                        }
                    }
                } else if (!isMicSuppressedByAutopilotOrSpeech()) {
                    releaseAudioDucking()
                    startCommandRecognizer()
                }
            }
            return stickyMode()
        }
        if (action == ACTION_STOP_LIVE_CONTROL) {
            NovaState.setLiveControl(false, false)
            Prefs.setLiveHandsFreeMode(this, false)
            FloatingOrbService.hideCursor()
            FloatingOrbService.syncState(this)
            main.post { endCommandSession(announce = false) }
            return stickyMode()
        }
        if (action == ACTION_PAUSE_LIVE_CONTROL) {
            NovaState.setLiveControl(true, true)
            stopAllRecognizers()
            FloatingOrbService.syncState(this)
            return stickyMode()
        }
        if (action == ACTION_START_LIVE_CONTROL) {
            Prefs.setLiveHandsFreeMode(this, true)
            NovaState.setLiveControl(true, false)
            FloatingOrbService.syncState(this)
            main.post { interruptAndListenNow() }
            return stickyMode()
        }
        if (action == ACTION_INTERRUPT_AND_LISTEN) {
            main.post { interruptAndListenNow() }
        } else if (action == ACTION_LISTEN_NOW) {
            main.post { activateCommandSession(initialCommand = null, spokenAck = false) }
        }

        return stickyMode()
    }

    /** START_STICKY ONLY when the user wants background wake active; START_NOT_STICKY otherwise. */
    private fun stickyMode(): Int =
        if (Prefs.wake(this) && !Prefs.privacyPaused(this)) START_STICKY else START_NOT_STICKY

    private fun recordFailure(reason: String) {
        NovaState.lastErrorReason = reason
        Prefs.setLastServiceFailure(this, reason)
    }

    private fun invalidateActiveStream() {
        activeStreamToken++
        activeStreamEnded = true
        pendingStreamUtterances.set(0)
        streamTimeoutRunnable?.let { main.removeCallbacks(it) }
        streamTimeoutRunnable = null
    }

    private fun shutdownImmediately() {
        running = false
        inCommandSession = false
        isProcessingCommand = false
        isSpeakingReply = false
        micConflictPaused = false
        wasAutopilotPausedMic = false
        NovaState.removeListener(autopilotStateListener)
        NeuralTtsEngine.stop()
        invalidateActiveStream()
        afterSpeechAction = null
        activeSpeechId = null
        main.removeCallbacksAndMessages(null)
        releaseAudioDucking()
        hideOverlayPill()
        stopAllRecognizers()
        runCatching { tts?.stop() }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        foregroundStarted = false
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
        NovaState.update(mode = ListenMode.STOPPED, status = "Stopped", micActive = false, remainingSec = 0)
        stopSelf()
    }

    private fun interruptAndListenNow() {
        invalidateActiveStream()
        AiRouter.cancelActiveRequest()
        if (NovaAccessibility.agentRunning || NovaState.autopilotActive) {
            NovaAccessibility.instance?.stopAgent()
            NovaOrchestrator.cancelAutonomousRun()
            FloatingOrbService.hideCursor()
        }
        wasAutopilotPausedMic = false
        NeuralTtsEngine.stop()
        tts?.stop()
        isSpeakingReply = false
        afterSpeechAction = null
        activeSpeechId = null
        activateCommandSession(initialCommand = null, spokenAck = false)
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val useBoundedSaver = Prefs.screenOffBatterySaver(this) && !pm.isInteractive
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nova:listen").apply {
                setReferenceCounted(false)
                if (useBoundedSaver) acquire(10 * 60 * 1000L) else acquire(30 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun loadEnginesAndStart() {
        NovaState.update(mode = ListenMode.LOADING_MODEL, status = "Loading Hey / Hi / Hello / Okay Nova engines...", micActive = false)
        thread {
            val engine = OpenWakeWordEngine(
                context = this,
                initialThreshold = Prefs.wakeThreshold(this),
                onWakeDetected = { phrase, _ ->
                    main.post {
                        if (running && !inCommandSession && !isSpeakingReply && !isProcessingCommand &&
                            SystemClock.elapsedRealtime() - wakeArmedAt > 1200L
                        ) {
                            NovaState.lastWakePhrase = phrase
                            NovaState.wakeTriggerCount++
                            activateCommandSession(initialCommand = null, spokenAck = Prefs.wakeVoiceReply(this))
                        }
                    }
                },
                onError = { err ->
                    main.post {
                        if (running && !inCommandSession) {
                            scheduleWakeRecovery(err)
                        }
                    }
                }
            )
            engine.setPowerMode(Prefs.powerMode(this))
            engine.setStrictVerify(Prefs.strictWakeVerify(this))
            engine.setNoiseCancellationEnabled(Prefs.noiseCancellationEnabled(this))

            // 1) Initialize Neural ONNX ("Hey Nova")
            val neuralOk = engine.initNeural()
            if (!running || (!Prefs.wake(this) && !inCommandSession) || Prefs.privacyPaused(this)) {
                runCatching { engine.release() }
                return@thread
            }

            wakeEngine = engine

            // 2) If Vosk Indian-English model is already cached locally, attach immediately for Hey/Hi/Okay Nova
            if (ModelFiles.isReady(this)) {
                runCatching {
                    val dir = ModelFiles.ensure(this)
                    val m = Model(dir.absolutePath)
                    voskModel = m
                    engine.attachVoskModel(m)
                }
            }

            if (neuralOk || voskModel != null) {
                main.post {
                    if (running && (Prefs.wake(this) || inCommandSession) && !Prefs.privacyPaused(this)) {
                        if (!inCommandSession) enterWakeMode()
                    } else {
                        shutdownImmediately()
                    }
                }
            }

            // 3) Ensure multi-phrase Vosk model is downloaded once in background so Hi Nova & Okay Nova always work too
            if (voskModel == null && PhoneInfoHelper.isOnline(this)) {
                try {
                    val dir = ModelFiles.ensure(this) { pct ->
                        if (!neuralOk) {
                            NovaState.update(
                                mode = ListenMode.LOADING_MODEL,
                                status = "Downloading multi-phrase voice model ($pct%)...",
                                modelProgress = pct
                            )
                            updateNotification("Downloading voice model ($pct%)...")
                        }
                    }
                    if (!running) return@thread
                    val m = Model(dir.absolutePath)
                    voskModel = m
                    engine.attachVoskModel(m)
                    NovaState.update(modelProgress = -1)
                    if (!neuralOk) {
                        main.post {
                            if (running && !inCommandSession && Prefs.wake(this) && !Prefs.privacyPaused(this)) {
                                enterWakeMode()
                            }
                        }
                    } else {
                        main.post {
                            if (running && !inCommandSession) {
                                NovaState.update(status = "Wake Ready — Say \"Hey Nova\", \"Hi Nova\", \"Hello Nova\" or \"Okay Nova\"")
                                updateNotification("Listening — Hey / Hi / Hello / Okay Nova")
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (!neuralOk) {
                        recordFailure("Voice model download failed: ${e.message}")
                        main.post {
                            NovaState.update(
                                mode = ListenMode.ERROR_RECOVERING,
                                status = "Model error: ${e.message}",
                                micActive = false,
                                modelProgress = -1
                            )
                        }
                    }
                }
            } else if (!neuralOk && voskModel == null) {
                recordFailure("Offline and voice models not cached yet — connect internet once")
                main.post {
                    NovaState.update(
                        mode = ListenMode.STOPPED,
                        status = "Connect internet once to finish downloading wake model",
                        micActive = false
                    )
                }
            }
        }
    }

    // ------------------------------------------------------------------ Stage 1: Wake Word Mode

    private fun enterWakeMode() {
        if (!running || !Prefs.wake(this) || Prefs.privacyPaused(this)) {
            shutdownImmediately()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Prefs.setWake(this, false)
            recordFailure("Microphone permission revoked")
            shutdownImmediately()
            return
        }

        stopAllRecognizers()
        releaseAudioDucking()
        hideOverlayPill()
        inCommandSession = false
        userSpeaking = false
        isProcessingCommand = false
        isSpeakingReply = false
        micConflictPaused = false
        sessionEndAt = 0L
        main.removeCallbacks(sessionTickRunnable)
        ActionExecutor.clearPending()

        acquireWakeLock()
        main.removeCallbacks(wakeWatchdogRunnable)
        main.postDelayed(wakeWatchdogRunnable, 15_000L)
        wakeArmedAt = SystemClock.elapsedRealtime()
        val eng = wakeEngine
        if (eng != null && (eng.isNeuralReady() || eng.isMultiPhraseReady())) {
            val started = eng.start()
            if (started) {
                errorRetryCount = 0
                val phrases = if (eng.isMultiPhraseReady()) "\"Hey Nova\", \"Hi Nova\", \"Hello Nova\" or \"Okay Nova\"" else "\"Hey Nova\""
                NovaState.update(
                    mode = ListenMode.WAKE_LISTENING,
                    status = "Wake Ready — Say $phrases",
                    micActive = true,
                    remainingSec = 0
                )
                updateNotification("Wake Ready — Say $phrases")
            } else {
                scheduleWakeRecovery("Microphone start failed")
            }
        } else {
            NovaState.update(mode = ListenMode.LOADING_MODEL, status = "Preparing wake engines...", micActive = false)
        }
    }

    // ---- Vosk Listener (Offline Command Fallback) ----

    override fun onPartialResult(hypothesis: String?) {
        if (!running || isProcessingCommand || isSpeakingReply) return
        val partial = extractVoskText(hypothesis, "partial")
        if (partial.isNotEmpty() && WakeStopDetector.isStopCommand(partial)) {
            handlePriorityStop()
        }
    }

    override fun onResult(hypothesis: String?) {
        if (!running || isProcessingCommand || isSpeakingReply) return
        val text = extractVoskText(hypothesis, "text")
        if (text.isNotEmpty()) {
            main.post { handleCommandTranscript(text) }
        }
    }

    override fun onFinalResult(hypothesis: String?) = onResult(hypothesis)

    override fun onError(exception: Exception?) {
        scheduleWakeRecovery("Offline voice error: ${exception?.message}")
    }

    override fun onTimeout() {
        if (running && !inCommandSession) main.post { enterWakeMode() }
    }

    private fun scheduleWakeRecovery(reason: String) {
        if (!running || !Prefs.wake(this) || Prefs.privacyPaused(this)) {
            shutdownImmediately()
            return
        }
        stopAllRecognizers()
        errorRetryCount++
        recordFailure(reason)
        val delayMs = (1500L * errorRetryCount).coerceAtMost(12_000L)
        NovaState.update(
            mode = ListenMode.ERROR_RECOVERING,
            status = "$reason (auto-recovering in ${delayMs / 1000}s...)",
            micActive = false,
            lastErrorReason = reason
        )
        updateNotification("Recovering mic...")
        main.postDelayed({
            if (running && Prefs.wake(this) && !Prefs.privacyPaused(this)) {
                if (inCommandSession) startCommandRecognizer() else enterWakeMode()
            }
        }, delayMs)
    }

    // ------------------------------------------------------------------ Stage 2: Command Mode

    private fun activateCommandSession(initialCommand: String?, spokenAck: Boolean = false) {
        if (!running) return
        stopAllRecognizers()
        inCommandSession = true
        isProcessingCommand = false
        isSpeakingReply = false
        requestAudioDucking()
        resetSessionTimer()
        playFeedbackBeep(high = true)
        showOverlayPill("Nova is listening...")

        if (!initialCommand.isNullOrBlank()) {
            handleCommandTranscript(initialCommand)
            return
        }

        if (spokenAck && ttsReady) {
            val ack = if (Prefs.replyLanguage(this) == "english") "Yes, I'm listening." else "Ji haan, boliye."
            updateOverlayPill(ack)
            speakAndThen(ack, cooldownMs = 260L) {
                if (running && inCommandSession && !isProcessingCommand && !isSpeakingReply && !isMicSuppressedByAutopilotOrSpeech()) {
                    startCommandRecognizer()
                }
            }
        } else {
            main.postDelayed({
                if (running && inCommandSession && !isProcessingCommand && !isSpeakingReply && !isMicSuppressedByAutopilotOrSpeech()) {
                    startCommandRecognizer()
                }
            }, 140L)
        }
    }

    private fun resetSessionTimer() {
        val dur = Prefs.sessionDurationMs(this)
        sessionEndAt = SystemClock.elapsedRealtime() + dur
        main.removeCallbacks(sessionTickRunnable)
        NovaState.update(remainingSec = (dur / 1000L).toInt())
        main.post(sessionTickRunnable)
    }

    private fun endCommandSession(announce: Boolean, reason: String = "Listening band.") {
        inCommandSession = false
        userSpeaking = false
        isProcessingCommand = false
        sessionEndAt = 0L
        main.removeCallbacks(sessionTickRunnable)
        ActionExecutor.clearPending()
        stopAllRecognizers()
        playFeedbackBeep(high = false)

        if (announce) {
            updateOverlayPill(reason)
            speakAndThen(reason) {
                main.postDelayed({
                    if (running && Prefs.wake(this) && !Prefs.privacyPaused(this)) enterWakeMode()
                    else shutdownImmediately()
                }, 280L)
            }
        } else {
            if (Prefs.wake(this) && !Prefs.privacyPaused(this)) enterWakeMode()
            else shutdownImmediately()
        }
    }

    private fun handlePriorityStop() {
        invalidateActiveStream()
        AiRouter.cancelActiveRequest()
        MacroStore.cancelActiveWorkflow()
        NovaOrchestrator.clearActiveTask()
        NovaAccessibility.instance?.stopAgent()
        VoiceFlashcardManager.stopSession()
        InterviewVivaManager.stopSession()
        NeuralTtsEngine.stop()
        tts?.stop()
        isSpeakingReply = false
        afterSpeechAction = null
        activeSpeechId = null
        NovaState.update(heard = "Stop", reply = "Listening stopped. Wake mode active.")
        endCommandSession(announce = true, reason = "Theek hai, sunna band.")
    }

    private fun startCommandRecognizer() {
        if (!running || !inCommandSession || isProcessingCommand || isMicSuppressedByAutopilotOrSpeech()) {
            stopAllRecognizers()
            return
        }
        stopAllRecognizers()

        val canUseAndroidSr = SpeechRecognizer.isRecognitionAvailable(this) &&
            (PhoneInfoHelper.isOnline(this) || Build.VERSION.SDK_INT >= 31)

        if (canUseAndroidSr) {
            startAndroidSpeechRecognizer()
        } else {
            startOfflineVoskCommandFallback()
        }
    }

    private fun startAndroidSpeechRecognizer() {
        if (isMicSuppressedByAutopilotOrSpeech()) {
            destroyAndroidSr()
            return
        }
        // Release TTS audio focus cleanly before opening mic (critical on Vivo/OriginOS Android 15)
        releaseAudioDucking()
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(this)
            androidSr = sr
            var bestPartial = ""
            sr.setRecognitionListener(object : AndroidRecListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    androidSrRetryCount = 0
                    userSpeaking = false
                    bestPartial = ""
                    updateOverlayPill("Listening...")
                    NovaState.update(
                        mode = ListenMode.COMMAND_LISTENING,
                        status = "Listening for your command...",
                        micActive = true
                    )
                }

                override fun onBeginningOfSpeech() { userSpeaking = true }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { userSpeaking = false }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (isSpeakingReply || isProcessingCommand) return
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (partial.isNotBlank()) {
                        val h = HinglishConverter.toHinglish(partial)
                        if (h.length >= bestPartial.length ||
                            NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(h)) != null &&
                            NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(bestPartial)) == null
                        ) {
                            bestPartial = h
                        }
                        val merged = NovaOrchestrator.mergePartialAppPrefix(bestPartial, h)
                        val repairedPartial = VoiceIntentRepair.repair(merged, index.apps).repaired
                        updateOverlayPill(repairedPartial)
                        if (WakeStopDetector.isStopCommand(h)) handlePriorityStop()
                    }
                }

                override fun onResults(results: Bundle?) {
                    userSpeaking = false
                    val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val best = candidates.firstOrNull { cand ->
                        NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(cand)) != null
                    } ?: candidates.firstOrNull().orEmpty()
                    val spoken = NovaOrchestrator.mergePartialAppPrefix(bestPartial, best)
                    destroyAndroidSr()
                    if (isSpeakingReply || isProcessingCommand) return
                    if (spoken.isBlank()) continueSessionOrSleep()
                    else handleCommandTranscript(spoken)
                }

                override fun onError(error: Int) {
                    userSpeaking = false
                    destroyAndroidSr()
                    if (!running || !inCommandSession || isMicSuppressedByAutopilotOrSpeech()) return
                    when (error) {
                        SpeechRecognizer.ERROR_CLIENT,
                        SpeechRecognizer.ERROR_AUDIO,
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                            val maxRetries = if (ActionExecutor.hasActivePending()) 4 else 2
                            if (androidSrRetryCount < maxRetries && PhoneInfoHelper.isOnline(this@ListenService)) {
                                androidSrRetryCount++
                                releaseAudioDucking()
                                main.postDelayed({
                                    if (running && inCommandSession && !isProcessingCommand && !isSpeakingReply &&
                                        !isMicSuppressedByAutopilotOrSpeech()
                                    ) {
                                        startAndroidSpeechRecognizer()
                                    }
                                }, 650L)
                            } else {
                                startOfflineVoskCommandFallback()
                            }
                        }
                        SpeechRecognizer.ERROR_NETWORK,
                        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                        SpeechRecognizer.ERROR_SERVER,
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> startOfflineVoskCommandFallback()
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> continueSessionOrSleep()
                        else -> main.postDelayed({ continueSessionOrSleep() }, 400L)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val listenTimeoutMs = Prefs.listenTimeoutMs(this)
            val isConfirmWait = ActionExecutor.hasActivePending()
            val endPauseMs = if (isConfirmWait) 1100L else (listenTimeoutMs / 2L).coerceIn(2400L, 4800L)
            val minLenMs = if (isConfirmWait) 1400L else listenTimeoutMs.coerceIn(4500L, 18_000L)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
                putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("hi-IN"))
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, endPauseMs)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, (endPauseMs - 300L).coerceIn(800L, 4200L))
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, minLenMs)
            }
            if (isMicSuppressedByAutopilotOrSpeech()) {
                destroyAndroidSr()
                return
            }
            sr.startListening(intent)
        } catch (_: Exception) {
            destroyAndroidSr()
            if (!isMicSuppressedByAutopilotOrSpeech()) {
                startOfflineVoskCommandFallback()
            }
        }
    }

    private fun startOfflineVoskCommandFallback() {
        if (isMicSuppressedByAutopilotOrSpeech()) {
            stopAllRecognizers()
            return
        }
        val m = voskModel ?: run {
            // Never kill an active call/SMS confirmation session when offline Vosk is absent!
            if (ActionExecutor.hasActivePending() && PhoneInfoHelper.isOnline(this)) {
                updateOverlayPill("Listening for Haan / Nahi...")
                main.postDelayed({
                    if (running && inCommandSession && !isSpeakingReply && !isProcessingCommand) {
                        startAndroidSpeechRecognizer()
                    }
                }, 650L)
                return
            }
            updateOverlayPill("Offline — voice model not installed yet.")
            endCommandSession(announce = false)
            return
        }
        try {
            val rec = Recognizer(m, 16000.0f)
            val svc = SpeechService(rec, 16000.0f)
            svc.startListening(this)
            voskCommandService = svc
            updateOverlayPill("Listening offline...")
            NovaState.update(
                mode = ListenMode.COMMAND_LISTENING,
                status = "Listening (Offline Mode)...",
                micActive = true
            )
        } catch (e: Exception) {
            scheduleWakeRecovery("Offline mic error: ${e.message}")
        }
    }

    private fun continueSessionOrSleep() {
        if (!running || !inCommandSession || isProcessingCommand || isMicSuppressedByAutopilotOrSpeech()) {
            if (isMicSuppressedByAutopilotOrSpeech()) stopAllRecognizers()
            return
        }
        if (NovaState.liveControlActive) {
            if (NovaState.liveControlPaused) {
                stopAllRecognizers()
                updateNotification("Live Control Paused")
                return
            }
            resetSessionTimer()
            main.postDelayed({
                if (running && inCommandSession && NovaState.liveControlActive && !NovaState.liveControlPaused &&
                    !isProcessingCommand && !isMicSuppressedByAutopilotOrSpeech()
                ) {
                    startCommandRecognizer()
                }
            }, 120L)
            return
        }
        val hasInteractiveAwait = ActionExecutor.hasActivePending() || NovaOrchestrator.hasActiveTask() || VoiceFlashcardManager.active || InterviewVivaManager.active
        if (hasInteractiveAwait) {
            resetSessionTimer()
            if (ActionExecutor.hasActivePending()) {
                showOverlayPill("Haan ya Nahi bolo...")
            }
            main.postDelayed({
                if (running && inCommandSession && !isProcessingCommand && !isMicSuppressedByAutopilotOrSpeech()) {
                    startCommandRecognizer()
                }
            }, 350L)
            return
        }
        if (!Prefs.continuousMode(this) || SystemClock.elapsedRealtime() >= sessionEndAt) {
            endCommandSession(announce = false)
        } else {
            main.postDelayed({
                if (running && inCommandSession && !isProcessingCommand && !isMicSuppressedByAutopilotOrSpeech()) {
                    startCommandRecognizer()
                }
            }, 250L)
        }
    }

    // ------------------------------------------------------------------ Command Dispatch

    private fun handleCommandTranscript(rawTranscript: String) {
        if (!running || isSpeakingReply) return
        val hinglish = HinglishConverter.toHinglish(rawTranscript)
        if (hinglish.isBlank()) {
            continueSessionOrSleep()
            return
        }

        if (WakeStopDetector.isStopCommand(hinglish)) {
            DynamicSkillRunner.cancelActiveRun()
            handlePriorityStop()
            return
        }
        if (DynamicSkillRunner.isRunning && DynamicSkillRunner.isCancelPhrase(hinglish)) {
            DynamicSkillRunner.cancelActiveRun()
            stopAllRecognizers()
            finishCommandReply(hinglish, "Skill execution rok diya.", appPkg = null)
            return
        }

        val sosPhrase = Prefs.voiceSosPhrase(this).lowercase(Locale.ROOT)
        if (sosPhrase.isNotBlank() && hinglish.lowercase(Locale.ROOT).contains(sosPhrase)) {
            stopAllRecognizers()
            isProcessingCommand = true
            val sosCmd = Command(Kind.EMERGENCY, query = "voice_sos", heard = hinglish)
            ActionExecutor.runAsync(this, index, sosCmd) { reply ->
                finishCommandReply(hinglish, reply, appPkg = null)
            }
            return
        }

        val stripped = WakeStopDetector.stripWake(hinglish, isPartial = false)
        val effectiveText = when {
            stripped != null && stripped.isBlank() -> {
                resetSessionTimer()
                continueSessionOrSleep()
                return
            }
            stripped != null -> stripped
            else -> hinglish
        }

        stopAllRecognizers()
        isProcessingCommand = true

        if (NovaAccessibility.agentRunning) {
            val low = effectiveText.lowercase(Locale.ROOT).trim()
            val acc = NovaAccessibility.instance
            when {
                low in setOf("ruko", "pause", "hold on", "ek second", "ek minute") || low.startsWith("pause ") -> {
                    acc?.pauseAgent()
                    finishCommandReply(effectiveText, "Autopilot pause kar diya.", appPkg = null)
                    return
                }
                low in setOf("resume", "chalo", "continue", "aage badho", "start") -> {
                    acc?.resumeAgent()
                    finishCommandReply(effectiveText, "Autopilot resume kar diya.", appPkg = null)
                    return
                }
                else -> {
                    val repaired = VoiceIntentRepair.repair(effectiveText, index.apps, Contacts.listDisplayNames(this))
                    acc?.injectLiveUserCorrection(repaired.repaired)
                    finishCommandReply(effectiveText, "Samajh gaya, live update kar diya.", appPkg = null)
                    return
                }
            }
        }

        val repair = VoiceIntentRepair.repair(effectiveText, index.apps, Contacts.listDisplayNames(this))
        val repairedText = repair.repaired.ifBlank { effectiveText }
        updateOverlayPill(repairedText)
        NovaState.update(mode = ListenMode.PROCESSING, status = "Processing: $repairedText", heard = repairedText, micActive = false)

        if (ActionExecutor.hasActivePending()) {
            ActionExecutor.handleConfirmationInput(repairedText) { confirmReply ->
                if (confirmReply.isNotEmpty()) {
                    finishCommandReply(repairedText, confirmReply, appPkg = null)
                } else {
                    ActionExecutor.clearPending()
                    dispatchToResolver(repairedText)
                }
            }
            return
        }

        if (VoiceFlashcardManager.active) {
            val fcReply = VoiceFlashcardManager.handleAnswer(repairedText)
            if (fcReply.isNotEmpty()) {
                finishCommandReply(repairedText, fcReply, appPkg = null)
                return
            }
        }

        // J.A.R.V.I.S. 1-command routines & multi-step compound missions
        val missionCheck = JarvisMissionEngine.tryHandleMission(this, index, parser, repairedText)
        if (missionCheck.handled) {
            finishCommandReply(repairedText, missionCheck.reply, appPkg = null)
            return
        }

        if (InterviewVivaManager.active) {
            thread {
                val vivaReply = InterviewVivaManager.handleAnswer(this, repairedText)
                main.post {
                    if (vivaReply.isNotEmpty()) finishCommandReply(repairedText, vivaReply, appPkg = null)
                    else dispatchToResolver(repairedText)
                }
            }
            return
        }

        if (NovaOrchestrator.hasActiveTask()) {
            thread {
                val taskReply = NovaOrchestrator.tryContinueActiveTask(this, repairedText)
                main.post {
                    if (taskReply != null) finishCommandReply(repairedText, taskReply, appPkg = null)
                    else dispatchToResolver(repairedText)
                }
            }
            return
        }

        dispatchToResolver(repairedText)
    }

    private fun dispatchToResolver(text: String) {
        AiRouter.resetCancellation()
        index.refresh()
        CommandIntentRegistry.matchSystemIntent(text)?.let { sysMatch ->
            val reply = when (sysMatch.intent) {
                CommandIntentRegistry.SystemIntent.RESET_AI_CIRCUIT -> {
                    AiRouter.resetCircuit()
                    "AI provider circuit-breaker reset ho gaya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_BATTERY_SAVER -> {
                    Prefs.setScreenOffBatterySaver(this, true)
                    "Screen-off wake battery saver ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_BATTERY_SAVER -> {
                    Prefs.setScreenOffBatterySaver(this, false)
                    "Screen-off wake battery saver OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_ACTION_GUARD -> {
                    Prefs.setSensitiveActionGuard(this, true)
                    "Sensitive action confirmation guard ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_ACTION_GUARD -> {
                    Prefs.setSensitiveActionGuard(this, false)
                    "Sensitive action confirmation guard OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.AI_HEALTH_REPORT -> AiRouter.usageAndHealthSummary(this)
                CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_AWAY -> {
                    Prefs.setWhatsappAwayAutoReplyEnabled(this, true)
                    "WhatsApp Away Auto-Reply mode ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_AWAY -> {
                    Prefs.setWhatsappAwayAutoReplyEnabled(this, false)
                    "WhatsApp Away Auto-Reply mode OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_REMOTE -> {
                    Prefs.setWhatsappRemoteTriggerEnabled(this, true)
                    "WhatsApp Remote Command Trigger ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_REMOTE -> {
                    Prefs.setWhatsappRemoteTriggerEnabled(this, false)
                    "WhatsApp Remote Command Trigger OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_LIVE_CONTROL -> {
                    Prefs.setLiveHandsFreeMode(this, true)
                    NovaState.setLiveControl(true, false)
                    FloatingOrbService.syncState(this)
                    "Live Hands-Free Control Mode ON kar diya hai. Seedha commands bolte jaiye!"
                }
                CommandIntentRegistry.SystemIntent.DISABLE_LIVE_CONTROL -> {
                    Prefs.setLiveHandsFreeMode(this, false)
                    NovaState.setLiveControl(false, false)
                    FloatingOrbService.hideCursor()
                    FloatingOrbService.syncState(this)
                    endCommandSession(announce = true, reason = "Live Control band kar diya.")
                    return
                }
                CommandIntentRegistry.SystemIntent.ENABLE_NOISE_CANCEL -> {
                    Prefs.setNoiseCancellationEnabled(this, true)
                    wakeEngine?.setNoiseCancellationEnabled(true)
                    "Noise cancellation aur echo suppression ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_NOISE_CANCEL -> {
                    Prefs.setNoiseCancellationEnabled(this, false)
                    wakeEngine?.setNoiseCancellationEnabled(false)
                    "Noise cancellation OFF kar diya hai — raw clean mic active hai."
                }
            }
            finishCommandReply(text, reply, appPkg = null)
            return
        }

        // Sub-Second (<350ms) Local Screen Commander before cloud AI
        val fastReply = FastScreenCommander.tryExecuteFast(this, text)
        if (fastReply != null) {
            if (NovaState.liveControlActive && !NovaState.liveControlPaused) {
                isProcessingCommand = false
                updateOverlayPill(fastReply)
                NovaState.update(mode = ListenMode.COMMAND_LISTENING, status = fastReply, heard = text, reply = fastReply, micActive = true)
                continueSessionOrSleep()
            } else {
                finishCommandReply(text, fastReply, appPkg = null)
            }
            return
        }
        val matchedDynamicSkill = DynamicSkillRunner.findMatch(this, text)
        if (matchedDynamicSkill != null) {
            ActionExecutor.runDynamicSkillAsync(this, index, matchedDynamicSkill, text) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        if (NovaSelfUpdater.looksLikeUpdateCheckCommand(text)) {
            val cmd = Command(
                kind = Kind.ROUTINE_RUN,
                query = "nova_self_update_check",
                heard = text,
                body = text
            )
            ActionExecutor.runAsync(this, index, cmd) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        if (NovaSelfCodeTool.looksLikeSelfCodeIntent(text)) {
            val cmd = Command(
                kind = Kind.ROUTINE_RUN,
                query = "nova_self_code:$text",
                heard = text,
                body = text
            )
            ActionExecutor.runAsync(this, index, cmd) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        if (DynamicSkillTools.looksLikeSkillIntent(text)) {
            val cmd = Command(
                kind = Kind.ROUTINE_RUN,
                query = "dynamic_skill_manage:$text",
                heard = text,
                body = text
            )
            ActionExecutor.runAsync(this, index, cmd) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        val matchedMacro = MacroStore.findMatch(this, text)
        if (matchedMacro != null) {
            ActionExecutor.runWorkflowAsync(this, index, parser, matchedMacro.trigger, matchedMacro.actions, text) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        val multiSteps = NovaOrchestrator.detectMultiStepPlan(text, index.apps)
        if (multiSteps.isNotEmpty()) {
            ActionExecutor.runAutonomousPipelineAsync(this, text, multiSteps) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        val chained = UltimatePowerHelper.splitChainedCommands(text)
        if (chained.size >= 2) {
            ActionExecutor.runChainedAsync(this, index, parser, chained, text) { reply ->
                finishCommandReply(text, reply, appPkg = null)
            }
            return
        }
        Resolver.resolve(this, index, parser, text) { cmd ->
            // Handle voice-initiated privacy pause cleanly: speak confirmation BEFORE shutting down
            if (cmd.kind == Kind.PRIVACY_PAUSE && cmd.query != "off") {
                isProcessingCommand = false
                val msg = "Privacy mode ON. Wake word, mic aur history sab pause kar diye hain."
                NovaState.update(mode = ListenMode.SPEAKING, status = msg, heard = text, reply = msg, micActive = false)
                speakAndThen(msg) {
                    ActionExecutor.pauseEverything(this)
                }
                return@resolve
            }

            if (MainAssistantAgent.supportsVoiceStreaming(this, cmd)) {
                runStreamingVoiceCommand(cmd.heard.ifEmpty { text }, cmd)
                return@resolve
            }

            ActionExecutor.runAsync(this, index, cmd) { reply ->
                finishCommandReply(cmd.heard.ifEmpty { text }, reply, appPkg = cmd.app?.pkg)
            }
        }
    }

    /** True Two-Way Streaming Voice: starts speaking Sentence #1 as soon as SSE delivers it (<1s feel). */
    private fun runStreamingVoiceCommand(heardText: String, cmd: Command) {
        val streamToken = SystemClock.elapsedRealtime()
        activeStreamToken = streamToken
        activeStreamEnded = false
        pendingStreamUtterances.set(0)
        currentCooldownMs = 500L

        var spokeAny = false
        var uttSeq = 0

        afterSpeechAction = {
            if (running) {
                if (inCommandSession) continueSessionOrSleep()
                else if (Prefs.wake(this) && !Prefs.privacyPaused(this)) enterWakeMode()
                else shutdownImmediately()
            }
        }

        fun scheduleStreamSafetyTimeout(extraMs: Long) {
            streamTimeoutRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable {
                if (activeStreamToken == streamToken && isSpeakingReply) {
                    activeStreamEnded = true
                    pendingStreamUtterances.set(0)
                    onTtsFinished()
                }
            }
            streamTimeoutRunnable = r
            main.postDelayed(r, extraMs)
        }

        thread {
            val reply = try {
                MainAssistantAgent.dispatchStreaming(
                    context = this,
                    c = cmd,
                    onTokenDelta = { accumulated ->
                        if (running && activeStreamToken == streamToken) {
                            updateOverlayPill(accumulated.take(120))
                            NovaState.update(
                                mode = if (spokeAny) ListenMode.SPEAKING else ListenMode.PROCESSING,
                                status = accumulated,
                                heard = heardText,
                                reply = accumulated,
                                micActive = false
                            )
                        }
                    },
                    onSentence = { sentence ->
                        main.post {
                            if (!running || activeStreamToken != streamToken || AiRouter.isCancelled()) return@post
                            val engine = tts
                            if (!ttsReady || engine == null || sentence.isBlank()) return@post
                            val isFirst = !spokeAny
                            if (isFirst) {
                                spokeAny = true
                                isProcessingCommand = false
                                isSpeakingReply = true
                                stopAllRecognizers()
                                NovaState.update(mode = ListenMode.SPEAKING, micActive = false)
                                if (Prefs.bargeInEnabled(this) && HeadsetAutoReceiver.isAudioHeadsetConnected(this)) {
                                    startBargeInListener()
                                }
                            }
                            val id = "stream-$streamToken-${uttSeq++}"
                            activeSpeechId = id
                            pendingStreamUtterances.incrementAndGet()
                            scheduleStreamSafetyTimeout((sentence.length * 105L + 12_000L).coerceIn(12_000L, 65_000L))
                            val queueMode = if (isFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                            val res = runCatching { engine.speak(sentence, queueMode, null, id) }.getOrDefault(TextToSpeech.ERROR)
                            if (res == TextToSpeech.ERROR) {
                                pendingStreamUtterances.decrementAndGet()
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                "Command chalane me error aaya: ${e.message?.take(100)}"
            }

            SmartMemory.recordCommand(this, heardText, reply)
            main.post {
                if (!running || activeStreamToken != streamToken) return@post
                activeStreamEnded = true
                if (inCommandSession) resetSessionTimer()
                NovaState.update(
                    mode = if (spokeAny) ListenMode.SPEAKING else ListenMode.PROCESSING,
                    status = reply,
                    heard = heardText,
                    reply = reply,
                    micActive = false
                )
                showResultNotification(heardText, reply, cmd.app?.pkg)
                NovaAppWidgetProvider.requestUpdate(this)

                if (!spokeAny) {
                    afterSpeechAction = null
                    finishCommandReply(heardText, reply, appPkg = cmd.app?.pkg)
                } else if (pendingStreamUtterances.get() <= 0) {
                    onTtsFinished()
                }
            }
        }
    }

    private fun finishCommandReply(heard: String, reply: String, appPkg: String?) {
        isProcessingCommand = false
        if (inCommandSession) resetSessionTimer()

        updateOverlayPill(reply.take(120))
        NovaState.update(
            mode = ListenMode.SPEAKING,
            status = reply,
            heard = heard,
            reply = reply,
            micActive = false
        )
        showResultNotification(heard, reply, appPkg)
        NovaAppWidgetProvider.requestUpdate(this)

        // Strict Mic-Mute Reply + 500 ms acoustic cooldown before reopening mic
        speakAndThen(reply) {
            if (!running) return@speakAndThen
            if (ActionExecutor.hasActivePending() && !inCommandSession) {
                inCommandSession = true
                resetSessionTimer()
            }
            if (inCommandSession) continueSessionOrSleep()
            else if (Prefs.wake(this) && !Prefs.privacyPaused(this)) enterWakeMode()
            else shutdownImmediately()
        }
    }

    // ------------------------------------------------------------------ Audio Ducking, Overlay & Strict Mic-Mute TTS

    private fun requestAudioDucking() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs)
                .build()
            focusRequest = req
            am.requestAudioFocus(req)
        } catch (_: Exception) {}
    }

    private fun releaseAudioDucking() {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
            focusRequest = null
        } catch (_: Exception) {}
    }

    private fun showOverlayPill(text: String) {
        if (!Settings.canDrawOverlays(this)) return
        if (Prefs.edgeGlowEnabled(this)) {
            FloatingOrbService.setGlow(this, true)
        }
        if (Prefs.liveBubbleEnabled(this)) {
            FloatingOrbService.postBubble(this, text, "", 9_000L)
        }
        main.post {
            val old = pillView ?: return@post
            pillView = null
            pillText = null
            runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(old) }
        }
    }

    private fun updateOverlayPill(text: String) {
        if (Settings.canDrawOverlays(this) && Prefs.liveBubbleEnabled(this)) {
            if (!NovaAccessibility.agentRunning) {
                FloatingOrbService.postBubble(this, text, "", 9_000L)
            }
        }
    }

    private fun hideOverlayPill() {
        if (!NovaAccessibility.agentRunning && !NovaState.taskRunning) {
            FloatingOrbService.setGlow(this, false)
        }
        main.post {
            val v = pillView ?: return@post
            pillView = null
            pillText = null
            runCatching { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
        }
    }

    private fun stopAllRecognizers() {
        wakeEngine?.stop()
        destroyAndroidSr()
        try {
            voskCommandService?.stop()
            voskCommandService?.shutdown()
        } catch (_: Exception) {}
        voskCommandService = null
        stopBargeInListener()
        userSpeaking = false
    }

    private fun destroyAndroidSr() {
        try {
            androidSr?.stopListening()
            androidSr?.cancel()
            androidSr?.destroy()
        } catch (_: Exception) {}
        androidSr = null
    }

    private var currentCooldownMs = 500L

    private fun speakAndThen(message: String, cooldownMs: Long = 500L, onDone: () -> Unit) {
        isSpeakingReply = true
        currentCooldownMs = cooldownMs
        stopAllRecognizers()

        val engine = tts
        if (!ttsReady || engine == null || message.isBlank()) {
            isSpeakingReply = false
            main.postDelayed(onDone, 250L)
            return
        }
        val id = "nova-${SystemClock.elapsedRealtime()}"
        activeSpeechId = id
        afterSpeechAction = onDone
        NovaState.update(mode = ListenMode.SPEAKING, micActive = false)

        val cleanSpeech = MarkdownFormatter.stripForSpeech(message).ifBlank { message }
        val estimatedMs = (cleanSpeech.length * 140L).coerceIn(5500L, 65_000L)

        fun speakViaAndroidTts() {
            main.postDelayed({ if (activeSpeechId == id) onTtsFinished() }, estimatedMs)
            try {
                val res = engine.speak(cleanSpeech, TextToSpeech.QUEUE_FLUSH, null, id)
                if (res == TextToSpeech.ERROR) {
                    onTtsFinished()
                } else if (cleanSpeech.length >= 45 && Prefs.bargeInEnabled(this) && HeadsetAutoReceiver.isAudioHeadsetConnected(this)) {
                    // Echo-safe Hands-Free Barge-In: sharper 45-char threshold while earbuds/headset are connected
                    startBargeInListener()
                }
            } catch (_: Exception) {
                onTtsFinished()
            }
        }

        // Human-like Gemini Native Neural Voice first, with seamless Android TTS fallback
        if (cleanSpeech.length <= 380 && NeuralTtsEngine.isConfigured(this)) {
            val started = NeuralTtsEngine.speak(
                context = this,
                text = cleanSpeech,
                voiceName = "Kore",
                onDone = { if (activeSpeechId == id) onTtsFinished() },
                onFallback = { if (activeSpeechId == id) speakViaAndroidTts() }
            )
            if (started) {
                main.postDelayed({ if (activeSpeechId == id) onTtsFinished() }, (estimatedMs + 8000L).coerceAtMost(70_000L))
                return
            }
        }
        speakViaAndroidTts()
    }

    private fun startBargeInListener() {
        val m = voskModel ?: return
        stopBargeInListener()
        try {
            val grammar = "[\"stop\", \"ruko\", \"skip\", \"bas\", \"chup\", \"cancel\", \"nova\", \"[unk]\"]"
            val rec = Recognizer(m, 16000.0f, grammar)
            val svc = SpeechService(rec, 16000.0f)
            svc.startListening(object : VoskListener {
                override fun onPartialResult(hypothesis: String?) = checkBargeIn(extractVoskText(hypothesis, "partial"))
                override fun onResult(hypothesis: String?) = checkBargeIn(extractVoskText(hypothesis, "text"))
                override fun onFinalResult(hypothesis: String?) = checkBargeIn(extractVoskText(hypothesis, "text"))
                override fun onError(exception: Exception?) {}
                override fun onTimeout() {}
            })
            bargeInService = svc
        } catch (_: Exception) {
            stopBargeInListener()
        }
    }

    private fun checkBargeIn(spoken: String) {
        if (!isSpeakingReply || spoken.isBlank()) return
        val w = spoken.lowercase(Locale.ROOT)
        if (w.contains("stop") || w.contains("ruko") || w.contains("skip") || w.contains("bas") || w.contains("chup")) {
            main.post {
                if (isSpeakingReply) {
                    stopBargeInListener()
                    interruptAndListenNow()
                }
            }
        }
    }

    private fun stopBargeInListener() {
        try {
            bargeInService?.stop()
            bargeInService?.shutdown()
        } catch (_: Exception) {}
        bargeInService = null
    }

    private fun handleUtteranceComplete(id: String?) {
        if (id == null) return
        val tok = activeStreamToken
        if (id.startsWith("stream-$tok-")) {
            val left = pendingStreamUtterances.decrementAndGet().coerceAtLeast(0)
            if (activeStreamEnded && left == 0) {
                onTtsFinished()
            }
            return
        }
        if (id == activeSpeechId) onTtsFinished()
    }

    private fun onTtsFinished() {
        main.post {
            streamTimeoutRunnable?.let { main.removeCallbacks(it) }
            streamTimeoutRunnable = null
            stopBargeInListener()
            val next = afterSpeechAction
            afterSpeechAction = null
            activeSpeechId = null
            main.postDelayed({
                isSpeakingReply = false
                if (NovaState.mode == ListenMode.SPEAKING) {
                    NovaState.update(
                        mode = if (inCommandSession) ListenMode.COMMAND_LISTENING else ListenMode.WAKE_LISTENING,
                        micActive = false
                    )
                }
                next?.invoke()
            }, currentCooldownMs)
        }
    }

    private fun playFeedbackBeep(high: Boolean) {
        if (!Prefs.soundFeedback(this)) return
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 70)
            tg.startTone(if (high) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_NACK, 110)
            main.postDelayed({ runCatching { tg.release() } }, 300L)
        } catch (_: Exception) {}
        try {
            @Suppress("DEPRECATION")
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vib.vibrate(VibrationEffect.createOneShot(if (high) 45 else 25, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun extractVoskText(json: String?, key: String): String {
        if (json.isNullOrBlank()) return ""
        return try {
            val raw = JSONObject(json).optString(key, "").trim()
            if (raw == "[unk]") "" else raw.replace("[unk]", "").trim()
        } catch (_: Exception) { "" }
    }

    // ------------------------------------------------------------------ Notifications

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_LISTEN, "Nova Active Listener", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_RESULT, "Nova Results", NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(null, null)
            }
        )
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val listenNow = PendingIntent.getService(
            this, 1, Intent(this, ListenService::class.java).setAction(ACTION_INTERRUPT_AND_LISTEN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopSvc = PendingIntent.getService(
            this, 2, Intent(this, ListenService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAgent = PendingIntent.getService(
            this, 4, Intent(this, ListenService::class.java).setAction(ACTION_STOP_AGENT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CH_LISTEN)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Nova v18.0 Ultra Autopilot")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(0, "Listen Now", listenNow)
            .addAction(0, "Stop Speech", stopAgent)
            .addAction(0, "Turn Off", stopSvc)
            .build()
    }

    private fun updateNotification(text: String) {
        if (!foregroundStarted) return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(text))
    }

    private fun showResultNotification(heard: String, reply: String, pkg: String?) {
        val launch = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        val b = NotificationCompat.Builder(this, CH_RESULT)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Nova: $heard")
            .setContentText(reply)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reply))
            .setAutoCancel(true)
            .setTimeoutAfter(15000)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        if (launch != null) {
            b.setContentIntent(
                PendingIntent.getActivity(
                    this, 3, launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
        }
        getSystemService(NotificationManager::class.java).notify(RESULT_ID, b.build())
    }

    override fun onDestroy() {
        running = false
        inCommandSession = false
        isSpeakingReply = false
        micConflictPaused = false
        wasAutopilotPausedMic = false
        NovaState.removeListener(autopilotStateListener)
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(batteryReceiver) }
        headsetReceiver?.let { runCatching { unregisterReceiver(it) } }
        headsetReceiver = null
        runCatching {
            (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
                .unregisterAudioRecordingCallback(recordingCallback)
        }
        releaseAudioDucking()
        hideOverlayPill()
        stopAllRecognizers()
        runCatching { wakeEngine?.release() }
        wakeEngine = null
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        runCatching { voskModel?.close() }
        voskModel = null
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        foregroundStarted = false
        runCatching { getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) }
        NovaState.update(mode = ListenMode.STOPPED, status = "Stopped", micActive = false, remainingSec = 0)
        super.onDestroy()
    }
}
