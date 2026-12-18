package com.palmpad.app.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.palmpad.app.ui.Palette
import kotlin.math.abs

/**
 * 抖音模式主手势区：识别上下短滑，一次短滑只发一步滚动（不做连续/惯性滚动）。
 * - 位移 > 60dp 且时长 < 400ms 判为一次切视频；
 * - 横向位移占比过大则忽略，避免误触；
 * - 手指上滑 → 下一个视频（Scroll lines=+1）；手指下滑 → 上一个视频（lines=-1）。
 */
class SwipeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** up=true 表示向上滑（下一个视频）；false 表示向下滑（上一个视频）。 */
    var onSwipe: ((up: Boolean) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val thresholdPx = 60f * density
    private val maxDurationMs = 400L

    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L

    private var flashUpUntil = 0L
    private var flashDownUntil = 0L

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.touchpadBg }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x50, 0x50, 0x50)
        textAlign = Paint.Align.CENTER
        textSize = 14f * density
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arrowPath = Path()
    private val normalArrow = Color.rgb(0x5A, 0x5A, 0x5A)
    private val accent = Palette.accent

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                downX = event.x
                downY = event.y
                downTime = System.currentTimeMillis()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (tracking) {
                    tracking = false
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val elapsed = System.currentTimeMillis() - downTime
                    if (elapsed < maxDurationMs && abs(dy) > thresholdPx && abs(dy) > abs(dx) * 1.2f) {
                        val up = dy < 0
                        val now = System.currentTimeMillis()
                        if (up) flashUpUntil = now + 180 else flashDownUntil = now + 180
                        onSwipe?.invoke(up)
                        invalidate()
                        postDelayed({ invalidate() }, 200)
                    }
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                tracking = false
                return true
            }
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val cx = width / 2f
        val cy = height / 2f
        val now = System.currentTimeMillis()
        val upActive = now < flashUpUntil
        val downActive = now < flashDownUntil

        val spacing = (110f * density).coerceAtMost(height * 0.28f)
        val arrowHalfW = 22f * density
        val arrowH = 26f * density

        // 顶部向上箭头（下一个视频）
        arrowPaint.color = if (upActive) accent else normalArrow
        arrowPath.reset()
        arrowPath.moveTo(cx - arrowHalfW, cy - spacing + arrowH)
        arrowPath.lineTo(cx, cy - spacing)
        arrowPath.lineTo(cx + arrowHalfW, cy - spacing + arrowH)
        canvas.drawPath(arrowPath, arrowPaint)

        // 底部向下箭头（上一个视频）
        arrowPaint.color = if (downActive) accent else normalArrow
        arrowPath.reset()
        arrowPath.moveTo(cx - arrowHalfW, cy + spacing - arrowH)
        arrowPath.lineTo(cx, cy + spacing)
        arrowPath.lineTo(cx + arrowHalfW, cy + spacing - arrowH)
        canvas.drawPath(arrowPath, arrowPaint)

        canvas.drawText("上滑 下一个视频", cx, cy - spacing + arrowH + 34f * density, hintPaint)
        canvas.drawText("下滑 上一个视频", cx, cy + spacing - arrowH - 20f * density, hintPaint)
        canvas.drawText("手机音量键调节电脑音量", cx, cy + 8f * density, hintPaint)
    }
}
