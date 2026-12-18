using InTheHand.Net.Sockets;
using PalmPad.Desktop.Pairing;

namespace PalmPad.Desktop.Net;

/// <summary>
/// 经典蓝牙 RFCOMM（SPP UUID）服务端：接受手机端蓝牙连接，
/// 在字节流上按换行符切分 JSON 消息，复用与 WebSocket 完全相同的 Session 协议。
/// 需要电脑与手机先在系统蓝牙设置中完成配对。
/// </summary>
public sealed class BluetoothServer : IDisposable
{
    public static readonly Guid ServiceUuid = Guid.Parse("00001101-0000-1000-8000-00805F9B34FB");

    private readonly PairingStore _pairing;
    private readonly MessageRouter _router;
    private readonly Action<string> _log;
    private readonly CancellationTokenSource _cts = new();
    private BluetoothListener? _listener;
    private bool _disposed;

    public Action<Session>? SessionConfigurator { get; set; }

    public BluetoothServer(PairingStore pairing, MessageRouter router, Action<string> log)
    {
        _pairing = pairing;
        _router = router;
        _log = log;
    }

    public void Start()
    {
        try
        {
            var listener = new BluetoothListener(ServiceUuid)
            {
                ServiceName = "PalmPad",
            };
            listener.Start();
            _listener = listener;
            _log("蓝牙服务已启动 (RFCOMM SPP)");
            _ = Task.Run(AcceptLoopAsync);
        }
        catch (Exception ex)
        {
            _log($"蓝牙服务启动失败（不影响 Wi-Fi 连接）: {ex.Message}");
        }
    }

    private async Task AcceptLoopAsync()
    {
        while (!_cts.IsCancellationRequested && _listener is { } listener)
        {
            try
            {
                var client = await Task.Run(() => listener.AcceptBluetoothClient(), _cts.Token);
                _ = Task.Run(() => HandleClientAsync(client));
            }
            catch (OperationCanceledException) { break; }
            catch (ObjectDisposedException) { break; }
            catch (Exception ex)
            {
                if (!_cts.IsCancellationRequested) _log($"蓝牙 accept 错误: {ex.Message}");
            }
        }
    }

    private async Task HandleClientAsync(BluetoothClient client)
    {
        try
        {
            var stream = client.GetStream();
            _log("蓝牙连接已建立");
            using var conn = new LineStreamConnection(stream, client);
            var session = new Session(conn, _pairing, _router, _log);
            SessionConfigurator?.Invoke(session);
            await session.RunAsync();
        }
        catch (Exception ex)
        {
            _log($"蓝牙连接处理失败: {ex.Message}");
            try { client.Dispose(); } catch { }
        }
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _cts.Cancel();
        try { _listener?.Stop(); } catch { }
        try { _listener?.Dispose(); } catch { }
        _cts.Dispose();
    }
}
