package com.nova.assistant

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    enum class Screen {
        SPLASH, HOME, VOICE, CONVERSATION, HISTORY, SETTINGS, MODELS, VOICE_WAKE, PERMISSIONS
    }

    // ThreadMessage & ChatThreadAdapter extracted to ChatThreadAdapter.kt (v17.0)

    private lateinit var index: AppIndex
    private lateinit var parser: CommandParser
    private var localTts: TextToSpeech? = null
    private var inlineSr: SpeechRecognizer? = null
    private var availableVoices: List<String> = emptyList()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var currentScreen: Screen = Screen.SPLASH
    private var lastParentBeforeVoice: Screen = Screen.HOME
    private var activeThread = mutableListOf<ThreadMessage>()
    private lateinit var chatAdapter: ChatThreadAdapter
    private var currentStreamUiToken: Long = 0L
    private var isGeneratingReply = false
    private var sttPaused = false
    private var sttStartedAtMs = 0L
    private var pendingVoiceTranscript = ""
    private var inlineBestPartial = ""

    private var askedPermissions = false
    private var askedOverlay = false
    private var askedBattery = false

    // Screen root containers
    private lateinit var screenSplash: LinearLayout
    private lateinit var screenHome: LinearLayout
    private lateinit var screenVoice: LinearLayout
    private lateinit var screenConversation: LinearLayout
    private lateinit var screenHistory: LinearLayout
    private lateinit var screenSettings: LinearLayout
    private lateinit var screenModels: LinearLayout
    private lateinit var screenVoiceWake: LinearLayout
    private lateinit var screenPermissions: LinearLayout
    private lateinit var splashProgressFill: View

    // Home views
    private lateinit var homeDateLabel: TextView
    private lateinit var homeGreetingText: TextView
    private lateinit var homeVoiceStatusLabel: TextView
    private lateinit var homeActiveModelPill: TextView
    private lateinit var homeWaveform: VoiceWaveformView
    private lateinit var homeCommandInput: EditText
    private lateinit var btnHomeSend: ImageButton

    // Voice listening screen views
    private lateinit var voiceTimerText: TextView
    private lateinit var listeningWaveform: VoiceWaveformView
    private lateinit var listeningTitle: TextView
    private lateinit var listeningTranscriptQuote: TextView
    private lateinit var btnVoicePause: TextView
    private lateinit var btnVoiceJarvisLive: TextView
    private var jarvisLiveSession: JarvisLiveVoiceSession? = null

    // Conversation screen views
    private lateinit var chatThreadTitle: TextView
    private lateinit var chatAgentStatusBar: LinearLayout
    private lateinit var chatAgentStatusText: TextView
    private lateinit var chatRecyclerView: RecyclerView
    private lateinit var chatCommandInput: EditText
    private lateinit var btnChatSend: ImageButton

    // History screen views
    private lateinit var historySearchInput: EditText
    private lateinit var historyTodayHeader: TextView
    private lateinit var historyTodayList: LinearLayout
    private lateinit var historyYesterdayHeader: TextView
    private lateinit var historyYesterdayList: LinearLayout
    private lateinit var historyEmptyText: TextView

    // Settings screen views
    private lateinit var settingsAvatarInitials: TextView
    private lateinit var settingsProfileName: TextView
    private lateinit var settingsProfileSubtitle: TextView
    private lateinit var settingsModelValue: TextView
    private lateinit var settingsWakeValue: TextView
    private lateinit var settingsPermCount: TextView
    private lateinit var settingsOfflineValue: TextView
    private lateinit var settingsThemeValue: TextView
    private lateinit var settingsAgentStatusValue: TextView
    private lateinit var settingsPowerValue: TextView
    private lateinit var subtitleTactileHaptics: TextView

    // Restored Direct RailRadar Settings Views
    private lateinit var railRadarKeyInput: EditText
    private lateinit var railRadarUrlInput: EditText
    private lateinit var railRadarStatusText: TextView
    private lateinit var railRadarTrainInput: EditText

    // Editorial sliding switch tracks/thumbs
    private lateinit var trackContextMemory: FrameLayout
    private lateinit var thumbContextMemory: View
    private lateinit var trackTactileHaptics: FrameLayout
    private lateinit var thumbTactileHaptics: View
    private lateinit var trackOfflineSync: FrameLayout
    private lateinit var thumbOfflineSync: View
    private lateinit var trackFloatingOrb: FrameLayout
    private lateinit var thumbFloatingOrb: View
    private lateinit var trackEdgeGlow: FrameLayout
    private lateinit var thumbEdgeGlow: View
    private lateinit var trackLiveBubble: FrameLayout
    private lateinit var thumbLiveBubble: View
    private lateinit var trackAutoSendCrossApp: FrameLayout
    private lateinit var thumbAutoSendCrossApp: View
    private lateinit var subtitleAutoSendCrossApp: TextView
    private lateinit var trackWaRemoteTrigger: FrameLayout
    private lateinit var thumbWaRemoteTrigger: View
    private lateinit var subtitleWaRemoteTrigger: TextView
    private lateinit var trackWaAwayMode: FrameLayout
    private lateinit var thumbWaAwayMode: View
    private lateinit var subtitleWaAwayMode: TextView
    private lateinit var settingsWaTrustedValue: TextView
    private lateinit var trackPrivacyMode: FrameLayout
    private lateinit var thumbPrivacyMode: View
    private lateinit var trackLowBattery: FrameLayout
    private lateinit var thumbLowBattery: View
    private lateinit var trackHeadsetMusic: FrameLayout
    private lateinit var thumbHeadsetMusic: View
    private lateinit var trackHeadsetNotifs: FrameLayout
    private lateinit var thumbHeadsetNotifs: View
    private lateinit var trackBargeIn: FrameLayout
    private lateinit var thumbBargeIn: View
    private lateinit var trackVolTrigger: FrameLayout
    private lateinit var thumbVolTrigger: View

    // AI Model Selection screen views
    private lateinit var modelsRadioList: LinearLayout
    private lateinit var modelConfigHeaderLabel: TextView
    private lateinit var modelApiKeyInput: EditText
    private lateinit var btnGetProviderApiKey: TextView
    private lateinit var modelIdInput: EditText
    private lateinit var modelBaseUrlWrap: LinearLayout
    private lateinit var modelBaseUrlInput: EditText
    private lateinit var modelTestResultText: TextView
    private lateinit var secondaryProviderText: TextView
    private lateinit var tertiaryProviderText: TextView
    private lateinit var modelHealthSummaryText: TextView

    // Voice & Wake-Word screen views
    private lateinit var segWakeHeyNova: TextView
    private lateinit var segWakeAll: TextView
    private lateinit var segWakeOff: TextView
    private lateinit var wakeSensPctText: TextView
    private lateinit var wakeSensSeekBar: SeekBar
    private lateinit var segCadenceMeasured: TextView
    private lateinit var segCadenceNatural: TextView
    private lateinit var segCadenceBrisk: TextView
    private lateinit var segSession15: TextView
    private lateinit var segSession30: TextView
    private lateinit var segSession40: TextView
    private lateinit var segListen6: TextView
    private lateinit var segListen10: TextView
    private lateinit var segListen15: TextView
    private lateinit var segListen20: TextView
    private lateinit var segLangHinglish: TextView
    private lateinit var segLangEnglish: TextView
    private lateinit var segLangHindi: TextView
    private lateinit var trackContinuousMode: FrameLayout
    private lateinit var thumbContinuousMode: View
    private lateinit var trackStrictVerify: FrameLayout
    private lateinit var thumbStrictVerify: View
    private lateinit var trackWakeAck: FrameLayout
    private lateinit var thumbWakeAck: View
    private lateinit var voicePickerValue: TextView

    // Permissions screen views
    private lateinit var permStatusMic: FrameLayout
    private lateinit var permStatusCalendar: FrameLayout
    private lateinit var permStatusNotifs: FrameLayout
    private lateinit var permStatusAccessibility: FrameLayout
    private lateinit var permStatusCamera: FrameLayout
    private lateinit var permStatusOverlay: FrameLayout
    private lateinit var permStatusPhone: FrameLayout

    private val stateListener: () -> Unit = {
        if (startupUiReady) {
            runCatching { refreshLiveState() }
        }
    }

    private val voiceTimerRunnable = object : Runnable {
        override fun run() {
            if (currentScreen != Screen.VOICE || sttPaused) return
            val elapsedSec = ((SystemClock.elapsedRealtime() - sttStartedAtMs) / 1000L).coerceAtLeast(0L)
            voiceTimerText.text = String.format(Locale.US, "%02d:%02d", elapsedSec / 60L, elapsedSec % 60L)
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private val speechFallbackLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            if (r.resultCode == Activity.RESULT_OK) {
                val spoken = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                if (!spoken.isNullOrBlank()) {
                    executeCommand(spoken, isVoice = true)
                } else {
                    navigateTo(lastParentBeforeVoice, forward = false)
                }
            } else {
                navigateTo(lastParentBeforeVoice, forward = false)
            }
        }

    private val filePickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) handlePickedDocument(uri)
        }

    private val wakePermsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            continueWakeSetup()
            refreshPermissionsUi()
        }

    private val extraPermsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshPermissionsUi()
        }

    @Volatile
    private var startupUiReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        StartupCrashGuard.installGlobalHandler(this)
        runCatching { Prefs.applyThemeMode(this) }
        runCatching { installSplashScreen() }
        super.onCreate(savedInstanceState)

        val previousCrash = StartupCrashGuard.readLastCrash(this)
        if (previousCrash != null) {
            startupUiReady = false
            showStartupCrashTextScreen(
                title = "Nova Recovered From Previous Crash",
                stackText = previousCrash,
                allowRetry = true
            )
            return
        }

        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            setContentView(R.layout.activity_main)
            findViewById<View>(R.id.mainRoot)?.let { rootV ->
                ViewCompat.setOnApplyWindowInsetsListener(rootV) { v, insets ->
                    val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
                    v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom)
                    insets
                }
            }

            index = AppIndex(this)
            parser = CommandParser(index)
            initLocalTts()

            bindAllViews()
            setupEditorialMotionAndActions()
            setupBackNavigation()
            restorePersistentAiContext()
            refreshActiveScreen()
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { index.refresh() }
            }

            if (intent.getBooleanExtra("autostart", false)) {
                intent.removeExtra("autostart")
                if (!Prefs.privacyPaused(this)) Prefs.setWake(this, true)
                showScreenImmediate(Screen.HOME)
            } else if (intent.getBooleanExtra("open_permissions", false)) {
                intent.removeExtra("open_permissions")
                showScreenImmediate(Screen.PERMISSIONS)
                refreshPermissionsUi()
            } else if (intent.getBooleanExtra("open_conversation", false)) {
                handleOpenConversationIntent(intent)
                showScreenImmediate(Screen.CONVERSATION)
                renderConversationThread()
            } else if (!Prefs.onboardingDone(this)) {
                startActivity(Intent(this, OnboardingActivity::class.java))
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                showScreenImmediate(Screen.HOME)
            } else {
                showScreenImmediate(Screen.HOME)
            }
            startupUiReady = true
        } catch (t: Throwable) {
            startupUiReady = false
            StartupCrashGuard.saveCrashTrace(this, t, "MainActivity.onCreate")
            showStartupCrashScreen(t)
        }
    }

    private fun showStartupCrashScreen(t: Throwable) {
        val stack = android.util.Log.getStackTraceString(t)
        val details = "Nova v${BuildConfig.VERSION_NAME} (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} / SDK ${Build.VERSION.SDK_INT})\n\n$stack"
        showStartupCrashTextScreen(
            title = "Nova Startup Crash Caught",
            stackText = details,
            allowRetry = false
        )
    }

    private fun showStartupCrashTextScreen(title: String, stackText: String, allowRetry: Boolean) {
        setContentView(
            StartupCrashGuard.buildCrashView(
                activity = this,
                title = title,
                stackTraceText = stackText,
                onContinue = if (allowRetry) {
                    { recreate() }
                } else {
                    null
                }
            )
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!startupUiReady) return
        if (intent.getBooleanExtra("open_permissions", false)) {
            intent.removeExtra("open_permissions")
            navigateTo(Screen.PERMISSIONS, forward = true)
        } else if (intent.getBooleanExtra("open_conversation", false)) {
            handleOpenConversationIntent(intent)
            navigateTo(Screen.CONVERSATION, forward = true)
        }
    }

    private fun handleOpenConversationIntent(intent: Intent) {
        intent.removeExtra("open_conversation")
        val sTitle = intent.getStringExtra("summary_title").orEmpty().trim()
        val sBody = intent.getStringExtra("summary_body").orEmpty().trim()
        intent.removeExtra("summary_title")
        intent.removeExtra("summary_body")
        if (sTitle.isNotBlank() || sBody.isNotBlank()) {
            val formatted = if (sTitle.isNotBlank() && sBody.isNotBlank()) "**$sTitle**\n$sBody" else sTitle.ifBlank { sBody }
            if (activeThread.lastOrNull()?.text != formatted) {
                activeThread.add(ThreadMessage(isUser = false, text = formatted, modelTag = "Nova Autopilot"))
            }
            chatThreadTitle.text = sTitle.ifBlank { "Autopilot Summary" }.take(28)
        }
    }

    private fun runSplashSequence() {
        showScreenImmediate(Screen.SPLASH)
        splashProgressFill.scaleX = 0.25f
        splashProgressFill.pivotX = 0f
        splashProgressFill.animate().scaleX(1f).setDuration(680L).start()
        mainHandler.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            if (!Prefs.onboardingDone(this)) {
                startActivity(Intent(this, OnboardingActivity::class.java))
                @Suppress("DEPRECATION")
                overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                showScreenImmediate(Screen.HOME)
            } else {
                navigateTo(Screen.HOME, forward = true)
            }
        }, 720L)
    }

    private fun initLocalTts() {
        localTts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                localTts?.language = if (Prefs.replyLanguage(this) == "english") Locale("en", "IN") else Locale("hi", "IN")
                localTts?.setSpeechRate(Prefs.ttsSpeed(this))
                availableVoices = localTts?.voices
                    ?.filter { it.locale.language in setOf("en", "hi") && !it.isNetworkConnectionRequired }
                    ?.map { it.name }
                    ?.sorted()
                    .orEmpty()
                runOnUiThread { refreshVoiceWakeUi() }
            }
        }
    }

    private fun bindAllViews() {
        screenSplash = findViewById(R.id.screenSplash)
        screenHome = findViewById(R.id.screenHome)
        screenVoice = findViewById(R.id.screenVoice)
        screenConversation = findViewById(R.id.screenConversation)
        screenHistory = findViewById(R.id.screenHistory)
        screenSettings = findViewById(R.id.screenSettings)
        screenModels = findViewById(R.id.screenModels)
        screenVoiceWake = findViewById(R.id.screenVoiceWake)
        screenPermissions = findViewById(R.id.screenPermissions)
        splashProgressFill = findViewById(R.id.splashProgressFill)

        homeDateLabel = findViewById(R.id.homeDateLabel)
        homeGreetingText = findViewById(R.id.homeGreetingText)
        homeVoiceStatusLabel = findViewById(R.id.homeVoiceStatusLabel)
        homeActiveModelPill = findViewById(R.id.homeActiveModelPill)
        homeWaveform = findViewById(R.id.homeWaveform)
        homeCommandInput = findViewById(R.id.homeCommandInput)
        btnHomeSend = findViewById(R.id.btnHomeSend)

        voiceTimerText = findViewById(R.id.voiceTimerText)
        listeningWaveform = findViewById(R.id.listeningWaveform)
        listeningTitle = findViewById(R.id.listeningTitle)
        listeningTranscriptQuote = findViewById(R.id.listeningTranscriptQuote)
        btnVoicePause = findViewById(R.id.btnVoicePause)
        btnVoiceJarvisLive = findViewById(R.id.btnVoiceJarvisLive)

        chatThreadTitle = findViewById(R.id.chatThreadTitle)
        chatAgentStatusBar = findViewById(R.id.chatAgentStatusBar)
        chatAgentStatusText = findViewById(R.id.chatAgentStatusText)
        chatRecyclerView = findViewById(R.id.chatRecyclerView)
        chatAdapter = ChatThreadAdapter { speakable ->
            localTts?.speak(speakable, TextToSpeech.QUEUE_FLUSH, null, "replay-${System.currentTimeMillis()}")
        }
        chatRecyclerView.layoutManager = LinearLayoutManager(this)
        chatRecyclerView.itemAnimator = null
        chatRecyclerView.adapter = chatAdapter
        chatCommandInput = findViewById(R.id.chatCommandInput)
        btnChatSend = findViewById(R.id.btnChatSend)

        historySearchInput = findViewById(R.id.historySearchInput)
        historyTodayHeader = findViewById(R.id.historyTodayHeader)
        historyTodayList = findViewById(R.id.historyTodayList)
        historyYesterdayHeader = findViewById(R.id.historyYesterdayHeader)
        historyYesterdayList = findViewById(R.id.historyYesterdayList)
        historyEmptyText = findViewById(R.id.historyEmptyText)

        settingsAvatarInitials = findViewById(R.id.settingsAvatarInitials)
        settingsProfileName = findViewById(R.id.settingsProfileName)
        settingsProfileSubtitle = findViewById(R.id.settingsProfileSubtitle)
        settingsModelValue = findViewById(R.id.settingsModelValue)
        settingsWakeValue = findViewById(R.id.settingsWakeValue)
        settingsPermCount = findViewById(R.id.settingsPermCount)
        settingsOfflineValue = findViewById(R.id.settingsOfflineValue)
        settingsThemeValue = findViewById(R.id.settingsThemeValue)
        settingsAgentStatusValue = findViewById(R.id.settingsAgentStatusValue)
        settingsPowerValue = findViewById(R.id.settingsPowerValue)
        subtitleTactileHaptics = findViewById(R.id.subtitleTactileHaptics)

        railRadarKeyInput = findViewById(R.id.railRadarKeyInput)
        railRadarUrlInput = findViewById(R.id.railRadarUrlInput)
        railRadarStatusText = findViewById(R.id.railRadarStatusText)
        railRadarTrainInput = findViewById(R.id.railRadarTrainInput)

        trackContextMemory = findViewById(R.id.trackContextMemory)
        thumbContextMemory = findViewById(R.id.thumbContextMemory)
        trackTactileHaptics = findViewById(R.id.trackTactileHaptics)
        thumbTactileHaptics = findViewById(R.id.thumbTactileHaptics)
        trackOfflineSync = findViewById(R.id.trackOfflineSync)
        thumbOfflineSync = findViewById(R.id.thumbOfflineSync)
        trackFloatingOrb = findViewById(R.id.trackFloatingOrb)
        thumbFloatingOrb = findViewById(R.id.thumbFloatingOrb)
        trackEdgeGlow = findViewById(R.id.trackEdgeGlow)
        thumbEdgeGlow = findViewById(R.id.thumbEdgeGlow)
        trackLiveBubble = findViewById(R.id.trackLiveBubble)
        thumbLiveBubble = findViewById(R.id.thumbLiveBubble)
        trackAutoSendCrossApp = findViewById(R.id.trackAutoSendCrossApp)
        thumbAutoSendCrossApp = findViewById(R.id.thumbAutoSendCrossApp)
        subtitleAutoSendCrossApp = findViewById(R.id.subtitleAutoSendCrossApp)
        trackWaRemoteTrigger = findViewById(R.id.trackWaRemoteTrigger)
        thumbWaRemoteTrigger = findViewById(R.id.thumbWaRemoteTrigger)
        subtitleWaRemoteTrigger = findViewById(R.id.subtitleWaRemoteTrigger)
        trackWaAwayMode = findViewById(R.id.trackWaAwayMode)
        thumbWaAwayMode = findViewById(R.id.thumbWaAwayMode)
        subtitleWaAwayMode = findViewById(R.id.subtitleWaAwayMode)
        settingsWaTrustedValue = findViewById(R.id.settingsWaTrustedValue)
        trackPrivacyMode = findViewById(R.id.trackPrivacyMode)
        thumbPrivacyMode = findViewById(R.id.thumbPrivacyMode)
        trackLowBattery = findViewById(R.id.trackLowBattery)
        thumbLowBattery = findViewById(R.id.thumbLowBattery)
        trackHeadsetMusic = findViewById(R.id.trackHeadsetMusic)
        thumbHeadsetMusic = findViewById(R.id.thumbHeadsetMusic)
        trackHeadsetNotifs = findViewById(R.id.trackHeadsetNotifs)
        thumbHeadsetNotifs = findViewById(R.id.thumbHeadsetNotifs)
        trackBargeIn = findViewById(R.id.trackBargeIn)
        thumbBargeIn = findViewById(R.id.thumbBargeIn)
        trackVolTrigger = findViewById(R.id.trackVolTrigger)
        thumbVolTrigger = findViewById(R.id.thumbVolTrigger)

        modelsRadioList = findViewById(R.id.modelsRadioList)
        modelConfigHeaderLabel = findViewById(R.id.modelConfigHeaderLabel)
        modelApiKeyInput = findViewById(R.id.modelApiKeyInput)
        btnGetProviderApiKey = findViewById(R.id.btnGetProviderApiKey)
        modelIdInput = findViewById(R.id.modelIdInput)
        modelBaseUrlWrap = findViewById(R.id.modelBaseUrlWrap)
        modelBaseUrlInput = findViewById(R.id.modelBaseUrlInput)
        modelTestResultText = findViewById(R.id.modelTestResultText)
        secondaryProviderText = findViewById(R.id.secondaryProviderText)
        tertiaryProviderText = findViewById(R.id.tertiaryProviderText)
        modelHealthSummaryText = findViewById(R.id.modelHealthSummaryText)

        segWakeHeyNova = findViewById(R.id.segWakeHeyNova)
        segWakeAll = findViewById(R.id.segWakeAll)
        segWakeOff = findViewById(R.id.segWakeOff)
        wakeSensPctText = findViewById(R.id.wakeSensPctText)
        wakeSensSeekBar = findViewById(R.id.wakeSensSeekBar)
        segCadenceMeasured = findViewById(R.id.segCadenceMeasured)
        segCadenceNatural = findViewById(R.id.segCadenceNatural)
        segCadenceBrisk = findViewById(R.id.segCadenceBrisk)
        segSession15 = findViewById(R.id.segSession15)
        segSession30 = findViewById(R.id.segSession30)
        segSession40 = findViewById(R.id.segSession40)
        segListen6 = findViewById(R.id.segListen6)
        segListen10 = findViewById(R.id.segListen10)
        segListen15 = findViewById(R.id.segListen15)
        segListen20 = findViewById(R.id.segListen20)
        segLangHinglish = findViewById(R.id.segLangHinglish)
        segLangEnglish = findViewById(R.id.segLangEnglish)
        segLangHindi = findViewById(R.id.segLangHindi)
        trackContinuousMode = findViewById(R.id.trackContinuousMode)
        thumbContinuousMode = findViewById(R.id.thumbContinuousMode)
        trackStrictVerify = findViewById(R.id.trackStrictVerify)
        thumbStrictVerify = findViewById(R.id.thumbStrictVerify)
        trackWakeAck = findViewById(R.id.trackWakeAck)
        thumbWakeAck = findViewById(R.id.thumbWakeAck)
        voicePickerValue = findViewById(R.id.voicePickerValue)

        permStatusMic = findViewById(R.id.permStatusMic)
        permStatusCalendar = findViewById(R.id.permStatusCalendar)
        permStatusNotifs = findViewById(R.id.permStatusNotifs)
        permStatusAccessibility = findViewById(R.id.permStatusAccessibility)
        permStatusCamera = findViewById(R.id.permStatusCamera)
        permStatusOverlay = findViewById(R.id.permStatusOverlay)
        permStatusPhone = findViewById(R.id.permStatusPhone)

        homeWaveform.displayMode = VoiceWaveformView.DisplayMode.HOME_BAR
        homeWaveform.continuousIdleWave = true
        listeningWaveform.displayMode = VoiceWaveformView.DisplayMode.RADIAL_LISTENING
        listeningWaveform.continuousIdleWave = true
    }

    private fun screenView(s: Screen): View = when (s) {
        Screen.SPLASH -> screenSplash
        Screen.HOME -> screenHome
        Screen.VOICE -> screenVoice
        Screen.CONVERSATION -> screenConversation
        Screen.HISTORY -> screenHistory
        Screen.SETTINGS -> screenSettings
        Screen.MODELS -> screenModels
        Screen.VOICE_WAKE -> screenVoiceWake
        Screen.PERMISSIONS -> screenPermissions
    }

    private fun showScreenImmediate(target: Screen) {
        Screen.values().forEach { s ->
            screenView(s).visibility = if (s == target) View.VISIBLE else View.GONE
        }
        currentScreen = target
    }

    private fun navigateTo(target: Screen, forward: Boolean = true) {
        if (currentScreen == target) return
        if (currentScreen == Screen.VOICE && target != Screen.VOICE) {
            stopInlineListening()
        }
        val outView = screenView(currentScreen)
        val inView = screenView(target)
        currentScreen = target
        EditorialMotion.transitionScreens(outView, inView, forward)

        when (target) {
            Screen.HOME -> refreshHomeUi()
            Screen.HISTORY -> refreshHistoryUi()
            Screen.SETTINGS -> refreshSettingsUi()
            Screen.MODELS -> refreshModelsUi()
            Screen.VOICE_WAKE -> refreshVoiceWakeUi()
            Screen.PERMISSIONS -> refreshPermissionsUi()
            Screen.CONVERSATION -> renderConversationThread()
            else -> Unit
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when (currentScreen) {
                    Screen.MODELS, Screen.VOICE_WAKE, Screen.PERMISSIONS -> navigateTo(Screen.SETTINGS, forward = false)
                    Screen.VOICE -> navigateTo(lastParentBeforeVoice, forward = false)
                    Screen.CONVERSATION, Screen.HISTORY, Screen.SETTINGS -> navigateTo(Screen.HOME, forward = false)
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun setupEditorialMotionAndActions() {
        // Attach 0.95x Spring Physics + subtle haptics to EVERY clickable button & hairline row across the UI
        EditorialMotion.applySpringPressToTree(findViewById(R.id.mainRoot)) { Prefs.tactileHaptics(this) }

        // --- Home Screen (03) ---
        findViewById<View>(R.id.btnHomeHistory).setOnClickListener { navigateTo(Screen.HISTORY, forward = true) }
        findViewById<View>(R.id.btnHomeSettings).setOnClickListener { navigateTo(Screen.SETTINGS, forward = true) }
        findViewById<View>(R.id.btnHomeVoiceGrid)?.setOnClickListener {
            val acc = NovaAccessibility.instance
            if (acc == null) {
                Toast.makeText(this, "Enable Nova Accessibility in Control -> Permissions first.", Toast.LENGTH_LONG).show()
                navigateTo(Screen.PERMISSIONS, forward = true)
            } else {
                val count = acc.showVoiceGrid()
                Toast.makeText(this, if (count > 0) "Voice Grid ON ($count targets)" else "No clickable targets visible", Toast.LENGTH_SHORT).show()
            }
        }
        homeActiveModelPill.setOnClickListener { navigateTo(Screen.MODELS, forward = true) }
        homeVoiceStatusLabel.setOnClickListener { navigateTo(Screen.VOICE_WAKE, forward = true) }
        homeWaveform.setOnClickListener { openVoiceListening(Screen.HOME) }
        findViewById<View>(R.id.homeAcousticDial)?.setOnClickListener { openVoiceListening(Screen.HOME) }
        findViewById<View>(R.id.btnHomeMic).setOnClickListener { openVoiceListening(Screen.HOME) }

        // --- Nova v27.0 Bento Quick Macro Cards & Banking Guard Strip ---
        findViewById<View>(R.id.cardMacroYtShare)?.setOnClickListener {
            homeCommandInput.setText("Is YouTube video ka link copy karo, y2mate.com par paste karke download karo aur Rahul ko WhatsApp par bhejo")
            homeCommandInput.requestFocus()
            homeCommandInput.setSelection(homeCommandInput.text?.length ?: 0)
        }
        findViewById<View>(R.id.cardMacroPhotosReceipt)?.setOnClickListener {
            homeCommandInput.setText("Photos me meri college fees jama karwane wali raseed dhundh kar Rahul ko bhejo")
            homeCommandInput.requestFocus()
            homeCommandInput.setSelection(homeCommandInput.text?.length ?: 0)
        }
        findViewById<View>(R.id.cardMacroReelsComment)?.setOnClickListener {
            executeCommand("Reel kholo", isVoice = false)
        }
        findViewById<View>(R.id.cardMacroSmartTv)?.setOnClickListener {
            EditorialHubSheets.showEcosystemSheet(this) { cmd -> executeCommand(cmd, isVoice = false) }
        }
        findViewById<View>(R.id.rowHomeBankingGuard)?.setOnClickListener {
            Toast.makeText(this, "SensitiveActionGuard locked: Banking, UPI PINs, OTPs & payments are always blocked.", Toast.LENGTH_LONG).show()
        }
        findViewById<View>(R.id.waGuardCard)?.setOnClickListener {
            EditorialHubSheets.showWhatsAppAutomationSheet(this)
        }

        // --- Nova v23.1 Approved Craft Home UI Wiring ---
        findViewById<View>(R.id.homeCompanionCard)?.setOnClickListener {
            findViewById<NovaCompanionView>(R.id.homeCompanionSprite)?.triggerTapSquash()
            EditorialMotion.animateSquashBounce(findViewById(R.id.homeCharAvatarBox))
            openVoiceListening(Screen.HOME)
        }
        findViewById<View>(R.id.btnCharKibo)?.setOnClickListener { selectHomeCompanionCharacter("kibo") }
        findViewById<View>(R.id.btnCharMochi)?.setOnClickListener { selectHomeCompanionCharacter("mochi") }
        findViewById<View>(R.id.btnCharSora)?.setOnClickListener { selectHomeCompanionCharacter("sora") }

        findViewById<View>(R.id.tileHomeWake)?.setOnClickListener {
            val next = !Prefs.wake(this)
            Prefs.setWake(this, next)
            if (next) runCatching { ContextCompat.startForegroundService(this, Intent(this, ListenService::class.java)) } else runCatching { stopService(Intent(this, ListenService::class.java)) }
            refreshCraftHomeTiles(animate = true)
        }
        findViewById<View>(R.id.tileHomeChar)?.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                }
                Toast.makeText(this, "Overlay permission ON karo taaki Character screen par dikhe", Toast.LENGTH_LONG).show()
            } else {
                val next = !Prefs.floatingOrb(this)
                Prefs.setFloatingOrb(this, next)
                FloatingOrbService.syncState(this)
            }
            refreshCraftHomeTiles(animate = true)
        }
        findViewById<View>(R.id.tileHomeWa)?.setOnClickListener {
            val next = !Prefs.whatsappAwayAutoReplyEnabled(this)
            Prefs.setWhatsappAwayAutoReplyEnabled(this, next)
            refreshCraftHomeTiles(animate = true)
        }
        findViewById<View>(R.id.tileHomeNc)?.setOnClickListener {
            val next = !Prefs.noiseCancellationEnabled(this)
            Prefs.setNoiseCancellationEnabled(this, next)
            refreshCraftHomeTiles(animate = true)
        }

        findViewById<View>(R.id.navDockHome)?.setOnClickListener { navigateTo(Screen.HOME, forward = false) }
        findViewById<View>(R.id.navDockChat)?.setOnClickListener { navigateTo(Screen.CONVERSATION, forward = true) }
        findViewById<View>(R.id.navDockHubs)?.setOnClickListener { navigateTo(Screen.MODELS, forward = true) }
        findViewById<View>(R.id.navDockSettings)?.setOnClickListener { navigateTo(Screen.SETTINGS, forward = true) }

        findViewById<View>(R.id.rowPrompt1).setOnClickListener {
            executeCommand(findViewById<TextView>(R.id.homePrompt1Text).text.toString(), isVoice = false)
        }
        findViewById<View>(R.id.rowPrompt2).setOnClickListener {
            executeCommand(findViewById<TextView>(R.id.homePrompt2Text).text.toString(), isVoice = false)
        }
        findViewById<View>(R.id.rowPromptHubs).setOnClickListener {
            openHubDirectorySheet()
        }
        findViewById<View>(R.id.rowPromptStudios).setOnClickListener {
            EditorialHubSheets.showStudiosSheet(this)
        }

        btnHomeSend.setOnClickListener { submitComposerInput(homeCommandInput) }
        homeCommandInput.setOnEditorActionListener { _, act, _ ->
            if (act == EditorInfo.IME_ACTION_SEND || act == EditorInfo.IME_ACTION_DONE) {
                submitComposerInput(homeCommandInput)
                true
            } else false
        }

        // --- Voice Listening Screen (04) ---
        findViewById<View>(R.id.btnVoiceClose).setOnClickListener {
            jarvisLiveSession?.stop()
            stopInlineListening()
            navigateTo(lastParentBeforeVoice, forward = false)
        }
        findViewById<View>(R.id.btnVoiceSettings).setOnClickListener {
            jarvisLiveSession?.stop()
            stopInlineListening()
            navigateTo(Screen.VOICE_WAKE, forward = true)
        }
        findViewById<View>(R.id.btnListeningMicCenter).setOnClickListener {
            if (sttPaused) startInlineListeningSession() else stopAndSubmitVoice()
        }
        btnVoicePause.setOnClickListener {
            if (sttPaused) {
                sttPaused = false
                btnVoicePause.text = "Pause"
                listeningTitle.text = "Listening..."
                startInlineListeningSession()
            } else {
                sttPaused = true
                btnVoicePause.text = "Resume"
                listeningTitle.text = "Paused"
                stopInlineListening()
            }
        }
        btnVoiceJarvisLive.setOnClickListener {
            val activeSession = jarvisLiveSession
            if (activeSession?.isActive() == true) {
                activeSession.stop()
                btnVoiceJarvisLive.text = "JARVIS Live"
                listeningTitle.text = "Voice ready"
            } else {
                stopInlineListening()
                val session = JarvisLiveVoiceSession(this, object : JarvisLiveVoiceSession.Listener {
                    override fun onSessionStateChanged(active: Boolean, status: String) {
                        btnVoiceJarvisLive.text = if (active) "Live ON" else "JARVIS Live"
                        listeningTitle.text = status
                    }

                    override fun onTranscript(text: String) {
                        listeningTranscriptQuote.text = "“${text.take(180)}”"
                    }

                    override fun onError(message: String) {
                        btnVoiceJarvisLive.text = "JARVIS Live"
                        listeningTranscriptQuote.text = message
                    }
                })
                jarvisLiveSession = session
                session.start()
            }
        }
        findViewById<View>(R.id.btnVoiceDone).setOnClickListener {
            jarvisLiveSession?.stop()
            stopAndSubmitVoice()
        }

        // --- Conversation Screen (05) ---
        findViewById<View>(R.id.btnChatBackHistory).setOnClickListener { navigateTo(Screen.HOME, forward = false) }
        findViewById<View>(R.id.btnChatSettings).setOnClickListener { navigateTo(Screen.SETTINGS, forward = true) }
        chatAgentStatusBar.setOnClickListener { EditorialHubSheets.showAgentActivitySheet(this) }
        findViewById<View>(R.id.btnChatMic).setOnClickListener { openVoiceListening(Screen.CONVERSATION) }
        btnChatSend.setOnClickListener {
            if (isGeneratingReply) {
                stopAllActiveAiAndSpeech()
            } else {
                submitComposerInput(chatCommandInput)
            }
        }
        chatCommandInput.setOnEditorActionListener { _, act, _ ->
            if (act == EditorInfo.IME_ACTION_SEND || act == EditorInfo.IME_ACTION_DONE) {
                if (!isGeneratingReply) submitComposerInput(chatCommandInput)
                true
            } else false
        }

        // --- History Screen (06) ---
        findViewById<View>(R.id.btnHistoryBack).setOnClickListener { navigateTo(Screen.HOME, forward = false) }
        findViewById<View>(R.id.btnHistorySettings).setOnClickListener { navigateTo(Screen.SETTINGS, forward = true) }
        historySearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshHistoryUi() }
            override fun afterTextChanged(s: Editable?) {}
        })

        // --- Settings Screen (07) ---
        findViewById<View>(R.id.btnSettingsBack).setOnClickListener { navigateTo(Screen.HOME, forward = false) }
        findViewById<View>(R.id.settingsProfileRow).setOnClickListener { showEditProfileDialog() }
        findViewById<View>(R.id.rowAiModel).setOnClickListener { navigateTo(Screen.MODELS, forward = true) }
        findViewById<View>(R.id.rowVoiceWake).setOnClickListener { navigateTo(Screen.VOICE_WAKE, forward = true) }
        findViewById<View>(R.id.rowPermissions).setOnClickListener { navigateTo(Screen.PERMISSIONS, forward = true) }
        findViewById<View>(R.id.rowHubTools).setOnClickListener { openHubDirectorySheet() }
        findViewById<View>(R.id.rowOfflineLlm).setOnClickListener {
            EditorialHubSheets.showDiagnosticsAndOfflineSheet(this) { navigateTo(Screen.PERMISSIONS, forward = true) }
        }
        findViewById<View>(R.id.rowThemeMode).setOnClickListener {
            val order = listOf(Prefs.THEME_LIGHT, Prefs.THEME_DARK, Prefs.THEME_AUTO)
            val cur = Prefs.themeMode(this)
            val next = order[(order.indexOf(cur) + 1) % order.size]
            Prefs.setThemeMode(this, next)
            refreshSettingsUi()
        }
        findViewById<View>(R.id.rowOpenImageStudio).setOnClickListener {
            startActivity(Intent(this, ImageStudioActivity::class.java))
        }
        findViewById<View>(R.id.rowOpenVideoStudio).setOnClickListener {
            startActivity(Intent(this, VideoStudioActivity::class.java))
        }
        findViewById<View>(R.id.rowOpenWebAgent).setOnClickListener {
            startActivity(Intent(this, WebAgentActivity::class.java))
        }
        findViewById<View>(R.id.rowOpenDocManager).setOnClickListener {
            EditorialHubSheets.showDocumentStudioSheet(this)
        }
        findViewById<View>(R.id.rowOpenCodingGithub).setOnClickListener {
            EditorialHubSheets.showCodingGithubSheet(this) { cmd -> executeCommand(cmd, isVoice = false) }
        }
        findViewById<View>(R.id.rowOpenAgentActivity).setOnClickListener {
            EditorialHubSheets.showAgentActivitySheet(this)
        }
        findViewById<View>(R.id.btnSaveTestRailRadar).setOnClickListener {
            val key = railRadarKeyInput.text?.toString()?.trim().orEmpty()
            val url = railRadarUrlInput.text?.toString()?.trim().orEmpty().ifEmpty { RailRadarHelper.DEFAULT_BASE_URL }
            Prefs.setRailRadar(this, key, url)
            railRadarStatusText.text = "Testing RailRadar API connection..."
            thread {
                val res = RailRadarHelper.testConnection(key, url)
                runOnUiThread {
                    railRadarStatusText.text = res.message
                    Toast.makeText(this, res.message, Toast.LENGTH_LONG).show()
                }
            }
        }
        findViewById<View>(R.id.btnAskRailRadarTrain).setOnClickListener {
            val q = railRadarTrainInput.text?.toString()?.trim().orEmpty()
            if (q.isNotBlank()) {
                executeCommand("train $q live status", isVoice = false)
            } else {
                Toast.makeText(this, "Enter train number or name (e.g. 12951).", Toast.LENGTH_SHORT).show()
            }
        }

        bindToggleRow(R.id.rowToggleContextMemory, { Prefs.saveHistoryRaw(this) }) { v ->
            Prefs.setSaveHistory(this, v)
            EditorialMotion.renderToggleVisual(this, trackContextMemory, thumbContextMemory, v, true)
        }
        bindToggleRow(R.id.rowToggleTactileHaptics, { Prefs.tactileHaptics(this) }) { v ->
            Prefs.setTactileHaptics(this, v)
            subtitleTactileHaptics.text = if (v) "Spring press response active" else "Muted"
            EditorialMotion.renderToggleVisual(this, trackTactileHaptics, thumbTactileHaptics, v, true)
        }
        bindToggleRow(R.id.rowToggleOfflineSync, { Prefs.offlineDictationSync(this) }) { v ->
            Prefs.setOfflineDictationSync(this, v)
            EditorialMotion.renderToggleVisual(this, trackOfflineSync, thumbOfflineSync, v, true)
            if (v && !ModelFiles.isReady(this) && PhoneInfoHelper.isOnline(this)) {
                Toast.makeText(this, "Syncing offline Vosk Indian voice pack...", Toast.LENGTH_SHORT).show()
                thread { runCatching { ModelFiles.ensure(this) } }
            }
        }
        bindToggleRow(R.id.rowToggleFloatingOrb, { Prefs.floatingOrb(this) }) { v ->
            if (v && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow Overlay access for the Floating Mini-Orb", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Prefs.setFloatingOrb(this, v)
                FloatingOrbService.syncState(this)
                EditorialMotion.renderToggleVisual(this, trackFloatingOrb, thumbFloatingOrb, v, true)
            }
        }
        bindToggleRow(R.id.rowToggleEdgeGlow, { Prefs.edgeGlowEnabled(this) }) { v ->
            if (v && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow Overlay permission for Screen Edge Glow", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Prefs.setEdgeGlowEnabled(this, v)
                if (!v) NovaState.setOverlayGlow(false)
                FloatingOrbService.syncState(this)
                EditorialMotion.renderToggleVisual(this, trackEdgeGlow, thumbEdgeGlow, v, true)
            }
        }
        bindToggleRow(R.id.rowToggleLiveBubble, { Prefs.liveBubbleEnabled(this) }) { v ->
            if (v && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Allow Overlay permission for Live Bubble", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } else {
                Prefs.setLiveBubbleEnabled(this, v)
                if (!v) NovaState.clearBubble()
                FloatingOrbService.syncState(this)
                EditorialMotion.renderToggleVisual(this, trackLiveBubble, thumbLiveBubble, v, true)
            }
        }
        bindToggleRow(R.id.rowToggleAutoSendCrossApp, { Prefs.autoSendCrossApp(this) }) { v ->
            Prefs.setAutoSendCrossApp(this, v)
            EditorialMotion.renderToggleVisual(this, trackAutoSendCrossApp, thumbAutoSendCrossApp, v, true)
            subtitleAutoSendCrossApp.text = if (v) {
                "Auto-Send ON (Payments/OTPs/Passwords hamesha blocked)"
            } else {
                "Ask confirmation before final Send (Payments always blocked)"
            }
        }
        bindToggleRow(R.id.rowToggleWaRemoteTrigger, { Prefs.whatsappRemoteTriggerEnabled(this) }) { v ->
            Prefs.setWhatsappRemoteTriggerEnabled(this, v)
            EditorialMotion.renderToggleVisual(this, trackWaRemoteTrigger, thumbWaRemoteTrigger, v, true)
            if (v && !NovaNotificationListener.connected) {
                Toast.makeText(this, "Enable Notification Access in Permissions for WhatsApp Trigger", Toast.LENGTH_LONG).show()
            }
        }
        bindToggleRow(R.id.rowToggleWaAwayMode, { Prefs.whatsappAwayAutoReplyEnabled(this) }) { v ->
            Prefs.setWhatsappAwayAutoReplyEnabled(this, v)
            EditorialMotion.renderToggleVisual(this, trackWaAwayMode, thumbWaAwayMode, v, true)
            if (v && !NovaNotificationListener.connected) {
                Toast.makeText(this, "Enable Notification Access in Permissions for Away Auto-Reply", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View?>(R.id.rowWaAutomationConfig)?.setOnClickListener {
            EditorialHubSheets.showWhatsAppAutomationSheet(this)
        }
        findViewById<View>(R.id.btnCtrlCharKibo)?.setOnClickListener { selectHomeCompanionCharacter("kibo") }
        findViewById<View>(R.id.btnCtrlCharMochi)?.setOnClickListener { selectHomeCompanionCharacter("mochi") }
        findViewById<View>(R.id.btnCtrlCharSora)?.setOnClickListener { selectHomeCompanionCharacter("sora") }
        findViewById<View>(R.id.rowBankingGuardLocked)?.setOnClickListener {
            Toast.makeText(this, "Banking, UPI PIN, OTP & password hard-block is permanently locked ON.", Toast.LENGTH_LONG).show()
        }
        bindToggleRow(R.id.rowToggleAmbientDial, { Prefs.ambientDialMotion(this) }) { v ->
            Prefs.setAmbientDialMotion(this, v)
            findViewById<View>(R.id.trackAmbientDial)?.let { tr ->
                findViewById<View>(R.id.thumbAmbientDial)?.let { th ->
                    EditorialMotion.renderToggleVisual(this, tr, th, v, true)
                }
            }
            refreshLiveState()
        }
        bindToggleRow(R.id.rowToggleWaAskReply, { !Prefs.privacyPaused(this) }) { v ->
            if (!v) ActionExecutor.pauseEverything(this) else ActionExecutor.resumeFromPrivacyPause(this)
            refreshSettingsUi()
            refreshLiveState()
        }
        bindToggleRow(R.id.rowToggleAutoSpeakerphone, { Prefs.autoSpeakerphoneCalls(this) }) { v ->
            Prefs.setAutoSpeakerphoneCalls(this, v)
            findViewById<View>(R.id.trackAutoSpeakerphone)?.let { tr ->
                findViewById<View>(R.id.thumbAutoSpeakerphone)?.let { th ->
                    EditorialMotion.renderToggleVisual(this, tr, th, v, true)
                }
            }
        }
        bindToggleRow(R.id.rowToggleYtSkipAd, { Prefs.youtubeAutoSkipAd(this) }) { v ->
            Prefs.setYoutubeAutoSkipAd(this, v)
            findViewById<View>(R.id.trackYtSkipAd)?.let { tr ->
                findViewById<View>(R.id.thumbYtSkipAd)?.let { th ->
                    EditorialMotion.renderToggleVisual(this, tr, th, v, true)
                }
            }
        }
        bindToggleRow(R.id.rowToggleEarbudsPrivacy, { Prefs.privateEarbudsMode(this) }) { v ->
            Prefs.setPrivateEarbudsMode(this, v)
            findViewById<View>(R.id.trackEarbudsPrivacy)?.let { tr ->
                findViewById<View>(R.id.thumbEarbudsPrivacy)?.let { th ->
                    EditorialMotion.renderToggleVisual(this, tr, th, v, true)
                }
            }
        }
        bindToggleRow(R.id.rowToggleWatchdog, { Prefs.serviceWatchdogEnabled(this) }) { v ->
            Prefs.setServiceWatchdogEnabled(this, v)
            findViewById<View>(R.id.trackWatchdog)?.let { tr ->
                findViewById<View>(R.id.thumbWatchdog)?.let { th ->
                    EditorialMotion.renderToggleVisual(this, tr, th, v, true)
                }
            }
        }
        bindToggleRow(R.id.rowTogglePrivacyMode, { Prefs.privacyPaused(this) }) { v ->
            if (v) ActionExecutor.pauseEverything(this) else ActionExecutor.resumeFromPrivacyPause(this)
            FloatingOrbService.syncState(this)
            EditorialMotion.renderToggleVisual(this, trackPrivacyMode, thumbPrivacyMode, Prefs.privacyPaused(this), true)
            refreshHomeUi()
        }
        bindToggleRow(R.id.rowToggleLowBattery, { Prefs.lowBatteryAlert(this) }) { v ->
            Prefs.setLowBatteryAlert(this, v)
            EditorialMotion.renderToggleVisual(this, trackLowBattery, thumbLowBattery, v, true)
        }
        bindToggleRow(R.id.rowToggleHeadsetMusic, { Prefs.headsetAutoMusic(this) }) { v ->
            Prefs.setHeadsetAutoMusic(this, v)
            EditorialMotion.renderToggleVisual(this, trackHeadsetMusic, thumbHeadsetMusic, v, true)
        }
        bindToggleRow(R.id.rowToggleHeadsetNotifs, { Prefs.headsetReadNotifs(this) }) { v ->
            Prefs.setHeadsetReadNotifs(this, v)
            EditorialMotion.renderToggleVisual(this, trackHeadsetNotifs, thumbHeadsetNotifs, v, true)
        }
        bindToggleRow(R.id.rowToggleBargeIn, { Prefs.bargeInEnabled(this) }) { v ->
            Prefs.setBargeInEnabled(this, v)
            EditorialMotion.renderToggleVisual(this, trackBargeIn, thumbBargeIn, v, true)
        }
        bindToggleRow(R.id.rowToggleVolTrigger, { Prefs.volumeTriggerEnabled(this) }) { v ->
            Prefs.setVolumeTriggerEnabled(this, v)
            EditorialMotion.renderToggleVisual(this, trackVolTrigger, thumbVolTrigger, v, true)
        }

        findViewById<View>(R.id.rowPowerProfile).setOnClickListener {
            val order = listOf(Prefs.POWER_BALANCED, Prefs.POWER_BATTERY_SAVER, Prefs.POWER_HIGH)
            val cur = Prefs.powerMode(this)
            val next = order[(order.indexOf(cur) + 1) % order.size]
            Prefs.setPowerMode(this, next)
            notifyServiceSettingsChanged()
            refreshSettingsUi()
        }
        findViewById<View>(R.id.rowDiagnostics).setOnClickListener {
            EditorialHubSheets.showDiagnosticsAndOfflineSheet(this) { navigateTo(Screen.PERMISSIONS, forward = true) }
        }
        findViewById<View>(R.id.rowBatterySetup).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Vivo T3 / OriginOS 6 Keep-Alive Checklist")
                .setMessage(NovaDiagnostics.vivoSetupInstructions())
                .setPositiveButton("1-Tap Keep-Alive Settings") { _, _ ->
                    Toast.makeText(this, NovaDiagnostics.openOemBackgroundSettings(this), Toast.LENGTH_LONG).show()
                }
                .setNeutralButton("Battery Unrestricted") { _, _ ->
                    runCatching {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                    }
                }
                .setNegativeButton("Close", null)
                .show()
        }
        findViewById<View>(R.id.rowReplayTour).setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }
        findViewById<View>(R.id.btnClearVoiceCache).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear Local Voice Cache")
                .setMessage("Remove cached voice conversation turn memory? Saved API keys stay safe.")
                .setPositiveButton("Clear Cache") { _, _ ->
                    GeminiClient.clearChatHistory()
                    activeThread.clear()
                    SmartMemory.clearHistory(this)
                    Toast.makeText(this, "Local voice & chat cache cleared.", Toast.LENGTH_SHORT).show()
                    refreshHistoryUi()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
        findViewById<View>(R.id.btnClearAllData).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Clear All Stored Data & Keys")
                .setMessage("Permanently remove all saved API keys, memories, chat history, expenses, and Vault docs?")
                .setPositiveButton("Erase Everything") { _, _ ->
                    Prefs.clearAllLocalData(this)
                    activeThread.clear()
                    refreshAllUi()
                    Toast.makeText(this, "All local data and encrypted keys cleared.", Toast.LENGTH_LONG).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        // --- AI Model Selection Screen (08) ---
        findViewById<View>(R.id.btnModelsBack).setOnClickListener { navigateTo(Screen.SETTINGS, forward = false) }
        findViewById<View>(R.id.btnToggleApiKeyVis)?.setOnClickListener {
            val isMasked = (modelApiKeyInput.inputType and android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD) !=
                android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            modelApiKeyInput.inputType = if (isMasked) {
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            modelApiKeyInput.setSelection(modelApiKeyInput.text?.length ?: 0)
        }
        findViewById<View>(R.id.btnSaveTestModel).setOnClickListener { saveAndTestActiveModel() }
        findViewById<View>(R.id.btnFetchModels).setOnClickListener { fetchAndPickProviderModels() }
        findViewById<View>(R.id.btnCustomAuthHeaderToggle).setOnClickListener {
            val next = if (Prefs.customAuthHeader(this) == "Bearer") "x-api-key" else "Bearer"
            Prefs.setCustomAuthHeader(this, next)
            refreshModelsUi()
        }
        findViewById<View>(R.id.btnSaveCustomProfile).setOnClickListener { promptSaveCustomProfile() }
        findViewById<View>(R.id.btnManageCustomProfiles).setOnClickListener { showManageCustomProfilesDialog() }
        findViewById<View>(R.id.btnPickFastProfile).setOnClickListener { showPickTaskProfileDialog(isVision = false) }
        findViewById<View>(R.id.btnPickVisionProfile).setOnClickListener { showPickTaskProfileDialog(isVision = true) }
        findViewById<View>(R.id.btnClearModelKey).setOnClickListener {
            val p = Prefs.aiProvider(this)
            Prefs.clearAiKey(this, p)
            modelApiKeyInput.setText("")
            modelTestResultText.visibility = View.VISIBLE
            modelTestResultText.text = "${OpenAiCompat.label(p)} key cleared."
            refreshModelsUi()
        }
        findViewById<View>(R.id.btnCycleSecondaryProvider).setOnClickListener { cycleFallbackProvider(isSecondary = true) }
        findViewById<View>(R.id.btnCycleTertiaryProvider).setOnClickListener { cycleFallbackProvider(isSecondary = false) }
        findViewById<View>(R.id.rowOpenOfflineLlmFromModels).setOnClickListener {
            EditorialHubSheets.showDiagnosticsAndOfflineSheet(this) { navigateTo(Screen.PERMISSIONS, forward = true) }
        }

        // --- Voice & Wake-Word Screen (09) ---
        findViewById<View>(R.id.btnWakeBack).setOnClickListener { navigateTo(Screen.SETTINGS, forward = false) }
        segWakeHeyNova.setOnClickListener { setWakeTriggerMode("hey_nova") }
        segWakeAll.setOnClickListener { setWakeTriggerMode("all") }
        segWakeOff.setOnClickListener { setWakeTriggerMode("off") }

        wakeSensSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                wakeSensPctText.text = "$progress%"
                if (fromUser) {
                    // Map 0..100 slider smoothly into threshold range 0.85f (strict) -> 0.45f (responsive)
                    val thresh = 0.85f - (progress / 100f) * 0.40f
                    Prefs.setWakeThreshold(this@MainActivity, thresh)
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) { notifyServiceSettingsChanged() }
        })

        segCadenceMeasured.setOnClickListener { updateCadence("measured") }
        segCadenceNatural.setOnClickListener { updateCadence("natural") }
        segCadenceBrisk.setOnClickListener { updateCadence("brisk") }

        segSession15.setOnClickListener { Prefs.setSessionDurationSeconds(this, 15); refreshVoiceWakeUi() }
        segSession30.setOnClickListener { Prefs.setSessionDurationSeconds(this, 30); refreshVoiceWakeUi() }
        segSession40.setOnClickListener { Prefs.setSessionDurationSeconds(this, 40); refreshVoiceWakeUi() }

        segListen6.setOnClickListener { Prefs.setListenTimeoutSeconds(this, 6); refreshVoiceWakeUi(); notifyServiceSettingsChanged() }
        segListen10.setOnClickListener { Prefs.setListenTimeoutSeconds(this, 10); refreshVoiceWakeUi(); notifyServiceSettingsChanged() }
        segListen15.setOnClickListener { Prefs.setListenTimeoutSeconds(this, 15); refreshVoiceWakeUi(); notifyServiceSettingsChanged() }
        segListen20.setOnClickListener { Prefs.setListenTimeoutSeconds(this, 20); refreshVoiceWakeUi(); notifyServiceSettingsChanged() }

        segLangHinglish.setOnClickListener { updateReplyLanguage("hinglish") }
        segLangEnglish.setOnClickListener { updateReplyLanguage("english") }
        segLangHindi.setOnClickListener { updateReplyLanguage("hindi") }

        bindToggleRow(R.id.rowToggleContinuousMode, { Prefs.continuousMode(this) }) { v ->
            Prefs.setContinuousMode(this, v)
            EditorialMotion.renderToggleVisual(this, trackContinuousMode, thumbContinuousMode, v, true)
            notifyServiceSettingsChanged()
        }

        bindToggleRow(R.id.rowToggleStrictVerify, { Prefs.strictWakeVerify(this) }) { v ->
            Prefs.setStrictWakeVerify(this, v)
            EditorialMotion.renderToggleVisual(this, trackStrictVerify, thumbStrictVerify, v, true)
            notifyServiceSettingsChanged()
        }
        bindToggleRow(R.id.rowToggleWakeAck, { Prefs.wakeVoiceReply(this) }) { v ->
            Prefs.setWakeVoiceReply(this, v)
            Prefs.setSoundFeedback(this, v)
            EditorialMotion.renderToggleVisual(this, trackWakeAck, thumbWakeAck, v, true)
            notifyServiceSettingsChanged()
        }
        findViewById<View>(R.id.rowVoicePicker).setOnClickListener { showVoicePickerDialog() }

        // --- Permissions Screen (10) ---
        findViewById<View>(R.id.btnPermBack).setOnClickListener { navigateTo(Screen.SETTINGS, forward = false) }
        findViewById<View>(R.id.permRowMic).setOnClickListener {
            extraPermsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
        findViewById<View>(R.id.permRowCalendar).setOnClickListener {
            extraPermsLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR))
        }
        findViewById<View>(R.id.permRowNotifs).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
                extraPermsLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            } else {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        findViewById<View>(R.id.permRowAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<View>(R.id.permRowCamera).setOnClickListener {
            extraPermsLauncher.launch(arrayOf(Manifest.permission.CAMERA))
        }
        findViewById<View>(R.id.permRowOverlay).setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        findViewById<View>(R.id.permRowPhone).setOnClickListener {
            val perms = mutableListOf(
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS,
                Manifest.permission.READ_PHONE_STATE
            )
            if (Build.VERSION.SDK_INT >= 26) perms += Manifest.permission.ANSWER_PHONE_CALLS
            extraPermsLauncher.launch(perms.toTypedArray())
        }
        findViewById<View>(R.id.btnReviewPermissions).setOnClickListener {
            val need = mutableListOf<String>()
            listOf(
                Manifest.permission.RECORD_AUDIO,
                Manifest.permission.READ_CALENDAR,
                Manifest.permission.CAMERA,
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.CALL_PHONE,
                Manifest.permission.SEND_SMS
            ).forEach { if (!granted(it)) need += it }
            if (Build.VERSION.SDK_INT >= 33) {
                if (!granted(Manifest.permission.POST_NOTIFICATIONS)) need += Manifest.permission.POST_NOTIFICATIONS
                if (!granted(Manifest.permission.READ_MEDIA_IMAGES)) need += Manifest.permission.READ_MEDIA_IMAGES
            } else {
                if (!granted(Manifest.permission.READ_EXTERNAL_STORAGE)) need += Manifest.permission.READ_EXTERNAL_STORAGE
            }
            if (Build.VERSION.SDK_INT >= 31) {
                if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) need += Manifest.permission.BLUETOOTH_CONNECT
                if (!granted(Manifest.permission.BLUETOOTH_SCAN)) need += Manifest.permission.BLUETOOTH_SCAN
            }
            if (need.isNotEmpty()) {
                extraPermsLauncher.launch(need.toTypedArray())
            } else {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        }
    }

    private fun bindToggleRow(rowId: Int, currentVal: () -> Boolean, onChange: (Boolean) -> Unit) {
        findViewById<View?>(rowId)?.setOnClickListener {
            onChange(!currentVal())
        }
    }

    private fun openHubDirectorySheet() {
        EditorialHubSheets.showHubDirectory(
            activity = this,
            onRunCommand = { cmd -> executeCommand(cmd, isVoice = false) },
            onPickDocument = { filePickerLauncher.launch(arrayOf("*/*")) },
            onOpenPermissions = { navigateTo(Screen.PERMISSIONS, forward = true) }
        )
    }

    // ------------------------------------------------------------------ Voice Listening Screen (04)
    private fun openVoiceListening(from: Screen) {
        lastParentBeforeVoice = from
        if (ListenService.running && !Prefs.privacyPaused(this)) {
            runCatching {
                startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_INTERRUPT_AND_LISTEN))
            }
            sttPaused = false
            sttStartedAtMs = SystemClock.elapsedRealtime()
            voiceTimerText.text = "00:00"
            listeningTitle.text = "Listening..."
            listeningTranscriptQuote.text = "“Speak naturally — Nova service active...”"
            btnVoicePause.text = "Pause"
            navigateTo(Screen.VOICE, forward = true)
            mainHandler.removeCallbacks(voiceTimerRunnable)
            mainHandler.post(voiceTimerRunnable)
            return
        }

        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(this, "Microphone permission required for voice listening.", Toast.LENGTH_SHORT).show()
            extraPermsLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            return
        }

        sttPaused = false
        pendingVoiceTranscript = ""
        sttStartedAtMs = SystemClock.elapsedRealtime()
        voiceTimerText.text = "00:00"
        listeningTitle.text = "Listening..."
        listeningTranscriptQuote.text = "“Speak naturally in Hinglish or English...”"
        btnVoicePause.text = "Pause"
        navigateTo(Screen.VOICE, forward = true)
        mainHandler.removeCallbacks(voiceTimerRunnable)
        mainHandler.post(voiceTimerRunnable)
        startInlineListeningSession()
    }

    private fun startInlineListeningSession() {
        stopInlineListening()
        AiRouter.resetCancellation()
        inlineBestPartial = ""
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            try {
                speechFallbackLauncher.launch(
                    Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                    }
                )
            } catch (_: Exception) {
                listeningTitle.text = "Speech engine unavailable"
                listeningTranscriptQuote.text = "“Type your request below on Home.”"
            }
            return
        }

        inlineSr = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    listeningTitle.text = "Listening..."
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {
                    NovaState.lastMicRms = ((rmsdB.coerceIn(0f, 12f) / 12f) * 1400f).toInt()
                }
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    listeningTitle.text = "Processing..."
                }
                override fun onError(error: Int) {
                    if (currentScreen == Screen.VOICE && !sttPaused) {
                        val msg = if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                            "Didn't catch that — tap mic to retry"
                        } else {
                            "Mic interrupted — tap mic to retry"
                        }
                        listeningTitle.text = msg
                    }
                }
                override fun onResults(results: Bundle?) {
                    val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    val bestFromResults = list.firstOrNull { cand ->
                        NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(cand)) != null
                    } ?: list.firstOrNull().orEmpty().trim()
                    val merged = NovaOrchestrator.mergePartialAppPrefix(inlineBestPartial, bestFromResults)
                    if (merged.isNotBlank()) {
                        pendingVoiceTranscript = merged
                        listeningTranscriptQuote.text = "“$merged”"
                        executeCommand(merged, isVoice = true)
                    } else if (pendingVoiceTranscript.isNotBlank()) {
                        val fallbackMerged = NovaOrchestrator.mergePartialAppPrefix(inlineBestPartial, pendingVoiceTranscript)
                        executeCommand(fallbackMerged, isVoice = true)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    if (part.isNotEmpty()) {
                        if (part.length >= inlineBestPartial.length ||
                            NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(part)) != null &&
                            NovaOrchestrator.detectPlatformMention(NovaOrchestrator.normalizeCreationSpeech(inlineBestPartial)) == null
                        ) {
                            inlineBestPartial = part
                        }
                        pendingVoiceTranscript = NovaOrchestrator.mergePartialAppPrefix(inlineBestPartial, part)
                        listeningTranscriptQuote.text = "“$pendingVoiceTranscript”"
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }

        val listenTimeoutMs = Prefs.listenTimeoutMs(this)
        val endPauseMs = (listenTimeoutMs / 2L).coerceIn(3200L, 5200L)
        val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-IN")
            putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("hi-IN"))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, endPauseMs)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, (endPauseMs - 500L).coerceIn(2500L, 4600L))
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, listenTimeoutMs.coerceIn(5500L, 20_000L))
        }
        runCatching { inlineSr?.startListening(recIntent) }
    }

    private fun stopInlineListening() {
        mainHandler.removeCallbacks(voiceTimerRunnable)
        runCatching { inlineSr?.stopListening() }
        runCatching { inlineSr?.destroy() }
        inlineSr = null
        NovaState.lastMicRms = 0
    }

    private fun stopAndSubmitVoice() {
        val rawCandidate = pendingVoiceTranscript.trim()
        val candidate = NovaOrchestrator.mergePartialAppPrefix(inlineBestPartial, rawCandidate)
        stopInlineListening()
        if (candidate.isNotBlank()) {
            executeCommand(candidate, isVoice = true)
        } else {
            navigateTo(lastParentBeforeVoice, forward = false)
        }
    }

    // ------------------------------------------------------------------ Command Execution & Conversation (05)
    private fun submitComposerInput(input: EditText) {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        input.setText("")
        executeCommand(text, isVoice = false)
    }

    private fun stopAllActiveAiAndSpeech() {
        currentStreamUiToken++
        isGeneratingReply = false
        AiRouter.cancelActiveRequest()
        MacroStore.cancelActiveWorkflow()
        NovaOrchestrator.cancelAutonomousRun()
        NovaOrchestrator.clearActiveTask()
        ActionExecutor.clearPending()
        VoiceFlashcardManager.stopSession()
        InterviewVivaManager.stopSession()
        localTts?.stop()
        NovaAccessibility.instance?.stopAgent()
        if (ListenService.running) {
            runCatching {
                startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_AGENT))
            }
        }
        updateSendStopButtonVisual()
    }

    private fun updateSendStopButtonVisual() {
        if (isGeneratingReply) {
            btnChatSend.setBackgroundResource(R.drawable.bg_warning_pill)
            btnChatSend.setImageResource(R.drawable.ic_stop_circle)
        } else {
            btnChatSend.setBackgroundResource(R.drawable.bg_segmented_active)
            btnChatSend.setImageResource(R.drawable.ic_arrow_upward)
        }
        btnChatSend.imageTintList = android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.nova_on_primary))
    }

    private fun executeCommand(rawText: String, isVoice: Boolean) {
        val preClean = HinglishConverter.toHinglish(rawText)
        if (preClean.isBlank()) return

        if (WakeStopDetector.isStopCommand(preClean)) {
            stopAllActiveAiAndSpeech()
            appendAssistantReply("Stopped.", OpenAiCompat.label(Prefs.aiProvider(this)), speak = false)
            return
        }
        val repair = VoiceIntentRepair.repair(preClean, index.apps, Contacts.listDisplayNames(this))
        val hinglish = repair.repaired.ifBlank { preClean }
        if (repair.badgeText.isNotBlank()) {
            FloatingOrbService.postBubble(this, hinglish, "", 4500L)
        }
        AiRouter.resetCancellation()

        activeThread.add(ThreadMessage(isUser = true, text = hinglish, isVoice = isVoice))
        chatThreadTitle.text = hinglish.take(28).let { if (hinglish.length > 28) "$it..." else it }
        if (currentScreen != Screen.CONVERSATION) {
            navigateTo(Screen.CONVERSATION, forward = true)
        } else {
            renderConversationThread()
        }

        if (VoiceFlashcardManager.active) {
            val fcReply = VoiceFlashcardManager.handleAnswer(hinglish)
            if (fcReply.isNotEmpty()) {
                appendAssistantReply(fcReply, "Study Coach", speak = isVoice)
                return
            }
        }
        if (InterviewVivaManager.active) {
            val placeholder = addStreamingAssistantPlaceholder("Interview Coach")
            thread {
                val vivaReply = InterviewVivaManager.handleAnswer(this, hinglish)
                runOnUiThread {
                    if (vivaReply.isNotEmpty()) finalizeStreamingBubble(placeholder, vivaReply, speak = isVoice)
                    else runResolverAndReply(hinglish, isVoice, placeholder)
                }
            }
            return
        }
        if (NovaOrchestrator.hasActiveTask()) {
            val placeholder = addStreamingAssistantPlaceholder("Travel Planner")
            thread {
                val taskReply = NovaOrchestrator.tryContinueActiveTask(this, hinglish)
                runOnUiThread {
                    if (taskReply != null) finalizeStreamingBubble(placeholder, taskReply, speak = isVoice)
                    else runResolverAndReply(hinglish, isVoice, placeholder)
                }
            }
            return
        }
        CommandIntentRegistry.matchSystemIntent(hinglish)?.let { sysMatch ->
            val reply = when (sysMatch.intent) {
                CommandIntentRegistry.SystemIntent.RESET_AI_CIRCUIT -> {
                    AiRouter.resetCircuit()
                    "AI provider circuit-breaker reset ho gaya hai. Sabhi providers ab active hain."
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
                    "Sensitive action confirmation guard ON kar diya hai (Calls/SMS/WhatsApp)."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_ACTION_GUARD -> {
                    Prefs.setSensitiveActionGuard(this, false)
                    "Sensitive action confirmation guard OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.AI_HEALTH_REPORT -> AiRouter.usageAndHealthSummary(this)
                CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_AWAY -> {
                    Prefs.setWhatsappAwayAutoReplyEnabled(this, true)
                    refreshSettingsUi()
                    "WhatsApp Away Auto-Reply mode ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_AWAY -> {
                    Prefs.setWhatsappAwayAutoReplyEnabled(this, false)
                    refreshSettingsUi()
                    "WhatsApp Away Auto-Reply mode OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_WHATSAPP_REMOTE -> {
                    Prefs.setWhatsappRemoteTriggerEnabled(this, true)
                    refreshSettingsUi()
                    "WhatsApp Remote Command Trigger ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_WHATSAPP_REMOTE -> {
                    Prefs.setWhatsappRemoteTriggerEnabled(this, false)
                    refreshSettingsUi()
                    "WhatsApp Remote Command Trigger OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_LIVE_CONTROL -> {
                    Prefs.setLiveHandsFreeMode(this, true)
                    NovaState.setLiveControl(true, false)
                    runCatching {
                        ContextCompat.startForegroundService(this, Intent(this, ListenService::class.java).setAction(ListenService.ACTION_START_LIVE_CONTROL))
                    }
                    FloatingOrbService.syncState(this)
                    "Live Hands-Free Control Mode ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_LIVE_CONTROL -> {
                    Prefs.setLiveHandsFreeMode(this, false)
                    NovaState.setLiveControl(false, false)
                    runCatching {
                        startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_STOP_LIVE_CONTROL))
                    }
                    FloatingOrbService.hideCursor()
                    FloatingOrbService.syncState(this)
                    "Live Hands-Free Control Mode OFF kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.ENABLE_NOISE_CANCEL -> {
                    Prefs.setNoiseCancellationEnabled(this, true)
                    notifyServiceSettingsChanged()
                    "Noise cancellation & echo suppression ON kar diya hai."
                }
                CommandIntentRegistry.SystemIntent.DISABLE_NOISE_CANCEL -> {
                    Prefs.setNoiseCancellationEnabled(this, false)
                    notifyServiceSettingsChanged()
                    "Noise cancellation OFF kar diya hai (raw clean mic active)."
                }
            }
            appendAssistantReply(reply, "Nova System", speak = isVoice)
            return
        }

        FastScreenCommander.tryExecuteFast(this, hinglish)?.let { fastReply ->
            appendAssistantReply(fastReply, "FastScreenCommander (<350ms)", speak = isVoice)
            return
        }

        if (ActionExecutor.hasActivePending()) {
            val placeholder = addStreamingAssistantPlaceholder("Nova Confirmation")
            ActionExecutor.handleConfirmationInput(hinglish) { reply ->
                if (reply.isNotEmpty()) {
                    finalizeStreamingBubble(placeholder, reply, speak = isVoice)
                } else {
                    ActionExecutor.clearPending()
                    runResolverAndReply(hinglish, isVoice, placeholder)
                }
            }
            return
        }

        if (JarvisMissionEngine.isCompoundMission(hinglish) &&
            NovaOrchestrator.detectMultiStepPlan(hinglish, index.apps).isEmpty() &&
            MacroStore.findMatch(this, hinglish) == null &&
            !hinglish.contains("whatsapp", ignoreCase = true) &&
            !hinglish.contains("comment", ignoreCase = true)
        ) {
            val placeholder = addStreamingAssistantPlaceholder("J.A.R.V.I.S. Mission Control")
            thread {
                val mission = JarvisMissionEngine.executeMission(this, hinglish) { step ->
                    JarvisMissionEngine.executeStepViaResolver(this, index, parser, step)
                }
                runOnUiThread { finalizeStreamingBubble(placeholder, mission.debrief, speak = isVoice) }
            }
            return
        }

        val modelLabel = "${OpenAiCompat.label(Prefs.aiProvider(this))} · ${Prefs.activeModel(this)}"
        val placeholder = addStreamingAssistantPlaceholder(modelLabel)
        runResolverAndReply(hinglish, isVoice, placeholder)
    }

    private fun runResolverAndReply(hinglish: String, speakOut: Boolean, placeholder: ThreadMessage) {
        isGeneratingReply = true
        updateSendStopButtonVisual()

        val matchedMacro = MacroStore.findMatch(this, hinglish)
        if (matchedMacro != null) {
            ActionExecutor.runWorkflowAsync(this, index, parser, matchedMacro.trigger, matchedMacro.actions, hinglish) { reply ->
                isGeneratingReply = false
                updateSendStopButtonVisual()
                finalizeStreamingBubble(placeholder, reply, speak = speakOut)
            }
            return
        }
        index.refresh()
        val multiSteps = NovaOrchestrator.detectMultiStepPlan(hinglish, index.apps)
        if (multiSteps.isNotEmpty()) {
            ActionExecutor.runAutonomousPipelineAsync(this, hinglish, multiSteps) { reply ->
                isGeneratingReply = false
                updateSendStopButtonVisual()
                finalizeStreamingBubble(placeholder, reply, speak = speakOut)
            }
            return
        }
        val chained = UltimatePowerHelper.splitChainedCommands(hinglish)
        if (chained.size >= 2) {
            ActionExecutor.runChainedAsync(this, index, parser, chained, hinglish) { reply ->
                isGeneratingReply = false
                updateSendStopButtonVisual()
                finalizeStreamingBubble(placeholder, reply, speak = speakOut)
            }
            return
        }

        Resolver.resolve(this, index, parser, hinglish) { cmd ->
            if (MainAssistantAgent.supportsVoiceStreaming(this, cmd)) {
                val myTok = ++currentStreamUiToken
                var spokeFirst = false
                var uttSeq = 0
                ActionExecutor.runStreamingAsync(
                    context = this,
                    c = cmd,
                    onPartial = { acc ->
                        if (currentStreamUiToken == myTok) {
                            updateMessageTextById(placeholder.id, acc)
                        }
                    },
                    onSentence = { sent ->
                        if (currentStreamUiToken == myTok && speakOut && !ListenService.running && sent.isNotBlank()) {
                            val mode = if (!spokeFirst) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                            spokeFirst = true
                            localTts?.speak(sent, mode, null, "ui-stream-$myTok-${uttSeq++}")
                        }
                    },
                    onDone = { reply ->
                        if (currentStreamUiToken != myTok) return@runStreamingAsync
                        isGeneratingReply = false
                        updateSendStopButtonVisual()
                        finalizeStreamingBubble(placeholder, reply, speak = speakOut && !spokeFirst)
                    }
                )
            } else {
                ActionExecutor.runAsync(this, index, cmd) { reply ->
                    isGeneratingReply = false
                    updateSendStopButtonVisual()
                    finalizeStreamingBubble(placeholder, reply, speak = speakOut)
                }
            }
        }
    }

    private fun addStreamingAssistantPlaceholder(modelTag: String): ThreadMessage {
        val m = ThreadMessage(isUser = false, text = "Thinking...", modelTag = modelTag)
        activeThread.add(m)
        renderConversationThread()
        return m
    }

    private fun updateMessageTextById(id: Long, newText: String) {
        val idx = activeThread.indexOfLast { it.id == id }
        if (idx >= 0) {
            activeThread[idx] = activeThread[idx].copy(text = newText)
            chatAdapter.submitList(activeThread.toList())
            if (activeThread.isNotEmpty()) {
                chatRecyclerView.scrollToPosition(activeThread.lastIndex)
            }
        }
    }

    private fun finalizeStreamingBubble(msg: ThreadMessage, finalReply: String, speak: Boolean) {
        updateMessageTextById(msg.id, finalReply)
        NovaAppWidgetProvider.requestUpdate(this)
        if (speak && !ListenService.running) {
            localTts?.speak(MarkdownFormatter.stripForSpeech(finalReply), TextToSpeech.QUEUE_FLUSH, null, "ui-${System.currentTimeMillis()}")
        }
    }

    private fun appendAssistantReply(reply: String, modelTag: String, speak: Boolean) {
        activeThread.add(ThreadMessage(isUser = false, text = reply, modelTag = modelTag))
        renderConversationThread()
        NovaAppWidgetProvider.requestUpdate(this)
        if (speak && !ListenService.running) {
            localTts?.speak(MarkdownFormatter.stripForSpeech(reply), TextToSpeech.QUEUE_FLUSH, null, "ui-${System.currentTimeMillis()}")
        }
    }

    private fun restorePersistentAiContext() {
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val recent = NovaMemoryDb.get(this@MainActivity).getHistory(limit = 7)
                    .reversed()
                    .map { it.heard to it.reply }
                if (recent.isNotEmpty() && GeminiClient.chatHistorySize() == 0) {
                    GeminiClient.restoreChatHistory(recent)
                }
            }
        }
    }

    private fun renderConversationThread() {
        val snapshot = activeThread.toList()
        chatAdapter.submitList(snapshot) {
            if (snapshot.isNotEmpty()) {
                chatRecyclerView.scrollToPosition(snapshot.lastIndex)
            }
        }
    }

    private fun handlePickedDocument(uri: Uri) {
        Toast.makeText(this, "Reading document...", Toast.LENGTH_SHORT).show()
        activeThread.add(ThreadMessage(isUser = true, text = "Selected file for Document AI"))
        navigateTo(Screen.CONVERSATION, forward = true)
        val placeholder = addStreamingAssistantPlaceholder("Document AI & Vault")
        thread {
            val summary = FileAssistant.loadAndSummarize(this, uri)
            runOnUiThread {
                finalizeStreamingBubble(placeholder, "${FileAssistant.activeDocSummaryLabel()}\n\n$summary", speak = false)
            }
        }
    }

    // ------------------------------------------------------------------ Screen Refreshes
    private fun refreshActiveScreen(target: Screen = currentScreen) {
        when (target) {
            Screen.HOME -> refreshHomeUi()
            Screen.HISTORY -> refreshHistoryUi()
            Screen.SETTINGS -> refreshSettingsUi()
            Screen.MODELS -> refreshModelsUi()
            Screen.VOICE_WAKE -> refreshVoiceWakeUi()
            Screen.PERMISSIONS -> refreshPermissionsUi()
            Screen.CONVERSATION -> renderConversationThread()
            else -> Unit
        }
        refreshLiveState()
    }

    private fun refreshAllUi() {
        refreshActiveScreen(currentScreen)
    }

    private fun refreshHomeUi() {
        val dateStr = SimpleDateFormat("EEEE · MMM d", Locale.ENGLISH).format(Date())
        homeDateLabel.text = dateStr

        val hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val tod = when (hr) {
            in 4..11 -> "Hey"
            in 12..16 -> "Hey"
            else -> "Hey"
        }
        val name = Prefs.userName(this)
        homeGreetingText.text = if (name.isNotEmpty()) "$tod,\n$name." else "$tod,\nChandan."

        findViewById<TextView>(R.id.homeVersionMonoPill)?.text = "v${BuildConfig.VERSION_NAME}"
        val p = Prefs.aiProvider(this)
        homeActiveModelPill.text = if (!PhoneInfoHelper.isOnline(this)) "Offline Engine" else Prefs.aiModel(this, p).ifEmpty { OpenAiCompat.label(p) }
        refreshCraftHomeTiles(animate = false)
    }

    private fun selectHomeCompanionCharacter(style: String) {
        Prefs.setCompanionCharacter(this, style)
        findViewById<NovaCompanionView>(R.id.homeCompanionSprite)?.apply {
            setCharacterStyle(style)
            triggerTapSquash()
        }
        EditorialMotion.animateSquashBounce(findViewById(R.id.homeCharAvatarBox))
        FloatingOrbService.syncState(this)
        refreshCraftHomeTiles(animate = false)
    }

    private fun refreshCraftHomeTiles(animate: Boolean) {
        val style = Prefs.companionCharacter(this)
        findViewById<NovaCompanionView>(R.id.homeCompanionSprite)?.setCharacterStyle(style)

        val charButtons = listOf(
            "kibo" to findViewById<TextView>(R.id.btnCharKibo),
            "mochi" to findViewById<TextView>(R.id.btnCharMochi),
            "sora" to findViewById<TextView>(R.id.btnCharSora),
            "kibo" to findViewById<TextView>(R.id.btnCtrlCharKibo),
            "mochi" to findViewById<TextView>(R.id.btnCtrlCharMochi),
            "sora" to findViewById<TextView>(R.id.btnCtrlCharSora)
        )
        for ((key, tv) in charButtons) {
            if (tv == null) continue
            val active = key == style
            tv.setBackgroundResource(if (active) R.drawable.bg_craft_dock_pill else R.drawable.bg_craft_tile)
            tv.setTextColor(ContextCompat.getColor(this, if (active) R.color.nova_surface else R.color.nova_on_surface))
        }

        val wakeOn = Prefs.wake(this)
        val charOn = Prefs.floatingOrb(this) && Settings.canDrawOverlays(this)
        val waOn = Prefs.whatsappAwayAutoReplyEnabled(this)
        val ncOn = Prefs.noiseCancellationEnabled(this)

        findViewById<View>(R.id.homeSwWakeTrack)?.let { tr ->
            findViewById<View>(R.id.homeSwWakeThumb)?.let { th ->
                EditorialMotion.renderToggleVisual(this, tr, th, wakeOn, animate)
            }
        }
        findViewById<TextView>(R.id.homeTileWakeStatus)?.text = if (wakeOn) "Mic Ready" else "Mic Off"

        findViewById<View>(R.id.homeSwCharTrack)?.let { tr ->
            findViewById<View>(R.id.homeSwCharThumb)?.let { th ->
                EditorialMotion.renderToggleVisual(this, tr, th, charOn, animate)
            }
        }
        findViewById<TextView>(R.id.homeTileCharStatus)?.text = when {
            !Settings.canDrawOverlays(this) -> "Tap to Allow"
            charOn -> "1-Line Only"
            else -> "Hidden"
        }

        findViewById<View>(R.id.homeSwWaTrack)?.let { tr ->
            findViewById<View>(R.id.homeSwWaThumb)?.let { th ->
                EditorialMotion.renderToggleVisual(this, tr, th, waOn, animate)
            }
        }
        findViewById<TextView>(R.id.homeTileWaStatus)?.text = if (waOn) "1:1 Only" else "Paused"

        findViewById<View>(R.id.homeSwNcTrack)?.let { tr ->
            findViewById<View>(R.id.homeSwNcThumb)?.let { th ->
                EditorialMotion.renderToggleVisual(this, tr, th, ncOn, animate)
            }
        }
        findViewById<TextView>(R.id.homeTileNcStatus)?.text = if (ncOn) "Active" else "Off (Natural)"
    }

    private fun refreshLiveState() {
        val trulyRunning = NovaDiagnostics.isServiceTrulyActive()
        val paused = Prefs.privacyPaused(this)
        homeVoiceStatusLabel.text = when {
            paused -> "Privacy paused"
            trulyRunning && NovaState.mode == ListenMode.COMMAND_LISTENING -> "Listening..."
            NovaState.taskRunning || NovaAccessibility.agentRunning -> "Executing steps..."
            NovaState.mode == ListenMode.SPEAKING -> "Speaking reply..."
            trulyRunning -> "Wake ready"
            else -> "Voice ready"
        }
        val activeMode = if (trulyRunning) NovaState.mode else ListenMode.WAKE_LISTENING
        homeWaveform.updateFromState(activeMode)
        findViewById<AcousticDialView>(R.id.homeAcousticDial)?.updateFromNovaState(
            mode = activeMode,
            acting = NovaState.taskRunning || NovaState.autopilotActive || NovaAccessibility.agentRunning
        )
        findViewById<NovaCompanionView>(R.id.homeCompanionSprite)?.setCompanionMode(
            when {
                NovaState.mode == ListenMode.COMMAND_LISTENING -> NovaCompanionView.CompanionMode.LISTENING
                NovaState.mode == ListenMode.SPEAKING -> NovaCompanionView.CompanionMode.SPEAKING
                NovaState.taskRunning || NovaAccessibility.agentRunning -> NovaCompanionView.CompanionMode.ACTING
                else -> NovaCompanionView.CompanionMode.IDLE
            }
        )
        listeningWaveform.updateFromState(if (currentScreen == Screen.VOICE) ListenMode.COMMAND_LISTENING else NovaState.mode)
        if (trulyRunning && NovaState.lastHeard.isNotBlank() && currentScreen == Screen.VOICE) {
            listeningTranscriptQuote.text = "“${NovaState.lastHeard}”"
        }

        // Update Trace WhatsApp Ask-Before-Reply Guard Card
        val badge = findViewById<TextView>(R.id.waGuardStatusBadge)
        val senderTv = findViewById<TextView>(R.id.waGuardSenderText)
        val bodyTv = findViewById<TextView>(R.id.waGuardBodyText)
        if (badge != null && senderTv != null && bodyTv != null) {
            val st = NovaState.waGuardStatus
            badge.text = st
            val badgeColor = when (st) {
                "WAITING" -> R.color.signal_amber
                "REPLIED" -> R.color.signal_blue
                "SAFE REFUSAL" -> R.color.accent_vermilion
                else -> R.color.signal_green
            }
            badge.setTextColor(ContextCompat.getColor(this, badgeColor))
            senderTv.text = if (NovaState.waGuardSender.isNotBlank()) {
                "${NovaState.waGuardSender} · 1:1 Guard"
            } else {
                "1:1 chats protected · Group auto-reply locked OFF"
            }
            bodyTv.text = NovaState.waGuardSummary
        }

        val showTraceBar = NovaState.taskRunning || NovaState.agentTrace.isNotEmpty()
        chatAgentStatusBar.visibility = if (showTraceBar) View.VISIBLE else View.GONE
        if (showTraceBar) {
            chatAgentStatusText.text = NovaState.taskProgressSummary.ifBlank { NovaState.activeAgent }
            val stepHost = findViewById<LinearLayout>(R.id.traceStepRowsContainer)
            if (stepHost != null) {
                val recentSteps = NovaState.agentTrace.take(3).reversed()
                if (recentSteps.isEmpty()) {
                    stepHost.visibility = View.GONE
                } else {
                    stepHost.visibility = View.VISIBLE
                    stepHost.removeAllViews()
                    val mono = runCatching { ResourcesCompat.getFont(this, R.font.jetbrains_mono) }.getOrNull()
                    recentSteps.forEachIndexed { idx, entry ->
                        val num = String.format(Locale.US, "%02d", idx + 1)
                        stepHost.addView(TextView(this).apply {
                            text = "$num · ${entry.agent} -> ${entry.step} [${entry.status}]"
                            textSize = 10.5f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            typeface = mono ?: Typeface.MONOSPACE
                            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface_variant))
                        })
                    }
                }
            }
        }
        settingsAgentStatusValue.text = if (NovaState.taskRunning) "Running" else NovaState.taskProgressSummary.take(24)
    }

    private fun refreshHistoryUi() {
        val q = historySearchInput.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val all = SmartMemory.getHistory(this)
        val filtered = if (q.isEmpty()) all else all.filter {
            it.heard.lowercase(Locale.ROOT).contains(q) || it.reply.lowercase(Locale.ROOT).contains(q)
        }

        historyTodayList.removeAllViews()
        historyYesterdayList.removeAllViews()

        if (filtered.isEmpty()) {
            historyTodayHeader.visibility = View.GONE
            historyYesterdayHeader.visibility = View.GONE
            historyEmptyText.visibility = View.VISIBLE
            return
        }
        historyEmptyText.visibility = View.GONE

        val startToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val todayItems = filtered.filter { it.time >= startToday }
        val earlierItems = filtered.filter { it.time < startToday }

        historyTodayHeader.visibility = if (todayItems.isNotEmpty()) View.VISIBLE else View.GONE
        historyYesterdayHeader.visibility = if (earlierItems.isNotEmpty()) View.VISIBLE else View.GONE

        val density = resources.displayMetrics.density
        val newsreader = runCatching { ResourcesCompat.getFont(this, R.font.newsreader) }.getOrNull()
        val inter = runCatching { ResourcesCompat.getFont(this, R.font.inter) }.getOrNull()

        fun populateGroup(container: LinearLayout, items: List<HistoryItem>, isToday: Boolean) {
            val fmt = SimpleDateFormat(if (isToday) "HH:mm" else "MMM d", Locale.US)
            container.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * density).toInt().coerceAtLeast(1))
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.nova_outline_variant))
            })
            items.forEachIndexed { idx, item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    isClickable = true
                    isFocusable = true
                    setPadding(0, (14 * density).toInt(), 0, (14 * density).toInt())
                }
                row.addView(ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams((18 * density).toInt(), (18 * density).toInt()).apply {
                        topMargin = (3 * density).toInt()
                        marginEnd = (14 * density).toInt()
                    }
                    val looksVoice = item.heard.lowercase(Locale.ROOT).contains("nova") || item.heard.split(" ").size <= 4
                    setImageResource(if (looksVoice) R.drawable.ic_graphic_eq else R.drawable.ic_chat_bubble)
                    setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface_variant))
                })
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                col.addView(TextView(this).apply {
                    text = item.heard
                    textSize = 17.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = newsreader ?: Typeface.SERIF
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface))
                })
                col.addView(TextView(this).apply {
                    text = item.reply.replace("\n", " ").take(110)
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = inter ?: Typeface.SANS_SERIF
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface_variant))
                    setPadding(0, (2 * density).toInt(), 0, 0)
                })
                row.addView(col)
                row.addView(TextView(this).apply {
                    text = fmt.format(Date(item.time))
                    textSize = 12f
                    typeface = inter ?: Typeface.SANS_SERIF
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface_variant))
                    setPadding((10 * density).toInt(), 0, 0, 0)
                })
                EditorialMotion.attachSpringPress(row)
                row.setOnClickListener {
                    activeThread.clear()
                    activeThread.add(ThreadMessage(isUser = true, text = item.heard, timestampMs = item.time))
                    activeThread.add(ThreadMessage(isUser = false, text = item.reply, modelTag = "Saved Thread", timestampMs = item.time))
                    GeminiClient.restoreChatHistory(listOf(item.heard to item.reply))
                    chatThreadTitle.text = item.heard.take(28)
                    navigateTo(Screen.CONVERSATION, forward = true)
                }
                container.addView(row)
                EditorialMotion.animateRowEntrance(row, idx)
                container.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (1 * density).toInt().coerceAtLeast(1))
                    setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.nova_outline_variant))
                })
            }
        }

        if (todayItems.isNotEmpty()) populateGroup(historyTodayList, todayItems, isToday = true)
        if (earlierItems.isNotEmpty()) populateGroup(historyYesterdayList, earlierItems, isToday = false)
    }

    private fun refreshSettingsUi() {
        val name = Prefs.userName(this).ifEmpty { "Nova Workspace" }
        settingsProfileName.text = name
        settingsProfileSubtitle.text = Prefs.userSubtitle(this)
        val initials = name.split(" ").filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercaseChar().toString() }.ifEmpty { "NV" }
        settingsAvatarInitials.text = initials

        val p = Prefs.aiProvider(this)
        settingsModelValue.text = "${OpenAiCompat.label(p)} · ${Prefs.aiModel(this, p).take(20)}"
        settingsWakeValue.text = when (Prefs.wakeTriggerPhrase(this)) {
            "off" -> "Off"
            "hey_nova" -> "Hey Nova"
            else -> "Hey / Hi / Okay Nova"
        }
        val permGranted = countGrantedPermissions()
        settingsPermCount.text = "$permGranted of 7"
        val ggufCount = OfflineModelManager.installedModels(this).size
        settingsOfflineValue.text = if (ggufCount > 0) "$ggufCount GGUF · FTS5" else "FTS5 + Loopback"

        settingsPowerValue.text = when (Prefs.powerMode(this)) {
            Prefs.POWER_BATTERY_SAVER -> "Battery Saver"
            Prefs.POWER_HIGH -> "Performance"
            else -> "Balanced"
        }
        settingsThemeValue.text = when (Prefs.themeMode(this)) {
            Prefs.THEME_DARK -> "Obsidian Dark"
            Prefs.THEME_AUTO -> "System"
            else -> "Warm Paper Light"
        }
        settingsAgentStatusValue.text = if (NovaState.taskRunning) "Running" else NovaState.taskProgressSummary.take(24)

        val rrKey = Prefs.railRadarKey(this)
        if (railRadarKeyInput.text?.toString() != rrKey) railRadarKeyInput.setText(rrKey)
        val rrUrl = Prefs.railRadarBaseUrl(this)
        if (railRadarUrlInput.text?.toString() != rrUrl) railRadarUrlInput.setText(rrUrl)
        railRadarStatusText.text = if (rrKey.isNotEmpty()) {
            "RailRadar API key encrypted & ready ($rrUrl)"
        } else {
            "Save RailRadar API key for voice-only Indian Railways live status"
        }

        subtitleTactileHaptics.text = if (Prefs.tactileHaptics(this)) "Spring press response active" else "Muted"
        EditorialMotion.renderToggleVisual(this, trackContextMemory, thumbContextMemory, Prefs.saveHistoryRaw(this), false)
        EditorialMotion.renderToggleVisual(this, trackTactileHaptics, thumbTactileHaptics, Prefs.tactileHaptics(this), false)
        EditorialMotion.renderToggleVisual(this, trackOfflineSync, thumbOfflineSync, Prefs.offlineDictationSync(this), false)
        EditorialMotion.renderToggleVisual(this, trackFloatingOrb, thumbFloatingOrb, Prefs.floatingOrb(this), false)
        EditorialMotion.renderToggleVisual(this, trackEdgeGlow, thumbEdgeGlow, Prefs.edgeGlowEnabled(this), false)
        EditorialMotion.renderToggleVisual(this, trackLiveBubble, thumbLiveBubble, Prefs.liveBubbleEnabled(this), false)
        val autoSendOn = Prefs.autoSendCrossApp(this)
        EditorialMotion.renderToggleVisual(this, trackAutoSendCrossApp, thumbAutoSendCrossApp, autoSendOn, false)
        subtitleAutoSendCrossApp.text = if (autoSendOn) {
            "Auto-Send ON (Payments/OTPs/Passwords hamesha blocked)"
        } else {
            "Ask confirmation before final Send (Payments always blocked)"
        }
        val waRemoteOn = Prefs.whatsappRemoteTriggerEnabled(this)
        EditorialMotion.renderToggleVisual(this, trackWaRemoteTrigger, thumbWaRemoteTrigger, waRemoteOn, false)
        subtitleWaRemoteTrigger.text = if (waRemoteOn) {
            "Trusted: ${Prefs.whatsappTrustedSenders(this).ifBlank { "Prefixes nova:/play/song" }}"
        } else {
            "Run commands from trusted WhatsApp contacts"
        }
        val waAwayOn = Prefs.whatsappAwayAutoReplyEnabled(this)
        EditorialMotion.renderToggleVisual(this, trackWaAwayMode, thumbWaAwayMode, waAwayOn, false)
        subtitleWaAwayMode.text = if (waAwayOn) {
            "Active (1:1 Hinglish auto-reply · 20s cooldown)"
        } else {
            "Polite 1:1 Hinglish AI reply with 20s anti-loop guard"
        }
        settingsWaTrustedValue.text = Prefs.whatsappTrustedSenders(this).ifBlank { "Configure" }.take(22)
        EditorialMotion.renderToggleVisual(this, trackPrivacyMode, thumbPrivacyMode, Prefs.privacyPaused(this), false)
        EditorialMotion.renderToggleVisual(this, trackLowBattery, thumbLowBattery, Prefs.lowBatteryAlert(this), false)
        EditorialMotion.renderToggleVisual(this, trackHeadsetMusic, thumbHeadsetMusic, Prefs.headsetAutoMusic(this), false)
        EditorialMotion.renderToggleVisual(this, trackHeadsetNotifs, thumbHeadsetNotifs, Prefs.headsetReadNotifs(this), false)
        EditorialMotion.renderToggleVisual(this, trackBargeIn, thumbBargeIn, Prefs.bargeInEnabled(this), false)
        EditorialMotion.renderToggleVisual(this, trackVolTrigger, thumbVolTrigger, Prefs.volumeTriggerEnabled(this), false)

        // v27.0 Control Hub toggles (Ambient Dial Motion & Zero-Touch Guardrails)
        fun syncTogglePair(trackId: Int, thumbId: Int, enabled: Boolean) {
            val tr = findViewById<View>(trackId) ?: return
            val th = findViewById<View>(thumbId) ?: return
            EditorialMotion.renderToggleVisual(this, tr, th, enabled, false)
        }
        syncTogglePair(R.id.trackAmbientDial, R.id.thumbAmbientDial, Prefs.ambientDialMotion(this))
        syncTogglePair(R.id.trackWaAskReply, R.id.thumbWaAskReply, !Prefs.privacyPaused(this))
        syncTogglePair(R.id.trackAutoSpeakerphone, R.id.thumbAutoSpeakerphone, Prefs.autoSpeakerphoneCalls(this))
        syncTogglePair(R.id.trackYtSkipAd, R.id.thumbYtSkipAd, Prefs.youtubeAutoSkipAd(this))
        syncTogglePair(R.id.trackEarbudsPrivacy, R.id.thumbEarbudsPrivacy, Prefs.privateEarbudsMode(this))
        syncTogglePair(R.id.trackWatchdog, R.id.thumbWatchdog, Prefs.serviceWatchdogEnabled(this))
    }

    private fun showEditProfileDialog() {
        val density = resources.displayMetrics.density
        val pad = (18 * density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        val etName = EditText(this).apply {
            hint = "Display name"
            setText(Prefs.userName(this@MainActivity))
        }
        val etSub = EditText(this).apply {
            hint = "Subtitle / Role"
            setText(Prefs.userSubtitle(this@MainActivity))
        }
        box.addView(etName)
        box.addView(etSub)
        AlertDialog.Builder(this)
            .setTitle("Edit Editorial Profile")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Prefs.setUserName(this, etName.text?.toString().orEmpty())
                Prefs.setUserSubtitle(this, etSub.text?.toString().orEmpty())
                refreshHomeUi()
                refreshSettingsUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ------------------------------------------------------------------ Screen 08: AI Model Selection
    private data class EngineSpec(val id: String, val title: String, val desc: String, val meta: String)
    private data class ApiKeyShortcut(val label: String, val url: String, val a11yHint: String, val tooltip: String)

    private fun apiKeyShortcutFor(providerId: String): ApiKeyShortcut? {
        val url = OpenAiCompat.apiKeyPageUrl(providerId) ?: return null
        return when (providerId) {
            OpenAiCompat.GEMINI -> ApiKeyShortcut(
                label = "Get API Key ↗",
                url = url,
                a11yHint = "Open Google AI Studio to generate API key",
                tooltip = "Generate your Google AI Studio API key"
            )
            OpenAiCompat.OPENROUTER -> ApiKeyShortcut(
                label = "Get Free API Key ↗",
                url = url,
                a11yHint = "Open OpenRouter to generate API key",
                tooltip = "Generate your OpenRouter API key"
            )
            else -> null
        }
    }

    private fun openExternalApiKeyPage(url: String) {
        runCatching {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(this, "Could not open browser for: $url", Toast.LENGTH_LONG).show()
        }
    }

    private val engineSpecs = listOf(
        EngineSpec(OpenAiCompat.GEMINI, "Google Gemini", "Deep reasoning, Search Grounding & Vision", "1M context · Dual auth"),
        EngineSpec(OpenAiCompat.OPENAI, "OpenAI GPT-4o Mini", "Balanced multimodal drafting & analysis", "128K context · Multimodal"),
        EngineSpec(OpenAiCompat.GROQ, "Groq Llama 3.3 70B", "Ultra-low latency for real-time voice", "128K context · Fast"),
        EngineSpec(OpenAiCompat.CLAUDE, "Claude 3.7 Sonnet", "Nuanced editorial writing & code review", "200K context · Anthropic"),
        EngineSpec(OpenAiCompat.GROK, "Grok (xAI)", "Fast conversational intelligence & reasoning", "128K context · xAI"),
        EngineSpec(OpenAiCompat.OPENROUTER, "OpenRouter", "Access free & multi-provider open models", "Multi-model gateway"),
        EngineSpec(OpenAiCompat.CUSTOM, "Custom / Ollama", "Local Ollama / vLLM / self-hosted Base URL", "Configurable endpoint")
    )

    private fun refreshModelsUi() {
        modelsRadioList.removeAllViews()
        val selected = Prefs.aiProvider(this)
        val density = resources.displayMetrics.density
        val spaceGrotesk = runCatching { ResourcesCompat.getFont(this, R.font.space_grotesk) }.getOrNull()
        val inter = runCatching { ResourcesCompat.getFont(this, R.font.inter) }.getOrNull()
        val mono = runCatching { ResourcesCompat.getFont(this, R.font.jetbrains_mono) }.getOrNull()

        val pairs = engineSpecs.chunked(2)
        pairs.forEachIndexed { rowIdx, pair ->
            val gridRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (rowIdx > 0) topMargin = (8 * density).toInt()
                }
            }
            pair.forEachIndexed { colIdx, spec ->
                val isSel = spec.id == selected
                val hasKey = Prefs.aiKey(this, spec.id).isNotEmpty() ||
                    (spec.id == OpenAiCompat.CUSTOM && Prefs.customAiBaseUrl(this).isNotBlank())
                val health = AiRouter.providerHealthFor(spec.id)
                val latencyStr = if (health != null && health.lastLatencyMs > 0L) " · ${health.lastLatencyMs}ms" else ""

                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(if (isSel) R.drawable.bg_craft_hero_card else R.drawable.bg_craft_tile)
                    isClickable = true
                    isFocusable = true
                    minimumHeight = (88 * density).toInt()
                    val p = (12 * density).toInt()
                    setPadding(p, p, p, p)
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (colIdx == 0) marginEnd = (8 * density).toInt()
                    }
                }
                val topLine = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topLine.addView(TextView(this).apply {
                    text = when {
                        isSel -> "ACTIVE"
                        hasKey -> "READY"
                        spec.id == OpenAiCompat.CUSTOM -> "OPTIONAL"
                        else -> "CLOUD"
                    }
                    textSize = 9.5f
                    setTypeface(mono ?: Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(
                        ContextCompat.getColor(
                            this@MainActivity,
                            when {
                                isSel -> R.color.accent_vermilion
                                hasKey -> R.color.signal_green
                                else -> R.color.text_muted
                            }
                        )
                    )
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                topLine.addView(View(this).apply {
                    val dotSz = (7 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(dotSz, dotSz)
                    setBackgroundResource(if (isSel) R.drawable.bg_segmented_active else R.drawable.bg_circle_outline)
                })
                card.addView(topLine)

                card.addView(TextView(this).apply {
                    text = spec.title
                    textSize = 14.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTypeface(spaceGrotesk ?: Typeface.SANS_SERIF, Typeface.BOLD)
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface))
                    setPadding(0, (8 * density).toInt(), 0, (2 * density).toInt())
                })
                card.addView(TextView(this).apply {
                    text = "${spec.meta}$latencyStr"
                    textSize = 10.5f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    typeface = mono ?: Typeface.MONOSPACE
                    setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_surface_variant))
                })

                val shortcut = apiKeyShortcutFor(spec.id)
                if (shortcut != null) {
                    card.addView(TextView(this).apply {
                        text = shortcut.label
                        textSize = 10.5f
                        setTypeface(inter ?: Typeface.SANS_SERIF, Typeface.BOLD)
                        setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_primary))
                        contentDescription = shortcut.a11yHint
                        tooltipText = shortcut.tooltip
                        isClickable = true
                        isFocusable = true
                        setPadding(0, (6 * density).toInt(), 0, 0)
                        setOnClickListener { openExternalApiKeyPage(shortcut.url) }
                    })
                }

                EditorialMotion.attachSpringPress(card)
                card.setOnClickListener {
                    Prefs.setAiProvider(this, spec.id)
                    modelTestResultText.text = ""
                    modelTestResultText.visibility = View.GONE
                    refreshModelsUi()
                    refreshHomeUi()
                    refreshSettingsUi()
                }
                gridRow.addView(card)
            }
            if (pair.size == 1) {
                gridRow.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                })
            }
            modelsRadioList.addView(gridRow)
        }

        modelConfigHeaderLabel.text = "Configure ${OpenAiCompat.label(selected)}"
        findViewById<View>(R.id.customKeyOptionalBadge)?.visibility =
            if (selected == OpenAiCompat.CUSTOM) View.VISIBLE else View.GONE
        modelApiKeyInput.setText(Prefs.aiKey(this, selected))
        val selectedShortcut = apiKeyShortcutFor(selected)
        if (selectedShortcut != null) {
            btnGetProviderApiKey.visibility = View.VISIBLE
            btnGetProviderApiKey.text = selectedShortcut.label
            btnGetProviderApiKey.contentDescription = selectedShortcut.a11yHint
            btnGetProviderApiKey.tooltipText = selectedShortcut.tooltip
            btnGetProviderApiKey.setOnClickListener { openExternalApiKeyPage(selectedShortcut.url) }
        } else {
            btnGetProviderApiKey.visibility = View.GONE
            btnGetProviderApiKey.setOnClickListener(null)
        }
        modelIdInput.setText(Prefs.aiModel(this, selected))
        modelIdInput.hint = "Model (default: ${OpenAiCompat.defaultModel(selected)})"
        modelBaseUrlWrap.visibility = if (selected == OpenAiCompat.CUSTOM) View.VISIBLE else View.GONE
        modelBaseUrlInput.setText(Prefs.customAiBaseUrl(this))

        val savedProfiles = Prefs.customApiProfiles(this)
        val fastName = savedProfiles.firstOrNull { it.id == Prefs.fastTextProfileId(this) }?.name
        val visName = savedProfiles.firstOrNull { it.id == Prefs.visionProfileId(this) }?.name
        findViewById<TextView>(R.id.customProfileSummaryText)?.text = buildString {
            append("${savedProfiles.size} saved profiles")
            if (fastName != null) append(" · Fast: $fastName")
            if (visName != null) append(" · Vision: $visName")
        }
        findViewById<TextView>(R.id.btnCustomAuthHeaderToggle)?.text = "Auth: ${Prefs.customAuthHeader(this)}"

        val sec = Prefs.secondaryAiProvider(this)
        val ter = Prefs.tertiaryAiProvider(this)
        secondaryProviderText.text = if (sec == "none") "None" else OpenAiCompat.label(sec)
        tertiaryProviderText.text = if (ter == "none") "None" else OpenAiCompat.label(ter)
        modelHealthSummaryText.text = AiRouter.usageAndHealthSummary(this)
    }

    private fun saveAndTestActiveModel() {
        val provider = Prefs.aiProvider(this)
        val key = modelApiKeyInput.text?.toString()?.trim()?.replace("\\s+".toRegex(), "").orEmpty()
        val model = modelIdInput.text?.toString()?.trim().orEmpty().ifEmpty { OpenAiCompat.defaultModel(provider) }
        if (provider == OpenAiCompat.CUSTOM) {
            Prefs.setCustomAiBaseUrl(this, modelBaseUrlInput.text?.toString().orEmpty())
        }
        Prefs.setAiKeyModel(this, provider, key, model)
        modelTestResultText.visibility = View.VISIBLE
        if (key.isEmpty() && provider != OpenAiCompat.CUSTOM) {
            modelTestResultText.text = "Key cleared/empty. Saved default model ($model)."
            refreshModelsUi()
            return
        }
        modelTestResultText.text = "Testing ${OpenAiCompat.label(provider)} connection..."
        val customBase = Prefs.customAiBaseUrl(this)
        val authHeader = Prefs.customAuthHeader(this)
        thread {
            val outcome = if (provider == OpenAiCompat.GEMINI) {
                GeminiClient.testAndResolveModel(key, model)
            } else {
                OpenAiCompat.test(provider, key, model, customBase, authHeader)
            }
            runOnUiThread {
                if (outcome.ok && outcome.workingModel != model) {
                    Prefs.setAiKeyModel(this, provider, key, outcome.workingModel)
                }
                modelTestResultText.text = outcome.message
                refreshModelsUi()
                refreshHomeUi()
                refreshSettingsUi()
            }
        }
    }

    private fun fetchAndPickProviderModels() {
        val provider = Prefs.aiProvider(this)
        val key = modelApiKeyInput.text?.toString()?.trim()?.replace("\\s+".toRegex(), "").orEmpty()
        val customBase = modelBaseUrlInput.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.customAiBaseUrl(this) }
        val authHeader = Prefs.customAuthHeader(this)
        if (provider != OpenAiCompat.CUSTOM && key.isEmpty()) {
            modelTestResultText.visibility = View.VISIBLE
            modelTestResultText.text = "Enter an API key first to fetch available models."
            return
        }
        modelTestResultText.visibility = View.VISIBLE
        modelTestResultText.text = "Fetching models from ${OpenAiCompat.label(provider)}..."
        thread {
            val result = runCatching {
                if (provider == OpenAiCompat.GEMINI) {
                    GeminiClient.fetchAvailableModels(key)
                } else {
                    OpenAiCompat.fetchAvailableModels(provider, key, customBase, authHeader)
                }
            }
            runOnUiThread {
                result.onSuccess { ids ->
                    if (ids.isEmpty()) {
                        modelTestResultText.text = "No models returned by ${OpenAiCompat.label(provider)}."
                    } else {
                        modelTestResultText.text = "Fetched ${ids.size} models. Pick one below."
                        showSearchableModelPickerDialog(ids)
                    }
                }.onFailure { err ->
                    modelTestResultText.text = "Fetch failed: ${err.message?.take(120)}"
                }
            }
        }
    }

    private fun showSearchableModelPickerDialog(modelIds: List<String>) {
        val sorted = modelIds.sortedWith(
            compareByDescending<String> { it.contains(":free", ignoreCase = true) || it.contains("free", ignoreCase = true) }
                .thenBy { it.lowercase(Locale.ROOT) }
        )
        val density = resources.displayMetrics.density
        val pad = (14 * density).toInt()
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val searchEt = EditText(this).apply {
            hint = "Filter models (e.g. :free, flash, llama)..."
            maxLines = 1
        }
        val lv = android.widget.ListView(this)
        fun displayLabels(items: List<String>): List<String> = items.map { id ->
            if (id.contains(":free", ignoreCase = true) || id.contains("free", ignoreCase = true)) "FREE · $id" else id
        }
        var currentFiltered = sorted
        val adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, displayLabels(currentFiltered).toMutableList())
        lv.adapter = adapter
        searchEt.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
                currentFiltered = if (q.isEmpty()) sorted else sorted.filter { it.lowercase(Locale.ROOT).contains(q) }
                adapter.clear()
                adapter.addAll(displayLabels(currentFiltered))
                adapter.notifyDataSetChanged()
            }
        })
        wrap.addView(searchEt)
        wrap.addView(lv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (320 * density).toInt()))

        val dlg = AlertDialog.Builder(this)
            .setTitle("Select Model (${sorted.size})")
            .setView(wrap)
            .setNegativeButton("Close", null)
            .create()
        lv.setOnItemClickListener { _, _, pos, _ ->
            val picked = currentFiltered.getOrNull(pos) ?: return@setOnItemClickListener
            modelIdInput.setText(picked)
            dlg.dismiss()
        }
        dlg.show()
    }

    private fun promptSaveCustomProfile() {
        val baseUrl = modelBaseUrlInput.text?.toString()?.trim().orEmpty().ifEmpty { Prefs.customAiBaseUrl(this) }
        val apiKey = modelApiKeyInput.text?.toString()?.trim()?.replace("\\s+".toRegex(), "").orEmpty()
        val modelId = modelIdInput.text?.toString()?.trim().orEmpty().ifEmpty { OpenAiCompat.CUSTOM_DEFAULT_MODEL }
        val authHeader = Prefs.customAuthHeader(this)

        val nameEt = EditText(this).apply {
            hint = "Profile Name (e.g. Apinex, Ollama Local, OpenRouter Free)"
        }
        AlertDialog.Builder(this)
            .setTitle("Save Custom API Profile")
            .setMessage("Base URL: $baseUrl\nModel: $modelId\nAuth: $authHeader")
            .setView(nameEt)
            .setPositiveButton("Save") { _, _ ->
                val name = nameEt.text?.toString()?.trim().orEmpty().ifEmpty { "Custom ${System.currentTimeMillis() % 1000}" }
                val id = "prof-${System.currentTimeMillis()}"
                val prof = Prefs.CustomApiProfile(id, name, baseUrl, apiKey, modelId, authHeader)
                Prefs.saveCustomApiProfile(this, prof)
                Prefs.setActiveCustomProfile(this, prof)
                modelTestResultText.visibility = View.VISIBLE
                modelTestResultText.text = "Saved profile '$name'."
                refreshModelsUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showManageCustomProfilesDialog() {
        val list = Prefs.customApiProfiles(this)
        if (list.isEmpty()) {
            Toast.makeText(this, "No saved Custom API profiles yet. Tap Save Profile first.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { p -> "${p.name} · ${p.modelId.ifBlank { "default" }} (${p.authHeader})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Saved Custom API Profiles")
            .setItems(labels) { _, idx ->
                val prof = list[idx]
                Prefs.setAiProvider(this, OpenAiCompat.CUSTOM)
                Prefs.setActiveCustomProfile(this, prof)
                modelTestResultText.visibility = View.VISIBLE
                modelTestResultText.text = "Activated '${prof.name}'."
                refreshModelsUi()
                refreshHomeUi()
                refreshSettingsUi()
            }
            .setNeutralButton("Delete One") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Delete Profile")
                    .setItems(labels) { _, idx ->
                        Prefs.deleteCustomApiProfile(this, list[idx].id)
                        refreshModelsUi()
                    }
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showPickTaskProfileDialog(isVision: Boolean) {
        val list = Prefs.customApiProfiles(this)
        if (list.isEmpty()) {
            Toast.makeText(this, "Save at least one Custom API profile first.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = (listOf("Default Active Profile") + list.map { "${it.name} (${it.modelId})" }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(if (isVision) "Select Vision Profile" else "Select Fast Text Profile")
            .setItems(labels) { _, idx ->
                val id = if (idx == 0) "" else list[idx - 1].id
                if (isVision) Prefs.setVisionProfileId(this, id) else Prefs.setFastTextProfileId(this, id)
                refreshModelsUi()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun cycleFallbackProvider(isSecondary: Boolean) {
        val options = listOf(
            "none",
            OpenAiCompat.GEMINI,
            OpenAiCompat.GROQ,
            OpenAiCompat.OPENAI,
            OpenAiCompat.CLAUDE,
            OpenAiCompat.OPENROUTER,
            OpenAiCompat.GROK,
            OpenAiCompat.CUSTOM
        )
        val cur = if (isSecondary) Prefs.secondaryAiProvider(this) else Prefs.tertiaryAiProvider(this)
        val next = options[(options.indexOf(cur) + 1) % options.size]
        if (isSecondary) Prefs.setSecondaryAiProvider(this, next) else Prefs.setTertiaryAiProvider(this, next)
        refreshModelsUi()
    }

    // ------------------------------------------------------------------ Screen 09: Voice & Wake-Word
    private fun setWakeTriggerMode(mode: String) {
        Prefs.setWakeTriggerPhrase(this, mode)
        continueWakeSetup()
        refreshVoiceWakeUi()
        refreshSettingsUi()
        refreshHomeUi()
    }

    private fun updateCadence(cadence: String) {
        Prefs.setSpokenCadence(this, cadence)
        localTts?.setSpeechRate(Prefs.ttsSpeed(this))
        notifyServiceSettingsChanged()
        refreshVoiceWakeUi()
    }

    private fun updateReplyLanguage(lang: String) {
        Prefs.setReplyLanguage(this, lang)
        localTts?.language = if (lang == "english") Locale("en", "IN") else Locale("hi", "IN")
        notifyServiceSettingsChanged()
        refreshVoiceWakeUi()
    }

    private fun styleSegment(view: TextView, active: Boolean) {
        if (active) {
            view.setBackgroundResource(R.drawable.bg_segmented_active)
            view.setTextColor(ContextCompat.getColor(this, R.color.nova_on_primary))
        } else {
            view.background = null
            view.setTextColor(ContextCompat.getColor(this, R.color.nova_on_surface_variant))
        }
    }

    private fun refreshVoiceWakeUi() {
        val trigger = Prefs.wakeTriggerPhrase(this)
        styleSegment(segWakeHeyNova, trigger == "hey_nova")
        styleSegment(segWakeAll, trigger == "all")
        styleSegment(segWakeOff, trigger == "off")

        val thresh = Prefs.wakeThreshold(this)
        val pct = (((0.85f - thresh) / 0.40f) * 100f).toInt().coerceIn(0, 100)
        wakeSensSeekBar.progress = pct
        wakeSensPctText.text = "$pct%"

        val cad = Prefs.spokenCadence(this)
        styleSegment(segCadenceMeasured, cad == "measured")
        styleSegment(segCadenceNatural, cad == "natural")
        styleSegment(segCadenceBrisk, cad == "brisk")

        val dur = Prefs.sessionDurationSeconds(this)
        styleSegment(segSession15, dur == 15)
        styleSegment(segSession30, dur == 30)
        styleSegment(segSession40, dur == 40)

        val lto = Prefs.listenTimeoutSeconds(this)
        styleSegment(segListen6, lto == 6)
        styleSegment(segListen10, lto == 10)
        styleSegment(segListen15, lto == 15)
        styleSegment(segListen20, lto == 20)

        val lang = Prefs.replyLanguage(this)
        styleSegment(segLangHinglish, lang == "hinglish")
        styleSegment(segLangEnglish, lang == "english")
        styleSegment(segLangHindi, lang == "hindi")

        EditorialMotion.renderToggleVisual(this, trackContinuousMode, thumbContinuousMode, Prefs.continuousMode(this), false)
        EditorialMotion.renderToggleVisual(this, trackStrictVerify, thumbStrictVerify, Prefs.strictWakeVerify(this), false)
        EditorialMotion.renderToggleVisual(this, trackWakeAck, thumbWakeAck, Prefs.wakeVoiceReply(this), false)
        val v = Prefs.ttsVoice(this)
        voicePickerValue.text = if (v.isEmpty()) "Auto Indian" else v.take(20)
    }

    private fun showVoicePickerDialog() {
        if (availableVoices.isEmpty()) {
            Toast.makeText(this, "Using Auto Indian offline voice.", Toast.LENGTH_SHORT).show()
            return
        }
        val items = (listOf("Auto (Best Indian Voice)") + availableVoices).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Select Offline TTS Voice")
            .setItems(items) { _, which ->
                Prefs.setTtsVoice(this, if (which == 0) "" else availableVoices[which - 1])
                refreshVoiceWakeUi()
                notifyServiceSettingsChanged()
            }
            .show()
    }

    // ------------------------------------------------------------------ Screen 10: Permissions
    private fun countGrantedPermissions(): Int {
        var count = 0
        if (granted(Manifest.permission.RECORD_AUDIO)) count++
        if (granted(Manifest.permission.READ_CALENDAR)) count++
        if (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)) count++
        if (NovaAccessibility.instance != null) count++
        if (granted(Manifest.permission.CAMERA)) count++
        if (Settings.canDrawOverlays(this)) count++
        if (granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.CALL_PHONE)) count++
        return count
    }

    private fun renderPermBadge(container: FrameLayout, ok: Boolean, warningLabel: String = "Allow") {
        container.removeAllViews()
        val density = resources.displayMetrics.density
        if (ok) {
            container.addView(ImageView(this).apply {
                val sz = (22 * density).toInt()
                layoutParams = FrameLayout.LayoutParams(sz, sz)
                setImageResource(R.drawable.ic_check_circle_filled)
            })
        } else {
            container.addView(TextView(this).apply {
                text = warningLabel
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nova_on_warning))
                setBackgroundResource(R.drawable.bg_warning_pill)
                setPadding((10 * density).toInt(), (4 * density).toInt(), (10 * density).toInt(), (4 * density).toInt())
            })
        }
    }

    private fun refreshPermissionsUi() {
        renderPermBadge(permStatusMic, granted(Manifest.permission.RECORD_AUDIO), "Required")
        renderPermBadge(permStatusCalendar, granted(Manifest.permission.READ_CALENDAR), "Allow")
        val notifOk = (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)) && NovaNotificationListener.connected
        renderPermBadge(permStatusNotifs, notifOk, "Paused")
        renderPermBadge(permStatusAccessibility, NovaAccessibility.instance != null, "Enable")
        renderPermBadge(permStatusCamera, granted(Manifest.permission.CAMERA), "Allow")
        renderPermBadge(permStatusOverlay, Settings.canDrawOverlays(this), "Paused")
        val phoneOk = granted(Manifest.permission.READ_CONTACTS) && granted(Manifest.permission.CALL_PHONE)
        renderPermBadge(permStatusPhone, phoneOk, "Allow")
    }

    // ------------------------------------------------------------------ Service & Lifecycle Helpers
    private fun continueWakeSetup() {
        val wakeEnabled = Prefs.wake(this) && !Prefs.privacyPaused(this)
        if (!wakeEnabled) {
            if (ListenService.running) {
                ListenService.running = false
                runCatching { stopService(Intent(this, ListenService::class.java)) }
            }
            return
        }
        // Defer background wake service setup until onboarding completes so permission prompts don't race OnboardingActivity
        if (!Prefs.onboardingDone(this)) return

        val need = mutableListOf<String>()
        if (!granted(Manifest.permission.RECORD_AUDIO)) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            need += Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty() && !askedPermissions) {
            askedPermissions = true
            runCatching { wakePermsLauncher.launch(need.toTypedArray()) }
            return
        }
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            Prefs.setWake(this, false)
            Prefs.setLastServiceFailure(this, "Microphone permission denied")
            return
        }
        if (!Settings.canDrawOverlays(this) && !askedOverlay) {
            askedOverlay = true
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return
            }
        }
        val pm = getSystemService(POWER_SERVICE) as? PowerManager
        if (pm != null && !pm.isIgnoringBatteryOptimizations(packageName) && !askedBattery) {
            askedBattery = true
            runCatching {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                return
            }
        }
        if (!ListenService.running) {
            runCatching {
                ContextCompat.startForegroundService(this, Intent(this, ListenService::class.java))
            }.onFailure { err ->
                Prefs.setLastServiceFailure(this, "Start foreground failed: ${err.message}")
            }
        }
    }

    private fun notifyServiceSettingsChanged() {
        if (ListenService.running) {
            runCatching {
                startService(Intent(this, ListenService::class.java).setAction(ListenService.ACTION_APPLY_SETTINGS))
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!startupUiReady) return
        NovaState.addListener(stateListener)
    }

    override fun onStop() {
        super.onStop()
        NovaState.removeListener(stateListener)
    }

    override fun onResume() {
        super.onResume()
        if (!startupUiReady) return
        try {
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { index.refresh() }
            }
            continueWakeSetup()
            if (!NovaAccessibility.agentRunning && !NovaState.taskRunning) {
                NovaState.clearBubble()
                NovaState.clearSummaryCard()
                NovaState.setOverlayGlow(false)
            }
            FloatingOrbService.syncState(this)
            refreshActiveScreen(currentScreen)
        } catch (t: Throwable) {
            startupUiReady = false
            StartupCrashGuard.saveCrashTrace(this, t, "MainActivity.onResume")
            showStartupCrashScreen(t)
        }
    }

    override fun onDestroy() {
        runCatching { jarvisLiveSession?.stop() }
        if (startupUiReady) {
            runCatching { stopInlineListening() }
        }
        runCatching { localTts?.stop(); localTts?.shutdown() }
        super.onDestroy()
    }

    private fun granted(p: String): Boolean =
        ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED
}
