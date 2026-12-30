pluginManagement {
    repositories {
        google()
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

rootProject.name = "noctule"

include(":noctule-core", ":noctule-modem-ggwave", ":noctule-audio", ":noctule-auth", ":noctule-android", ":noctule-demo", ":noctule-eeko")
