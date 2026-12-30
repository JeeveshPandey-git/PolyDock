package com.polydock.app

/** Release metadata, generated from /version.json at build time. */
object AppVersion {
    val versionName: String = BuildConfig.VERSION_NAME
    val codename: String = BuildConfig.CODENAME
    val protocolVersion: Int = BuildConfig.PROTOCOL_VERSION
    val displayString = "PolyDock v$versionName (\"$codename\")"
}
