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
        versionCode = 9
        versionName = "0.2.7-scale-experiment"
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
        // CPU build must fail on ambiguous C++ runtime providers. Preserve the
        // existing experimental QNN packaging until its separate runtime audit.
        if (providers.gradleProperty("labQnn").orNull == "true") {
            jniLibs.pickFirsts += "**/libc++_shared.so"
        }
        // QNN needs actual filesystem paths to backend libraries.
        jniLibs.useLegacyPackaging = true
    }
}
dependencies {
    implementation(project(":lib-android"))
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}
