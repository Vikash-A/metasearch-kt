plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("maven-publish")
}

group = providers.environmentVariable("GROUP").orElse("com.github.vikash-a").get()
version = providers.environmentVariable("VERSION").orElse("0.1.0").get()

val liveTestEnabled = providers.gradleProperty("metasearchLive").orElse("false").get()

android {
    namespace = "com.github.vikasha.metasearch"
    compileSdk = 37

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.all {
            it.systemProperty("metasearch.live", liveTestEnabled)
            it.testLogging {
                showStandardStreams = true
            }
        }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

kotlin {
    explicitApi()
}

dependencies {
    implementation(libs.kotlinxCoroutinesCore)
    implementation(libs.kotlinxSerializationJson)
    implementation(libs.jsoup)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinxCoroutinesTest)
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                groupId = project.group.toString()
                artifactId = "metasearch-kt"
                version = project.version.toString()

                pom {
                    name.set("metasearch-kt")
                    description.set(
                        "Lightweight, serverless Kotlin metasearch library for Android with parallel multi-engine fan-out, Reciprocal Rank Fusion, SSRF-safe URL canonicalization, and respectful Retry-After circuit breaking."
                    )
                    url.set("https://github.com/vikash-a/metasearch-kt")
                    licenses {
                        license {
                            name.set("The Apache License, Version 2.0")
                            url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                        }
                    }
                    developers {
                        developer {
                            id.set("vikash-a")
                            name.set("Vikash Agarwal")
                        }
                    }
                    scm {
                        connection.set("scm:git:git://github.com/vikash-a/metasearch-kt.git")
                        developerConnection.set("scm:git:ssh://github.com:vikash-a/metasearch-kt.git")
                        url.set("https://github.com/vikash-a/metasearch-kt")
                    }
                }
            }
        }
    }
}
