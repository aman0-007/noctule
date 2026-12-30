plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.ksp) apply false
}

// What Maven Central asks of every module, on top of the name and description that each one sets.
subprojects {
    plugins.withId("maven-publish") {
        apply(plugin = "signing")
        val docs = tasks.register<Jar>("javadocJar") {
            archiveClassifier.set("javadoc")
            from(rootProject.file("docs/KOTLIN.md")) // The API's documentation is in the sources.
        }
        extensions.configure<PublishingExtension> {
            // Only a folder. publish-to-maven-central.sh uploads it in one piece.
            repositories.maven(rootProject.layout.buildDirectory.dir("maven-central")) { name = "Bundle" }
            publications.withType<MavenPublication>().configureEach {
                artifact(docs)
                pom {
                    url.set("https://github.com/aman0-007/noctule")
                    licenses {
                        license {
                            name.set("Apache-2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0")
                        }
                    }
                    developers {
                        developer {
                            id.set("aman0-007")
                            name.set("aman0-007")
                            url.set("https://github.com/aman0-007")
                        }
                    }
                    scm {
                        url.set("https://github.com/aman0-007/noctule")
                        connection.set("scm:git:https://github.com/aman0-007/noctule.git")
                        developerConnection.set("scm:git:ssh://git@github.com/aman0-007/noctule.git")
                    }
                }
            }
        }
        // Without a key, as on JitPack and on a developer's computer, nothing is signed.
        val signingKey = providers.environmentVariable("SIGNING_KEY").orNull
        if (!signingKey.isNullOrBlank()) {
            extensions.configure<SigningExtension> {
                useInMemoryPgpKeys(signingKey, providers.environmentVariable("SIGNING_PASSWORD").orNull.orEmpty())
                sign(extensions.getByType<PublishingExtension>().publications)
            }
        }
    }
}
