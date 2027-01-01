import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The Input module's logic: plain JVM, so it is tested without an emulator. Its screens are in :app.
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
    api(project(":core:module"))
    testImplementation(libs.junit)
}
