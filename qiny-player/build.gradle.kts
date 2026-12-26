import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "io.github.qiny.player"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    api(project(":qiny-core"))
    api(project(":qiny-codec"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(project(":qiny-native"))
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

afterEvaluate {
    extensions.configure<PublishingExtension>("publishing") {
        publications {
            register<MavenPublication>("release") {
                from(project.components["release"])
                groupId = "io.github.qiny"
                artifactId = "qiny-player"
                version = project.version.toString()
                pom {
                    name = "Qiny Player"
                    description = "Drop-in Android playback component (QinyPlayer) with native lossless decoders, AudioTrack output and audio focus for Qiny (轻音)."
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
