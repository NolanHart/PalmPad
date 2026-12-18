package com.palmpad.app.protocol

import org.json.JSONObject

/** 协议 v1 消息模型，对应 docs/03-通信协议.md，与 Desktop 端字段一致。 */
sealed interface Message {
    val type: String
    fun toJson(): String
}

// ---------- UDP 发现 ----------

data class Discover(val v: Int = 1) : Message {
    override val type = "discover"
    override fun toJson() = JSONObject().put("type", type).put("v", v).toString()
}

data class DiscoverAck(
    val addr: String,
    val port: Int,
    val device: String,
    val pairingRequired: Boolean,
) {
    companion object {
        fun from(json: JSONObject) = DiscoverAck(
            addr = json.optString("addr"),
            port = json.optInt("port", 8765),
            device = json.optString("device"),
            pairingRequired = json.optBoolean("pairing_required", true),
        )
    }
}

// ---------- WebSocket 客户端 -> 服务端 ----------

data class Hello(val deviceId: String, val device: String, val version: Int = 1) : Message {
    override val type = "hello"
    override fun toJson() = JSONObject()
        .put("type", type).put("version", version)
        .put("device_id", deviceId).put("device", device).toString()
}

data class Pair(val deviceId: String, val code: String) : Message {
    override val type = "pair"
    override fun toJson() = JSONObject()
        .put("type", type).put("device_id", deviceId).put("code", code).toString()
}

data class Move(val dx: Int, val dy: Int) : Message {
    override val type = "move"
    // 高频消息：直接字符串拼接，避免每帧创建 JSONObject 的开销。
    override fun toJson() = "{\"type\":\"move\",\"dx\":$dx,\"dy\":$dy}"
}

/** 将鼠标移动到主屏幕的归一化坐标（x/y ∈ [0,1]）；用于打开评论区/作者主页后自动聚焦。 */
data class MoveTo(val x: Double, val y: Double) : Message {
    override val type = "move_to"
    override fun toJson() = "{\"type\":\"move_to\",\"x\":$x,\"y\":$y}"
}

data class Click(val button: String = "left", val action: String = "tap") : Message {
    override val type = "click"
    override fun toJson() = JSONObject().put("type", type).put("button", button).put("action", action).toString()
}

data class Scroll(val lines: Int) : Message {
    override val type = "scroll"
    override fun toJson() = JSONObject().put("type", type).put("lines", lines).toString()
}

data class Volume(val action: String) : Message {
    override val type = "volume"
    override fun toJson() = JSONObject().put("type", type).put("action", action).toString()
}

data class KeyMsg(val code: String, val action: String = "tap") : Message {
    override val type = "key"
    override fun toJson() = JSONObject().put("type", type).put("code", code).put("action", action).toString()
}

data class TextMsg(val text: String) : Message {
    override val type = "text"
    override fun toJson() = JSONObject().put("type", type).put("text", text).toString()
}

data class Ping(val t: Long) : Message {
    override val type = "ping"
    override fun toJson() = JSONObject().put("type", type).put("t", t).toString()
}

// ---------- WebSocket 服务端 -> 客户端 ----------

data class HelloAck(val ok: Boolean, val version: Int, val hint: String?, val reason: String?) {
    companion object {
        fun from(json: JSONObject) = HelloAck(
            ok = json.optBoolean("ok"),
            version = json.optInt("version", 1),
            hint = json.optString("hint").ifEmpty { null },
            reason = json.optString("reason").ifEmpty { null },
        )
    }
}

data class Pong(val t: Long) {
    companion object {
        fun from(json: JSONObject) = Pong(json.optLong("t"))
    }
}

data class ErrorMsg(val code: Int, val message: String) {
    companion object {
        fun from(json: JSONObject) = ErrorMsg(json.optInt("code"), json.optString("message"))
    }
}

/** 解析服务端下发的文本帧；未知 type 返回 null。 */
object ServerMessage {
    fun parse(text: String): Any? = try {
        val json = JSONObject(text)
        when (json.optString("type")) {
            "hello_ack" -> HelloAck.from(json)
            "pong" -> Pong.from(json)
            "error" -> ErrorMsg.from(json)
            else -> null
        }
    } catch (e: Exception) {
        null
    }
}
