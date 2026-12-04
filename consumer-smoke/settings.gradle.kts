pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("../build/engine-maven"); content { includeGroup("io.github.sirarikako.kitsunescan") } }
        google(); mavenCentral()
    }
}
rootProject.name = "EngineConsumerSmoke"
include(":app")
