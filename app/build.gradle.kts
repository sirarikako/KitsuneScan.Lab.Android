plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.kitsunescan.lab"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kitsunescan.lab"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0-poc"
        ndk { abiFilters += "arm64-v8a" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging { jniLibs.pickFirsts += "**/libc++_shared.so" }
}
dependencies {
    // 1.20.1 was not published for Android; 1.22.0 also addresses ARM64 16 KiB alignment.
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("org.opencv:opencv:4.11.0")
    testImplementation("junit:junit:4.13.2")
}
