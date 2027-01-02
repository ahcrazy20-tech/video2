# ProGuard rules for Video2

# Sherpa's native JNI uses reflected Java/Kotlin config fields and result types.
-keep class com.k2fsa.sherpa.onnx.** { *; }
