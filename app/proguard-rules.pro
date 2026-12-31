# Pocket — R8 / ProGuard Keep Rules

# Keep readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# AndroidX Room / WorkManager / Startup (R8 Full Mode reflection keep rules)
# room-runtime:2.6.1's consumer rules keep `* extends RoomDatabase` without `<init>()`,
# allowing R8 Full Mode to strip WorkDatabase_Impl.<init>() and crash InitializationProvider.
-keep class androidx.room.RoomDatabase {
    public <init>();
    <init>();
}
-keep class * extends androidx.room.RoomDatabase {
    public <init>();
    <init>();
}
-keep class androidx.work.impl.WorkDatabase {
    public <init>();
    <init>();
}
-keep class androidx.work.impl.WorkDatabase_Impl {
    public <init>();
    <init>();
    *;
}
-keep class * implements androidx.room.migration.AutoMigrationSpec {
    public <init>();
    <init>();
}
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.InputMerger {
    public <init>();
}
-keep class * implements androidx.startup.Initializer {
    public <init>();
    <init>();
}
-keep class * extends androidx.lifecycle.ViewModel {
    public <init>(...);
}
-keep class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}

# kotlinx.serialization runtime, enums & generated serializers
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.pocket.app.**$$serializer { *; }
-keepclassmembers class com.pocket.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocket.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.pocket.app.** { *; }
-keepclassmembers enum com.pocket.app.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Android WorkManager background automation worker & components
-keep class com.pocket.app.core.runtime.AutomationWorker { *; }
-keep class com.pocket.app.core.runtime.AgentRuntimeService { *; }
-keep class com.pocket.app.core.runtime.TermuxResultReceiver { *; }
-keep class com.pocket.app.core.provider.WorkspaceDocumentsProvider { *; }
-keep class com.pocket.app.core.voice.NativeVoiceAudioEngine { *; }
-keep class com.pocket.app.core.bridges.ShizukuShellBridge { *; }
-keep class com.pocket.app.core.bridges.UsbOtgBridgeServer { *; }

# Mozilla Rhino embedded JS sandbox (uses reflection for host classes & scripts)
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.lang.invoke.**
-dontwarn javax.script.**
-dontwarn java.beans.**

# OkHttp / Okio optional JVM platform backends not present on Android
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
