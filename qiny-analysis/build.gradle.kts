import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("java-library")
    alias(libs.plugins.kotlin.jvm)
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
    withSourcesJar()
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        allWarningsAsErrors.set(true)
    }
}

dependencies {
    api(project(":qiny-core"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            from(components["java"])
            groupId = "io.github.qiny"
            artifactId = "qiny-analysis"
            version = project.version.toString()
            pom {
                name = "Qiny Analysis"
                description = "Optional pure-JVM audio analysis: BS.1770 loudness / ReplayGain, spectrum and spectrogram for Qiny (轻音)."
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