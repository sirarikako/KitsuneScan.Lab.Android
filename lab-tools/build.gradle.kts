plugins {
    id("com.android.library")
}
android {
    namespace = "com.kitsunescan.lab.tools"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        minSdk = 33
    }
    flavorDimensions += "runtime"
    productFlavors {
        create("standard") {
            dimension = "runtime"
            isDefault = true
        }
        create("qnnExperimental") {
            dimension = "runtime"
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
    api(project(":engine-android"))
    testImplementation("junit:junit:4.13.2")
}
