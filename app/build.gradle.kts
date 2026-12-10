import org.gradle.api.artifacts.component.ModuleComponentIdentifier

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21"
}
val arm64Only = providers.gradleProperty("arm64Only").orNull == "true"
val r8Test = providers.gradleProperty("r8Test").orNull == "true"
val ciBuildNumber = providers.gradleProperty("ciBuildNumber").orNull?.toIntOrNull()?.takeIf { it > 0 }
val ciBuildAttempt = providers.gradleProperty("ciBuildAttempt").orNull?.toIntOrNull()?.coerceAtLeast(1) ?: 1
val ciGitSha = providers.gradleProperty("ciGitSha").orNull?.trim()?.take(7)?.takeIf { it.matches(Regex("[0-9a-fA-F]{7}")) }
val baseVersionCode = 10
val baseVersionName = "0.2.8-engine-contract"
val resolvedVersionCode = ciBuildNumber?.let { baseVersionCode + it * 10 + (ciBuildAttempt - 1) } ?: baseVersionCode
val resolvedVersionName = if (ciBuildNumber != null) {
    val buildTag = if (ciBuildAttempt > 1) "b$ciBuildNumber.$ciBuildAttempt" else "b$ciBuildNumber"
    if (ciGitSha != null) "$baseVersionName+$buildTag.${ciGitSha.lowercase()}" else "$baseVersionName+$buildTag"
} else {
    baseVersionName
}

android {
    namespace = "com.kitsunescan.lab"
    buildFeatures.compose = true
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.kitsunescan.lab"
        minSdk = 33
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testProguardFiles("test-proguard-rules.pro")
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
    flavorDimensions += "runtime"
    productFlavors {
        create("standard") {
            dimension = "runtime"
            isDefault = true
            ndk { abiFilters += if (arm64Only) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64") }
        }
        create("qnnExperimental") {
            dimension = "runtime"
            ndk { abiFilters += "arm64-v8a" }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // The separate instrumentation APK calls shared tracing APIs by their original names.
            // Preserve them only in the minified target used by the R8 smoke test.
            if (r8Test) proguardFiles("r8-smoke-proguard-rules.pro")
        }
    }
    testBuildType = if (r8Test) "release" else "debug"
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
androidComponents {
    // QNN needs physical backend library paths under nativeLibraryDir; standard keeps uncompressed 16 KiB ZIP alignment.
    onVariants(selector().withFlavor("runtime" to "qnnExperimental")) { variant ->
        variant.packaging.jniLibs.useLegacyPackaging.set(true)
    }
}
kotlin {
    compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.11.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation(project(":engine-android"))
    implementation(project(":lab-tools"))
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
}

// Audit actual external Maven artifacts, excluding AGP project secondary variants.
tasks.register("writeRuntimeArtifacts") {
    val runtimeVariant = providers.gradleProperty("runtimeVariant").orElse("standard").get()
    doLast {
        val output = layout.buildDirectory.file("runtime-artifacts-$runtimeVariant.tsv").get().asFile
        output.parentFile.mkdirs()
        val view = configurations.getByName("${runtimeVariant}ReleaseRuntimeClasspath").incoming.artifactView {
            componentFilter { it is ModuleComponentIdentifier }
        }
        val rows = view.artifacts.artifacts.map { artifact ->
            val id = artifact.id.componentIdentifier as ModuleComponentIdentifier
            "${id.group}:${id.module}:${id.version}\t${artifact.file.absolutePath}"
        }.sorted()
        output.writeText(rows.joinToString("\n") + "\n")
    }
}
