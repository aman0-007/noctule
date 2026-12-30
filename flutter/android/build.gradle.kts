plugins {
    id("com.android.library")
}

// Set to test a version of the SDK from the local Maven repository instead of a published one.
val localVersion = providers.gradleProperty("noctuleVersion").orNull

rootProject.allprojects {
    repositories {
        google()
        mavenCentral()
        if (localVersion != null) mavenLocal()
        maven("https://jitpack.io") {
            content { includeGroup("com.github.aman0-007.noctule") }
        }
    }
}

android {
    namespace = "io.github.aman0007.noctule.flutter"
    compileSdk = 36

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("com.github.aman0-007.noctule:noctule-android:${localVersion ?: "d8b3b0e372"}")
}
