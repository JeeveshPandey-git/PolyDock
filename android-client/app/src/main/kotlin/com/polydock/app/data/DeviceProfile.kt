package com.polydock.app.data

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.polydock.app.AppVersion
import com.polydock.transport.PhoneInfo
import java.security.SecureRandom

/** How this phone introduces itself. The ID is random and made once per installation. */
object DeviceProfile {
    private const val KEY_ID = "device_id"

    fun load(context: Context): PhoneInfo {
        val preferences = context.getSharedPreferences("polydock", Context.MODE_PRIVATE)
        val id = preferences.getString(KEY_ID, null) ?: newId().also {
            preferences.edit().putString(KEY_ID, it).apply()
        }
        val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"

        return PhoneInfo(id, name.take(64), AppVersion.versionName, AppVersion.codename, AppVersion.protocolVersion)
    }

    private fun newId(): String =
        ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
}
