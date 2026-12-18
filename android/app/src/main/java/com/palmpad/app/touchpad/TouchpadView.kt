package com.palmpad.app.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.palmpad.app.protocol.Click
import com.palmpad.app.protocol.Message
import com.palmpad.app.protocol.Move
import com.palmpad.app.protocol.Scroll
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 通用触控板：采集单指相对移动、点击、长按右键与双指滚动。对应架构文档 3.1/3.2。
 * - 单指移动：按相邻事件像素位移发 Move(dx,dy)，右正下正；
 * - 轻触：位移 < 8dp 且时长 < 400ms → Click(left,tap)；
 * - 长按：位移 <= 8dp 且按下满 400ms → Click(right,tap)，抬起不再触发左键；
 * - 双指滚动：跟踪两根手指的平均纵向位移，每累计 20dp 发 Scroll(lines)，手指下滑为正（向下滚）；
 * - 滚动结束后剩余单指在全部抬起前忽略，避免松手瞬间指针跳变。
 */
class TouchpadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** 输入意图回调，由宿主通过 InputClient 发送。 */
    var onInput: ((Message) -> Unit)? = null

    /** 双指长按约 600ms（期间不明显移动）回调：用于抖音模式重新锁定内嵌触控板。 */
    var onTwoFingerLongPress: (() -> Unit)? = null

    /** 画面中央提示文字，宿主可按场景替换。 */
    var hintText: String = "单指移动 · 轻触左键 · 长按右键 · 双指滚动"

    /** 防误触锁：锁定后忽略所有触摸，并在画面上提示解锁方式。 */
    var locked: Boolean = false
        set(value) {
            field = value
            if (value) {
                cancelLongPressTimer()
                cancelTwoFingerLongPress()
                mode = Mode.IDLE
                activePointerId = -1
            }
            invalidate()
        }

    /** 指针灵敏度倍率（本地换算），范围 [0.25, 2.0]。 */
    var sensitivity: Float = 1f
        set(value) { field = value.coerceIn(0.25f, 2f); resetResidual() }

    // 灵敏度换算的亚像素残差：避免乘系数后取整导致小位移被吞掉。
    private var residualX = 0f
    private var residualY = 0f

    private fun resetResidual() { residualX = 0f; residualY = 0f }

    private enum class Mode { IDLE, ONE_FINGER, SCROLL, IGNORE }

    private val density = resources.displayMetrics.density
    private val clickSlopPx = 8f * density
    private val longPressMs = 400L

    /** 双指每滚动一行需要的手指平均位移。 */
    private val scrollStepPx = 20f * density

    private var mode = Mode.IDLE
    private var activePointerId = -1
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var movedBeyondSlop = false
    private var longPressFired = false

    // 双指滚动：跟踪两根手指的 pointerId 与平均 Y，残差累积换算行数。
    private var scrollPointerId0 = -1
    private var scrollPointerId1 = -1
    private var scrollLastY = 0f
    private var scrollResidualY = 0f

    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        if (mode == Mode.ONE_FINGER && !movedBeyondSlop) {
            longPressFired = true
            resetResidual()
            onInput?.invoke(Click("right", "tap"))
        }
    }

    private fun cancelLongPressTimer() {
        handler.removeCallbacks(longPressRunnable)
    }

    // 双指长按：用于抖音模式内嵌触控板的「重新锁定」手势。
    private val twoFingerLongPressMs = 600L
    private val twoFingerSlopPx = 30f * density
    private var twoFingerDown = false
    private var twoFingerStartX = 0f
    private var twoFingerStartY = 0f
    private val twoFingerRunnable = Runnable {
        if (twoFingerDown) {
            twoFingerDown = false
            mode = Mode.IGNORE
            onTwoFingerLongPress?.invoke()
        }
    }

    private fun cancelTwoFingerLongPress() {
        handler.removeCallbacks(twoFingerRunnable)
        twoFingerDown = false
    }

    private fun startTwoFingerLongPress(event: MotionEvent) {
        cancelTwoFingerLongPress()
        twoFingerDown = true
        twoFingerStartX = (event.getX(0) + event.getX(1)) / 2f
        twoFingerStartY = (event.getY(0) + event.getY(1)) / 2f
        handler.postDelayed(twoFingerRunnable, twoFingerLongPressMs)
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x12, 0x12, 0x12) }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x4E, 0x4E, 0x4E)
        textAlign = Paint.Align.CENTER
        textSize = 13f * density
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        canvas.drawText(
            if (locked) "触控已锁定 · 点顶部锁图标解锁" else hintText,
            width / 2f, height / 2f, hintPaint,
        )
    }

    /** 进入双指滚动：取前两根手指作为跟踪对象，取消尚未触发的点击/长按。 */
    private fun enterScroll(event: MotionEvent) {
        mode = Mode.SCROLL
        cancelLongPressTimer()
        longPressFired = false
        scrollPointerId0 = event.getPointerId(0)
        scrollPointerId1 = event.getPointerId(1)
        scrollLastY = (event.getY(0) + event.getY(1)) / 2f
        scrollResidualY = 0f
        resetResidual()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (locked) return true
        return when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mode = Mode.ONE_FINGER
                activePointerId = event.getPointerId(0)
                lastX = event.getX(0)
                lastY = event.getY(0)
                downX = lastX
                downY = lastY
                downTime = System.currentTimeMillis()
                movedBeyondSlop = false
                longPressFired = false
                resetResidual()
                cancelLongPressTimer()
                cancelTwoFingerLongPress()
                handler.postDelayed(longPressRunnable, longPressMs)
                parent?.requestDisallowInterceptTouchEvent(true)
                true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 第二指按下：转入双指滚动；两指保持不动 600ms 触发「重新锁定」。
                if (mode == Mode.ONE_FINGER && event.pointerCount >= 2) {
                    enterScroll(event)
                }
                if (event.pointerCount == 2) {
                    startTwoFingerLongPress(event)
                } else {
                    cancelTwoFingerLongPress()
                }
                true
            }

            MotionEvent.ACTION_MOVE -> {
                if (twoFingerDown) {
                    if (event.pointerCount != 2) {
                        cancelTwoFingerLongPress()
                    } else {
                        val avgX = (event.getX(0) + event.getX(1)) / 2f
                        val avgY = (event.getY(0) + event.getY(1)) / 2f
                        if (hypot(avgX - twoFingerStartX, avgY - twoFingerStartY) > twoFingerSlopPx) {
                            cancelTwoFingerLongPress()
                        }
                    }
                }
                when (mode) {
                    Mode.ONE_FINGER -> {
                        // 兜底：多指同时移动但漏了 POINTER_DOWN 时转为滚动。
                        if (event.pointerCount >= 2) {
                            enterScroll(event)
                            return true
                        }
                        val index = event.findPointerIndex(activePointerId)
                        if (index < 0) return true

                        val x = event.getX(index)
                        val y = event.getY(index)
                        if (longPressFired) {
                            // 已触发右键，按住期间不再移动指针。
                            lastX = x
                            lastY = y
                            return true
                        }

                        // 先乘灵敏度，再用亚像素残差累积后取整，低倍率下仍能跟手。
                        val rawDx = (x - lastX) * sensitivity
                        val rawDy = (y - lastY) * sensitivity
                        lastX = x
                        lastY = y
                        val dxF = rawDx + residualX
                        val dyF = rawDy + residualY
                        val dx = dxF.toInt()
                        val dy = dyF.toInt()
                        residualX = dxF - dx
                        residualY = dyF - dy

                        if (hypot(x - downX, y - downY) > clickSlopPx) {
                            if (!movedBeyondSlop) {
                                movedBeyondSlop = true
                                cancelLongPressTimer()
                            }
                        }
                        if (dx != 0 || dy != 0) onInput?.invoke(Move(dx, dy))
                        true
                    }

                    Mode.SCROLL -> {
                        val i0 = event.findPointerIndex(scrollPointerId0)
                        val i1 = event.findPointerIndex(scrollPointerId1)
                        if (i0 < 0 || i1 < 0) return true
                        val avgY = (event.getY(i0) + event.getY(i1)) / 2f
                        val dy = avgY - scrollLastY
                        scrollLastY = avgY
                        scrollResidualY += dy
                        if (abs(scrollResidualY) >= scrollStepPx) {
                            // 自然滚动（页面跟随手指）：手指下滑（dy>0）→ 内容下移 → lines 为负（向上滚）；
                            // 手指上滑（dy<0）→ lines 为正（向下滚）。
                            val lines = (-scrollResidualY / scrollStepPx).toInt()
                            if (lines != 0) {
                                scrollResidualY += lines * scrollStepPx
                                onInput?.invoke(Scroll(lines))
                            }
                        }
                        true
                    }

                    Mode.IGNORE -> true
                    Mode.IDLE -> true
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                cancelTwoFingerLongPress()
                if (mode == Mode.SCROLL) {
                    // 一根手指抬起：停止滚动，剩余手指在全部抬起前忽略。
                    mode = Mode.IGNORE
                } else if (mode == Mode.ONE_FINGER) {
                    // 主指针抬起而仍有其他指：切换到剩余指针继续，避免坐标跳变。
                    val upIndex = event.actionIndex
                    val upId = event.getPointerId(upIndex)
                    if (upId == activePointerId) {
                        val newIndex = if (upIndex == 0) 1 else 0
                        if (event.pointerCount > newIndex) {
                            activePointerId = event.getPointerId(newIndex)
                            lastX = event.getX(newIndex)
                            lastY = event.getY(newIndex)
                        } else {
                            mode = Mode.IDLE
                            activePointerId = -1
                        }
                    }
                }
                true
            }

            MotionEvent.ACTION_UP -> {
                cancelLongPressTimer()
                cancelTwoFingerLongPress()
                if (mode == Mode.ONE_FINGER && !longPressFired) {
                    val index = event.findPointerIndex(activePointerId)
                    if (index >= 0) {
                        val elapsed = System.currentTimeMillis() - downTime
                        val withinSlop = hypot(event.getX(index) - downX, event.getY(index) - downY) <= clickSlopPx
                        if (!movedBeyondSlop && withinSlop && elapsed < longPressMs) {
                            onInput?.invoke(Click("left", "tap"))
                        }
                    }
                }
                mode = Mode.IDLE
                activePointerId = -1
                true
            }

            MotionEvent.ACTION_CANCEL -> {
                cancelLongPressTimer()
                cancelTwoFingerLongPress()
                mode = Mode.IDLE
                activePointerId = -1
                true
            }

            else -> super.onTouchEvent(event)
        }
    }

    override fun onDetachedFromWindow() {
        cancelLongPressTimer()
        cancelTwoFingerLongPress()
        super.onDetachedFromWindow()
    }
}
