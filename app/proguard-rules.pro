# R8 keep rules (release minify + shrinkResources enabled in the
# v0.2.10 patch). The app code needs no keeps: no reflection, no
# name-based serialization (org.json with manual keys), no WebView
# JS interfaces, no dynamically loaded classes. The keeps below are
# for ML Kit: its bundled face-detection / selfie-segmentation
# models run in native code that calls back into these Java classes
# by name through JNI, so renaming or shrinking them would break
# Face / Makeup / Eyes / Background at runtime.
-keep class com.google.mlkit.** { *; }
-keep class com.google.android.gms.internal.mlkit** { *; }
-keep class com.google.android.gms.internal.vision.** { *; }
# TensorFlow Lite rides inside ML Kit and is likewise JNI-driven.
-keep class org.tensorflow.lite.** { *; }

-keepattributes Signature
-keepattributes *Annotation*
