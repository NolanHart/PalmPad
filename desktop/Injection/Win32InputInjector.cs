using System.Runtime.InteropServices;

namespace PalmPad.Desktop.Injection;

/// <summary>
/// 通过 user32.dll SendInput 注入真实鼠标事件。阶段 1 接入相对移动与左键点击，
/// 顺带实现滚轮（后续抖音阶段用）。key/volume/text 由接口默认实现留待后续阶段。
/// INPUT 联合体用显式布局，dwExtraInfo 用 nint 自动适配 x86/x64 尺寸。
/// </summary>
public sealed class Win32InputInjector : IInputInjector
{
    private const uint INPUT_MOUSE = 0;

    private const uint MOUSEEVENTF_MOVE = 0x0001;
    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;

    [StructLayout(LayoutKind.Sequential)]
    private struct MOUSEINPUT
    {
        public int dx;
        public int dy;
        public int mouseData;
        public uint dwFlags;
        public uint time;
        public nint dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KEYBDINPUT
    {
        public ushort wVk;
        public ushort wScan;
        public uint dwFlags;
        public uint time;
        public nint dwExtraInfo;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct INPUTUNION
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct INPUT
    {
        public uint type;
        public INPUTUNION u;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint nInputs, [In] INPUT[] pInputs, int cbSize);

    private static readonly int InputSize = Marshal.SizeOf<INPUT>();
    private static readonly object Gate = new();

    public void Move(int dx, int dy)
    {
        if (dx == 0 && dy == 0) return;
        Send(Mouse(MOUSEEVENTF_MOVE, dx, dy));
    }

    public void Click(string button, string action)
    {
        var (down, up) = button switch
        {
            "right" => (MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP),
            "middle" => (MOUSEEVENTF_MIDDLEDOWN, MOUSEEVENTF_MIDDLEUP),
            _ => (MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP),
        };
        switch (action)
        {
            case "down": Send(Mouse(down)); break;
            case "up": Send(Mouse(up)); break;
            default: Send(Mouse(down), Mouse(up)); break; // tap
        }
    }

    public void Scroll(int lines)
    {
        if (lines == 0) return;
        // 协议：lines 正值向下；Windows 中 mouseData 正值表示滚轮向上，因此取反。
        Send(Mouse(MOUSEEVENTF_WHEEL, data: -lines * 120));
    }

    private static INPUT Mouse(uint flags, int dx = 0, int dy = 0, int data = 0)
    {
        var input = new INPUT { type = INPUT_MOUSE };
        input.u.mi = new MOUSEINPUT { dx = dx, dy = dy, mouseData = data, dwFlags = flags };
        return input;
    }

    private static void Send(params INPUT[] inputs)
    {
        lock (Gate)
        {
            // 单会话注入，返回 0 表示被 UAC 安全桌面等拦截；阶段 1 静默处理。
            SendInput((uint)inputs.Length, inputs, InputSize);
        }
    }
}
