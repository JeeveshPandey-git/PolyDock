package com.polydock.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class VersionWiringTest {
    private val json = File(checkNotNull(System.getProperty("polydock.versionJson"))).readText()

    private fun field(name: String): String =
        checkNotNull(Regex("\"$name\"\\s*:\\s*\"?([^\",}\\r\\n]+)\"?").find(json)) { "Missing $name" }
            .groupValues[1].trim()

    @Test
    fun buildConfigIsGeneratedFromVersionJson() {
        assertEquals(field("versionName"), BuildConfig.VERSION_NAME)
        assertEquals(field("versionCode").toInt(), BuildConfig.VERSION_CODE)
        assertEquals(field("codename"), BuildConfig.CODENAME)
        assertEquals(field("protocolVersion").toInt(), BuildConfig.PROTOCOL_VERSION)
        assertEquals("PolyDock v${BuildConfig.VERSION_NAME} (\"${BuildConfig.CODENAME}\")", AppVersion.displayString)
    }
}
