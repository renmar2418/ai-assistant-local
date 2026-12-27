# AI Assistant Local — R8 / ProGuard Keep Rules (v1.4.8)

# Keep readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# Native JNI bridge (llama_jni.cpp invokes ByteTokenCallback.onTokenBytes via GetMethodID)
-keep class com.localagent.app.core.llm.LlamaCppBridge { *; }
-keep interface com.localagent.app.core.llm.LlamaCppBridge$* { *; }
-keep class com.localagent.app.core.llm.LlamaCppBridge$* { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# kotlinx.serialization runtime & generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.localagent.app.**$$serializer { *; }
-keepclassmembers class com.localagent.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.localagent.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.localagent.app.** { *; }

# Android WorkManager background automation worker
-keep class com.localagent.app.core.runtime.AutomationWorker { *; }
-keep class com.localagent.app.core.runtime.AgentRuntimeService { *; }
-keep class com.localagent.app.core.runtime.TermuxResultReceiver { *; }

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
