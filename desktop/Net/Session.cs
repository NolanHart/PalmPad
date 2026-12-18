using PalmPad.Desktop.Pairing;
using PalmPad.Desktop.Protocol;

namespace PalmPad.Desktop.Net;

/// <summary>会话状态，对应 docs/02-架构设计.md 第 5 节状态机。</summary>
public enum SessionState { Handshake, WaitPair, Active, Closed }

/// <summary>
/// 单条 WebSocket 会话：握手 -> 配对校验 -> 活跃输入注入，含心跳超时。
/// 握手阶段处理 hello/pair/ping，活跃阶段的输入消息交由 MessageRouter 注入。
/// </summary>
public sealed class Session
{
    private static readonly TimeSpan Timeout = TimeSpan.FromSeconds(6);

    private readonly WebSocketConnection _ws;
    private readonly PairingStore _pairing;
    private readonly MessageRouter _router;
    private readonly Action<string> _log;
    private readonly CancellationTokenSource _cts = new();

    private string _deviceId = "";
    private string _device = "";
    private DateTime _lastActivity = DateTime.UtcNow;
    private volatile bool _timedOut;

    public SessionState State { get; private set; } = SessionState.Handshake;

    /// <summary>指针灵敏度系数，服务端二次调节（文档 3.1）。阶段 2 暴露给设置项，默认 1。</summary>
    public double Sensitivity { get; set; } = 1.0;

    public Session(WebSocketConnection ws, PairingStore pairing, MessageRouter router, Action<string> log)
    {
        _ws = ws;
        _pairing = pairing;
        _router = router;
        _log = log;
    }

    public async Task RunAsync()
    {
        var watchdog = WatchdogAsync();
        try
        {
            // 直接复用 _cts，避免每条消息创建 CTS/Timer 带来的开销。
            while (!_cts.IsCancellationRequested && State != SessionState.Closed)
            {
                var frame = await _ws.ReceiveAsync(_cts.Token);
                if (frame is null) break;

                _lastActivity = DateTime.UtcNow;
                var (opcode, text) = frame.Value;

                if (opcode == 8) break;               // close
                if (opcode == 9) continue;            // 客户端 ping 控制帧，回 pong
                if (opcode != 1) continue;            // 只处理文本帧

                var msg = Proto.Parse(text);
                if (msg is null)
                {
                    await SendErrorAsync(1001, "invalid message");
                    continue;
                }

                await DispatchAsync(msg);
            }
        }
        catch (OperationCanceledException) { _log(_timedOut ? "会话因超时结束" : "会话已取消"); }
        catch (Exception ex) { _log($"会话异常: {ex.Message}"); }
        finally
        {
            State = SessionState.Closed;
            _cts.Cancel();
            _ws.Dispose();
            await watchdog;
            _cts.Dispose();
            _log("会话已关闭");
        }
    }

    /// <summary>独立超时监控：超过 Timeout 无任何消息则取消会话。</summary>
    private async Task WatchdogAsync()
    {
        try
        {
            while (!_cts.IsCancellationRequested)
            {
                await Task.Delay(1000, _cts.Token);
                if (DateTime.UtcNow - _lastActivity > Timeout)
                {
                    _timedOut = true;
                    _log("心跳超时，关闭会话");
                    _cts.Cancel();
                    break;
                }
            }
        }
        catch (OperationCanceledException) { }
    }

    private async Task DispatchAsync(IMessage msg)
    {
        switch (msg)
        {
            case HelloMsg hello:
                await OnHelloAsync(hello);
                break;

            case PairMsg pair:
                await OnPairAsync(pair);
                break;

            case PingMsg ping:
                if (State == SessionState.Active)
                    await _ws.SendTextAsync(Proto.ToJson(new PongMsg { T = ping.T }));
                break;

            default:
                if (State == SessionState.Active)
                    await _router.RouteAsync(msg, this, _cts.Token);
                else
                    await SendErrorAsync(2003, "device not paired");
                break;
        }
    }

    private async Task OnHelloAsync(HelloMsg hello)
    {
        if (hello.Version != 1)
        {
            await SendErrorAsync(2001, "unsupported protocol version");
            await CloseAsync("版本不兼容");
            return;
        }
        if (string.IsNullOrWhiteSpace(hello.DeviceId))
        {
            await SendErrorAsync(1003, "missing device_id");
            return;
        }

        _deviceId = hello.DeviceId;
        _device = hello.Device ?? "";

        if (_pairing.IsPaired(_deviceId))
        {
            State = SessionState.Active;
            await _ws.SendTextAsync(Proto.ToJson(new HelloAckMsg
            {
                Ok = true, Version = 1, Hint = "connected"
            }));
            _log($"已配对设备直接连接: {_device} ({ShortId(_deviceId)})");
        }
        else
        {
            State = SessionState.WaitPair;
            await _ws.SendTextAsync(Proto.ToJson(new HelloAckMsg
            {
                Ok = false, Version = 1, Reason = "pairing_required"
            }));
            _log($"未配对设备请求接入: {_device} ({ShortId(_deviceId)})，等待配对码");
        }
    }

    private async Task OnPairAsync(PairMsg pair)
    {
        if (State != SessionState.WaitPair)
        {
            await SendErrorAsync(2003, "not waiting for pairing");
            return;
        }
        if (!string.Equals(pair.DeviceId, _deviceId, StringComparison.Ordinal))
        {
            await SendErrorAsync(1003, "device_id mismatch");
            return;
        }

        if (_pairing.TryPair(pair.DeviceId, pair.Code))
        {
            State = SessionState.Active;
            await _ws.SendTextAsync(Proto.ToJson(new HelloAckMsg
            {
                Ok = true, Version = 1, Hint = "paired"
            }));
            _log($"配对成功: {_device} ({ShortId(_deviceId)})");
        }
        else
        {
            await SendErrorAsync(2002, "invalid pairing code");
            await CloseAsync("配对码错误");
        }
    }

    private async Task SendErrorAsync(int code, string message)
        => await _ws.SendTextAsync(Proto.ToJson(new ErrorMsg { Code = code, Message = message }));

    private async Task CloseAsync(string reason)
    {
        _log($"关闭会话: {reason}");
        try { await _ws.CloseAsync(); } catch { }
        State = SessionState.Closed;
        _cts.Cancel();
    }

    private static string ShortId(string id)
        => id.Length <= 8 ? id : id[..8];
}
