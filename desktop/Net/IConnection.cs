namespace PalmPad.Desktop.Net;

/// <summary>
/// 传输连接抽象：WebSocket 与蓝牙 RFCOMM 都实现该接口，让 Session 协议层与传输层解耦。
/// ReceiveAsync 返回 (opcode, text)，null 表示连接结束；非文本连接统一返回 opcode=1。
/// </summary>
public interface IConnection : IDisposable
{
    Task<(int Opcode, string Text)?> ReceiveAsync(CancellationToken ct = default);
    Task SendTextAsync(string text, CancellationToken ct = default);
    Task CloseAsync(CancellationToken ct = default);
}
