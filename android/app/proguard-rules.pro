# ---------------------------------------------------------------------------
# MeetMind AI — release (R8) keep rules.
#
# Most third-party libraries ship their own consumer rules; the entries below
# cover reflection-based entry points that R8 cannot infer on its own.
# ---------------------------------------------------------------------------

# --- Kotlin / KotlinX -------------------------------------------------------
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontwarn kotlin.**
-keepclassmembers class kotlin.Metadata { public <methods>; }

# kotlinx.serialization: @Serializable classes are resolved via generated
# serializers, so keep the companions and serializer statics.
-keepattributes RuntimeVisibleAnnotations
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
    static **$* *;
}
-keepclassmembers class **$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.developer_rahul.meetmind_ai.**$$serializer { *; }

# --- Retrofit / OkHttp ------------------------------------------------------
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keepclasseswithmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**

# --- LiveKit / WebRTC -------------------------------------------------------
-keep class io.livekit.android.** { *; }
-keep class org.webrtc.** { *; }
-dontwarn io.livekit.android.**
-dontwarn org.webrtc.**

# --- Firebase / GMS ---------------------------------------------------------
-keep class com.google.firebase.** { *; }
-dontwarn com.google.firebase.**

# --- App model / DTO layer (reflection + serialization) ---------------------
-keep class com.developer_rahul.meetmind_ai.data.** { *; }

# --- Enums used by reflection ----------------------------------------------
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# --- Parcelables ------------------------------------------------------------
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
