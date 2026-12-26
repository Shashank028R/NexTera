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
