import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    `maven-publish`
}

group = providers.gradleProperty("NOCTULE_GROUP").get()
version = providers.gradleProperty("NOCTULE_VERSION").get()

android {
    namespace = "io.github.aman0007.noctule.modem.ggwave"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()
    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        externalNativeBuild { cmake { targets += "noctule_modem_ggwave" } }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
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
    // Shared tests run on the JVM against a host build of the bridge, and on devices.
    sourceSets {
        getByName("test").kotlin.srcDir("src/sharedTest/kotlin")
        getByName("androidTest").kotlin.srcDir("src/sharedTest/kotlin")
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
    testImplementation(libs.junit4)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.coroutines.test)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(kotlin("test-junit"))
    androidTestImplementation(libs.androidx.test.runner)
}

// --- Host build of the same C++, for JVM tests and sanitizers. Needs cmake and a C++ compiler.

fun registerHostBuild(name: String, target: String, sanitize: String): TaskProvider<Exec> {
    val outputDir = layout.buildDirectory.dir("host-native/$name")
    return tasks.register<Exec>("buildHostNative${name.replaceFirstChar(Char::uppercase)}") {
        group = "verification"
        inputs.dir("src/main/cpp")
        inputs.dir("src/test/cpp")
        outputs.dir(outputDir)
        val out = outputDir.get().asFile.absolutePath
        // No build type, so that assertions inside ggwave stay on.
        commandLine(
            "sh", "-c",
            "cmake -S src/main/cpp -B '$out' -DCMAKE_CXX_FLAGS='-O2 -g' -DNOCTULE_SANITIZE='$sanitize' && " +
                "cmake --build '$out' --target $target",
        )
    }
}

val hostBridge = registerHostBuild("bridge", "noctule_modem_ggwave", "")

fun registerSanitizerTest(name: String, sanitize: String): TaskProvider<Exec> {
    val build = registerHostBuild(name, "modem_test", sanitize)
    return tasks.register<Exec>("nativeTest${name.replaceFirstChar(Char::uppercase)}") {
        group = "verification"
        description = "Runs the C++ tests with -fsanitize=$sanitize"
        dependsOn(build)
        environment("UBSAN_OPTIONS", "halt_on_error=1:print_stacktrace=1")
        commandLine(layout.buildDirectory.file("host-native/$name/modem_test").get().asFile.absolutePath)
    }
}

val memoryTest = registerSanitizerTest("memory", "address,undefined")
val threadTest = registerSanitizerTest("thread", "thread")

tasks.named("check") { dependsOn(memoryTest, threadTest) }

tasks.withType<Test>().configureEach {
    dependsOn(hostBridge)
    val libraryDir = layout.buildDirectory.dir("host-native/bridge").get().asFile
    inputs.file(File(libraryDir, System.mapLibraryName("noctule_modem_ggwave")))
    jvmArgs("-Djava.library.path=$libraryDir", "-Xcheck:jni")
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                artifactId = project.name
                pom {
                    name.set("Noctule Modem (ggwave)")
                    description.set("Android near-ultrasonic acoustic modem backed by ggwave v0.4.3 for Noctule.")
                    url.set("https://github.com/aman0-007/noctule")
                    licenses {
                        license {
                            name.set("Apache-2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                    scm {
                        url.set("https://github.com/aman0-007/noctule")
                    }
                }
            }
        }
        repositories {
            maven {
                name = "GitHubPackages"
                url = uri("https://maven.pkg.github.com/aman0-007/noctule")
                credentials {
                    username = System.getenv("GITHUB_ACTOR") ?: providers.gradleProperty("gpr.user").orNull
                    password = System.getenv("GITHUB_TOKEN") ?: providers.gradleProperty("gpr.key").orNull
                }
            }
        }
    }
}
