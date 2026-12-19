package com.example.callcounter.util

import android.content.Context
import android.provider.Settings
import com.example.callcounter.domain.DeviceIdentityPolicy
import java.util.UUID

/** 统一设备标识：优先系统 ANDROID_ID，异常值回退为本地持久化随机 UUID。 */
object DeviceIdentity {

    private const val PREFS_NAME = "call_counter_prefs"
    private const val KEY_FALLBACK_DEVICE_ID = "fallback_device_id"

    fun resolve(context: Context): String {
        val appContext = context.applicationContext
        val androidId = runCatching {
            Settings.Secure.getString(appContext.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        if (DeviceIdentityPolicy.isUsable(androidId)) return androidId!!.trim()

        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_FALLBACK_DEVICE_ID, null)
        if (DeviceIdentityPolicy.isUsable(existing)) return existing!!.trim()

        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_FALLBACK_DEVICE_ID, generated).apply()
        return generated
    }
}
