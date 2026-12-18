using System;
using System.Threading;
using System.Windows.Forms;

namespace PalmPad.Desktop;

internal static class Program
{
    private const string InstanceMutexName = "Local\\PalmPad.Desktop.Instance";
    private const string ShowEventName = "Local\\PalmPad.Desktop.Show";

    [STAThread]
    private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();

        // 单实例：重复启动时不加载第二套服务，而是唤醒已运行实例的窗口。
        using var mutex = new Mutex(true, InstanceMutexName, out bool createdNew);
        if (!createdNew)
        {
            try
            {
                using var showEvent = EventWaitHandle.OpenExisting(ShowEventName);
                showEvent.Set();
            }
            catch
            {
                // 已有实例可能尚未创建事件，忽略即可
            }
            return;
        }

        bool startMinimized = false;
        foreach (var arg in args)
        {
            if (arg.Equals("--tray", StringComparison.OrdinalIgnoreCase) ||
                arg.Equals("--minimized", StringComparison.OrdinalIgnoreCase))
            {
                startMinimized = true;
            }
        }

        using var wakeEvent = new EventWaitHandle(false, EventResetMode.AutoReset, ShowEventName);
        Application.Run(new MainForm(startMinimized, wakeEvent));
    }
}
