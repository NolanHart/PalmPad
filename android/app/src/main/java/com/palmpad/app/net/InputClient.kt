package com.palmpad.app.net

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import com.palmpad.app.pairing.PairingStore
import com.palmpad.app.protocol.ErrorMsg
import com.palmpad.app.protocol.Hello
import com.palmpad.app.protocol.HelloAck
import com.palmpad.app.protocol.Message
import com.palmpad.app.protocol.Move
import com.palmpad.app.protocol.Pair
import com.palmpad.app.protocol.Ping
import com.palmpad.app.protocol.Pong
import com.palmpad.app.protocol.ServerMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit

enum class ConnState { IDLE, CONNECTING, ONLINE, RECONNECTING, ERROR }

/**
 * 单例输入客户端：封装 OkHttp WebSocket，负责连接、hello/配对握手、心跳与重连。
 * 两个模式页面共享同一实例（对应架构文档 InputClient）。
 */
class InputClient(
    private val store: PairingStore,
    private val scope: CoroutineScope,
    private val appContext: Context,
) {
    private val http = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS) // WebSocket 由心跳自行管理超时
        .connectTimeout(5, TimeUnit.SECONDS)
        .socketFactory(NoDelaySocketFactory()) // 关闭 Nagle，降低小包收发延迟
        .build()

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var targetAddr: String = ""
    private var targetPort: Int = 8765
    private var pendingCode: String? = null
    private var retryCount = 0
    private var manualStop = true

    // 蓝牙 RFCOMM 传输（与 Wi-Fi WebSocket 二选一）
    private var useBluetooth = false
    private var btSocket: BluetoothSocket? = null
    private val btLock = Object()
    private var btOutput: OutputStream? = null
    private var btWriterThread: Thread? = null
    private var btRunning = false
    private val btOutbox = ArrayDeque<String>()
    private var btPendingDx = 0
    private var btPendingDy = 0
    private var btHasPendingMove = false

    /** 连接代次：每次打开/断开递增，旧连接的回调一律忽略，避免并发连接互相干扰。 */
    private var socketSeq = 0

    @Volatile
    var state: ConnState = ConnState.IDLE
        private set

    var listener: Listener? = null

    interface Listener {
        fun onState(state: ConnState)
        fun onLog(message: String)
        fun onPairingRequired()
        fun onConnected()
        fun onError(code: Int, message: String)
        /** 心跳 RTT（毫秒），用于界面延迟显示。 */
        fun onLatency(ms: Int) {}
    }

    /** 连接指定电脑（Wi-Fi WebSocket）；pendingCode 非空时为首次配对流程。 */
    fun connect(addr: String, port: Int, code: String? = null) {
        manualStop = false
        useBluetooth = false
        targetAddr = addr
        targetPort = port
        pendingCode = code
        retryCount = 0
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        socketSeq++
        closeBluetoothSocket()
        val old = webSocket
        webSocket = null
        old?.cancel()
        openSocket()
    }

    /** 通过经典蓝牙 RFCOMM（SPP）连接已配对的电脑；mac 为电脑蓝牙 MAC。 */
    fun connectBluetooth(mac: String, code: String? = null) {
        manualStop = false
        useBluetooth = true
        targetAddr = mac
        targetPort = 0
        pendingCode = code
        retryCount = 0
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        socketSeq++
        val old = webSocket
        webSocket = null
        old?.cancel()
        closeBluetoothSocket()
        openSocket()
    }

    private fun openSocket() {
        if (useBluetooth) {
            openBluetooth()
            return
        }
        val seq = ++socketSeq
        setState(ConnState.CONNECTING)
        val url = "ws://$targetAddr:$targetPort"
        listener?.onLog("连接 $url")
        val request = Request.Builder().url(url).build()
        webSocket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (seq != socketSeq) return
                listener?.onLog("WebSocket 已打开，发送 hello")
                // 握手及等待配对码期间也发心跳，避免服务端 6s 无消息超时断开导致弹窗重弹。
                startHeartbeat()
                val paired = store.isPaired(targetAddr, targetPort)
                send(Hello(store.deviceId, store.deviceName))
                listener?.onLog(if (paired) "本机已记录该电脑，等待确认" else "本机未配对，等待服务端要求配对码")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (seq != socketSeq) return
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (seq != socketSeq) return
                listener?.onLog("连接失败: ${t.message}")
                this@InputClient.webSocket = null
                heartbeatJob?.cancel()
                if (!manualStop) scheduleReconnect()
                else setState(ConnState.IDLE)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (seq != socketSeq) return
                listener?.onLog("连接关闭: $code $reason")
                this@InputClient.webSocket = null
                heartbeatJob?.cancel()
                if (!manualStop) scheduleReconnect()
                else setState(ConnState.IDLE)
            }
        })
    }

    private fun openBluetooth() {
        val seq = ++socketSeq
        setState(ConnState.CONNECTING)
        listener?.onLog("蓝牙连接 $targetAddr")
        scope.launch(Dispatchers.IO) {
            try {
                val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE)
                    as? BluetoothManager)?.adapter
                if (adapter == null || !adapter.isEnabled) {
                    throw IllegalStateException("蓝牙不可用或未开启")
                }
                val device = adapter.getRemoteDevice(targetAddr)
                try {
                    adapter.cancelDiscovery()
                } catch (_: Exception) {
                }
                val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
                try {
                    socket.connect()
                } catch (e: Exception) {
                    try { socket.close() } catch (_: Exception) {
                    }
                    throw e
                }
                if (seq != socketSeq) {
                    try { socket.close() } catch (_: Exception) {
                    }
                    return@launch
                }
                btSocket = socket
                startBluetoothWriter(socket.outputStream)
                listener?.onLog("蓝牙已连接，发送 hello")
                startHeartbeat()
                val paired = store.isPaired(targetAddr, targetPort)
                send(Hello(store.deviceId, store.deviceName))
                listener?.onLog(if (paired) "本机已记录该电脑，等待确认" else "本机未配对，等待服务端要求配对码")

                val input = socket.inputStream
                val buffer = ByteArray(4096)
                val pending = ByteArrayOutputStream()
                while (seq == socketSeq) {
                    val n = try {
                        input.read(buffer)
                    } catch (_: Exception) {
                        -1
                    }
                    if (n <= 0) break
                    pending.write(buffer, 0, n)
                    val bytes = pending.toByteArray()
                    var start = 0
                    for (i in bytes.indices) {
                        if (bytes[i] == '\n'.code.toByte()) {
                            val line = String(bytes, start, i - start, Charsets.UTF_8).trimEnd('\r')
                            start = i + 1
                            if (line.isNotEmpty() && seq == socketSeq) handleMessage(line)
                        }
                    }
                    if (start > 0) {
                        pending.reset()
                        if (start < bytes.size) pending.write(bytes, start, bytes.size - start)
                    }
                    if (pending.size() > (1 shl 20)) break
                }
                if (seq == socketSeq) {
                    listener?.onLog("蓝牙连接关闭")
                    closeBluetoothSocket()
                    heartbeatJob?.cancel()
                    if (!manualStop) scheduleReconnect() else setState(ConnState.IDLE)
                }
            } catch (e: Exception) {
                if (seq != socketSeq) return@launch
                listener?.onLog("蓝牙连接失败: ${e.message}")
                closeBluetoothSocket()
                heartbeatJob?.cancel()
                if (!manualStop) scheduleReconnect() else setState(ConnState.IDLE)
            }
        }
    }

    /**
     * 蓝牙专用写线程：合并连续 Move（8ms 窗口，最高约 125 条/秒）并把多条待发消息合并为一次写入 + flush，
     * 减少 RFCOMM 小包数量，显著降低蓝牙通道的排队延迟。非 Move 消息（点击/按键/心跳等）会先冲掉之前的 Move，保证顺序。
     */
    private fun startBluetoothWriter(output: OutputStream) {
        synchronized(btLock) {
            btOutput = output
            btOutbox.clear()
            btPendingDx = 0
            btPendingDy = 0
            btHasPendingMove = false
            btRunning = true
        }
        val thread = Thread({
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
            } catch (_: Exception) {
            }
            try {
                while (true) {
                    var batch: String? = null
                    synchronized(btLock) {
                        while (btRunning && btOutbox.isEmpty() && !btHasPendingMove) {
                            btLock.wait()
                        }
                        if (!btRunning) return@Thread
                        if (btOutbox.isEmpty() && btHasPendingMove) {
                            // 合并窗口：固定等待最多 8ms，期间到达的 Move 继续累加，到点后合并为一条消息。
                            // 若期间有非 Move 消息进入 outbox，则立刻结束等待并优先发送。
                            val deadline = System.nanoTime() + 8_000_000L
                            while (btRunning && btOutbox.isEmpty() && btHasPendingMove) {
                                val remainingNs = deadline - System.nanoTime()
                                if (remainingNs <= 0L) break
                                btLock.wait(remainingNs / 1_000_000L, (remainingNs % 1_000_000L).toInt())
                            }
                        }
                        if (!btRunning) return@Thread
                        if (btOutbox.isEmpty() && btHasPendingMove) {
                            val dx = btPendingDx
                            val dy = btPendingDy
                            btPendingDx = 0
                            btPendingDy = 0
                            btHasPendingMove = false
                            if (dx != 0 || dy != 0) {
                                btOutbox.addLast("{\"type\":\"move\",\"dx\":$dx,\"dy\":$dy}")
                            }
                        }
                        if (btOutbox.isEmpty()) continue
                        val sb = StringBuilder()
                        while (btOutbox.isNotEmpty()) {
                            sb.append(btOutbox.removeFirst()).append('\n')
                        }
                        batch = sb.toString()
                    }
                    val data = batch ?: continue
                    try {
                        output.write(data.toByteArray(Charsets.UTF_8))
                        output.flush()
                    } catch (_: Exception) {
                        // 写失败由读循环发现断线并触发重连
                        return@Thread
                    }
                }
            } catch (_: InterruptedException) {
            }
        }, "PalmPad-BtWriter").apply {
            isDaemon = true
            start()
        }
        synchronized(btLock) {
            btWriterThread = thread
        }
    }

    private fun closeBluetoothSocket() {
        val output: OutputStream?
        val thread: Thread?
        synchronized(btLock) {
            btRunning = false
            btOutbox.clear()
            btPendingDx = 0
            btPendingDy = 0
            btHasPendingMove = false
            output = btOutput
            btOutput = null
            thread = btWriterThread
            btWriterThread = null
            btLock.notifyAll()
        }
        try { thread?.join(200L) } catch (_: InterruptedException) {
        }
        try { output?.close() } catch (_: Exception) {
        }
        val socket = btSocket
        btSocket = null
        try { socket?.close() } catch (_: Exception) {
        }
    }

    private fun handleMessage(text: String) {
        when (val msg = ServerMessage.parse(text)) {
            is HelloAck -> {
                if (msg.ok) {
                    store.markPaired(targetAddr, targetPort)
                    setState(ConnState.ONLINE)
                    listener?.onConnected()
                    listener?.onLog("握手成功（${msg.hint ?: "connected"}）")
                } else if (msg.reason == "pairing_required") {
                    setState(ConnState.CONNECTING)
                    val code = pendingCode
                    if (code.isNullOrBlank()) {
                        listener?.onPairingRequired()
                        listener?.onLog("服务端要求配对码")
                    } else {
                        send(Pair(store.deviceId, code))
                        listener?.onLog("已发送配对码")
                    }
                }
            }
            is Pong -> {
                val rtt = (System.currentTimeMillis() - msg.t).coerceAtLeast(0L).toInt()
                if (useBluetooth) Log.d(TAG, "蓝牙 RTT ${rtt}ms")
                listener?.onLatency(rtt)
            }
            is ErrorMsg -> {
                if (msg.code == 2002) pendingCode = ""
                listener?.onError(msg.code, msg.message)
                listener?.onLog("服务端错误 ${msg.code}: ${msg.message}")
            }
            else -> listener?.onLog("未知消息: $text")
        }
    }

    /** 用户在配对对话框输入码后调用，发送 pair 消息。 */
    fun submitPairingCode(code: String) {
        pendingCode = code
        send(Pair(store.deviceId, code))
        listener?.onLog("已发送配对码")
    }

    fun send(msg: Message): Boolean {
        if (useBluetooth) {
            synchronized(btLock) {
                if (!btRunning || btOutput == null) return false
                if (msg is Move) {
                    // 累积位移，由写线程在合并窗口到期后一次发出
                    btPendingDx += msg.dx
                    btPendingDy += msg.dy
                    btHasPendingMove = true
                    btLock.notifyAll()
                    return true
                }
                // 非 Move 消息：先把之前累积的位移冲进队列，保证“先移动再点击”的顺序
                if (btHasPendingMove) {
                    if (btPendingDx != 0 || btPendingDy != 0) {
                        btOutbox.addLast("{\"type\":\"move\",\"dx\":$btPendingDx,\"dy\":$btPendingDy}")
                    }
                    btPendingDx = 0
                    btPendingDy = 0
                    btHasPendingMove = false
                }
                btOutbox.addLast(msg.toJson())
                btLock.notifyAll()
                return true
            }
        }
        return webSocket?.send(msg.toJson()) ?: false
    }

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            // 蓝牙经典链路易进入 sniff 省电模式带来上百毫秒延迟；用更密的保活心跳让链路保持活跃，
            // Wi-Fi 仍保持 2s 一次心跳。
            val interval = if (useBluetooth) 300L else 2000L
            while (true) {
                if (!send(Ping(System.currentTimeMillis()))) break
                delay(interval)
            }
        }
    }

    private fun scheduleReconnect() {
        heartbeatJob?.cancel()
        if (reconnectJob?.isActive == true) return
        // 重连后需要重新输入配对码，避免自动重发上一次可能错误的码。
        pendingCode = ""
        reconnectJob = scope.launch(Dispatchers.IO) {
            retryCount++
            val backoff = minOf(500L * (1 shl (retryCount - 1)), 5000L)
            setState(ConnState.RECONNECTING)
            listener?.onLog("${backoff}ms 后重连（第 $retryCount 次）")
            delay(backoff)
            openSocket()
        }
    }

    fun disconnect() {
        manualStop = true
        socketSeq++
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        closeBluetoothSocket()
        val old = webSocket
        webSocket = null
        old?.close(1000, "user disconnect")
        setState(ConnState.IDLE)
    }

    private fun setState(s: ConnState) {
        state = s
        listener?.onState(s)
    }

    companion object {
        private const val TAG = "InputClient"

        /** 经典蓝牙串口（SPP）服务 UUID，与电脑端 BluetoothServer 保持一致。 */
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

/**
 * OkHttp 4.x 默认不设置 TCP_NODELAY，高频小包（每次触摸移动一条消息）会因 Nagle
 * 合并等待产生额外延迟。连接建立后立即把 tcpNoDelay 置 true。
 */
private class NoDelaySocketFactory : javax.net.SocketFactory() {
    override fun createSocket(): java.net.Socket = noDelaySocket()

    override fun createSocket(host: String?, port: Int): java.net.Socket =
        noDelaySocket().apply { connect(java.net.InetSocketAddress(host, port)) }

    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket =
        noDelaySocket().apply {
            bind(java.net.InetSocketAddress(localHost, localPort))
            connect(java.net.InetSocketAddress(host, port))
        }

    override fun createSocket(host: java.net.InetAddress?, port: Int): java.net.Socket =
        noDelaySocket().apply { connect(java.net.InetSocketAddress(host, port)) }

    override fun createSocket(
        address: java.net.InetAddress?, port: Int,
        localAddress: java.net.InetAddress?, localPort: Int,
    ): java.net.Socket = noDelaySocket().apply {
        bind(java.net.InetSocketAddress(localAddress, localPort))
        connect(java.net.InetSocketAddress(address, port))
    }

    private fun noDelaySocket(): java.net.Socket = object : java.net.Socket() {
        override fun connect(endpoint: java.net.SocketAddress?, timeout: Int) {
            super.connect(endpoint, timeout)
            try {
                tcpNoDelay = true
            } catch (_: Exception) {
            }
        }
    }
}
