package com.palmpad.app

import android.Manifest
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.palmpad.app.discovery.DiscoveryClient
import com.palmpad.app.net.ConnState
import com.palmpad.app.net.InputClient
import com.palmpad.app.pairing.PairingStore
import com.palmpad.app.protocol.Click
import com.palmpad.app.protocol.KeyMsg
import com.palmpad.app.protocol.MoveTo
import com.palmpad.app.protocol.Scroll
import com.palmpad.app.protocol.TextMsg
import com.palmpad.app.protocol.Volume
import com.palmpad.app.settings.Settings
import com.palmpad.app.touchpad.SwipeStripView
import com.palmpad.app.touchpad.SwipeView
import com.palmpad.app.touchpad.TouchpadView
import com.palmpad.app.ui.Haptics
import com.palmpad.app.ui.IconType
import com.palmpad.app.ui.IconView
import com.palmpad.app.ui.Palette
import com.palmpad.app.ui.ResizeHandleView
import com.palmpad.app.ui.dp
import com.palmpad.app.ui.rectRipple
import com.palmpad.app.ui.roundedBg
import com.palmpad.app.ui.roundedRipple
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 主界面（深色主题）：
 * - 连接电脑页：顶部标题栏（菜单/标题/添加）、Wifi 分组下的电脑列表；
 * - 触控控制页：顶部设备栏、左侧触控板、右侧可调宽度的抖音上下滑控制条
 *   （拖拽分隔条调节，最大半屏）、底部鼠标三键与工具栏。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var store: PairingStore
    private lateinit var settings: Settings
    private lateinit var client: InputClient

    // 连接页
    private lateinit var connectPanel: LinearLayout
    private lateinit var connectStatus: TextView
    private lateinit var wifiContainer: LinearLayout
    private lateinit var btContainer: LinearLayout
    private val devices = mutableListOf<DiscoveryClient.Device>()
    private val bondedComputers = mutableListOf<BluetoothDevice>()
    private val reachableBluetooth = mutableListOf<Pair<String, String>>()
    private var btProbing = false
    private var btProbeJob: Job? = null
    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshBluetoothDevices() }

    // 触控页
    private lateinit var controlPanel: LinearLayout
    private lateinit var deviceNameText: TextView
    private lateinit var latencyText: TextView
    private lateinit var touchpad: TouchpadView
    private lateinit var strip: SwipeStripView
    private lateinit var resizeHandle: ResizeHandleView
    private lateinit var contentRow: LinearLayout
    private lateinit var mouseButtonRow: LinearLayout
    private lateinit var touchpadTool: IconView
    private lateinit var touchTab: TextView
    private lateinit var douyinTab: TextView
    private lateinit var douyinPage: LinearLayout
    private lateinit var douyinSwipe: SwipeView
    private lateinit var douyinTouchpad: TouchpadView
    private lateinit var modeLockTool: IconView
    private lateinit var backTool: IconView
    private var backArmed = false
    private val backDisarmRunnable = Runnable {
        backArmed = false
        updateBackAppearance()
    }
    private var exitArmed = false
    private val exitDisarmRunnable = Runnable { exitArmed = false }

    // 键盘面板（阶段 3）
    private lateinit var keyboardPanel: LinearLayout
    private lateinit var keyInput: EditText
    private lateinit var keyboardTool: IconView
    private var sentText = ""
    private var suppressTextWatcher = false

    // 模式与面板状态（阶段 4/5）
    private enum class ControlMode { TOUCHPAD, DOUYIN }
    private var currentMode = ControlMode.TOUCHPAD
    private var keyboardOpen = false
    private var mouseButtonsVisible = true
    private var touchLocked = false
    private var douyinModeLocked = true
    private var douyinTouchpadUnlocked = false
    private var douyinLiked = false
    private var douyinRecommended = false
    private var douyinCommentsOpen = false
    private var douyinFastForwardJob: Job? = null

    private var pendingDeviceName = "已连接电脑"
    private var stripWidthPx = 0
    private var rowWidthPx = 0
    private var draggingStrip = false
    private var pairingDialog: AlertDialog? = null

    @Volatile
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        store = PairingStore(this)
        settings = Settings(this)
        client = InputClient(store, lifecycleScope, applicationContext)
        client.listener = object : InputClient.Listener {
            override fun onState(state: ConnState) = syncState(state)
            override fun onLog(message: String) = appendLog(message)
            override fun onPairingRequired() = runOnUiThread { showPairingDialog() }
            override fun onConnected() = runOnUiThread {
                Toast.makeText(this@MainActivity, "已连接，可以开始控制", Toast.LENGTH_SHORT).show()
            }
            override fun onError(code: Int, message: String) = runOnUiThread {
                if (code == 2002) {
                    Toast.makeText(this@MainActivity, "配对码错误，请重新输入", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this@MainActivity, "错误 $code: $message", Toast.LENGTH_LONG).show()
                }
            }
            override fun onLatency(ms: Int) = runOnUiThread {
                if (!::latencyText.isInitialized) return@runOnUiThread
                latencyText.text = "${ms}ms"
                latencyText.setTextColor(if (ms <= 60) Palette.accent else Color.rgb(0xFF, 0xB7, 0x4D))
            }
        }

        buildUi()
        scanDevices()
        // 系统返回键：连接页需连按两次退出到桌面；控制页复用左上角返回按钮逻辑（同一套防误触/锁定判断）。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleSystemBack()
            }
        })
    }

    private fun handleSystemBack() {
        if (::controlPanel.isInitialized && controlPanel.visibility == View.VISIBLE) {
            handleControlBack()
            return
        }
        if (exitArmed) {
            connectPanel.removeCallbacks(exitDisarmRunnable)
            exitArmed = false
            finish()
        } else {
            exitArmed = true
            connectPanel.removeCallbacks(exitDisarmRunnable)
            connectPanel.postDelayed(exitDisarmRunnable, 2000L)
            toast("再按一次返回桌面")
        }
    }

    // ---------- 界面构建 ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }
        buildConnectPanel()
        buildControlPanel()
        root.addView(connectPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(controlPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        controlPanel.visibility = View.GONE
        setContentView(root)

        // 适配全面屏与软键盘：内容避开状态栏/导航栏/输入法，背景仍铺满。
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(0, bars.top, 0, maxOf(bars.bottom, ime.bottom))
            insets
        }
    }

    private fun buildConnectPanel() {
        connectPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }

        // 顶部栏：菜单、标题、添加（手动输入）
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.bar)
            setPadding(dp(6), 0, dp(6), 0)
        }
        val menuBtn = IconView(this, IconType.MENU, Palette.textPrimary, 44, 22).apply {
            contentDescription = "重新扫描"
            background = rectRipple(0x22FFFFFF)
            setOnClickListener { scanDevices() }
        }
        topBar.addView(menuBtn)
        val title = TextView(this).apply {
            text = "连接电脑"
            textSize = 20f
            setTextColor(Palette.textPrimary)
        }
        topBar.addView(title, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        val addBtn = IconView(this, IconType.PLUS, Palette.accent, 44, 24).apply {
            contentDescription = "手动输入地址"
            background = rectRipple(0x33FFFFFF)
            setOnClickListener { showManualDialog() }
        }
        topBar.addView(addBtn)
        connectPanel.addView(topBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
        connectPanel.addView(divider())

        connectStatus = TextView(this).apply {
            text = "准备扫描…"
            textSize = 13f
            setTextColor(Palette.textSecondary)
            setPadding(dp(20), dp(10), dp(20), dp(4))
        }
        connectPanel.addView(connectStatus)

        val columns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.bg)
        }
        columns.addView(buildDeviceColumn(wifi = true), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        columns.addView(View(this).apply { setBackgroundColor(Palette.divider) },
            LinearLayout.LayoutParams(1, LinearLayout.LayoutParams.MATCH_PARENT))
        columns.addView(buildDeviceColumn(wifi = false), LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        connectPanel.addView(columns, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** 连接页左右分栏：左列 WiFi、右列蓝牙；每列标题固定，列表独立滚动。 */
    private fun buildDeviceColumn(wifi: Boolean): LinearLayout {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
        }
        header.addView(IconView(this,
            if (wifi) IconType.WIFI else IconType.BLUETOOTH, Palette.textSecondary, 26, 18))
        header.addView(TextView(this).apply {
            text = if (wifi) "WiFi" else "蓝牙"
            textSize = 14f
            setTextColor(Palette.textSecondary)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(10) })
        column.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(46)))
        column.addView(divider())

        val scroll = ScrollView(this).apply { isFillViewport = true }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }
        scroll.addView(container, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        column.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        if (wifi) wifiContainer = container else btContainer = container
        return column
    }

    private fun buildControlPanel() {
        controlPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bg)
        }

        // 顶部栏：返回（需连点两次防误触）、设备名、延迟、锁
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.bar)
            setPadding(dp(6), 0, dp(6), 0)
        }
        backTool = IconView(this, IconType.BACK, Palette.textPrimary, 44, 22).apply {
            contentDescription = "返回连接页（连点两次）"
            background = rectRipple(0x22FFFFFF)
            setOnClickListener { handleControlBack() }
        }
        topBar.addView(backTool)
        topBar.addView(IconView(this, IconType.MONITOR, Palette.accent, 30, 19),
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { marginStart = dp(2) })
        deviceNameText = TextView(this).apply {
            text = pendingDeviceName
            textSize = 18f
            setTextColor(Palette.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topBar.addView(deviceNameText, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(4)
        })
        latencyText = TextView(this).apply {
            text = "--"
            textSize = 12f
            setTextColor(Palette.textSecondary)
            gravity = Gravity.CENTER
        }
        topBar.addView(latencyText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4)
        })
        modeLockTool = IconView(this, IconType.LOCK, Palette.accent, 44, 20).apply {
            contentDescription = "锁定/解锁"
            background = rectRipple(0x22FFFFFF)
            setOnClickListener {
                if (currentMode == ControlMode.DOUYIN) {
                    douyinModeLocked = !douyinModeLocked
                    updateModeLockIcon()
                    toast(if (douyinModeLocked) "抖音模式已锁定" else "抖音模式已解锁，可切换模式")
                } else {
                    setTouchLocked(!touchLocked)
                    toast(if (touchLocked) "触控已锁定" else "触控已解锁")
                }
            }
        }
        topBar.addView(modeLockTool)
        controlPanel.addView(topBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(56)))
        controlPanel.addView(divider())

        // 模式切换标签：触控板 / 抖音（同一连接，切换不重连）
        controlPanel.addView(buildModeTabRow())

        // 中间主区：触控板 + 可拖动分隔条 + 抖音上下滑控制条
        contentRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.touchpadBg)
        }
        touchpad = TouchpadView(this).apply {
            sensitivity = settings.sensitivity
            onInput = { msg -> if (client.state == ConnState.ONLINE) client.send(msg) }
        }
        contentRow.addView(touchpad, LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.MATCH_PARENT, 1f))

        resizeHandle = ResizeHandleView(this)
        contentRow.addView(resizeHandle, LinearLayout.LayoutParams(dp(18),
            LinearLayout.LayoutParams.MATCH_PARENT))

        strip = SwipeStripView(this).apply {
            onStep = { up ->
                if (client.state == ConnState.ONLINE) {
                    // 上滑/▲ = 下一个视频（lines=+1）；下滑/▼ = 上一个视频（lines=-1）。
                    client.send(Scroll(if (up) 1 else -1))
                }
            }
        }
        val initialStrip = (resources.displayMetrics.widthPixels *
            settings.swipePanelPercent / 100).coerceAtLeast(dp(56))
        contentRow.addView(strip, LinearLayout.LayoutParams(initialStrip,
            LinearLayout.LayoutParams.MATCH_PARENT))

        resizeHandle.onDragStart = {
            draggingStrip = true
            stripWidthPx = strip.layoutParams.width
            rowWidthPx = contentRow.width
        }
        resizeHandle.onDrag = { dx ->
            if (rowWidthPx > 0) {
                val minW = (rowWidthPx * Settings.MIN_SWIPE_PANEL / 100f).toInt()
                val maxW = (rowWidthPx * Settings.MAX_SWIPE_PANEL / 100f).toInt()
                val target = (stripWidthPx - dx).roundToInt().coerceIn(minW, maxW)
                stripWidthPx = target
                applyStripWidth(target)
            }
        }
        resizeHandle.onDragEnd = {
            draggingStrip = false
            if (rowWidthPx > 0) {
                settings.swipePanelPercent = (stripWidthPx * 100f / rowWidthPx).roundToInt()
            }
        }
        contentRow.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l
            if (w > 0 && w != rowWidthPx) {
                rowWidthPx = w
                if (!draggingStrip) {
                    val minW = (w * Settings.MIN_SWIPE_PANEL / 100f).toInt()
                    val maxW = (w * Settings.MAX_SWIPE_PANEL / 100f).toInt()
                    val target = (w * settings.swipePanelPercent / 100f).roundToInt()
                        .coerceIn(minW, maxW)
                    stripWidthPx = target
                    applyStripWidth(target)
                }
            }
        }
        controlPanel.addView(contentRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 键盘面板（默认隐藏，点工具栏键盘图标展开）
        buildKeyboardPanel()
        controlPanel.addView(keyboardPanel, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 鼠标三键：左键（宽）/ 中键（窄）/ 右键（宽）
        mouseButtonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.bg)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        addMouseButton("左键", 3f, "left", 14f)
        addMouseButton("中键", 1f, "middle", 12f)
        addMouseButton("右键", 3f, "right", 14f)
        controlPanel.addView(mouseButtonRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))

        // 抖音模式页面（默认隐藏，切到「抖音模式」标签显示）
        buildDouyinPage()
        controlPanel.addView(douyinPage, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部工具栏
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Palette.bar)
        }
        addToolItem(toolbar, IconType.MENU, Palette.textPrimary, "设置") { showSettingsDialog() }
        touchpadTool = addToolItem(toolbar, IconType.TOUCHPAD, Palette.accent, "触控板模式") {
            trySwitchMode(ControlMode.TOUCHPAD)
        }
        addToolItem(toolbar, IconType.GLOBE, Palette.textSecondary, "浏览器") {
            toast("浏览器远程控制将在后续版本提供")
        }
        keyboardTool = addToolItem(toolbar, IconType.KEYBOARD, Palette.textSecondary, "键盘") {
            toggleKeyboardPanel()
        }
        val ctrl = TextView(this).apply {
            text = "Ctrl"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Palette.textSecondary)
            gravity = Gravity.CENTER
            background = rectRipple(0x22FFFFFF)
            isClickable = true
            contentDescription = "组合键"
            setOnClickListener {
                if (!keyboardOpen && currentMode != ControlMode.TOUCHPAD &&
                    !trySwitchMode(ControlMode.TOUCHPAD)
                ) {
                    return@setOnClickListener
                }
                if (!keyboardOpen) toggleKeyboardPanel()
                toast("常用组合键在键盘面板中：复制/粘贴/剪切/撤销/全选/Alt+Tab")
            }
        }
        toolbar.addView(ctrl, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        addToolItem(toolbar, IconType.ARROW_RIGHT, Palette.textSecondary, "收起/展开鼠标键") {
            if (currentMode == ControlMode.TOUCHPAD) {
                mouseButtonsVisible = !mouseButtonsVisible
                updateTouchpadModePanels()
            }
        }
        controlPanel.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
        applyMode(ControlMode.TOUCHPAD)
    }

    // ---------- 模式框架（阶段 4）与抖音模式（阶段 5） ----------

    private fun buildModeTabRow(): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Palette.bar)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        touchTab = TextView(this).apply {
            text = "触控板"
            textSize = 14f
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { trySwitchMode(ControlMode.TOUCHPAD) }
        }
        douyinTab = TextView(this).apply {
            text = "抖音模式"
            textSize = 14f
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { trySwitchMode(ControlMode.DOUYIN) }
        }
        row.addView(touchTab, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
        row.addView(douyinTab, LinearLayout.LayoutParams(0, dp(34), 1f).apply {
            setMargins(dp(2), 0, dp(2), 0)
        })
        return row
    }

    private fun buildDouyinPage() {
        douyinPage = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.touchpadBg)
            visibility = View.GONE
        }

        // 全屏手势区（默认锁定态，盲操使用）
        douyinSwipe = SwipeView(this).apply {
            onSwipe = { up ->
                if (client.state == ConnState.ONLINE) {
                    // 上滑 → 下一个视频（lines=+1）；下滑 → 上一个视频（lines=-1）。
                    client.send(Scroll(if (up) 1 else -1))
                }
            }
            onTap = {
                if (client.state == ConnState.ONLINE) client.send(KeyMsg("SPACE", "tap"))
            }
            onDoubleTap = { handleDouyinDoubleTap() }
            onSingleFingerLongPress = { handleDouyinFastForwardStart() }
            onSingleFingerLongPressEnd = { handleDouyinFastForwardStop() }
            onSingleFingerHorizontalSwipe = { _ -> handleDouyinCommentsToggle() }
            onTwoFingerDoubleTap = { handleDouyinRecommendToggle() }
            onTwoFingerSwipe = { direction -> handleDouyinTwoFingerSwipe(direction) }
            onTwoFingerLongPress = {
                if (client.state == ConnState.ONLINE) {
                    setDouyinTouchpadUnlocked(true)
                    Haptics.unlock(this@MainActivity)
                }
            }
        }
        douyinPage.addView(douyinSwipe, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // 内嵌触控板：仅在人眼观察操作（评论/收藏/分享）时由双指长按解锁显示；
        // 解锁后再次双指长按即重新上锁，不显示额外横幅提示。
        douyinTouchpad = TouchpadView(this).apply {
            sensitivity = settings.sensitivity
            hintText = "单指移动 · 轻触左键 · 双指滚动 · 双指长按重新锁定"
            onInput = { msg ->
                if (client.state == ConnState.ONLINE) client.send(msg)
            }
            onTwoFingerLongPress = {
                if (douyinTouchpadUnlocked) {
                    setDouyinTouchpadUnlocked(false)
                    Haptics.lock(this@MainActivity)
                }
            }
            visibility = View.GONE
        }
        douyinPage.addView(douyinTouchpad, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    /** 双击切换点赞：发送抖音网页版快捷键 Z（点赞/取消切换），两短震=点赞、一长震=取消。 */
    private fun handleDouyinDoubleTap() {
        if (client.state != ConnState.ONLINE) return
        client.send(KeyMsg("Z", "tap"))
        douyinLiked = !douyinLiked
        if (douyinLiked) Haptics.doubleShort(this) else Haptics.longPulse(this)
    }

    /**
     * 单指长按快进：按住期间连续发送方向键 →（抖音网页版快进），松开/取消/第二根手指按下时停止。
     */
    private fun handleDouyinFastForwardStart() {
        if (client.state != ConnState.ONLINE) return
        Haptics.tick(this)
        douyinFastForwardJob?.cancel()
        douyinFastForwardJob = lifecycleScope.launch {
            while (client.state == ConnState.ONLINE) {
                client.send(KeyMsg("ARROW_RIGHT", "tap"))
                delay(300L)
            }
        }
    }

    private fun handleDouyinFastForwardStop() {
        douyinFastForwardJob?.cancel()
        douyinFastForwardJob = null
    }

    /** 双指双击：推荐给朋友/取消推荐 toggle（快捷键 P）；一记中震=推荐，两记中短震=取消。 */
    private fun handleDouyinRecommendToggle() {
        if (client.state != ConnState.ONLINE) return
        client.send(KeyMsg("P", "tap"))
        douyinRecommended = !douyinRecommended
        if (douyinRecommended) Haptics.recommend(this) else Haptics.unrecommend(this)
    }

    /**
     * 双指滑动网页动作：
     * ← 分享（仅发送快捷键 V）
     * ↓ 作者主页（打开后鼠标移到主页内容区，单指上下滑浏览作者作品）
     * 评论改为单指左/右滑（见 handleDouyinCommentsToggle / SwipeView.onSingleFingerHorizontalSwipe）。
     */
    private fun handleDouyinTwoFingerSwipe(direction: String) {
        if (client.state != ConnState.ONLINE) return
        when (direction) {
            "left" -> {
                client.send(KeyMsg("V", "tap"))
                Haptics.tick(this)
                appendLog("抖音分享：发送 V（不移动鼠标）")
            }
            "down" -> handleDouyinOpenAuthorPage()
        }
    }

    private fun handleDouyinCommentsToggle() {
        client.send(KeyMsg("X", "tap"))
        douyinCommentsOpen = !douyinCommentsOpen
        // 评论区位于页面右侧；把鼠标移进去后，单指上下滑发出的滚轮会在评论区滚动。
        val x = if (douyinCommentsOpen) 0.82 else 0.50
        client.send(MoveTo(x, 0.50))
        Haptics.tick(this)
        appendLog("抖音评论：${if (douyinCommentsOpen) "打开" else "关闭"}，鼠标定位 ($x, 0.50)")
    }

    private fun handleDouyinOpenAuthorPage() {
        client.send(KeyMsg("F", "tap"))
        douyinCommentsOpen = false
        // 作者主页打开后，把鼠标移到左侧主内容区，单指上下滑即可滚动浏览作品。
        client.send(MoveTo(0.40, 0.50))
        Haptics.tick(this)
        appendLog("抖音作者主页：打开，鼠标定位 (0.40, 0.50)")
    }

    private fun setDouyinTouchpadUnlocked(unlocked: Boolean) {
        if (!::douyinSwipe.isInitialized) return
        douyinTouchpadUnlocked = unlocked
        douyinTouchpad.visibility = if (unlocked) View.VISIBLE else View.GONE
        douyinSwipe.visibility = if (unlocked) View.GONE else View.VISIBLE
        if (unlocked) douyinTouchpad.sensitivity = settings.sensitivity
    }

    private fun resetDouyinState() {
        handleDouyinFastForwardStop()
        douyinLiked = false
        douyinRecommended = false
        douyinCommentsOpen = false
        if (::douyinSwipe.isInitialized) setDouyinTouchpadUnlocked(false)
    }

    /** 抖音模式是否处于锁定态：默认上锁，防止误触切回触控板模式/断开连接。 */
    private fun isDouyinModeLocked(): Boolean =
        currentMode == ControlMode.DOUYIN && douyinModeLocked

    private fun warnDouyinModeLocked() {
        toast("抖音模式已锁定，点右上角锁图标解锁")
    }

    private fun updateModeLockIcon() {
        if (::modeLockTool.isInitialized) {
            val locked = if (currentMode == ControlMode.DOUYIN) douyinModeLocked else touchLocked
            modeLockTool.setIconColor(if (locked) Palette.accent else Palette.textSecondary)
        }
        updateBackAppearance()
    }

    /** 返回连接页（顶部返回图标与系统返回键共用）：受锁定限制，且需 2 秒内连点两次。 */
    private fun handleControlBack() {
        if (!::backTool.isInitialized) return
        if (isDouyinModeLocked()) {
            warnDouyinModeLocked()
            return
        }
        if (isBackLockedByTouchLock()) {
            toast("触控已锁定，点顶部锁图标解锁后再返回")
            return
        }
        if (backArmed) {
            backTool.removeCallbacks(backDisarmRunnable)
            backArmed = false
            updateBackAppearance()
            client.disconnect()
            showPanel(false)
            scanDevices()
        } else {
            backArmed = true
            updateBackAppearance()
            backTool.removeCallbacks(backDisarmRunnable)
            backTool.postDelayed(backDisarmRunnable, 2000L)
            toast("再按一次返回连接页")
        }
    }

    /** 当前是否被锁图标锁住，从而禁止返回连接页。 */
    private fun isBackLockedByTouchLock(): Boolean =
        currentMode == ControlMode.TOUCHPAD && touchLocked

    /** 返回图标外观：锁定态置灰禁用；已按一次时高亮等待第二次点击。 */
    private fun updateBackAppearance() {
        if (!::backTool.isInitialized) return
        when {
            isDouyinModeLocked() || isBackLockedByTouchLock() -> {
                backTool.removeCallbacks(backDisarmRunnable)
                backArmed = false
                backTool.setIconColor(Palette.textDim)
            }
            backArmed -> backTool.setIconColor(Palette.accent)
            else -> backTool.setIconColor(Palette.textPrimary)
        }
    }

    /** 复位返回按钮的“已按一次”状态（离开在线状态时调用）。 */
    private fun resetBackArm() {
        if (!::backTool.isInitialized) return
        backTool.removeCallbacks(backDisarmRunnable)
        backArmed = false
        updateBackAppearance()
    }

    /** 触控板模式防误触锁：锁定后触控板/右侧条/分隔条/鼠标键/键盘均不生效。 */
    private fun setTouchLocked(locked: Boolean) {
        touchLocked = locked
        if (::touchpad.isInitialized) {
            touchpad.locked = locked
            strip.locked = locked
            resizeHandle.locked = locked
        }
        if (locked && ::keyInput.isInitialized) {
            resetKeyboard()
        }
        updateModeLockIcon()
        updateTouchpadModePanels()
    }

    /** 用户触发的模式切换入口：抖音模式锁定期间禁止切回触控板模式。 */
    private fun trySwitchMode(mode: ControlMode): Boolean {
        if (currentMode == mode) return true
        if (isDouyinModeLocked()) {
            warnDouyinModeLocked()
            return false
        }
        applyMode(mode)
        return true
    }

    /** 切换模式：同一 Activity 内两套页面共享同一条 WebSocket，不重连。 */
    private fun applyMode(mode: ControlMode) {
        if (!::douyinPage.isInitialized) return
        if (currentMode != mode) {
            if (mode == ControlMode.DOUYIN) {
                keyboardOpen = false
                setKeyboardPanelVisible(false)
                hideSoftKeyboard()
                setTouchLocked(false)
            } else {
                resetDouyinState()
            }
        }
        currentMode = mode
        val touch = mode == ControlMode.TOUCHPAD
        // 每次进入抖音模式都默认上锁；回到触控板模式后锁状态复位，等待下次进入。
        douyinModeLocked = true
        if (touch) touchLocked = false
        styleTab(touchTab, touch)
        styleTab(douyinTab, !touch)
        douyinPage.visibility = if (touch) View.GONE else View.VISIBLE
        contentRow.visibility = if (touch) View.VISIBLE else View.GONE
        if (::touchpadTool.isInitialized) {
            touchpadTool.setIconColor(if (touch) Palette.accent else Palette.textSecondary)
        }
        if (::modeLockTool.isInitialized) {
            modeLockTool.visibility = View.VISIBLE
            updateModeLockIcon()
        }
        updateTouchpadModePanels()
    }

    private fun updateTouchpadModePanels() {
        if (!::keyboardPanel.isInitialized) return
        val touch = currentMode == ControlMode.TOUCHPAD
        keyboardPanel.visibility =
            if (touch && keyboardOpen && !touchLocked) View.VISIBLE else View.GONE
        mouseButtonRow.visibility =
            if (touch && mouseButtonsVisible && !touchLocked) View.VISIBLE else View.GONE
        if (::keyboardTool.isInitialized) {
            keyboardTool.setIconColor(
                if (touch && keyboardOpen && !touchLocked) Palette.accent else Palette.textSecondary)
        }
    }

    private fun styleTab(tab: TextView, active: Boolean) {
        tab.setTextColor(if (active) Palette.accent else Palette.textSecondary)
        tab.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        tab.background = if (active) {
            roundedRipple(Palette.surface, 0x33FFFFFF, dp(6).toFloat())
        } else {
            rectRipple(0x18FFFFFF)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // 仅抖音模式接管手机音量键，发给电脑调系统音量，手机音量不变。
        if (currentMode == ControlMode.DOUYIN && client.state == ConnState.ONLINE) {
            val action = when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> "up"
                KeyEvent.KEYCODE_VOLUME_DOWN -> "down"
                KeyEvent.KEYCODE_VOLUME_MUTE -> "mute"
                else -> null
            }
            if (action != null) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                    client.send(Volume(action))
                }
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun addMouseButton(label: String, weight: Float, button: String, textSizeSp: Float) {
        val tv = TextView(this).apply {
            text = label
            textSize = textSizeSp
            setTextColor(Palette.textSecondary)
            gravity = Gravity.CENTER
            background = roundedRipple(Palette.surface, 0x33FFFFFF, dp(3).toFloat())
            isClickable = true
            setOnClickListener {
                if (!touchLocked && client.state == ConnState.ONLINE) {
                    client.send(Click(button, "tap"))
                }
            }
        }
        val lp = LinearLayout.LayoutParams(0,
            LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
        mouseButtonRow.addView(tv, lp)
    }

    private fun addToolItem(
        toolbar: LinearLayout,
        type: IconType,
        color: Int,
        desc: String,
        onClick: () -> Unit,
    ): IconView {
        val view = IconView(this, type, color, 44, 22).apply {
            contentDescription = desc
            background = rectRipple(0x22FFFFFF)
            setOnClickListener { onClick() }
        }
        toolbar.addView(view, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        return view
    }

    // ---------- 键盘面板（阶段 3） ----------

    private fun buildKeyboardPanel() {
        keyboardPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.bar)
            setPadding(dp(8), dp(8), dp(8), dp(6))
            visibility = View.GONE
        }

        keyInput = EditText(this).apply {
            hint = "输入文字，实时同步到电脑"
            setHintTextColor(Palette.textDim)
            setTextColor(Palette.textPrimary)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
            minLines = 1
            background = roundedBg(Palette.surface, dp(6).toFloat())
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (s == null || suppressTextWatcher) return
                    // 中文输入法组词期间只同步已落定的前缀，避免把拼音/候选字重复发给电脑。
                    val cStart = BaseInputConnection.getComposingSpanStart(s)
                    val cEnd = BaseInputConnection.getComposingSpanEnd(s)
                    val committed = if (cStart >= 0 && cEnd > cStart) s.substring(0, cStart) else s.toString()
                    syncTextToPc(committed)
                }
            })
        }
        keyboardPanel.addView(keyInput, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))

        // 特殊键：Esc / Tab / 方向键 / 回车 / 退格
        val keyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val specialKeys = listOf(
            "Esc" to "ESC",
            "Tab" to "TAB",
            "←" to "ARROW_LEFT",
            "↑" to "ARROW_UP",
            "↓" to "ARROW_DOWN",
            "→" to "ARROW_RIGHT",
            "回车" to "ENTER",
            "退格" to "BACKSPACE",
        )
        for ((label, code) in specialKeys) {
            addPanelButton(keyRow, label, 1f, 11.5f) { sendKey(code, "tap") }
        }
        keyboardPanel.addView(keyRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(38)))

        // 常用组合键：Ctrl 组合 + Alt+Tab
        val comboRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        val ctrlCombos = listOf(
            "复制" to "C",
            "粘贴" to "V",
            "剪切" to "X",
            "撤销" to "Z",
            "全选" to "A",
        )
        for ((label, letter) in ctrlCombos) {
            addPanelButton(comboRow, label, 1f, 12f) { sendCtrlCombo(letter) }
        }
        addPanelButton(comboRow, "Alt+Tab", 1.35f, 11.5f) {
            sendKey("ALT", "down")
            sendKey("TAB", "tap")
            sendKey("ALT", "up")
        }
        keyboardPanel.addView(comboRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(38)))
    }

    private fun addPanelButton(
        row: LinearLayout,
        label: String,
        weight: Float,
        textSizeSp: Float,
        onClick: () -> Unit,
    ) {
        val tv = TextView(this).apply {
            text = label
            textSize = textSizeSp
            setTextColor(Palette.textSecondary)
            gravity = Gravity.CENTER
            background = roundedRipple(Palette.surface, 0x33FFFFFF, dp(4).toFloat())
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            setOnClickListener { onClick() }
        }
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weight).apply {
            setMargins(dp(2), 0, dp(2), 0)
        }
        row.addView(tv, lp)
    }

    private fun toggleKeyboardPanel() {
        if (!::keyboardPanel.isInitialized) return
        if (touchLocked) {
            toast("触控已锁定，请先点顶部锁图标解锁")
            return
        }
        if (!keyboardOpen && currentMode != ControlMode.TOUCHPAD) {
            if (!trySwitchMode(ControlMode.TOUCHPAD)) return
        }
        keyboardOpen = !keyboardOpen
        updateTouchpadModePanels()
        if (keyboardOpen) {
            setKeyboardPanelVisible(true)
            keyInput.requestFocus()
            showSoftKeyboard()
        } else {
            setKeyboardPanelVisible(false)
            hideSoftKeyboard()
        }
    }

    private fun setKeyboardPanelVisible(visible: Boolean) {
        keyboardPanel.visibility = if (visible) View.VISIBLE else View.GONE
        if (::keyboardTool.isInitialized) {
            keyboardTool.setIconColor(if (visible) Palette.accent else Palette.textSecondary)
        }
    }

    /** 离开在线状态时清空键盘面板，避免残留文本与电脑端焦点不一致。 */
    private fun resetKeyboard() {
        if (!::keyInput.isInitialized) return
        suppressTextWatcher = true
        keyInput.setText("")
        suppressTextWatcher = false
        sentText = ""
        keyboardOpen = false
        setKeyboardPanelVisible(false)
        hideSoftKeyboard()
    }

    private fun showSoftKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.showSoftInput(keyInput, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun hideSoftKeyboard() {
        if (!::keyInput.isInitialized) return
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(keyInput.windowToken, 0)
        keyInput.clearFocus()
    }

    private fun sendKey(code: String, action: String) {
        if (touchLocked) return
        if (client.state == ConnState.ONLINE) client.send(KeyMsg(code, action))
    }

    private fun sendCtrlCombo(letter: String) {
        if (touchLocked || client.state != ConnState.ONLINE) return
        client.send(KeyMsg("CTRL", "down"))
        client.send(KeyMsg(letter, "tap"))
        client.send(KeyMsg("CTRL", "up"))
    }

    /** 把输入框里已落定的文本差量同步到电脑：新增发 text，删除发退格。 */
    private fun syncTextToPc(target: String) {
        if (touchLocked) return
        if (target == sentText) return
        if (client.state != ConnState.ONLINE) {
            sentText = target
            return
        }
        when {
            target.startsWith(sentText) -> {
                val appended = target.substring(sentText.length)
                if (appended.isNotEmpty()) client.send(TextMsg(appended))
            }
            sentText.startsWith(target) -> {
                repeat(sentText.length - target.length) { client.send(KeyMsg("BACKSPACE", "tap")) }
            }
            else -> {
                repeat(sentText.length) { client.send(KeyMsg("BACKSPACE", "tap")) }
                if (target.isNotEmpty()) client.send(TextMsg(target))
            }
        }
        sentText = target
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Palette.divider)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 1.coerceAtLeast(1))
    }

    private fun applyStripWidth(px: Int) {
        if (!::strip.isInitialized) return
        val lp = strip.layoutParams ?: return
        if (lp.width != px) {
            lp.width = px
            strip.layoutParams = lp
        }
    }

    // ---------- 状态与交互 ----------

    private fun syncState(state: ConnState) {
        runOnUiThread {
            if (state != ConnState.ONLINE) {
                resetKeyboard()
                resetDouyinState()
                setTouchLocked(false)
                resetBackArm()
                applyMode(ControlMode.TOUCHPAD)
                if (::latencyText.isInitialized) {
                    latencyText.text = "--"
                    latencyText.setTextColor(Palette.textSecondary)
                }
            }
            when (state) {
                ConnState.ONLINE -> {
                    dismissPairingDialog()
                    exitArmed = false
                    if (::connectPanel.isInitialized) connectPanel.removeCallbacks(exitDisarmRunnable)
                    deviceNameText.text = pendingDeviceName
                    showPanel(true)
                }
                ConnState.IDLE -> {
                    showPanel(false)
                    if (!scanning) connectStatus.text = "未连接"
                }
                ConnState.CONNECTING -> {
                    showPanel(false)
                    connectStatus.text = "连接中…"
                }
                ConnState.RECONNECTING -> {
                    showPanel(false)
                    connectStatus.text = "重连中…"
                }
                ConnState.ERROR -> {
                    showPanel(false)
                    connectStatus.text = "连接错误"
                }
            }
        }
    }

    /** 切换连接页/控制页；仅在连接状态变化时改可见性，避免重建页面。 */
    private fun showPanel(controlVisible: Boolean) {
        connectPanel.visibility = if (controlVisible) View.GONE else View.VISIBLE
        controlPanel.visibility = if (controlVisible) View.VISIBLE else View.GONE
    }

    private fun rebuildDeviceRows() {
        rebuildWifiRows()
        rebuildBluetoothRows()
    }

    private fun rebuildWifiRows() {
        if (!::wifiContainer.isInitialized) return
        wifiContainer.removeAllViews()
        if (devices.isEmpty()) {
            addColumnHintRow(wifiContainer,
                if (scanning) "正在扫描局域网内的电脑…" else "未发现电脑\n点右上角 + 手动输入地址")
            return
        }
        for (device in devices) {
            val row = buildDeviceRow(device.name) {
                connect(device.addr, device.port, device.pairingRequired, device.name)
            }
            wifiContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
            wifiContainer.addView(divider())
        }
    }

    private fun rebuildBluetoothRows() {
        if (!::btContainer.isInitialized) return
        btContainer.removeAllViews()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission()) {
            addColumnHintRow(btContainer, "需要蓝牙权限\n点击授权") { ensureBluetoothPermission() }
            return
        }
        val adapter = try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (_: Exception) {
            null
        }
        if (adapter == null) {
            addColumnHintRow(btContainer, "本机不支持经典蓝牙")
            return
        }
        if (!adapter.isEnabled) {
            addColumnHintRow(btContainer, "蓝牙未开启\n点击去系统设置开启") { openBluetoothSettings() }
            return
        }
        if (bondedComputers.isEmpty()) {
            addColumnHintRow(btContainer, "暂无已配对电脑\n请在系统蓝牙中配对电脑") { openBluetoothSettings() }
            return
        }
        if (reachableBluetooth.isEmpty() && !btProbing) {
            addColumnHintRow(btContainer, "未发现运行 PalmPad 的蓝牙电脑\n请确认电脑端已启动并开启蓝牙") {
                startBluetoothProbe()
            }
            return
        }
        for ((name, mac) in reachableBluetooth.toList()) {
            val row = buildDeviceRow(name) { connectBluetooth(mac, name) }
            btContainer.addView(row, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52)))
            btContainer.addView(divider())
        }
        if (btProbing && reachableBluetooth.isEmpty()) {
            addColumnHintRow(btContainer, "正在查找运行 PalmPad 的电脑…")
        }
    }

    private fun buildDeviceRow(name: String, onClick: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            background = rectRipple(0x22FFFFFF)
            isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(IconView(this, IconType.MONITOR, Palette.accent, 26, 18))
        row.addView(TextView(this).apply {
            text = name
            textSize = 14f
            setTextColor(Palette.textPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(10) })
        return row
    }

    private fun addColumnHintRow(container: LinearLayout, text: String, onClick: (() -> Unit)? = null) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 12f
            setTextColor(Palette.textSecondary)
            setPadding(dp(12), dp(14), dp(12), dp(14))
            setLineSpacing(0f, 1.2f)
            if (onClick != null) {
                isClickable = true
                background = rectRipple(0x22FFFFFF)
                setOnClickListener { onClick() }
            }
        }
        container.addView(tv, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        container.addView(divider())
    }

    private fun safeBluetoothName(device: BluetoothDevice): String =
        try {
            device.name?.takeIf { it.isNotBlank() } ?: device.address
        } catch (_: Exception) {
            device.address
        }

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: Exception) {
            toast("请到系统设置中打开蓝牙")
        }
    }

    private fun scanDevices() {
        if (scanning) return
        scanning = true
        runOnUiThread {
            connectStatus.text = "正在扫描局域网内的电脑…"
            if (::wifiContainer.isInitialized) rebuildWifiRows()
        }
        refreshBluetoothDevices()
        appendLog("开始扫描局域网…")
        lifecycleScope.launch {
            try {
                val result = DiscoveryClient(this@MainActivity).discover()
                devices.clear()
                devices.addAll(result.sortedBy { it.name })
                runOnUiThread {
                    rebuildDeviceRows()
                    connectStatus.text = if (result.isEmpty()) {
                        "未发现电脑，点击右上角 + 手动输入地址"
                    } else {
                        "发现 ${result.size} 台电脑"
                    }
                }
                appendLog(if (result.isEmpty()) "未发现电脑，可手动输入地址" else "发现 ${result.size} 台电脑")
            } catch (e: Exception) {
                runOnUiThread { connectStatus.text = "扫描失败: ${e.message}" }
                appendLog("扫描失败: ${e.message}")
            } finally {
                scanning = false
            }
        }
    }

    private fun connect(addr: String, port: Int, needsPairing: Boolean, displayName: String) {
        pendingDeviceName = displayName
        val code = if (store.isPaired(addr, port) || !needsPairing) null else ""
        client.connect(addr, port, code)
    }

    private fun hasBluetoothPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun ensureBluetoothPermission() {
        if (hasBluetoothPermission()) {
            refreshBluetoothDevices()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } catch (_: Exception) {
                refreshBluetoothDevices()
            }
        } else {
            refreshBluetoothDevices()
        }
    }

    /** 只保留可能是电脑的已配对设备（过滤耳机、音箱、车机等），并且排除纯 BLE 设备。 */
    private fun isLikelyComputer(device: BluetoothDevice): Boolean {
        return try {
            if (device.type == BluetoothDevice.DEVICE_TYPE_LE) return false
            val major = device.bluetoothClass?.majorDeviceClass ?: return true
            major == 0 || major == BluetoothClass.Device.Major.COMPUTER
        } catch (_: Exception) {
            false
        }
    }

    private fun refreshBluetoothDevices() {
        bondedComputers.clear()
        try {
            if (hasBluetoothPermission()) {
                val adapter = (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
                if (adapter != null && adapter.isEnabled) {
                    val bonded = adapter.bondedDevices ?: emptySet()
                    bondedComputers.addAll(bonded.filter { it.address?.isNotBlank() == true && isLikelyComputer(it) }
                        .sortedBy { safeBluetoothName(it) })
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        runOnUiThread {
            if (::btContainer.isInitialized) rebuildBluetoothRows()
        }
        startBluetoothProbe()
    }

    /**
     * 蓝牙探测：已配对电脑不一定在运行 PalmPad。逐个探测 SPP UUID 的 RFCOMM 连接，
     * 能连上的才说明桌面端正在监听，显示在蓝牙列。
     */
    private fun startBluetoothProbe() {
        btProbeJob?.cancel()
        btProbeJob = null
        reachableBluetooth.clear()
        btProbing = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBluetoothPermission()) {
            runOnUiThread { if (::btContainer.isInitialized) rebuildBluetoothRows() }
            return
        }
        val adapter = try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (_: Exception) {
            null
        }
        if (adapter == null || !adapter.isEnabled || bondedComputers.isEmpty()) {
            runOnUiThread { if (::btContainer.isInitialized) rebuildBluetoothRows() }
            return
        }
        val candidates = bondedComputers.map { it.address to safeBluetoothName(it) }
        btProbing = true
        runOnUiThread { if (::btContainer.isInitialized) rebuildBluetoothRows() }
        btProbeJob = lifecycleScope.launch {
            try {
                // 安卓蓝牙栈会串行化 ACL 连接尝试，离线设备每个要等约 5s。
                // 顺序探测“电脑类”已配对设备，找到一台真正运行 PalmPad 的即可停止。
                for ((mac, name) in candidates) {
                    val ok = probeRfcomm(mac)
                    if (ok) {
                        runOnUiThread {
                            if (reachableBluetooth.none { it.second == mac }) {
                                reachableBluetooth.add(name to mac)
                            }
                            if (::btContainer.isInitialized) rebuildBluetoothRows()
                        }
                        break
                    }
                }
            } finally {
                btProbing = false
                runOnUiThread { if (::btContainer.isInitialized) rebuildBluetoothRows() }
            }
        }
    }

    /**
     * 探测一个已配对设备是否在运行 PalmPad：尝试连接 SPP UUID，成功即说明桌面端在监听。
     * 用独立线程 + join 超时，避免阻塞的 connect 让协程结构一直等待。
     */
    private suspend fun probeRfcomm(mac: String): Boolean = withContext(Dispatchers.IO) {
        val adapter = try {
            (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        } catch (_: Exception) {
            null
        } ?: return@withContext false
        val socket = try {
            adapter.getRemoteDevice(mac).createRfcommSocketToServiceRecord(InputClient.SPP_UUID)
        } catch (_: Exception) {
            return@withContext false
        }
        val connected = java.util.concurrent.atomic.AtomicBoolean(false)
        val worker = Thread {
            try {
                socket.connect()
                connected.set(true)
            } catch (_: Exception) {
            }
        }.apply {
            isDaemon = true
            start()
        }
        try {
            worker.join(6500L)
            if (worker.isAlive) {
                try { socket.close() } catch (_: Exception) {
                }
                worker.join(600L)
            }
        } catch (_: InterruptedException) {
        } finally {
            try { socket.close() } catch (_: Exception) {
            }
        }
        Log.d("PalmPad", "蓝牙探测 $mac -> ${connected.get()}")
        connected.get()
    }

    private fun connectBluetooth(mac: String, displayName: String) {
        if (!hasBluetoothPermission()) {
            ensureBluetoothPermission()
            return
        }
        pendingDeviceName = displayName
        val code = if (store.isPaired(mac, 0)) null else ""
        client.connectBluetooth(mac, code)
    }

    private fun showPairingDialog() {
        if (isFinishing || isDestroyed) return
        // 单实例：重连或重复提示时不再叠出第二个配对弹窗。
        if (pairingDialog?.isShowing == true) return
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.pairing_hint)
            setHintTextColor(Palette.textDim)
            gravity = Gravity.CENTER
            textSize = 22f
            setTextColor(Palette.textPrimary)
        }
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            setPadding(pad, dp(8), pad, 0)
            addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pairing_title)
            .setMessage("请输入电脑端显示的 6 位配对码")
            .setView(box)
            .setCancelable(false)
            .setPositiveButton(R.string.confirm, null)
            .setNegativeButton("取消") { _, _ ->
                dismissPairingDialog()
                client.disconnect()
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = input.text.toString().trim()
                if (code.length != 6) {
                    Toast.makeText(this, "配对码需为 6 位", Toast.LENGTH_SHORT).show()
                } else {
                    dismissPairingDialog()
                    client.submitPairingCode(code)
                }
            }
        }
        dialog.setOnDismissListener {
            if (pairingDialog === dialog) pairingDialog = null
        }
        pairingDialog = dialog
        dialog.show()
    }

    private fun dismissPairingDialog() {
        val d = pairingDialog
        pairingDialog = null
        try {
            if (d?.isShowing == true) d.dismiss()
        } catch (_: Exception) {
        }
    }

    private fun showManualDialog() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "例如 192.168.1.10:8765"
            setHintTextColor(Palette.textDim)
            setText("192.168.1.10:8765")
            setTextColor(Palette.textPrimary)
        }
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            setPadding(pad, dp(8), pad, 0)
            addView(input, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.manual_hint)
            .setView(box)
            .setPositiveButton(R.string.connect) { _, _ ->
                val parts = input.text.toString().trim().split(":")
                if (parts.size == 2) {
                    val port = parts[1].toIntOrNull() ?: 8765
                    connect(parts[0], port, needsPairing = true, displayName = parts[0])
                } else {
                    Toast.makeText(this, "格式应为 IP:端口", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSettingsDialog() {
        // 锁定状态下禁止打开设置/调节灵敏度，避免误触修改
        if (touchLocked) {
            toast("触控已锁定，请先点顶部锁图标解锁后再调设置")
            return
        }
        if (isDouyinModeLocked()) {
            warnDouyinModeLocked()
            return
        }
        val pad = dp(20)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val label = TextView(this).apply {
            text = "指针灵敏度"
            textSize = 15f
            setTextColor(Palette.textPrimary)
        }
        val value = TextView(this).apply {
            text = getString(R.string.sensitivity_value, settings.sensitivity)
            textSize = 15f
            setTextColor(Palette.accent)
        }
        row.addView(label, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(value)
        box.addView(row)

        val seekBar = SeekBar(this).apply {
            max = 175 // 25..200 对应 0.25x..2.0x
            progress = settings.sensitivityPercent - 25
            progressTintList = ColorStateList.valueOf(Palette.accent)
            thumbTintList = ColorStateList.valueOf(Palette.accent)
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (touchLocked || isDouyinModeLocked()) return
                settings.sensitivityPercent = progress + 25
                touchpad.sensitivity = settings.sensitivity
                if (::douyinTouchpad.isInitialized) {
                    douyinTouchpad.sensitivity = settings.sensitivity
                }
                value.text = getString(R.string.sensitivity_value, settings.sensitivity)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        box.addView(seekBar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))

        val hint = TextView(this).apply {
            text = "右侧滑动区：上滑或点 ▲ 切下一个视频，下滑或点 ▼ 切上一个视频；" +
                "拖动中间分隔条可调节宽度（最大半屏），宽度会自动保存。"
            textSize = 13f
            setTextColor(Palette.textSecondary)
            setLineSpacing(0f, 1.25f)
            setPadding(0, dp(8), 0, dp(4))
        }
        box.addView(hint)

        AlertDialog.Builder(this)
            .setTitle("触控板设置")
            .setView(box)
            .setPositiveButton("完成", null)
            .show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun appendLog(message: String) {
        Log.d("PalmPad", message)
    }

    override fun onDestroy() {
        dismissPairingDialog()
        client.disconnect()
        super.onDestroy()
    }
}
