# R8 / ProGuard rules for NexTera (com.sarthi.app)
-keepattributes *Annotation*, InnerClasses, Signature
-dontnote kotlinx.serialization.AnnotationsKt

# kotlinx.serialization runtime & generated serializers
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.sarthi.app.**$$serializer { *; }
-keepclassmembers class com.sarthi.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.sarthi.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Android Services & Receivers declared in AndroidManifest.xml
-keep class com.sarthi.app.access.SarthiAccessibilityService { *; }
-keep class com.sarthi.app.voice.VoiceForegroundService { *; }
-keep class com.sarthi.app.voice.ScreenShareService { *; }
-keep class com.sarthi.app.voice.NexTeraTileService { *; }
-keep class com.sarthi.app.voice.NexTeraVoiceInteractionService { *; }
-keep class com.sarthi.app.voice.NexTeraVoiceInteractionSessionService { *; }
-keep class com.sarthi.app.voice.NexTeraVoiceInteractionSession { *; }
-keep class com.sarthi.app.voice.NexTeraRecognitionService { *; }
-keep class com.sarthi.app.notifications.NexTeraNotificationListenerService { *; }
-keep class com.sarthi.app.safety.KillSwitchReceiver { *; }
-keep class com.sarthi.app.extras.ReminderReceiver { *; }

# OkHttp / optional TLS providers
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**

# Room database
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# pdfbox-android (Apache 2.0) on-device PDF editor
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn com.tom_roush.fontbox.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.commons.logging.**
