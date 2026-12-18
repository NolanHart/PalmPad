using PalmPad.Desktop.Injection;
using PalmPad.Desktop.Protocol;

namespace PalmPad.Desktop.Net;

/// <summary>
/// 按消息 type 路由到输入注入器。阶段 1 接通 move/click/scroll，
/// volume/key/text 由后续阶段接入（注入器接口已预留）。
/// </summary>
public sealed class MessageRouter
{
    private readonly IInputInjector _injector;
    private readonly Action<string> _log;

    public MessageRouter(IInputInjector injector, Action<string> log)
    {
        _injector = injector;
        _log = log;
    }

    public Task RouteAsync(IMessage msg, Session session, CancellationToken ct)
    {
        switch (msg)
        {
            case MoveMsg move:
                _injector.Move(Scale(move.Dx, session.Sensitivity), Scale(move.Dy, session.Sensitivity));
                break;

            case MoveToMsg moveTo:
                _log($"[网页动作] 鼠标定位 ({moveTo.X:0.00}, {moveTo.Y:0.00})");
                _injector.MoveTo(moveTo.X, moveTo.Y);
                break;

            case ClickMsg click:
                _injector.Click(click.Button, click.Action);
                break;

            case ScrollMsg scroll:
                _injector.Scroll(scroll.Lines);
                break;

            case VolumeMsg volume:
                _injector.Volume(volume.Action);
                break;

            case KeyMsg key:
                _injector.Key(key.Code, key.Action);
                break;

            case TextMsg text:
                _injector.Text(text.Text);
                break;

            default:
                _log($"[路由] 未处理的消息 {msg.Type}");
                break;
        }
        return Task.CompletedTask;
    }

    private static int Scale(int value, double factor)
        => (int)Math.Round(value * factor);
}
