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
        maven {
            url = uri("https://jitpack.io")
            content {
                includeGroup("com.github.aman0-007.sonic-sdk")
            }
        }
    }
}

rootProject.name = "noctule"

include(":noctule-core", ":noctule-modem-ggwave", ":noctule-audio", ":noctule-auth", ":noctule-android", ":noctule-demo", ":noctule-eeko")
