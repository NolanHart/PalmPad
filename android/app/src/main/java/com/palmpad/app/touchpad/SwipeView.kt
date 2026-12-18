package com.palmpad.app.touchpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.palmpad.app.ui.Palette
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * 抖音模式全屏手势区（默认锁定态，盲操使用）：
 * - 单指上/下滑（>60dp、<400ms、纵向主导）→ 一次性切视频（上滑 lines=+1 / 下滑 lines=-1）；
 * - 单击（延迟 280ms 判定）→ 暂停/播放；
 * - 双击（300ms 内、<24dp）→ 点赞 / 取消点赞 toggle；
 * - 双指长按约 600ms（期间位移过大/手指变化则取消）→ 解锁内嵌触控板；
 * 不做连续/惯性滚动；具体发送内容与触觉反馈由宿主决定。
 */
class SwipeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    /** up=true 向上滑（下一个视频）；false 向下滑（上一个视频）。 */
    var onSwipe: ((up: Boolean) -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onSingleFingerLongPress: (() -> Unit)? = null
    /** 单指长按触发后松手/取消（用于停止连续快进）。 */
    var onSingleFingerLongPressEnd: (() -> Unit)? = null
    /** 单指横向快滑（打开/关闭评论区）；right=true 右滑，false 左滑。起滑点需避开对应侧屏幕边缘防系统返回手势。 */
    var onSingleFingerHorizontalSwipe: ((right: Boolean) -> Unit)? = null
    var onTwoFingerLongPress: (() -> Unit)? = null
    var onTwoFingerDoubleTap: (() -> Unit)? = null
    /** 双指滑动方向："left"（分享）/ "down"（作者主页）。 */
    var onTwoFingerSwipe: ((direction: String) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val swipeThresholdPx = 60f * density
    private val tapSlopPx = 12f * density
    private val doubleTapSlopPx = 24f * density
    private val doubleTapTimeoutMs = 300L
    private val tapDecisionDelayMs = 280L
    private val maxSwipeDurationMs = 400L
    private val maxTapDurationMs = 320L
    private val singleLongPressMs = 500L
    private val twoFingerLongPressMs = 600L
    private val unlockMoveSlopPx = 30f * density
    private val twoFingerTapMaxMs = 250L
    private val twoFingerDoubleTapIntervalMs = 350L
    private val twoFingerTapSlopPx = 12f * density
    private val twoFingerDoubleTapSlopPx = 40f * density
    private val twoFingerSwipeThresholdPx = 55f * density
    private val twoFingerSwipeMaxMs = 600L

    private val handler = Handler(Looper.getMainLooper())

    private var tracking = false
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var maxPointers = 0

    // 单击延迟判定与双击识别
    private var pendingFirstTap = false
    private var singleTapRunnable: Runnable? = null
    private var lastTapUpTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f

    // 双指长按解锁
    private var twoFingerDown = false
    private var twoFingerLongPressed = false
    private var twoFingerStartX = 0f
    private var twoFingerStartY = 0f
    private var twoFingerRunnable: Runnable? = null

    // 双指双击（推荐/取消推荐）
    private var twoFingerMoved = false
    private var twoFingerSecondDownTime = 0L
    private var twoFingerFirstTapPending = false
    private var twoFingerFirstTapUpTime = 0L
    private var twoFingerFirstTapX = 0f
    private var twoFingerFirstTapY = 0f

    // 双指滑动（评论/分享/作者主页）
    private var twoFingerTracking = false
    private var twoFingerSwipeFired = false

    // 单指长按取消点赞
    private var singleLongPressFired = false
    private var singleLongPressRunnable: Runnable? = null

    private var flashUpUntil = 0L
    private var flashDownUntil = 0L

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Palette.touchpadBg }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x58, 0x58, 0x58)
        textAlign = Paint.Align.CENTER
        textSize = 12f * density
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

    private fun cancelSingleTap() {
        singleTapRunnable?.let { handler.removeCallbacks(it) }
        singleTapRunnable = null
        pendingFirstTap = false
    }

    private fun flushSingleTap() {
        if (pendingFirstTap) {
            cancelSingleTap()
            onTap?.invoke()
        }
    }

    private fun scheduleSingleTap() {
        pendingFirstTap = true
        val r = Runnable {
            if (pendingFirstTap) {
                pendingFirstTap = false
                singleTapRunnable = null
                onTap?.invoke()
            }
        }
        singleTapRunnable = r
        handler.postDelayed(r, tapDecisionDelayMs)
    }

    private fun cancelTwoFingerLongPress() {
        twoFingerRunnable?.let { handler.removeCallbacks(it) }
        twoFingerRunnable = null
        twoFingerDown = false
    }

    private fun cancelSingleLongPress() {
        singleLongPressRunnable?.let { handler.removeCallbacks(it) }
        singleLongPressRunnable = null
    }

    private fun startSingleLongPress() {
        cancelSingleLongPress()
        val r = Runnable {
            singleLongPressRunnable = null
            if (tracking && maxPointers == 1 && !twoFingerDown && !singleLongPressFired) {
                singleLongPressFired = true
                // 取消待判定的单击/双击，避免长按松手时误触发暂停/播放。
                cancelSingleTap()
                onSingleFingerLongPress?.invoke()
            }
        }
        singleLongPressRunnable = r
        handler.postDelayed(r, singleLongPressMs)
    }

    private fun endSingleLongPressIfFired() {
        if (singleLongPressFired) {
            singleLongPressFired = false
            onSingleFingerLongPressEnd?.invoke()
        }
    }

    private fun scheduleTwoFingerLongPress() {
        cancelTwoFingerLongPress()
        twoFingerDown = true
        twoFingerLongPressed = false
        val r = Runnable {
            if (twoFingerDown && !twoFingerLongPressed) {
                twoFingerLongPressed = true
                twoFingerDown = false
                twoFingerRunnable = null
                twoFingerFirstTapPending = false
                onTwoFingerLongPress?.invoke()
            }
        }
        twoFingerRunnable = r
        handler.postDelayed(r, twoFingerLongPressMs)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val now = System.currentTimeMillis()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (pendingFirstTap) {
                    val near = hypot(event.x - lastTapX, event.y - lastTapY) <= doubleTapSlopPx
                    val quick = now - lastTapUpTime <= doubleTapTimeoutMs
                    if (near && quick) {
                        singleTapRunnable?.let { handler.removeCallbacks(it) }
                        singleTapRunnable = null
                    } else {
                        flushSingleTap()
                    }
                }
                tracking = true
                downX = event.x
                downY = event.y
                downTime = now
                maxPointers = 1
                twoFingerDown = false
                twoFingerLongPressed = false
                twoFingerTracking = false
                twoFingerSwipeFired = false
                singleLongPressFired = false
                startSingleLongPress()
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!tracking) return true
                // 第二根手指加入时结束可能正在进行的单指长按（快进），并取消未触发的长按定时器
                endSingleLongPressIfFired()
                cancelSingleLongPress()
                maxPointers = max(maxPointers, event.pointerCount)
                if (event.pointerCount == 2 && maxPointers == 2) {
                    flushSingleTap()
                    twoFingerStartX = (event.getX(0) + event.getX(1)) / 2f
                    twoFingerStartY = (event.getY(0) + event.getY(1)) / 2f
                    twoFingerMoved = false
                    twoFingerSecondDownTime = now
                    twoFingerTracking = true
                    twoFingerSwipeFired = false
                    scheduleTwoFingerLongPress()
                } else if (event.pointerCount >= 3) {
                    twoFingerFirstTapPending = false
                    twoFingerTracking = false
                    cancelTwoFingerLongPress()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!singleLongPressFired && maxPointers == 1) {
                    if (hypot(event.getX(0) - downX, event.getY(0) - downY) > tapSlopPx) {
                        cancelSingleLongPress()
                    }
                }
                if (twoFingerTracking && event.pointerCount == 2) {
                    val avgX = (event.getX(0) + event.getX(1)) / 2f
                    val avgY = (event.getY(0) + event.getY(1)) / 2f
                    val dx = avgX - twoFingerStartX
                    val dy = avgY - twoFingerStartY
                    val moved = hypot(dx, dy)
                    if (moved > twoFingerTapSlopPx) {
                        twoFingerMoved = true
                    }
                    if (twoFingerDown && moved > unlockMoveSlopPx) {
                        cancelTwoFingerLongPress()
                    }
                    if (!twoFingerSwipeFired &&
                        moved >= twoFingerSwipeThresholdPx &&
                        now - twoFingerSecondDownTime <= twoFingerSwipeMaxMs
                    ) {
                        val adx = abs(dx)
                        val ady = abs(dy)
                        val direction = when {
                            adx > ady * 1.2f -> if (dx < 0) "left" else "right"
                            ady > adx * 1.2f -> if (dy < 0) "up" else "down"
                            else -> null
                        }
                        if (direction != null) {
                            twoFingerSwipeFired = true
                            twoFingerFirstTapPending = false
                            cancelTwoFingerLongPress()
                            onTwoFingerSwipe?.invoke(direction)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                twoFingerTracking = false
                if (twoFingerDown) {
                    cancelTwoFingerLongPress()
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!tracking) return true
                tracking = false
                twoFingerTracking = false
                cancelSingleLongPress()
                cancelTwoFingerLongPress()
                val elapsed = now - downTime
                val endX = event.getX(0)
                val endY = event.getY(0)
                val dx = endX - downX
                val dy = endY - downY
                val moved = hypot(dx, dy)
                val wasTwoFingerLongPress = twoFingerLongPressed
                val wasSingleLongPress = singleLongPressFired

                if (wasSingleLongPress) {
                    singleLongPressFired = false
                    twoFingerLongPressed = false
                    onSingleFingerLongPressEnd?.invoke()
                    return true
                }

                if (maxPointers == 1) {
                    val edgeGuardPx = width * 0.10f
                    val horizontalSwipe = elapsed < maxSwipeDurationMs &&
                        abs(dx) > swipeThresholdPx &&
                        abs(dx) > abs(dy) * 1.2f
                    val right = dx > 0
                    // 右滑需避开左侧边缘，左滑需避开右侧边缘，避免被系统返回手势拦截
                    val startOutsideEdge = if (right) downX >= edgeGuardPx
                        else downX <= width - edgeGuardPx
                    if (horizontalSwipe && startOutsideEdge) {
                        flushSingleTap()
                        onSingleFingerHorizontalSwipe?.invoke(right)
                    } else if (elapsed < maxSwipeDurationMs &&
                        abs(dy) > swipeThresholdPx &&
                        abs(dy) > abs(dx) * 1.2f
                    ) {
                        flushSingleTap()
                        val up = dy < 0
                        if (up) flashUpUntil = now + 180 else flashDownUntil = now + 180
                        onSwipe?.invoke(up)
                        invalidate()
                        handler.postDelayed({ invalidate() }, 200)
                    } else if (moved <= tapSlopPx && elapsed < maxTapDurationMs) {
                        val nearFirst = pendingFirstTap &&
                            now - lastTapUpTime <= doubleTapTimeoutMs &&
                            hypot(downX - lastTapX, downY - lastTapY) <= doubleTapSlopPx
                        if (nearFirst) {
                            cancelSingleTap()
                            onDoubleTap?.invoke()
                        } else {
                            flushSingleTap()
                            lastTapUpTime = now
                            lastTapX = downX
                            lastTapY = downY
                            scheduleSingleTap()
                        }
                    } else {
                        flushSingleTap()
                    }
                } else {
                    flushSingleTap()
                    // 双指双击（推荐/取消推荐）：每次点按 <=250ms、位移<=12dp；
                    // 第二次按下距第一次抬起 <=350ms 且两次位置相差 <=40dp。
                    if (maxPointers == 2 && !wasTwoFingerLongPress && !twoFingerMoved &&
                        elapsed <= twoFingerTapMaxMs
                    ) {
                        val nearFirst = twoFingerFirstTapPending &&
                            twoFingerSecondDownTime - twoFingerFirstTapUpTime <= twoFingerDoubleTapIntervalMs &&
                            hypot(twoFingerStartX - twoFingerFirstTapX, twoFingerStartY - twoFingerFirstTapY) <= twoFingerDoubleTapSlopPx
                        if (nearFirst) {
                            twoFingerFirstTapPending = false
                            onTwoFingerDoubleTap?.invoke()
                        } else {
                            twoFingerFirstTapPending = true
                            twoFingerFirstTapUpTime = now
                            twoFingerFirstTapX = twoFingerStartX
                            twoFingerFirstTapY = twoFingerStartY
                        }
                    } else if (maxPointers == 2 && !wasTwoFingerLongPress) {
                        twoFingerFirstTapPending = false
                    }
                }
                if (wasTwoFingerLongPress) {
                    twoFingerLongPressed = false
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                tracking = false
                twoFingerTracking = false
                cancelSingleLongPress()
                cancelTwoFingerLongPress()
                endSingleLongPressIfFired()
                singleLongPressFired = false
                twoFingerFirstTapPending = false
                return true
            }
        }
        return true
    }

    override fun onDetachedFromWindow() {
        cancelSingleTap()
        cancelSingleLongPress()
        cancelTwoFingerLongPress()
        endSingleLongPressIfFired()
        singleLongPressFired = false
        twoFingerFirstTapPending = false
        twoFingerTracking = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val cx = width / 2f
        val cy = height / 2f
        val now = System.currentTimeMillis()
        val upActive = now < flashUpUntil
        val downActive = now < flashDownUntil

        val spacing = (110f * density).coerceAtMost(height * 0.27f)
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

        canvas.drawText("上滑 下一个视频", cx, cy - spacing + arrowH + 32f * density, hintPaint)
        canvas.drawText("下滑 上一个视频", cx, cy + spacing - arrowH - 18f * density, hintPaint)
        canvas.drawText("单击 暂停/播放 · 双击 赞/取消", cx, cy - 22f * density, hintPaint)
        canvas.drawText("单指长按 快进 · 双指双击 推荐/取消", cx, cy + 2f * density, hintPaint)
        canvas.drawText("单指左/右滑 评论 · 双指 ← 分享 · 双指 ↓ 作者主页", cx, cy + 26f * density, hintPaint)
        canvas.drawText("双指长按 解锁/重新上锁触控板", cx, cy + 50f * density, hintPaint)
    }
}
