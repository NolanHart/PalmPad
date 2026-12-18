package com.palmpad.app.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.util.Log
import com.palmpad.app.protocol.Discover
import com.palmpad.app.protocol.DiscoverAck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets

/**
 * UDP 广播发现：
 * - 采集所有可能的局域网端点：当前默认网络（WiFi/以太网）以及枚举到的私有网卡（覆盖“手机开热点给电脑用”的 AP 网卡）；
 * - 每个端点单独绑定本机 IP，向该网段的定向广播与 255.255.255.255 发 discover，多轮重发抗丢包；
 * - 收集 discover_ack 并按 addr 去重。
 * 对应 docs/03-通信协议.md 第 2 节。
 */
class DiscoveryClient(private val context: Context) {

    data class Device(val addr: String, val port: Int, val name: String, val pairingRequired: Boolean)

    private data class LocalEndpoint(val address: InetAddress, val prefix: Int)

    suspend fun discover(timeoutMs: Long = 3000): List<Device> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, Device>()
        val endpoints = findLanEndpoints()
        Log.d(TAG, "本机 LAN 端点: " + endpoints.joinToString { "${it.address.hostAddress}/${it.prefix}" })

        val sockets = mutableListOf<Pair<DatagramSocket, LocalEndpoint?>>()
        if (endpoints.isEmpty()) {
            try {
                sockets.add(DatagramSocket() to null)
            } catch (e: Exception) {
                Log.w(TAG, "创建默认 socket 失败: ${e.message}")
            }
        } else {
            for (ep in endpoints) {
                try {
                    sockets.add(DatagramSocket(InetSocketAddress(ep.address, 0)) to ep)
                } catch (e: Exception) {
                    Log.w(TAG, "绑定 ${ep.address.hostAddress} 失败: ${e.message}")
                }
            }
            if (sockets.isEmpty()) {
                try {
                    sockets.add(DatagramSocket() to endpoints.first())
                } catch (_: Exception) {
                }
            }
        }
        if (sockets.isEmpty()) return@withContext emptyList()

        for ((socket, _) in sockets) {
            try {
                socket.broadcast = true
                socket.soTimeout = 100
            } catch (_: Exception) {
            }
        }

        try {
            val payload = Discover().toJson().toByteArray(StandardCharsets.UTF_8)
            val targetsBySocket = sockets.map { (socket, ep) ->
                val targets = broadcastTargets(ep)
                Log.d(TAG, "端点 ${ep?.address?.hostAddress ?: "default"} 广播目标: ${targets.joinToString()}")
                socket to targets
            }

            // 多轮发送：部分路由器/系统对首次广播丢包，重复 3 轮提升命中。
            repeat(3) { round ->
                for ((socket, targets) in targetsBySocket) {
                    for (target in targets) {
                        try {
                            socket.send(DatagramPacket(payload, payload.size, target, PORT))
                        } catch (e: Exception) {
                            if (round == 0) Log.w(TAG, "广播到 $target 失败: ${e.message}")
                        }
                    }
                }
                if (round < 2) Thread.sleep(250)
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
                for ((socket, _) in sockets) {
                    try {
                        val reply = DatagramPacket(buf, buf.size)
                        socket.receive(reply)
                        val text = String(reply.data, reply.offset, reply.length, StandardCharsets.UTF_8)
                        val json = JSONObject(text)
                        if (json.optString("type") != "discover_ack" || json.optInt("v", -1) != 1) continue
                        val ack = DiscoverAck.from(json)
                        if (!found.containsKey(ack.addr)) {
                            found[ack.addr] = Device(ack.addr, ack.port, ack.device, ack.pairingRequired)
                            Log.d(TAG, "发现设备: ${ack.device} @ ${ack.addr}:${ack.port}")
                        }
                    } catch (_: SocketTimeoutException) {
                        // 单次接收超时，轮到下一个 socket / 下一轮直到总截止时间
                    } catch (e: Exception) {
                        Log.w(TAG, "解析发现应答失败: ${e.message}")
                    }
                }
            }
            Log.d(TAG, "发现完成，共 ${found.size} 台")
        } finally {
            for ((socket, _) in sockets) {
                try { socket.close() } catch (_: Exception) {
                }
            }
        }
        found.values.toList()
    }

    /** 广播目标：定向广播优先（真机更可靠），外加全局广播兜底。 */
    private fun broadcastTargets(endpoint: LocalEndpoint?): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        if (endpoint != null) {
            val mask = endpoint.prefix
            if (mask in 0..32) {
                val ipInt = toInt(endpoint.address.address)
                val wildcard = if (mask == 32) 0 else (0xFFFFFFFF.toInt() ushr mask)
                val broadcast = ipInt or wildcard
                try {
                    result.add(InetAddress.getByAddress(intToBytes(broadcast)))
                } catch (e: Exception) {
                    Log.w(TAG, "计算定向广播失败: ${e.message}")
                }
            }
        }
        try { result.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        if (result.isEmpty()) result.add(InetAddress.getByName("255.255.255.255"))
        return result.toList()
    }

    /** 当前默认网络是 WiFi/以太网时取它的 IPv4 与前缀。 */
    private fun activeWifiEndpoint(): LocalEndpoint? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
            val link = cm.getLinkProperties(network) ?: return null
            for (la: LinkAddress in link.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return LocalEndpoint(addr, la.prefixLength)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "获取当前 WiFi IP 失败: ${e.message}")
        }
        return null
    }

    /**
     * 枚举局域网端点：默认 WiFi/以太网 + 其它私有 IPv4 网卡。
     * 手机开热点时默认网络往往是蜂窝数据，但热点 AP 网卡（wlan0/swlan0/ap0 等）有私有地址，需要单独发现。
     */
    private fun findLanEndpoints(): List<LocalEndpoint> {
        val result = LinkedHashMap<String, LocalEndpoint>()
        activeWifiEndpoint()?.let { ep ->
            result[ep.address.hostAddress ?: ""] = ep
        }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val name = nif.name.lowercase()
                    if (EXCLUDED_INTERFACES.any { name.startsWith(it) }) continue
                    for (ia in nif.interfaceAddresses) {
                        val addr = ia.address
                        if (addr is Inet4Address && !addr.isLoopbackAddress && isPrivateIpv4(addr)) {
                            val key = addr.hostAddress ?: continue
                            if (!result.containsKey(key)) {
                                result[key] = LocalEndpoint(addr, ia.networkPrefixLength.toInt())
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "枚举网络接口失败: ${e.message}")
        }
        return result.values.toList()
    }

    private fun isPrivateIpv4(addr: Inet4Address): Boolean {
        val bytes = addr.address
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return b0 == 10 ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168)
    }

    private fun toInt(bytes: ByteArray): Int =
        ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)

    private fun intToBytes(v: Int): ByteArray = byteArrayOf(
        (v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    companion object {
        private const val TAG = "DiscoveryClient"
        private const val PORT = 8766
        private val EXCLUDED_INTERFACES = listOf(
            "rmnet", "ccmni", "pdp", "ppp", "tun", "dummy", "lo", "sit", "ip6tnl", "gre", "erspan"
        )
    }
}
