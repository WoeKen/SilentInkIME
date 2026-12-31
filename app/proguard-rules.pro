# ==============================================================================
# SilentInk IME - Strict Zero-Log & Native Bridge ProGuard / R8 Rules
# ==============================================================================

# 1. Hard-strip all android.util.Log invocations in release APK
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static int wtf(...);
}

# 2. Keep JNI native bridge methods
-keep class io.silentink.ime.rime.RimeNativeBridge {
    native <methods>;
}

# 3. Keep sherpa-onnx offline speech recognizer classes (invoked dynamically when bundled)
-keep class com.k2fsa.sherpa.onnx.** { *; }

# 4. Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class * {
    @kotlinx.serialization.Serializable <fields>;
}
-keep class io.silentink.ime.updater.** { *; }
-keep class io.silentink.ime.UpdaterConfig** { *; }
-keep enum io.silentink.ime.UpdateChannel { *; }
