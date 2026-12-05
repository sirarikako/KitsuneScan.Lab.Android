# JNI uses name-based binding; preserve package and native declarations.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.kitsunescan.restoration.NativeBlend { *; }
-keep class ai.onnxruntime.** { *; }
-keep class org.opencv.** { *; }
