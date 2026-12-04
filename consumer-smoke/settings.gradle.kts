pluginManagement { repositories { google(); if (System.getenv("LAB_MAVEN_MIRROR") == "true") maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }; mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("../build/engine-maven"); content { includeGroup("io.github.sirarikako.kitsunescan") } }
        google(); if (System.getenv("LAB_MAVEN_MIRROR") == "true") maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }; mavenCentral()
    }
}
rootProject.name = "EngineConsumerSmoke"
include(":app")
