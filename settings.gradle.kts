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

rootProject.name = "sonic-sdk"

include(":sonic-core", ":sonic-modem-ggwave", ":sonic-audio", ":sonic-auth", ":sonic-android", ":sonic-demo", ":sonic-eeko")
