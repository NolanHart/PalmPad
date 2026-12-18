using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;

namespace PalmPad.Desktop.Net;

/// <summary>
/// 最小 RFC6455 WebSocket 实现：HTTP Upgrade 握手 + 文本/控制帧读写。
/// 仅监听局域网，支持客户端掩码帧与服务端非掩码帧；不含分片（客户端 JSON 为小帧）。
/// 用 TcpListener 实现以避开 HttpListener 的 URL ACL 配置（免配置体验）。
/// </summary>
public sealed class WebSocketConnection : IConnection
{
    private const string Guid = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private const int MaxPayload = 1 << 20; // 1 MiB

    private readonly NetworkStream _stream;
    private readonly SemaphoreSlim _writeGate = new(1, 1);
    private readonly byte[] _readBuf = new byte[16 * 1024];
    private int _readPos;
    private int _readLen;
    private bool _disposed;

    private WebSocketConnection(NetworkStream stream) => _stream = stream;

    public bool Connected => !_disposed && _stream.CanRead;

    /// <summary>执行服务端握手；失败抛 InvalidOperationException。</summary>
    public static async Task<WebSocketConnection> AcceptAsync(
        TcpClient client, CancellationToken ct = default)
    {
        // 关闭 Nagle：指针位移是高频小包，延迟敏感。
        client.NoDelay = true;
        var stream = client.GetStream();
        var request = new StringBuilder();
        var one = new byte[1];
        // 读取请求头直到空行。
        while (!request.ToString().Contains("\r\n\r\n"))
        {
            var n = await stream.ReadAsync(one, ct);
            if (n == 0) throw new InvalidOperationException("握手期间连接关闭");
            request.Append((char)one[0]);
            if (request.Length > 8192) throw new InvalidOperationException("握手请求过大");
        }

        var text = request.ToString();
        if (!text.StartsWith("GET ", StringComparison.Ordinal))
            throw new InvalidOperationException("非 GET 握手请求");

        var key = ExtractHeader(text, "Sec-WebSocket-Key");
        if (string.IsNullOrEmpty(key))
            throw new InvalidOperationException("缺少 Sec-WebSocket-Key");

        var hash = SHA1.HashData(Encoding.ASCII.GetBytes(key + Guid));
        var accept = Convert.ToBase64String(hash);
        var response = "HTTP/1.1 101 Switching Protocols\r\n" +
                       "Upgrade: websocket\r\n" +
                       "Connection: Upgrade\r\n" +
                       $"Sec-WebSocket-Accept: {accept}\r\n\r\n";
        var bytes = Encoding.ASCII.GetBytes(response);
        await stream.WriteAsync(bytes, ct);
        await stream.FlushAsync(ct);
        return new WebSocketConnection(stream);
    }

    /// <summary>
    /// 读取一帧。返回 (opcode, payload文本)；opcode 8=close 时 payload 可能为空。
    /// 返回 null 表示连接结束。
    /// </summary>
    public async Task<(int Opcode, string Text)?> ReceiveAsync(CancellationToken ct = default)
    {
        var header = await ReadExactAsync(2, ct);
        if (header is null) return null;

        var opcode = header[0] & 0x0F;
        var masked = (header[1] & 0x80) != 0;
        long len = header[1] & 0x7F;

        if (len == 126)
        {
            var ext = await ReadExactAsync(2, ct) ?? throw new EndOfStreamException();
            len = (ext[0] << 8) | ext[1];
        }
        else if (len == 127)
        {
            var ext = await ReadExactAsync(8, ct) ?? throw new EndOfStreamException();
            len = 0;
            for (var i = 0; i < 8; i++) len = (len << 8) | ext[i];
        }
        if (len > MaxPayload) throw new InvalidOperationException("WebSocket 帧过大");

        byte[]? mask = null;
        if (masked) mask = await ReadExactAsync(4, ct) ?? throw new EndOfStreamException();

        var payload = await ReadExactAsync((int)len, ct);
        if (payload is null) return null;

        if (mask is not null)
            for (var i = 0; i < payload.Length; i++) payload[i] ^= mask[i % 4];

        var text = opcode == 8 ? string.Empty : Encoding.UTF8.GetString(payload);
        return (opcode, text);
    }

    public Task SendTextAsync(string text, CancellationToken ct = default)
        => SendFrameAsync(0x1, Encoding.UTF8.GetBytes(text), ct);

    public Task SendPongAsync(long t, CancellationToken ct = default)
        => SendTextAsync($"{{\"type\":\"pong\",\"t\":{t}}}", ct);

    public Task CloseAsync(CancellationToken ct = default)
        => SendFrameAsync(0x8, Array.Empty<byte>(), ct);

    private async Task SendFrameAsync(int opcode, byte[] payload, CancellationToken ct)
    {
        await _writeGate.WaitAsync(ct);
        try
        {
            // 单次写入整帧，避免拆成两次写触发小包延迟。
            int headerLen = payload.Length < 126 ? 2 : payload.Length <= ushort.MaxValue ? 4 : 10;
            var frame = new byte[headerLen + payload.Length];
            frame[0] = (byte)(0x80 | opcode); // FIN + opcode
            if (headerLen == 2)
            {
                frame[1] = (byte)payload.Length;
            }
            else if (headerLen == 4)
            {
                frame[1] = 126;
                frame[2] = (byte)(payload.Length >> 8);
                frame[3] = (byte)payload.Length;
            }
            else
            {
                frame[1] = 127;
                for (var i = 0; i < 8; i++) frame[2 + i] = (byte)((long)payload.Length >> ((7 - i) * 8));
            }
            if (payload.Length > 0) Buffer.BlockCopy(payload, 0, frame, headerLen, payload.Length);
            await _stream.WriteAsync(frame, ct);
        }
        finally { _writeGate.Release(); }
    }

    private async Task<byte[]?> ReadExactAsync(int count, CancellationToken ct)
    {
        if (count == 0) return Array.Empty<byte>();
        var buffer = new byte[count];
        var offset = 0;
        while (offset < count)
        {
            if (_readPos >= _readLen)
            {
                _readPos = 0;
                _readLen = await _stream.ReadAsync(_readBuf, ct);
                if (_readLen == 0) return null;
            }
            var take = Math.Min(count - offset, _readLen - _readPos);
            Buffer.BlockCopy(_readBuf, _readPos, buffer, offset, take);
            _readPos += take;
            offset += take;
        }
        return buffer;
    }

    private static string? ExtractHeader(string request, string name)
    {
        foreach (var line in request.Split("\r\n", StringSplitOptions.RemoveEmptyEntries))
        {
            var idx = line.IndexOf(':');
            if (idx > 0 &&
                line[..idx].Trim().Equals(name, StringComparison.OrdinalIgnoreCase))
                return line[(idx + 1)..].Trim();
        }
        return null;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _writeGate.Dispose();
        _stream.Dispose();
    }
}
