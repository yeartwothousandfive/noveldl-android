# Keep source file names, line numbers, and app class names for actionable crash logs
-keepattributes SourceFile,LineNumberTable
-keepnames class com.noveldl.app.**

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.noveldl.app.**$$serializer { *; }
-keepclassmembers class com.noveldl.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.noveldl.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Hilt WorkManager worker reflection
-keepclassmembers class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# QuickJS JNI bridge & plugin runtime bindings
-keep class com.dokar.quickjs.** { *; }

# Jsoup optional annotations
-dontwarn com.google.re2j.**
-dontwarn org.jspecify.**

# OkHttp / Okio optional platform classes
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
