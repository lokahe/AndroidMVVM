pluginManagement {
    repositories {
        google() // Standard way to include Google Maven
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "AndroidMVVM"
include(
    ":app",
    ":auth",
    ":domain",
    ":backend-rovortex",
    ":http",
    ":log",
    ":store",
    ":database",
    ":crash"
)
 