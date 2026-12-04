plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.kitsunescan.lab"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    defaultConfig {
        applicationId = "com.kitsunescan.lab"
        minSdk = 33
        targetSdk = 35
        versionCode = 8
        versionName = "0.2.6-quality-diagnostics"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += if (providers.gradleProperty("labEmulator").orNull == "true") "x86_64" else "arm64-v8a" }
    }
    val labKey = System.getenv("LAB_SIGNING_KEY_PATH")
    if (!labKey.isNullOrBlank()) {
        signingConfigs.getByName("debug").apply {
            storeFile = file(labKey)
            storeType = "PKCS12"
            storePassword = "android"
            keyAlias = "kitsunelab"
            keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    packaging {
        jniLibs.pickFirsts += "**/libc++_shared.so"
        // QNN needs actual filesystem paths to backend libraries.
        jniLibs.useLegacyPackaging = true
    }
}
dependencies {
    // 1.20.1 was not published for Android; 1.22.0 also addresses ARM64 16 KiB alignment.
    val qnn = providers.gradleProperty("labQnn").orNull == "true"
    implementation(if(qnn) "com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2"
                   else "com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("org.opencv:opencv:4.11.0")
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
