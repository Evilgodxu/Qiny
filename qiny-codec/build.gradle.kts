import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "io.github.qiny.codec"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "4.4.5"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        disable += "ChromeOsAbiSupport"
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

tasks.withType<Test>().configureEach {
    systemProperty("qiny.rootDir", rootDir.absolutePath)
}

dependencies {
    api(project(":qiny-core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

afterEvaluate {
    extensions.configure<PublishingExtension>("publishing") {
        publications {
            register<MavenPublication>("release") {
                from(project.components["release"])
                groupId = "io.github.qiny"
                artifactId = "qiny-codec"
                version = project.version.toString()
                pom {
                    name = "Qiny Codec"
                    description = "Self-contained lossless audio decoders (FLAC/ALAC/APE/PCM/AIFF-C), resampler and demuxers of Qiny (轻音)."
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
                            name = "AGPL-3.0"
                            url = "https://www.gnu.org/licenses/agpl-3.0.txt"
                        }
                    }
                }
            }
        }
    }
}
