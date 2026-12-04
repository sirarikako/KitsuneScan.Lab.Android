plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}
val engineVersion = providers.gradleProperty("engineVersion").orElse("0.1.0-dev").get()
val qnn = providers.gradleProperty("labQnn").orNull == "true"
require(engineVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+(-[A-Za-z0-9.-]+)?")))
android {
    namespace = "com.kitsunescan.restoration.android"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    defaultConfig {
        minSdk = 33
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "ENGINE_VERSION", "\"$engineVersion\"")
        ndk { abiFilters += if (qnn) listOf("arm64-v8a") else listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON" } }
    }
    buildFeatures { buildConfig = true }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    publishing { singleVariant("release") { withSourcesJar() } }
}
dependencies {
    // Mutually exclusive runtime. QNN is lab-only pending redistribution review.
    api(if(qnn) "com.microsoft.onnxruntime:onnxruntime-android-qnn:1.23.2"
        else "com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    // 4.11.0 ships a 4 KiB libc++_shared.so (opencv/opencv#27310, fixed by #26057).
    // Keep the PC 4.11 fixtures unchanged to detect output regressions.
    api("org.opencv:opencv:4.12.0")
    if(qnn) constraints { api("com.qualcomm.qti:qnn-runtime:2.37.1") { version { strictly("2.37.1") } } }
    testImplementation("junit:junit:4.13.2")
}
afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = "io.github.sirarikako.kitsunescan"
                artifactId = if(qnn) "restoration-android-qnn-experimental" else "restoration-android"
                version = engineVersion
                pom {
                    name.set("KitsuneScan Android restoration engine")
                    description.set("Android image restoration runtime; model weights supplied separately.")
                    url.set("https://github.com/sirarikako/KitsuneScan.Lab.Android")
                }
            }
        }
        repositories {
            maven { name = "staging"; url = uri(rootProject.layout.buildDirectory.dir("engine-maven")) }
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/sirarikako/KitsuneScan.Lab.Android")
                credentials {
                    username = providers.gradleProperty("gpr.user").orNull ?: System.getenv("GITHUB_ACTOR")
                    password = providers.gradleProperty("gpr.key").orNull ?: System.getenv("GITHUB_TOKEN")
                }
            }
        }
    }
}
tasks.matching { it.name.contains("ToGitHubPackagesRepository") }.configureEach {
    doFirst {
        check(!qnn) { "QNN redistribution is not approved" }
        check(engineVersion.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) { "Only explicit stable versions may be published" }
        check(providers.gradleProperty("engineReleaseApproved").orNull == "true") { "Release approval required" }
    }
}
