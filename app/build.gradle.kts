import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// 发布签名沿用根目录 local.properties 中的配置（该文件不入库，密码/keystore 不提交）：
// KEYSTORE_PATH / KEYSTORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD。
// 未配置 keystore 时 release 构建保持未签名（CI 可直接 assembleRelease）。
val localProperties = Properties()
val localPropertiesFile = rootProject.file("local.properties")
if (localPropertiesFile.exists()) {
    FileInputStream(localPropertiesFile).use { localProperties.load(it) }
}
val releaseKeystore = localProperties.getProperty("KEYSTORE_PATH")?.takeIf { it.isNotBlank() }?.let(::file)
    ?.takeIf { it.isFile }
    ?: rootProject.file("../YiChaoMusic/jh.keystore").takeIf { it.isFile }
val releaseKeystorePassword = localProperties.getProperty("KEYSTORE_PASSWORD", "")

android {
    namespace = "io.github.qiny.sample"
    compileSdk = libs.versions.compileSdk.get().toInt()
    compileSdkMinor = libs.versions.compileSdkMinor.get().toInt()

    defaultConfig {
        applicationId = "io.github.qiny.sample"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 2
        versionName = "0.0.2"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 演示版用发布构建打全 ABI：arm64-v8a / armeabi-v7a / x86 / x86_64
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        if (releaseKeystore != null && releaseKeystorePassword.isNotBlank()) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseKeystorePassword
                keyAlias = localProperties.getProperty("KEY_ALIAS", "jh")
                keyPassword = localProperties.getProperty("KEY_PASSWORD", releaseKeystorePassword)
                // 与忆潮一致：仅用 v2 签名，开 v3 会让部分签名器省略 v2
                enableV2Signing = true
                enableV3Signing = false
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(project(":qiny-player"))
    // 可选模块：演示这些能力全部按需引入，不引就不会进 APK
    implementation(project(":qiny-native"))
    implementation(project(":qiny-media"))
    implementation(project(":qiny-usb"))
    implementation(project(":qiny-analysis"))
    implementation(project(":qiny-tag"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
