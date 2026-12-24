# Nova v21.0 Apex — Safe R8 / ProGuard Configuration
-optimizationpasses 2
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Keep Android entry points, Services, Receivers, Providers, and Custom Views
-keep public class com.nova.assistant.*Activity { *; }
-keep public class com.nova.assistant.*Service { *; }
-keep public class com.nova.assistant.*Receiver { *; }
-keep public class com.nova.assistant.*Provider { *; }
-keep public class com.nova.assistant.NovaAccessibility { *; }
-keep public class com.nova.assistant.NovaApp { *; }
-keep public class com.nova.assistant.VoiceWaveformView { *; }
-keep public class com.nova.assistant.EdgeGlowView { *; }
-keep public class com.nova.assistant.TargetHighlightOverlay { *; }
-keep public class com.nova.assistant.UiScreenMapper { *; }
-keep public class com.nova.assistant.IndexedScreenGraph { *; }
-keep public class com.nova.assistant.IndexedUiNode { *; }
-keep public class com.nova.assistant.AutopilotPlan { *; }
-keep public class com.nova.assistant.VoiceIntentRepair { *; }
-keep public class com.nova.assistant.VirtualCursorOverlay { *; }
-keep public class com.nova.assistant.FastScreenCommander { *; }
-keep public class com.nova.assistant.ThreadMessage { *; }
-keep public class com.nova.assistant.PlaybookCacheStore { *; }
-keep public class com.nova.assistant.RecordedPlaybookStep { *; }
-keep public class com.nova.assistant.PlaybookEntry { *; }
-keep public class com.nova.assistant.AppHealthTracker { *; }
-keep public class com.nova.assistant.AppHealthRecord { *; }
-keep public class com.nova.assistant.NeuralTtsEngine { *; }
-keep public class com.nova.assistant.StealthOverlayPolicy { *; }

# Keep WebView JavascriptInterface methods
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# ONNX Runtime (openWakeWord)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Vosk & JNA (Native offline speech recognition)
-keep class org.vosk.** { *; }
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-dontwarn com.sun.jna.**
-dontwarn org.vosk.**
-dontwarn java.awt.**

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# CameraX
-keep class androidx.camera.** { *; }
-dontwarn androidx.camera.**
