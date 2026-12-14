# proguard rules

# Keep all Java classes and methods
-keepclassmembers class * {
    public *;
    protected *;
}

# Keep all Kotlin metadata
-keepclassmembers class kotlin.** {
    *;
}

# Keep all Firebase classes
-keep class com.google.firebase.** { *; }
-keep class com.firebase.** { *; }
-keep class org.apache.** { *; }
-keep class org.bouncycastle.** { *; }

# Keep all Room database classes
-keep class androidx.room.** { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep all ViewModel classes
-keep class androidx.lifecycle.ViewModel { *; }
-keep class * extends androidx.lifecycle.ViewModel { *; }

# Keep all serialization classes
-keep class kotlinx.serialization.** { *; }
-keep @kotlinx.serialization.Serializable class * { *; }

# Keep Retrofit and OkHttp
-keep class retrofit2.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.google.gson.** { *; }

# Retrofit reads the generic return type of every endpoint (including the
# Continuation of suspend functions) through the JVM Signature attribute, and
# the HTTP verb annotations through the annotation attributes. If R8 strips
# these, every call fails at runtime with
# "java.lang.Class cannot be cast to java.lang.reflect.ParameterizedType".
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes RuntimeVisibleAnnotations
-keepattributes RuntimeVisibleParameterAnnotations
-keepattributes AnnotationDefault
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# Keep the retrofit service interfaces and the annotated endpoint methods.
-keep,allowobfuscation,allowshrinking interface * {
    @retrofit2.http.* <methods>;
}
-if interface * { @retrofit2.http.* <methods>; }
-keep,allowobfuscation interface <1>
-dontwarn retrofit2.**
-dontwarn javax.annotation.**

# Gson resolves the element type of TypeToken subclasses from their generic
# superclass signature, which is the same attribute Retrofit needs.
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken { *; }

# Gson maps JSON keys to field names by reflection, so request/response models
# must keep their original field names in release builds.
-keep class com.freetime.app.data.network.** { *; }
-keep class com.freetime.app.data.models.** { *; }
-keepclassmembers class com.freetime.app.data.repository.** { <fields>; }

# grpc-okhttp references the legacy OkHttp 2.x package (com.squareup.okhttp),
# but Android uses grpc-android's AndroidChannelBuilder and the app ships
# OkHttp 3.x (okhttp3). These types are never loaded on Android, so silence
# R8's missing-class errors for them.
-dontwarn com.squareup.okhttp.**

# Keep Socket.IO
-keep class io.socket.** { *; }
-keep class engine.io.** { *; }

# Keep Dagger Hilt
-keep class dagger.hilt.** { *; }
-keep class * extends dagger.hilt.android.HiltComponent { *; }
-keep @dagger.hilt.android.AndroidEntryPoint class * { *; }

# Keep Compose
-keep class androidx.compose.** { *; }
-keep @androidx.compose.** interface * { *; }


# Performance optimizations
-optimizationpasses 5
-dontusemixedcaseclassnames
-verbose

# Preserve line numbers for debugging
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Don't show ProGuard messages
-dontnote

# ═══════════════════════════════════════════════════════
# ANTI-TAMPER: Obfuscate security detection code
# Keep classes functional but scramble string constants
# ═══════════════════════════════════════════════════════
-keep class com.freetime.app.security.** { *; }
-repackageclasses com.freetime.app.security
-allowaccessmodification
-optimizationpasses 8

# Obfuscate string literals to hinder static analysis
-adaptclassstrings com.freetime.app.security.**
