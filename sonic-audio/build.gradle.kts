import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dev.sonicsdk.audio"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    api(project(":sonic-core"))
    // Tests only: the sensor is tested against real ggwave bursts.
    testImplementation(project(":sonic-modem-ggwave"))
    testImplementation(libs.junit4)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(kotlin("test-junit"))
    androidTestImplementation(libs.androidx.test.runner)
}

tasks.withType<Test>().configureEach {
    dependsOn(":sonic-modem-ggwave:buildHostNativeBridge")
    val bridge = rootDir.resolve("sonic-modem-ggwave/build/host-native/bridge")
    inputs.files(bridge.resolve(System.mapLibraryName("sonic_modem_ggwave")))
    jvmArgs("-Djava.library.path=$bridge")
}
