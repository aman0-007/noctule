import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}

group = providers.gradleProperty("NOCTULE_GROUP").get()
version = providers.gradleProperty("NOCTULE_VERSION").get()

android {
    namespace = "io.github.aman0007.noctule.android"
    resourcePrefix = "noctule_"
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
    sourceSets {
        // Reuse noctule-core's simulated room and modem for JVM session tests.
        getByName("test").kotlin.srcDir("../noctule-core/src/test/kotlin/io/github/aman0007/noctule/core/fakes")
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
    api(project(":noctule-core"))
    api(project(":noctule-audio"))
    api(project(":noctule-auth"))
    api(project(":noctule-modem-ggwave"))
    api(libs.androidx.activity)
    implementation(libs.coroutines.android)
    testImplementation(libs.junit4)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(kotlin("test-junit"))
    androidTestImplementation(libs.androidx.test.runner)
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { "UnitTest" in it.name }.configureEach {
    compilerOptions.optIn.add("kotlinx.coroutines.ExperimentalCoroutinesApi")
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = project.name
                pom {
                    name.set("Noctule Android")
                    description.set("Send texts and offline tickets between nearby Android phones with near-ultrasonic sound.")
                }
            }
        }
    }
}
