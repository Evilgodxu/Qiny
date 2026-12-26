import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "io.github.qiny.media"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

extensions.configure<KotlinAndroidProjectExtension> {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    api(project(":qiny-player"))
    implementation(project(":qiny-tag"))
    implementation(libs.androidx.core.ktx)
    api(libs.androidx.media)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

afterEvaluate {
    extensions.configure<PublishingExtension>("publishing") {
        publications {
            register<MavenPublication>("release") {
                from(project.components["release"])
                groupId = "io.github.qiny"
                artifactId = "qiny-media"
                version = project.version.toString()
                pom {
                    name = "Qiny Media"
                    description = "Optional MediaSession, MediaStyle notification and foreground service bridge for QinyPlayer (no UI)."
                    url = "https://github.com/Evilgodxu/Qiny"
                    developers {
                        developer {
                            id = "Evilgodxu"
                            name = "Evilgodxu"
                        }
                    }
                    scm {
                        url = "https://github.com/Evilgodxu/Qiny"
                        connection = "scm:git:https://github.com/Evilgodxu/Qiny.git"
                        developerConnection = "scm:git:ssh://git@github.com/Evilgodxu/Qiny.git"
                    }
                    licenses {
                        license {
                            name = "MIT"
                            url = "https://opensource.org/licenses/MIT"
                        }
                    }
                }
            }
        }
    }
}