package com.palmpad.app.ui

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

/** 盲操触觉反馈：不同动作使用可区分的震动节奏。 */
object Haptics {
    private fun vibrator(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    private fun play(ctx: Context, timings: LongArray) {
        val v = vibrator(ctx) ?: return
        try {
            v.vibrate(VibrationEffect.createWaveform(timings, -1))
        } catch (_: Exception) {
        }
    }

    /** 两短震：已点赞。 */
    fun doubleShort(ctx: Context) = play(ctx, longArrayOf(0, 28, 70, 28))

    /** 一长震：已取消点赞。 */
    fun longPulse(ctx: Context) = play(ctx, longArrayOf(0, 220))

    /** 解锁触控板提醒：轻-短-长，与点赞反馈区分。 */
    fun unlock(ctx: Context) = play(ctx, longArrayOf(0, 45, 55, 140))

    /** 重新上锁提醒：一记中等短震。 */
    fun lock(ctx: Context) = play(ctx, longArrayOf(0, 80))

    /** 推荐给朋友成功：一记中等震动。 */
    fun recommend(ctx: Context) = play(ctx, longArrayOf(0, 120))

    /** 取消推荐成功：两记中短震。 */
    fun unrecommend(ctx: Context) = play(ctx, longArrayOf(0, 80, 70, 80))

    /** 轻触一下：双指滑动网页动作（评论/分享/不感兴趣/作者主页）的反馈。 */
    fun tick(ctx: Context) = play(ctx, longArrayOf(0, 18))
}
