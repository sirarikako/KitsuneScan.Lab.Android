import org.gradle.api.artifacts.component.ModuleComponentIdentifier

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

// Audit actual external Maven artifacts, not AGP project secondary variants.
tasks.register("writeRuntimeArtifacts") {
    doLast {
        val output = layout.buildDirectory.file("runtime-artifacts.tsv").get().asFile
        output.parentFile.mkdirs()
        val view = configurations.getByName("releaseRuntimeClasspath").incoming.artifactView {
            componentFilter { it is ModuleComponentIdentifier }
        }
        val rows = view.artifacts.artifacts.map { artifact ->
            val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
            "${id.group}:${id.module}:${id.version}\t${artifact.file.absolutePath}"
        }.sorted()
        output.writeText(rows.joinToString("\n") + "\n")
    }
}
