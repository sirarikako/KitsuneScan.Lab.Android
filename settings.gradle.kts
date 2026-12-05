pluginManagement {
    repositories {
        google()
        if (System.getenv("LAB_MAVEN_MIRROR") == "true") {
            // Google Cloud hosted Maven Central mirror; keep Central for missing artifacts.
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (System.getenv("LAB_MAVEN_MIRROR") == "true") {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        }
        mavenCentral()
    }
}
rootProject.name = "KitsuneScan.Lab.Android"
include(":engine-android", ":lab-tools", ":app")
