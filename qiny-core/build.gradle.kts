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

tasks.withType<Test>().configureEach {
    systemProperty("qiny.rootDir", rootDir.absolutePath)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

publishing {
    publications {
        register<MavenPublication>("maven") {
            from(components["java"])
            groupId = "io.github.qiny"
            artifactId = "qiny-core"
            version = project.version.toString()
            pom {
                name = "Qiny Core"
                description = "Pure Kotlin audio playback engine, timeline and codec/container SPI of Qiny (轻音)."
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
