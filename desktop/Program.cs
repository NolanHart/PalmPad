using System;
using System.Windows.Forms;

namespace PalmPad.Desktop;

internal static class Program
{
    [STAThread]
    private static void Main(string[] args)
    {
        ApplicationConfiguration.Initialize();
        bool startMinimized = false;
        foreach (var arg in args)
        {
            if (arg.Equals("--tray", StringComparison.OrdinalIgnoreCase) ||
                arg.Equals("--minimized", StringComparison.OrdinalIgnoreCase))
            {
                startMinimized = true;
            }
        }
        Application.Run(new MainForm(startMinimized));
    }
}
