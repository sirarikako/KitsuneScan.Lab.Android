# Keep only the thin R8 smoke harness entry; JNI/ORT/OpenCV protection comes from :engine-android consumer-rules.pro.
-keep class com.kitsunescan.lab.R8SmokeHarness { public *; }
-dontwarn java.awt.**
