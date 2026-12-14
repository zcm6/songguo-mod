# Keep source file and line numbers for readable stack traces.
-keepattributes SourceFile,LineNumberTable,Signature,InnerClasses,EnclosingMethod,*Annotation*

# kotlinx.serialization (library consumer rules already handle Companion/INSTANCE/serializer via -if)
-dontnote kotlinx.serialization.AnnotationsKt
-keep,includedescriptorclasses class com.songguomusic.app.**$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable enum com.songguomusic.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# WebView @JavascriptInterface bridges (Emily stage, Daily CD, Plugin runtime, Qishui login)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class com.songguomusic.app.data.plugins.MusicPluginRuntime$Bridge { *; }
-keepclassmembers class com.songguomusic.app.ui.screens.home.DailyCdSceneView$Bridge { *; }
-keepclassmembers class com.songguomusic.app.visual.emily.EmilySceneView$Bridge { *; }
-keepclassmembers class com.songguomusic.app.data.remote.QishuiPassportWebRuntime** { *; }

# Retrofit API interfaces
-keep,allowobfuscation,allowshrinking interface com.songguomusic.app.data.remote.** { *; }
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations

# Room entities, DAOs & generated implementations
-keep class * extends androidx.room.RoomDatabase { *; }
-keep class com.songguomusic.app.data.**_Impl { *; }

# OkHttp / Okio / Conscrypt optional platform references
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.StringConcatFactory

# Strip verbose/debug logging in release builds to avoid hot-path string allocations
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
