package com.palmpad.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable

/** 深色界面配色：夜间使用不刺眼，强调色取截图中的青柠绿。 */
object Palette {
    val bg = Color.rgb(0x1A, 0x1A, 0x1A)
    val bar = Color.rgb(0x1E, 0x1E, 0x1E)
    val surface = Color.rgb(0x2A, 0x2A, 0x2A)
    val divider = Color.rgb(0x2C, 0x2C, 0x2C)
    val textPrimary = Color.rgb(0xE8, 0xE8, 0xE8)
    val textSecondary = Color.rgb(0x9A, 0x9A, 0x9A)
    val textDim = Color.rgb(0x5E, 0x5E, 0x5E)
    val accent = Color.rgb(0x8B, 0xC3, 0x4A)
    val touchpadBg = Color.rgb(0x12, 0x12, 0x12)
}

fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
fun Context.dpf(value: Float): Float = value * resources.displayMetrics.density

/** 圆角纯色背景。 */
fun roundedBg(color: Int, radiusPx: Float): GradientDrawable =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = radiusPx
    }

/** 圆角 + 按压水波纹背景（按钮）。 */
fun roundedRipple(normal: Int, rippleColor: Int, radiusPx: Float): RippleDrawable =
    RippleDrawable(
        ColorStateList.valueOf(rippleColor),
        GradientDrawable().apply {
            setColor(normal)
            cornerRadius = radiusPx
        },
        null,
    )

/** 矩形按压水波纹（列表行/工具栏项）。 */
fun rectRipple(rippleColor: Int): RippleDrawable =
    RippleDrawable(ColorStateList.valueOf(rippleColor), null, null)
