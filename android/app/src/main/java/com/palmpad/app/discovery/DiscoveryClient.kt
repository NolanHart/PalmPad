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
import java.nio.charset.StandardCharsets

/**
 * UDP 广播发现：
 * - 绑定 WiFi 本机 IP（避免多网络接口下从蜂窝网发出）；
 * - 同时向子网定向广播与 255.255.255.255 发 discover，多轮重发抗丢包；
 * - 收集 discover_ack 并按 addr 去重。
 * 对应 docs/03-通信协议.md 第 2 节。
 */
class DiscoveryClient(private val context: Context) {

    data class Device(val addr: String, val port: Int, val name: String, val pairingRequired: Boolean)

    suspend fun discover(timeoutMs: Long = 3000): List<Device> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, Device>()
        val localIp = findWifiIpv4()
        Log.d(TAG, "本机 WiFi IP = $localIp")

        val socket = try {
            if (localIp != null) DatagramSocket(InetSocketAddress(localIp, 0))
            else DatagramSocket()
        } catch (e: Exception) {
            Log.w(TAG, "绑定本地 IP 失败，改用默认 socket: ${e.message}")
            DatagramSocket()
        }
        socket.broadcast = true
        socket.soTimeout = 400

        try {
            val payload = Discover().toJson().toByteArray(StandardCharsets.UTF_8)
            val targets = broadcastTargets()
            Log.d(TAG, "广播目标: ${targets.joinToString()}")

            // 多轮发送：部分路由器/系统对首次广播丢包，重复 3 轮提升命中。
            repeat(3) { round ->
                for (target in targets) {
                    try {
                        socket.send(DatagramPacket(payload, payload.size, target, PORT))
                    } catch (e: Exception) {
                        Log.w(TAG, "第 ${round + 1} 轮广播到 $target 失败: ${e.message}")
                    }
                }
                if (round < 2) Thread.sleep(250)
            }

            val deadline = System.currentTimeMillis() + timeoutMs
            val buf = ByteArray(2048)
            while (System.currentTimeMillis() < deadline) {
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
                } catch (_: java.net.SocketTimeoutException) {
                    // 单轮接收超时，继续直到总截止时间。
                } catch (e: Exception) {
                    Log.w(TAG, "解析发现应答失败: ${e.message}")
                }
            }
            Log.d(TAG, "发现完成，共 ${found.size} 台")
        } finally {
            socket.close()
        }
        found.values.toList()
    }

    /** 广播目标：定向广播优先（真机更可靠），外加全局广播兜底。 */
    private fun broadcastTargets(): List<InetAddress> {
        val result = LinkedHashSet<InetAddress>()
        val ip = findWifiIpv4()
        val mask = findWifiPrefix()
        if (ip != null && mask != null && mask in 0..32) {
            val ipInt = toInt(ip.getAddress())
            val wildcard = if (mask == 32) 0 else (0xFFFFFFFF.toInt() ushr mask)
            val broadcast = ipInt or wildcard
            try {
                result.add(InetAddress.getByAddress(intToBytes(broadcast)))
            } catch (e: Exception) {
                Log.w(TAG, "计算定向广播失败: ${e.message}")
            }
        }
        try { result.add(InetAddress.getByName("255.255.255.255")) } catch (_: Exception) {}
        if (result.isEmpty()) result.add(InetAddress.getByName("255.255.255.255"))
        return result.toList()
    }

    private fun findWifiIpv4(): InetAddress? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return null
            val caps = cm.getNetworkCapabilities(network) ?: return null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
            val link = cm.getLinkProperties(network) ?: return null
            for (la: LinkAddress in link.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) return addr
            }
        } catch (e: Exception) {
            Log.w(TAG, "获取 WiFi IP 失败: ${e.message}")
        }
        return null
    }

    private fun findWifiPrefix(): Int? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return null
            val link = cm.getLinkProperties(network) ?: return null
            for (la: LinkAddress in link.linkAddresses) {
                if (la.address is Inet4Address && !la.address.isLoopbackAddress) return la.prefixLength
            }
        } catch (_: Exception) {}
        return null
    }

    private fun toInt(bytes: ByteArray): Int =
        ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)

    private fun intToBytes(v: Int): ByteArray = byteArrayOf(
        (v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    companion object {
        private const val TAG = "DiscoveryClient"
        private const val PORT = 8766
    }
}
