# R8 keep rules for Trace Controller release build

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.livetracker.**$$serializer { *; }
-keepclassmembers class com.livetracker.** {
    *** Companion;
}
-keepclasseswithmembers class com.livetracker.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Supabase / Ktor / OkHttp
-keep class io.github.jan.supabase.** { *; }
-keep class io.ktor.** { *; }
-dontwarn io.ktor.**
-dontwarn kotlinx.atomicfu.**
-dontwarn okhttp3.**
-dontwarn okio.**
-keepattributes Signature
-keepattributes EnclosingMethod

# MapLibre Native + GeoJSON + Gson
-keep class org.maplibre.android.** { *; }
-keep class org.maplibre.geojson.** { *; }
-keep class org.maplibre.turf.** { *; }
-keep class com.google.gson.** { *; }
-dontwarn org.maplibre.android.**
-dontwarn org.maplibre.geojson.**

# WebRTC
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**

# WorkManager
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Room
-keep class * extends androidx.room.RoomDatabase { *; }
-dontwarn androidx.room.paging.**

# Tink
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# Firebase Messaging
-keep class com.google.firebase.messaging.** { *; }
-dontwarn com.google.firebase.**

# Preserve line numbers for crash stacktraces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
