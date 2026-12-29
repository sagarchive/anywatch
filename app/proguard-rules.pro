# Preserve Rust JNI bridge methods and kotlinx.serialization models
-keep class com.anywatch.app.nativebridge.AnyWatchNativeBridge { *; }
-keep class com.anywatch.app.watch.** { *; }
-keep class com.anywatch.app.apple.** { *; }
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keepclassmembers class * {
    native <methods>;
}
