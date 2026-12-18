namespace PalmPad.Desktop.Injection;

/// <summary>
/// 输入注入抽象。阶段 1 接入 Move/Click，其余方法供后续阶段实现，
/// 便于 MessageRouter 与真实 Windows 注入解耦、便于测试替换。
/// </summary>
public interface IInputInjector
{
    /// <summary>相对移动指针，dx 右正、dy 下正（鼠标计数）。</summary>
    void Move(int dx, int dy);

    /// <summary>绝对移动鼠标到主屏幕归一化坐标（x/y ∈ [0,1]），用于网页动作后聚焦评论区/作者主页。</summary>
    void MoveTo(double x, double y) { }

    /// <summary>鼠标按键：button=left/right/middle，action=tap/down/up。</summary>
    void Click(string button, string action);

    /// <summary>滚轮，lines 正值向下；Windows 注入 mouseData = -lines*120（正值在系统里表示向上）。</summary>
    void Scroll(int lines) { }

    /// <summary>特殊键，code 见协议 5.3，action=tap/down/up。</summary>
    void Key(string code, string action) { }

    /// <summary>系统音量：up/down/mute（阶段 5 已实现：VK_VOLUME_UP/DOWN/MUTE）。</summary>
    void Volume(string action) { }

    /// <summary>逐字符 Unicode 文本注入（阶段 3 已实现）。</summary>
    void Text(string text) { }
}
