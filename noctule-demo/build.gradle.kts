import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "io.github.aman0007.noctule.demo"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "io.github.aman0007.noctule.demo"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 2
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            // Minified to verify the SDK libraries' R8 consumer rules end-to-end.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Demo test APK only: signed with the local debug key for direct sideloading.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    // The published SDK. -PlocalSdk builds against this checkout instead.
    if (providers.gradleProperty("localSdk").isPresent) {
        implementation(project(":noctule-android"))
    } else {
        implementation("com.github.aman0-007.sonic-sdk:noctule-android:4c5d209315")
    }
}
