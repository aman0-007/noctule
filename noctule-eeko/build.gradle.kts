import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "io.github.aman0007.noctule.eeko"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "io.github.aman0007.noctule.eeko"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 8
        versionName = "2.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures { compose = true }

    sourceSets {
        // Reuse noctule-core's simulated room and modem.
        getByName("test").kotlin.srcDir("../noctule-core/src/test/kotlin/io/github/aman0007/noctule/core/fakes")
    }

    // Android installs an update only if it is signed with the same key as the app it replaces.
    // GitHub Actions has that key, see RELEASING.md. Other builds use this computer's debug key.
    val releaseKey = System.getenv("APP_SIGNING_FILE")?.takeIf { it.isNotEmpty() }?.let { path ->
        signingConfigs.create("release") {
            storeFile = file(path)
            storeType = "PKCS12"
            storePassword = System.getenv("APP_SIGNING_PASSWORD")
            keyAlias = "noctule"
            keyPassword = storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = releaseKey ?: signingConfigs.getByName("debug")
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

val sdkVersion = "0.3.0"

dependencies {
    // The SDK's modules, straight, as an app does that wants more control than NoctuleClient gives.
    // Published ones, like in any other app. -PlocalSdk builds against this checkout instead.
    for (module in listOf("noctule-core", "noctule-audio", "noctule-auth", "noctule-modem-ggwave")) {
        if (providers.gradleProperty("localSdk").isPresent) implementation(project(":$module"))
        else implementation("io.github.aman0-007:$module:$sdkVersion")
    }
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    testImplementation(libs.junit4)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(kotlin("test-junit"))
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { "UnitTest" in it.name }.configureEach {
    compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
}
