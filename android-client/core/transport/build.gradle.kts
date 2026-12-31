import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Plain JVM module: TLS, datagrams, pairing and authentication with no Android APIs,
// so all of it is tested on the PC. Discovery and the Keystore live in :app.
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
    api(project(":core:protocol"))
    implementation(libs.bouncycastle)
    testImplementation(libs.junit)
}
