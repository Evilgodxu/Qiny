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
    testImplementation(libs.junit)
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            from(components["java"])
            groupId = "io.github.qiny"
            artifactId = "qiny-tag"
            version = project.version.toString()
            pom {
                name = "Qiny Tag"
                description = "Optional pure-JVM metadata read/write for FLAC, MP3/ID3v2, MP4/M4A, Ogg, APE, WAV and AIFF for Qiny (轻音)."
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