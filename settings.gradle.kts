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

rootProject.name = "sonic-sdk"

include(":sonic-core", ":sonic-modem-ggwave", ":sonic-audio", ":sonic-auth", ":sonic-android", ":sonic-demo")
