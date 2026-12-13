# Keep JNI entrypoints intact for Rust liblibrecut_core.so and liblibrecut_whisper.so
-keep class org.libre.cut.engine.NativeEngine {
    native <methods>;
}
-keep class org.libre.cut.engine.ai.AutoCaptionEngine {
    native <methods>;
}
-keep class org.libre.cut.engine.ai.AutoCaptionEngine$Companion {
    native <methods>;
}

# Keep kotlinx.serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class org.libre.cut.engine.**$$serializer { *; }
-keepclassmembers class org.libre.cut.engine.** {
    *** Companion;
}

# ONNX Runtime Android JNI
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**
