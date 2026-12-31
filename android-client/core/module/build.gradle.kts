import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Plain JVM module: the feature contract and its host, with no Android APIs and no sockets.
plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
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

dependencies {
    api(project(":core:protocol"))
    testImplementation(libs.junit)
}
