# JNI uses name-based binding; preserve original package and native declarations.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class com.kitsunescan.lab.NativeBlend { *; }
-keep class ai.onnxruntime.** { *; }
-keep class org.opencv.** { *; }
