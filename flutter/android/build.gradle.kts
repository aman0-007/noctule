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
    implementation("io.github.aman0-007:noctule-android:${localVersion ?: "0.2.1"}")
}
