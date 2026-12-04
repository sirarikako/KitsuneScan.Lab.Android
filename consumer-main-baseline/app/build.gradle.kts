plugins {
    id("com.android.application") version "9.5.3"
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}
val engineVersion=providers.gradleProperty("engineVersion").orElse("0.1.0-dev")
android {
    namespace = "com.kitsunescan.consumer"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.kitsunescan.consumer"
        minSdk = 36
        targetSdk = 37
        ndk { abiFilters += "arm64-v8a" }
    }
    sourceSets["main"].java.srcDir("../../consumer-smoke/app/src/main/java")
    sourceSets["main"].manifest.srcFile("../../consumer-smoke/app/src/main/AndroidManifest.xml")
    buildTypes {
        release {
            isMinifyEnabled=true
            signingConfig=signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"../../consumer-smoke/app/proguard-rules.pro")
        }
    }
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
dependencies {
    implementation("io.github.sirarikako.kitsunescan:restoration-android:${engineVersion.get()}")
}
