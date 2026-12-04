plugins {
    id("com.android.application") version "8.7.3"
    id("org.jetbrains.kotlin.android") version "2.0.21"
}
val qnn = providers.gradleProperty("consumerQnn").orNull == "true"
val engineVersion=providers.gradleProperty("engineVersion").orElse("0.1.0-dev")
android {
    namespace = "com.kitsunescan.consumer"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.kitsunescan.consumer"
        minSdk = 33
        targetSdk = 35
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += if(providers.gradleProperty("arm64").orNull=="true") "arm64-v8a" else "x86_64" }
    }
    buildTypes {
        release {
            isMinifyEnabled=true
            signingConfig=signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"),"proguard-rules.pro")
        }
    }
    testBuildType="release"
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget="17" }
    if(qnn) packaging { jniLibs.useLegacyPackaging = true }
    // No pickFirst: competing C++ runtime providers must fail the consumer build.
}
dependencies {
    implementation("io.github.sirarikako.kitsunescan:${if(qnn) "restoration-android-qnn-experimental" else "restoration-android"}:${engineVersion.get()}")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

tasks.register("writeRuntimeArtifacts") {
    doLast {
        val output = layout.buildDirectory.file("runtime-artifacts.tsv").get().asFile
        output.parentFile.mkdirs()
        output.writeText(configurations.getByName("releaseRuntimeClasspath").resolvedConfiguration.resolvedArtifacts
            .sortedBy { it.moduleVersion.id.toString() }
            .joinToString("\n") { "${it.moduleVersion.id}\t${it.file.absolutePath}" } + "\n")
    }
}
