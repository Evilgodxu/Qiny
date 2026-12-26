import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

// 纯 Kotlin 容器解复用与 PCM 工具模块：不再包含任何原生库或自研解码核。
// 要自研无损解码请额外引入可选模块 :qiny-native，并把 LosslessDecoderFactory 作为插件传入。
android {
    namespace = "io.github.qiny.codec"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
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
                    description = "Demuxers (FLAC/MP3/MP4/Ogg/WAV/AIFF/APE/MKV/ADTS/AMR), PCM utilities and pure-Kotlin fallback decoders of Qiny (轻音)."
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