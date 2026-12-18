using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using PalmPad.Desktop.Pairing;

namespace PalmPad.Desktop.Net;

/// <summary>
/// TCP 8765 上的 WebSocket 服务端：accept 连接、执行握手、创建会话。
/// 仅监听局域网网卡端口（0.0.0.0），不主动做端口映射。
/// </summary>
public sealed class WsServer : IDisposable
{
    private readonly TcpListener _listener;
    private readonly PairingStore _pairing;
    private readonly MessageRouter _router;
    private readonly Action<string> _log;
    private readonly CancellationTokenSource _cts = new();
    private readonly ConcurrentDictionary<Session, byte> _sessions = new();

    /// <summary>
    /// 会话创建时的配置钩子（如按设置项注入灵敏度系数）。
    /// 对应架构文档 3.1「服务端保留灵敏度调节权」。
    /// </summary>
    public Action<Session>? SessionConfigurator { get; set; }

    public WsServer(PairingStore pairing, MessageRouter router, Action<string> log,
        int port = Discovery.DiscoveryServer.ControlPort)
    {
        _pairing = pairing;
        _router = router;
        _log = log;
        _listener = new TcpListener(IPAddress.Any, port);
    }

    public void Start()
    {
        _listener.Start();
        _log($"WebSocket 服务已启动 TCP {((IPEndPoint)_listener.LocalEndpoint).Port}");
        _ = Task.Run(AcceptLoopAsync);
    }

    private async Task AcceptLoopAsync()
    {
        while (!_cts.IsCancellationRequested)
        {
            try
            {
                var client = await _listener.AcceptTcpClientAsync(_cts.Token);
                _ = Task.Run(() => HandleClientAsync(client));
            }
            catch (OperationCanceledException) { break; }
            catch (SocketException ex) { _log($"accept 错误: {ex.Message}"); }
        }
    }

    private async Task HandleClientAsync(TcpClient client)
    {
        WebSocketConnection? ws = null;
        try
        {
            ws = await WebSocketConnection.AcceptAsync(client, _cts.Token);
            _log($"WebSocket 握手完成: {client.Client.RemoteEndPoint}");
            var session = new Session(ws, _pairing, _router, _log);
            SessionConfigurator?.Invoke(session);
            _sessions[session] = 0;
            await session.RunAsync();
            _sessions.TryRemove(session, out _);
        }
        catch (OperationCanceledException) { }
        catch (Exception ex)
        {
            _log($"连接处理失败: {ex.Message}");
        }
        finally
        {
            ws?.Dispose();
            client.Dispose();
        }
    }

    public void Dispose()
    {
        _cts.Cancel();
        _listener.Stop();
        _cts.Dispose();
    }
}
