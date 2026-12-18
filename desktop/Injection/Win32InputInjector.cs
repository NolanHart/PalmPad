using System.Runtime.InteropServices;

namespace PalmPad.Desktop.Injection;

/// <summary>
/// 通过 user32.dll SendInput 注入真实鼠标/键盘事件：
/// 相对移动、按键点击、滚轮、文本（KEYEVENTF_UNICODE 逐字符）与特殊键/组合键（虚拟键码）。
/// INPUT 联合体用显式布局，dwExtraInfo 用 nint 自动适配 x86/x64 尺寸。
/// </summary>
public sealed class Win32InputInjector : IInputInjector
{
    private const uint INPUT_MOUSE = 0;
    private const uint INPUT_KEYBOARD = 1;

    private const uint MOUSEEVENTF_MOVE = 0x0001;
    private const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    private const uint MOUSEEVENTF_LEFTUP = 0x0004;
    private const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    private const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    private const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    private const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    private const uint MOUSEEVENTF_WHEEL = 0x0800;

    private const uint KEYEVENTF_EXTENDEDKEY = 0x0001;
    private const uint KEYEVENTF_KEYUP = 0x0002;
    private const uint KEYEVENTF_UNICODE = 0x0004;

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

    [DllImport("user32.dll")]
    private static extern uint MapVirtualKey(uint uCode, uint uMapType);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool SetCursorPos(int x, int y);

    [DllImport("user32.dll")]
    private static extern int GetSystemMetrics(int nIndex);

    private const int SM_CXSCREEN = 0;
    private const int SM_CYSCREEN = 1;

    private static readonly int InputSize = Marshal.SizeOf<INPUT>();
    private static readonly object Gate = new();

    public void Move(int dx, int dy)
    {
        if (dx == 0 && dy == 0) return;
        Send(Mouse(MOUSEEVENTF_MOVE, dx, dy));
    }

    public void MoveTo(double x, double y)
    {
        if (double.IsNaN(x) || double.IsNaN(y) || double.IsInfinity(x) || double.IsInfinity(y)) return;
        x = Math.Clamp(x, 0.0, 1.0);
        y = Math.Clamp(y, 0.0, 1.0);
        int screenW = GetSystemMetrics(SM_CXSCREEN);
        int screenH = GetSystemMetrics(SM_CYSCREEN);
        if (screenW <= 0 || screenH <= 0) return;
        SetCursorPos(
            (int)Math.Round(x * (screenW - 1)),
            (int)Math.Round(y * (screenH - 1)));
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

    public void Key(string code, string action)
    {
        if (!TryResolveKey(code, out var vk)) return;
        bool extended = IsExtendedKey(vk);
        switch (action)
        {
            case "down":
                Send(Keyboard(vk, extended));
                break;
            case "up":
                Send(Keyboard(vk, extended, up: true));
                break;
            default: // tap：分开按下/抬起并留少许间隔，避免部分浏览器忽略零间隔按键
                Send(Keyboard(vk, extended));
                System.Threading.Thread.Sleep(20);
                Send(Keyboard(vk, extended, up: true));
                break;
        }
    }

    public void Text(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        foreach (var ch in text)
        {
            if (ch == '\r') continue;              // \r\n 只触发一次回车
            if (ch == '\n') { Key("ENTER", "tap"); continue; }
            if (ch == '\t') { Key("TAB", "tap"); continue; }
            Send(UnicodeKey(ch, up: false), UnicodeKey(ch, up: true));
        }
    }

    public void Volume(string action)
    {
        ushort vk = action switch
        {
            "up" => 0xAF,     // VK_VOLUME_UP
            "down" => 0xAE,   // VK_VOLUME_DOWN
            "mute" => 0xAD,   // VK_VOLUME_MUTE
            _ => 0,
        };
        if (vk == 0) return;
        Send(Keyboard(vk, extended: true), Keyboard(vk, extended: true, up: true));
    }

    private static INPUT Keyboard(ushort vk, bool extended = false, bool up = false)
    {
        uint flags = 0;
        if (extended) flags |= KEYEVENTF_EXTENDEDKEY;
        if (up) flags |= KEYEVENTF_KEYUP;
        var input = new INPUT { type = INPUT_KEYBOARD };
        // 补上扫描码：Chrome/Edge 的键盘事件 event.code 依赖扫描码，只填 wVk 时网页快捷键可能收不到。
        ushort scan = (ushort)MapVirtualKey(vk, 0);
        input.u.ki = new KEYBDINPUT { wVk = vk, wScan = scan, dwFlags = flags };
        return input;
    }

    private static INPUT UnicodeKey(char ch, bool up)
    {
        var input = new INPUT { type = INPUT_KEYBOARD };
        input.u.ki = new KEYBDINPUT
        {
            wVk = 0,
            wScan = ch,
            dwFlags = KEYEVENTF_UNICODE | (up ? KEYEVENTF_KEYUP : 0),
        };
        return input;
    }

    /// <summary>协议 5.3 键名枚举 → Windows 虚拟键码。</summary>
    private static bool TryResolveKey(string code, out ushort vk)
    {
        vk = 0;
        if (string.IsNullOrWhiteSpace(code)) return false;
        var trimmed = code.Trim();
        if (trimmed.Length == 1)
        {
            var ch = char.ToUpperInvariant(trimmed[0]);
            if ((ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9'))
            {
                vk = ch;
                return true;
            }
        }
        var upper = trimmed.ToUpperInvariant();
        if (upper.Length >= 2 && upper[0] == 'F' &&
            int.TryParse(upper.AsSpan(1), out var fn) && fn >= 1 && fn <= 12)
        {
            vk = (ushort)(0x70 + fn - 1); // F1=0x70 .. F12=0x7B
            return true;
        }
        vk = upper switch
        {
            "ENTER" => 0x0D,
            "BACKSPACE" => 0x08,
            "TAB" => 0x09,
            "ESC" => 0x1B,
            "SPACE" => 0x20,
            "ARROW_UP" => 0x26,
            "ARROW_DOWN" => 0x28,
            "ARROW_LEFT" => 0x25,
            "ARROW_RIGHT" => 0x27,
            "HOME" => 0x24,
            "END" => 0x23,
            "PAGE_UP" => 0x21,
            "PAGE_DOWN" => 0x22,
            "DELETE" => 0x2E,
            "CTRL" => 0x11,
            "ALT" => 0x12,
            "SHIFT" => 0x10,
            "WIN" => 0x5B,
            _ => 0,
        };
        return vk != 0;
    }

    /// <summary>方向键、编辑键等需要带 EXTENDEDKEY 标志才能被应用正确识别。</summary>
    private static bool IsExtendedKey(ushort vk) =>
        vk is 0x21 or 0x22 or 0x23 or 0x24 or 0x25 or 0x26 or 0x27 or 0x28 or 0x2E or 0x5B;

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
            // 单会话注入，返回 0 表示被 UAC 安全桌面等拦截；记录一次错误便于排查
            uint sent = SendInput((uint)inputs.Length, inputs, InputSize);
            if (sent == 0)
            {
                Console.WriteLine($"[SendInput] 注入失败 Win32Error={Marshal.GetLastWin32Error()}");
            }
        }
    }
}
