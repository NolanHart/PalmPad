package com.palmpad.app.pairing

import android.content.Context
import java.util.UUID

/** 手机端配对凭证：持久 device_id + 已配对电脑（addr:port）。对应架构文档 PairingStore。 */
class PairingStore(context: Context) {
    private val prefs = context.getApplicationContext()
        .getSharedPreferences("palmpad_pairing", Context.MODE_PRIVATE)

    /** 首次生成并持久化，后续免输识别用。 */
    val deviceId: String by lazy {
        var id = prefs.getString(KEY_DEVICE_ID, null)
        if (id.isNullOrBlank()) {
            id = UUID.randomUUID().toString()
            prefs.edit().putString(KEY_DEVICE_ID, id).apply()
        }
        id
    }

    val deviceName: String = android.os.Build.MODEL

    private fun keyFor(addr: String, port: Int) = "${addr}:${port}"

    fun isPaired(addr: String, port: Int): Boolean =
        prefs.getBoolean(KEY_PREFIX + keyFor(addr, port), false)

    fun markPaired(addr: String, port: Int) {
        prefs.edit().putBoolean(KEY_PREFIX + keyFor(addr, port), true).apply()
    }

    fun unpaired(addr: String, port: Int) {
        prefs.edit().remove(KEY_PREFIX + keyFor(addr, port)).apply()
    }

    companion object {
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_PREFIX = "paired_"
    }
}
