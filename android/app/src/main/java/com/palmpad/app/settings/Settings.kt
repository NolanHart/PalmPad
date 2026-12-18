package com.palmpad.app.settings

import android.content.Context

/** 本地偏好：指针灵敏度、右侧抖音滑动区宽度。对应架构文档 Settings 模块（SharedPreferences）。 */
class Settings(context: Context) {
    private val prefs = context.getApplicationContext()
        .getSharedPreferences("palmpad_settings", Context.MODE_PRIVATE)

    /**
     * 指针灵敏度倍率，范围 [0.25, 2.0]，默认 0.7（真机反馈偏高）。
     * 以整数百分比存储（25..200）避免浮点精度问题。
     */
    var sensitivityPercent: Int
        get() = prefs.getInt(KEY_SENSITIVITY, DEFAULT_SENSITIVITY)
        set(value) = prefs.edit().putInt(KEY_SENSITIVITY, value.coerceIn(25, 200)).apply()

    val sensitivity: Float get() = sensitivityPercent / 100f

    /**
     * 右侧抖音上下滑控制区占屏幕宽度的百分比，范围 [12, 50]，默认 18。
     * 用户可拖拽分隔条手动调节，最大半屏。
     */
    var swipePanelPercent: Int
        get() = prefs.getInt(KEY_SWIPE_PANEL, DEFAULT_SWIPE_PANEL)
        set(value) = prefs.edit().putInt(KEY_SWIPE_PANEL, value.coerceIn(12, 50)).apply()

    companion object {
        private const val KEY_SENSITIVITY = "sensitivity_percent"
        private const val DEFAULT_SENSITIVITY = 70
        private const val KEY_SWIPE_PANEL = "swipe_panel_percent"
        private const val DEFAULT_SWIPE_PANEL = 18
        const val MIN_SWIPE_PANEL = 12
        const val MAX_SWIPE_PANEL = 50
    }
}
