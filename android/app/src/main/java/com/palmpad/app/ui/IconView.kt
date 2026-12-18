package com.palmpad.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View

enum class IconType {
    MENU, WIFI, MONITOR, BACK, REFRESH, PLUS, TOUCHPAD, GLOBE, KEYBOARD, CTRL, ARROW_RIGHT, LOCK, BLUETOOTH,
}

/**
 * 轻量矢量图标：全部用 Canvas 绘制，避免引入额外图标资源，保证离线可用与风格统一。
 * 图标在自身视图内居中绘制，视图可放大作为触控热区。
 */
class IconView(
    context: Context,
    private val type: IconType,
    color: Int = Palette.textPrimary,
    sizeDp: Int = 44,
    private val iconDp: Int = 22,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val desiredPx = (sizeDp * density).toInt()
    private val strokeWidth = 1.7f * density

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = this@IconView.strokeWidth
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val path = Path()
    private val rect = RectF()

    /** 动态切换图标颜色（例如工具栏激活态高亮）。 */
    fun setIconColor(newColor: Int) {
        strokePaint.color = newColor
        fillPaint.color = newColor
        textPaint.color = newColor
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(
            resolveSize(desiredPx, widthMeasureSpec),
            resolveSize(desiredPx, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val half = iconDp * density / 2f
        val cx = width / 2f
        val cy = height / 2f
        val l = cx - half
        val t = cy - half
        val r = cx + half
        val b = cy + half
        val w = r - l
        val h = b - t
        val sp = strokePaint.also { it.strokeWidth = strokeWidth }

        when (type) {
            IconType.MENU -> {
                for (f in floatArrayOf(0.24f, 0.5f, 0.76f)) {
                    val y = t + h * f
                    canvas.drawLine(l + w * 0.1f, y, r - w * 0.1f, y, sp)
                }
            }

            IconType.PLUS -> {
                val arm = 0.3f * w
                canvas.drawLine(cx - arm, cy, cx + arm, cy, strokePaint.also { it.strokeWidth = 2.2f * density })
                canvas.drawLine(cx, cy - arm, cx, cy + arm, strokePaint.also { it.strokeWidth = 2.2f * density })
            }

            IconType.BACK -> {
                path.reset()
                path.moveTo(cx + w * 0.14f, t + h * 0.14f)
                path.lineTo(cx - w * 0.2f, cy)
                path.lineTo(cx + w * 0.14f, b - h * 0.14f)
                canvas.drawPath(path, strokePaint.also { it.strokeWidth = 2f * density })
            }

            IconType.WIFI -> {
                val baseY = t + h * 0.8f
                val radii = floatArrayOf(0.62f * h, 0.4f * h)
                for (radius in radii) {
                    rect.set(cx - radius, baseY - radius, cx + radius, baseY + radius)
                    canvas.drawArc(rect, 215f, 110f, false, strokePaint.also { it.strokeWidth = 1.9f * density })
                }
                canvas.drawCircle(cx, baseY, 0.075f * h, fillPaint)
            }

            IconType.MONITOR -> {
                rect.set(l + w * 0.06f, t + h * 0.14f, r - w * 0.06f, t + h * 0.72f)
                canvas.drawRoundRect(rect, w * 0.08f, w * 0.08f, strokePaint)
                canvas.drawLine(cx, t + h * 0.72f, cx, t + h * 0.87f, strokePaint)
                canvas.drawLine(cx - w * 0.2f, t + h * 0.88f, cx + w * 0.2f, t + h * 0.88f, strokePaint)
            }

            IconType.REFRESH -> {
                val radius = 0.4f * w
                rect.set(cx - radius, cy - radius, cx + radius, cy + radius)
                canvas.drawArc(rect, -55f, 285f, false, strokePaint)
                // 箭头：位于圆弧终点，沿切线方向绘制小三角。
                val endRad = Math.toRadians((-55f + 285f).toDouble())
                val px = cx + radius * Math.cos(endRad).toFloat()
                val py = cy + radius * Math.sin(endRad).toFloat()
                val tx = -Math.sin(endRad).toFloat()
                val ty = Math.cos(endRad).toFloat()
                val nx = -ty
                val ny = tx
                path.reset()
                path.moveTo(px + tx * 0.13f * w, py + ty * 0.13f * w)
                path.lineTo(px + nx * 0.13f * w - tx * 0.04f * w, py + ny * 0.13f * w - ty * 0.04f * w)
                path.lineTo(px - nx * 0.13f * w - tx * 0.04f * w, py - ny * 0.13f * w - ty * 0.04f * w)
                path.close()
                canvas.drawPath(path, fillPaint)
            }

            IconType.TOUCHPAD -> {
                rect.set(l + w * 0.08f, t + h * 0.16f, r - w * 0.08f, b - h * 0.16f)
                canvas.drawRoundRect(rect, w * 0.14f, w * 0.14f, strokePaint)
                canvas.drawCircle(cx, cy, w * 0.085f, strokePaint)
            }

            IconType.GLOBE -> {
                canvas.drawCircle(cx, cy, 0.42f * w, strokePaint)
                rect.set(cx - 0.2f * w, cy - 0.42f * h, cx + 0.2f * w, cy + 0.42f * h)
                canvas.drawOval(rect, strokePaint)
                canvas.drawLine(l + w * 0.08f, cy, r - w * 0.08f, cy, strokePaint)
                canvas.drawArc(
                    RectF(l + w * 0.08f, cy - 0.42f * h, r - w * 0.08f, cy + 0.42f * h),
                    205f, 130f, false, strokePaint.also { it.strokeWidth = 1.3f * density },
                )
            }

            IconType.KEYBOARD -> {
                rect.set(l + w * 0.06f, t + h * 0.26f, r - w * 0.06f, b - h * 0.26f)
                canvas.drawRoundRect(rect, w * 0.1f, w * 0.1f, strokePaint)
                for (f in floatArrayOf(0.26f, 0.42f, 0.58f, 0.74f)) {
                    canvas.drawCircle(l + w * f, t + h * 0.43f, w * 0.035f, fillPaint)
                }
                val spaceY = t + h * 0.62f
                canvas.drawLine(l + w * 0.3f, spaceY, r - w * 0.3f, spaceY, strokePaint)
            }

            IconType.CTRL -> {
                textPaint.textSize = h * 0.62f
                val baseline = cy - (textPaint.descent() + textPaint.ascent()) / 2f
                canvas.drawText("Ctrl", cx, baseline, textPaint)
            }

            IconType.ARROW_RIGHT -> {
                path.reset()
                path.moveTo(cx - w * 0.16f, t + h * 0.22f)
                path.lineTo(cx - w * 0.16f, b - h * 0.22f)
                path.lineTo(cx + w * 0.24f, cy)
                path.close()
                canvas.drawPath(path, fillPaint)
            }

            IconType.LOCK -> {
                // 锁梁（半圆 + 两侧竖线）与锁体
                rect.set(cx - w * 0.17f, t + h * 0.14f, cx + w * 0.17f, t + h * 0.5f)
                canvas.drawArc(rect, 180f, 180f, false, strokePaint)
                canvas.drawLine(cx - w * 0.17f, t + h * 0.32f, cx - w * 0.17f, t + h * 0.46f, strokePaint)
                canvas.drawLine(cx + w * 0.17f, t + h * 0.32f, cx + w * 0.17f, t + h * 0.46f, strokePaint)
                rect.set(l + w * 0.2f, t + h * 0.44f, r - w * 0.2f, b - h * 0.12f)
                canvas.drawRoundRect(rect, w * 0.08f, w * 0.08f, strokePaint)
                canvas.drawCircle(cx, t + h * 0.68f, w * 0.045f, fillPaint)
            }

            IconType.BLUETOOTH -> {
                path.reset()
                path.moveTo(cx, t + h * 0.08f)
                path.lineTo(cx, b - h * 0.08f)
                path.moveTo(cx, t + h * 0.08f)
                path.lineTo(cx + w * 0.26f, t + h * 0.32f)
                path.lineTo(cx - w * 0.26f, b - h * 0.32f)
                path.moveTo(cx, b - h * 0.08f)
                path.lineTo(cx + w * 0.26f, b - h * 0.32f)
                path.lineTo(cx - w * 0.26f, t + h * 0.32f)
                canvas.drawPath(path, strokePaint)
            }
        }
    }
}
