using System.Text.Json;
using System.Text.Json.Serialization;

namespace PalmPad.Desktop.Protocol;

/// <summary>协议 v1 消息基类。字段定义对应 docs/03-通信协议.md。</summary>
public interface IMessage
{
    string Type { get; }
}

// ---------- UDP 发现（端口 8766） ----------

public sealed record DiscoverMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "discover";
    [JsonPropertyName("v")] public int V { get; init; } = 1;
}

public sealed record DiscoverAckMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "discover_ack";
    [JsonPropertyName("v")] public int V { get; init; } = 1;
    [JsonPropertyName("addr")] public string Addr { get; init; } = "";
    [JsonPropertyName("port")] public int Port { get; init; }
    [JsonPropertyName("device")] public string Device { get; init; } = "";
    [JsonPropertyName("pairing_required")] public bool PairingRequired { get; init; }
}

// ---------- WebSocket 客户端 -> 服务端 ----------

public sealed record HelloMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "hello";
    [JsonPropertyName("version")] public int Version { get; init; } = 1;
    [JsonPropertyName("device_id")] public string DeviceId { get; init; } = "";
    [JsonPropertyName("device")] public string? Device { get; init; }
}

public sealed record PairMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "pair";
    [JsonPropertyName("device_id")] public string DeviceId { get; init; } = "";
    [JsonPropertyName("code")] public string Code { get; init; } = "";
}

public sealed record MoveMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "move";
    [JsonPropertyName("dx")] public int Dx { get; init; }
    [JsonPropertyName("dy")] public int Dy { get; init; }
}

/// <summary>将鼠标移动到主屏幕归一化坐标（x/y ∈ [0,1]），用于评论/作者主页自动聚焦。</summary>
public sealed record MoveToMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "move_to";
    [JsonPropertyName("x")] public double X { get; init; }
    [JsonPropertyName("y")] public double Y { get; init; }
}

public sealed record ClickMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "click";
    [JsonPropertyName("button")] public string Button { get; init; } = "left";
    [JsonPropertyName("action")] public string Action { get; init; } = "tap";
}

public sealed record ScrollMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "scroll";
    [JsonPropertyName("lines")] public int Lines { get; init; }
}

public sealed record VolumeMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "volume";
    [JsonPropertyName("action")] public string Action { get; init; } = "";
}

public sealed record KeyMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "key";
    [JsonPropertyName("code")] public string Code { get; init; } = "";
    [JsonPropertyName("action")] public string Action { get; init; } = "tap";
}

public sealed record TextMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "text";
    [JsonPropertyName("text")] public string Text { get; init; } = "";
}

public sealed record PingMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "ping";
    [JsonPropertyName("t")] public long T { get; init; }
}

// ---------- WebSocket 服务端 -> 客户端 ----------

public sealed record HelloAckMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "hello_ack";
    [JsonPropertyName("ok")] public bool Ok { get; init; }
    [JsonPropertyName("version")] public int Version { get; init; } = 1;
    [JsonPropertyName("hint")] public string? Hint { get; init; }
    [JsonPropertyName("reason")] public string? Reason { get; init; }
}

public sealed record PongMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "pong";
    [JsonPropertyName("t")] public long T { get; init; }
}

public sealed record ErrorMsg : IMessage
{
    [JsonPropertyName("type")] public string Type => "error";
    [JsonPropertyName("code")] public int Code { get; init; }
    [JsonPropertyName("message")] public string Message { get; init; } = "";
}

/// <summary>协议序列化与按 type 分发解析。未知字段被忽略，兼容后续演进。</summary>
public static class Proto
{
    public static readonly JsonSerializerOptions Options = new()
    {
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    };

    public static string ToJson<T>(T msg) where T : IMessage
        => JsonSerializer.Serialize(msg, Options);

    /// <summary>先读 type，再反序列化为对应消息类型。无 type 或格式非法返回 null。</summary>
    public static IMessage? Parse(string json)
    {
        try
        {
            using var doc = JsonDocument.Parse(json);
            var root = doc.RootElement;
            if (root.ValueKind != JsonValueKind.Object ||
                !root.TryGetProperty("type", out var t) ||
                t.ValueKind != JsonValueKind.String)
                return null;

            return t.GetString() switch
            {
                "discover" => root.Deserialize<DiscoverMsg>(Options),
                "discover_ack" => root.Deserialize<DiscoverAckMsg>(Options),
                "hello" => root.Deserialize<HelloMsg>(Options),
                "pair" => root.Deserialize<PairMsg>(Options),
                "move" => root.Deserialize<MoveMsg>(Options),
                "move_to" => root.Deserialize<MoveToMsg>(Options),
                "click" => root.Deserialize<ClickMsg>(Options),
                "scroll" => root.Deserialize<ScrollMsg>(Options),
                "volume" => root.Deserialize<VolumeMsg>(Options),
                "key" => root.Deserialize<KeyMsg>(Options),
                "text" => root.Deserialize<TextMsg>(Options),
                "ping" => root.Deserialize<PingMsg>(Options),
                "hello_ack" => root.Deserialize<HelloAckMsg>(Options),
                "pong" => root.Deserialize<PongMsg>(Options),
                "error" => root.Deserialize<ErrorMsg>(Options),
                _ => null,
            };
        }
        catch (JsonException)
        {
            return null;
        }
    }
}
