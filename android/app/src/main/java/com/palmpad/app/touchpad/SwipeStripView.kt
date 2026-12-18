package com.palmpad.app.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * 右侧抖音上下滑控制区（宽度由宿主调节，最大可占屏幕一半）：
 * - 手指上滑 / 点顶部 ▲ → Scroll(lines = +1) = 下一个视频；
 * - 手指下滑 / 点底部 ▼ → Scroll(lines = -1) = 上一个视频；
 * - 拖动过程中每滑动 44dp 触发一次（带 220ms 冷却），避免误触连切多条。
 */
class SwipeStripView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** up=true 表示向上滑（下一个视频）；false 表示向下滑（上一个视频）。 */
    var onStep: ((up: Boolean) -> Unit)? = null

    /** 防误触锁：锁定后忽略触摸并隐藏箭头。 */
    var locked: Boolean = false
        set(value) {
            field = value
            if (value) {
                touching = false
                highlightUp = false
                highlightDown = false
            }
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val arrowZonePx = 64f * density
    private val swipeStepPx = 44f * density
    private val swipeMinPx = 20f * density
    private val cooldownMs = 220L

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowPath = Path()
    private val arrowNormal = Color.rgb(0xE8, 0xE8, 0xE8)
    private val arrowAccent = Color.rgb(0x8B, 0xC3, 0x4A)

    private var shaderWidth = -1
    private var touching = false
    private var touchDownY = 0f
    private var lastY = 0f
    private var dragAccum = 0f
    private var lastStepTime = 0L
    private var highlightUp = false
    private var highlightDown = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && (w != shaderWidth || bgPaint.shader == null)) {
            shaderWidth = w
            // 横向渐变：两侧深、中间略亮，与参考图中的竖条质感一致。
            bgPaint.shader = LinearGradient(
                0f, 0f, w.toFloat(), 0f,
                intArrayOf(0xFF232323.toInt(), 0xFF6C6C6C.toInt(), 0xFF575757.toInt(), 0xFF262626.toInt()),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
    }

    private fun emit(up: Boolean) {
        lastStepTime = System.currentTimeMillis()
        onStep?.invoke(up)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                touchDownY = event.y
                lastY = event.y
                dragAccum = 0f
                highlightUp = event.y <= arrowZonePx
                highlightDown = event.y >= height - arrowZonePx
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!touching) return true
                val y = event.y
                dragAccum += y - lastY
                lastY = y
                val now = System.currentTimeMillis()
                if (abs(dragAccum) >= swipeStepPx && now - lastStepTime >= cooldownMs) {
                    val up = dragAccum < 0f
                    emit(up)
                    dragAccum = 0f
                    highlightUp = up
                    highlightDown = !up
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!touching) return true
                val moved = abs(event.y - touchDownY)
                if (moved < swipeMinPx) {
                    // 轻触：顶部区域 = 上滑（下一个），底部区域 = 下滑（上一个）。
                    if (event.y <= arrowZonePx) emit(true)
                    else if (event.y >= height - arrowZonePx) emit(false)
                }
                touching = false
                highlightUp = false
                highlightDown = false
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                touching = false
                highlightUp = false
                highlightDown = false
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRoundRect(0f, 0f, w, h, 4f * density, 4f * density, bgPaint)
        if (locked) return

        val arrowHalf = 6.5f * density
        val arrowHeight = 4.5f * density
        val cx = w / 2f

        // 顶部 ▲
        arrowPaint.color = if (highlightUp) arrowAccent else arrowNormal
        val topCy = (34f * density).coerceAtMost(h * 0.25f)
        arrowPath.reset()
        arrowPath.moveTo(cx, topCy - arrowHeight)
        arrowPath.lineTo(cx + arrowHalf, topCy + arrowHeight)
        arrowPath.lineTo(cx - arrowHalf, topCy + arrowHeight)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowPaint)

        // 底部 ▼
        arrowPaint.color = if (highlightDown) arrowAccent else arrowNormal
        val bottomCy = h - (34f * density).coerceAtMost(h * 0.25f)
        arrowPath.reset()
        arrowPath.moveTo(cx, bottomCy + arrowHeight)
        arrowPath.lineTo(cx + arrowHalf, bottomCy - arrowHeight)
        arrowPath.lineTo(cx - arrowHalf, bottomCy - arrowHeight)
        arrowPath.close()
        canvas.drawPath(arrowPath, arrowPaint)
    }
}
