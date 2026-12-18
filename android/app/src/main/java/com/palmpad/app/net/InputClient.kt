package com.palmpad.app.net

import android.util.Log
import com.palmpad.app.pairing.PairingStore
import com.palmpad.app.protocol.ErrorMsg
import com.palmpad.app.protocol.Hello
import com.palmpad.app.protocol.HelloAck
import com.palmpad.app.protocol.Message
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
import java.util.concurrent.TimeUnit

enum class ConnState { IDLE, CONNECTING, ONLINE, RECONNECTING, ERROR }

/**
 * 单例输入客户端：封装 OkHttp WebSocket，负责连接、hello/配对握手、心跳与重连。
 * 两个模式页面共享同一实例（对应架构文档 InputClient）。
 */
class InputClient(
    private val store: PairingStore,
    private val scope: CoroutineScope,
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
    }

    /** 连接指定电脑；pendingCode 非空时为首次配对流程。 */
    fun connect(addr: String, port: Int, code: String? = null) {
        manualStop = false
        targetAddr = addr
        targetPort = port
        pendingCode = code
        retryCount = 0
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        val old = webSocket
        webSocket = null
        old?.cancel()
        openSocket()
    }

    private fun openSocket() {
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
            is Pong -> { /* 心跳回显，可用于测延迟 */ }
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

    fun send(msg: Message): Boolean = webSocket?.send(msg.toJson()) ?: false

    private fun startHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(2000)
                if (!send(Ping(System.currentTimeMillis()))) break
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
