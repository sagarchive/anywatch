-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod
-keep class com.openaudiohub.app.data.** { *; }
-keepclassmembers class com.openaudiohub.app.data.** { *; }
-keep class com.openaudiohub.app.watch.** { *; }
-keepclassmembers class com.openaudiohub.app.watch.** { *; }
-keep class com.openaudiohub.app.drivers.NativeProtocolBridge {
    native <methods>;
}
