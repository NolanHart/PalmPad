using System.Text;

namespace PalmPad.Desktop.Net;

/// <summary>
/// 在字节流（蓝牙 RFCOMM）上按换行符切分 JSON 消息，复用同一套协议文本。
/// 写入时每条消息追加 '\n' 并立即 flush。
/// </summary>
public sealed class LineStreamConnection : IConnection
{
    private readonly Stream _stream;
    private readonly IDisposable? _owner;
    private readonly SemaphoreSlim _writeGate = new(1, 1);
    private readonly byte[] _readBuf = new byte[4096];
    private readonly List<byte> _pending = new(8192);
    private bool _disposed;

    public LineStreamConnection(Stream stream, IDisposable? owner = null)
    {
        _stream = stream;
        _owner = owner;
    }

    public async Task<(int Opcode, string Text)?> ReceiveAsync(CancellationToken ct = default)
    {
        while (!_disposed)
        {
            var idx = _pending.IndexOf((byte)'\n');
            if (idx >= 0)
            {
                var lineBytes = _pending.GetRange(0, idx).ToArray();
                _pending.RemoveRange(0, idx + 1);
                var text = Encoding.UTF8.GetString(lineBytes).TrimEnd('\r');
                if (text.Length == 0) continue;
                return (1, text);
            }

            var n = await _stream.ReadAsync(_readBuf.AsMemory(0, _readBuf.Length), ct);
            if (n <= 0) return null;
            for (var i = 0; i < n; i++) _pending.Add(_readBuf[i]);
            if (_pending.Count > 1 << 20) return null; // 异常超长数据保护
        }
        return null;
    }

    public async Task SendTextAsync(string text, CancellationToken ct = default)
    {
        if (_disposed) return;
        var payload = Encoding.UTF8.GetBytes(text + "\n");
        await _writeGate.WaitAsync(ct);
        try
        {
            await _stream.WriteAsync(payload, ct);
            await _stream.FlushAsync(ct);
        }
        finally
        {
            _writeGate.Release();
        }
    }

    public Task CloseAsync(CancellationToken ct = default)
    {
        Dispose();
        return Task.CompletedTask;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        try { _stream.Dispose(); } catch { }
        try { _owner?.Dispose(); } catch { }
        _writeGate.Dispose();
    }
}
