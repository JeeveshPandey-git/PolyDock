import com.google.protobuf.gradle.proto
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Plain JVM module: no Android APIs, so its tests run without an emulator or the Android SDK.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.protobuf)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// The schema is shared with the Windows server.
sourceSets {
    main {
        proto {
            srcDir(rootProject.layout.projectDirectory.dir("../protocol/proto"))
        }
    }
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}"
    }
    generateProtoTasks {
        all().configureEach {
            builtins {
                maybeCreate("java").option("lite")
            }
        }
    }
}

dependencies {
    api(libs.protobuf.javalite)
    testImplementation(libs.junit)
}

tasks.test {
    val vectors = rootProject.layout.projectDirectory.dir("../protocol/testvectors")
    inputs.dir(vectors).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("polydock.testvectors", vectors.asFile.absolutePath)
}
