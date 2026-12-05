plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.kitsunescan.restoration"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    defaultConfig {
        minSdk = 33
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += if (providers.gradleProperty("labEmulator").orNull == "true") "x86_64" else "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    // 1.20.1 was not published for Android; 1.22.0 also addresses ARM64 16 KiB alignment.
    val qnn = providers.gradleProperty("labQnn").orNull == "true"
    api(if (qnn) "com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2"
        else "com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    api("org.opencv:opencv:4.11.0")
    testImplementation("junit:junit:4.13.2")
}
