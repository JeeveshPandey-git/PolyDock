import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
}

// /version.json is the only place release metadata is edited.
val versionFile = rootProject.layout.projectDirectory.file("../version.json")
val versionText = providers.fileContents(versionFile).asText.orNull
    ?: throw GradleException("Cannot read ${versionFile.asFile}")
val versionJson = JsonSlurper().parseText(versionText) as Map<*, *>

fun invalid(key: String): Nothing =
    throw GradleException("Missing or malformed '$key' in ${versionFile.asFile}")

fun versionString(key: String, pattern: String): String =
    (versionJson[key] as? String)?.takeIf { Regex(pattern).matches(it) } ?: invalid(key)

fun versionNumber(key: String, range: IntRange): Int =
    (versionJson[key] as? Int)?.takeIf { it in range } ?: invalid(key)

val releaseName = versionString("versionName", """\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?""")
val releaseCode = versionNumber("versionCode", 1..2_100_000_000)
val releaseCodename = versionString("codename", """[A-Za-z0-9 -]+""")
val releaseProtocol = versionNumber("protocolVersion", 1..255)

android {
    namespace = "com.polydock.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.polydock.app"
        minSdk = 29
        targetSdk = 37
        versionCode = releaseCode
        versionName = releaseName
        buildConfigField("String", "CODENAME", "\"$releaseCodename\"")
        buildConfigField("int", "PROTOCOL_VERSION", "$releaseProtocol")
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            // BouncyCastle is a multi-release jar; Android has no use for its OSGi manifest.
            excludes += "META-INF/versions/9/OSGI-INF/MANIFEST.MF"
        }
    }

    testOptions {
        unitTests.all {
            it.inputs.file(versionFile)
            it.systemProperty("polydock.versionJson", versionFile.asFile.absolutePath)
        }
    }
}

dependencies {
    implementation(project(":core:module"))
    implementation(project(":core:protocol"))
    implementation(project(":core:transport"))
    implementation(project(":feature:gamepad"))
    implementation(project(":feature:input"))
    implementation(project(":feature:sync"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    testImplementation(libs.junit)
}
