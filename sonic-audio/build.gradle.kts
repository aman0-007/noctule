import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}

group = providers.gradleProperty("SONIC_GROUP").get()
version = providers.gradleProperty("SONIC_VERSION").get()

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
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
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

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = project.name
                pom {
                    name.set("Sonic Audio")
                    description.set("Android microphone, speaker, routing, volume, and channel sensing for the Sonic SDK.")
                    url.set("https://github.com/aman0-007/sonic-sdk")
                    scm {
                        url.set("https://github.com/aman0-007/sonic-sdk")
                    }
                }
            }
        }
        repositories {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/aman0-007/sonic-sdk")
                credentials {
                    username = System.getenv("GITHUB_ACTOR") ?: providers.gradleProperty("gpr.user").orNull
                    password = System.getenv("GITHUB_TOKEN") ?: providers.gradleProperty("gpr.key").orNull
                }
            }
        }
    }
}
