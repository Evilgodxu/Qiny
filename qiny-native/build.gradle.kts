import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.library)
    `maven-publish`
}

android {
    namespace = "io.github.qiny.nativecodec"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            // ABI 跟随宿主配置：默认构建 4 个主流 ABI 并打入 AAR，宿主 App 可用自己的 ndk.abiFilters /
            // splits.abi 决定最终打进 APK 的 ABI；也可在宿主根 gradle.properties 或命令行用
            // -Pqiny.abis=arm64-v8a,x86_64 直接裁剪本库的构建产物。
            abiFilters += qinyAbis()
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

dependencies {
    api(project(":qiny-core"))
    api(project(":qiny-codec"))
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
}

afterEvaluate {
    extensions.configure<PublishingExtension>("publishing") {
        publications {
            register<MavenPublication>("release") {
                from(project.components["release"])
                groupId = "io.github.qiny"
                artifactId = "qiny-native"
                version = project.version.toString()
                pom {
                    name = "Qiny Native"
                    description = "Optional self-developed native lossless decoders (FLAC/ALAC/APE/PCM/AIFF-C) and resampler plugin for Qiny (轻音)."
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
/** 读取宿主传入的 ABI 列表（qiny.abis，逗号分隔），未指定时默认全部 4 个主流 ABI */
fun qinyAbis(): List<String> =
    (providers.gradleProperty("qiny.abis").orNull ?: "armeabi-v7a,arm64-v8a,x86,x86_64")
        .split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
