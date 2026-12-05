plugins {
    id("com.android.library")
}
val engineVersion = providers.gradleProperty("engineVersion").orElse("0.1.0-dev").get()
require(engineVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(-[A-Za-z0-9.-]+)?")))

android {
    namespace = "com.kitsunescan.restoration"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"
    ndkVersion = "27.2.12479018"
    defaultConfig {
        minSdk = 33
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "ENGINE_VERSION", "\"$engineVersion\"")
        externalNativeBuild {
            cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" }
        }
    }
    buildFeatures { buildConfig = true }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    flavorDimensions += "runtime"
    productFlavors {
        create("standard") {
            dimension = "runtime"
            isDefault = true
            ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        }
        create("qnnExperimental") {
            dimension = "runtime"
            ndk { abiFilters += listOf("arm64-v8a") }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
dependencies {
    // Mutually exclusive runtime flavors. QNN remains Lab-only pending redistribution license review.
    add("standardApi", "com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    add("qnnExperimentalApi", "com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2")
    constraints {
        add("qnnExperimentalApi", "com.qualcomm.qti:qnn-runtime:2.37.1") {
            version { strictly("2.37.1") }
        }
    }
    api("org.opencv:opencv:4.11.0")
    testImplementation("junit:junit:4.13.2")
}
