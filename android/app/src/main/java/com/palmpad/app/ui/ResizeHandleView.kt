package com.palmpad.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

/** 触控区与抖音滑动区之间的分隔条：拖拽可调节滑动区宽度，带居中小把手提示可拖动。 */
class ResizeHandleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var onDragStart: (() -> Unit)? = null

    /** 每次移动的水平增量（向右为正）。 */
    var onDrag: ((deltaX: Float) -> Unit)? = null
    var onDragEnd: (() -> Unit)? = null

    /** 防误触锁：锁定后不可拖动调宽。 */
    var locked: Boolean = false
        set(value) {
            field = value
            if (value) dragging = false
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private var dragging = false
    private var lastRawX = 0f

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x32, 0x32, 0x32)
        strokeWidth = 1f * density
    }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x58, 0x58, 0x58)
        style = Paint.Style.FILL
    }
    private val gripActivePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Palette.accent
        style = Paint.Style.FILL
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = true
                lastRawX = event.rawX
                onDragStart?.invoke()
                parent?.requestDisallowInterceptTouchEvent(true)
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) {
                    val dx = event.rawX - lastRawX
                    lastRawX = event.rawX
                    if (dx != 0f) onDrag?.invoke(dx)
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    onDragEnd?.invoke()
                    invalidate()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        canvas.drawLine(cx, 0f, cx, height.toFloat(), linePaint)

        // 居中的竖向小把手，提示此处可拖动调宽。
        val gripW = 4f * density
        val gripH = 44f * density
        val cy = height / 2f
        val paint = if (dragging) gripActivePaint else gripPaint
        canvas.drawRoundRect(
            cx - gripW / 2f, cy - gripH / 2f, cx + gripW / 2f, cy + gripH / 2f,
            gripW / 2f, gripW / 2f, paint,
        )
    }
}
