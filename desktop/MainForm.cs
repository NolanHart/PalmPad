using System;
using System.Drawing;
using System.Threading;
using System.Windows.Forms;
using Microsoft.Win32;
using PalmPad.Desktop.Discovery;
using PalmPad.Desktop.Injection;
using PalmPad.Desktop.Net;
using PalmPad.Desktop.Pairing;

namespace PalmPad.Desktop;

internal sealed class MainForm : Form
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string RunValueName = "PalmPad";

    private readonly PairingStore _pairing = new();
    private readonly Label _codeLabel;
    private readonly Label _addrLabel;
    private readonly ListBox _deviceList;
    private readonly TextBox _logBox;
    private readonly CheckBox _autoStartBox;
    private readonly bool _startMinimized;
    private readonly EventWaitHandle? _wakeEvent;

    private NotifyIcon? _trayIcon;
    private Icon? _appIcon;
    private bool _exitRequested;
    private bool _trayTipShown;
    private bool _loadingAutoStart;
    private DiscoveryServer? _discovery;
    private WsServer? _ws;
    private BluetoothServer? _bluetooth;

    public MainForm(bool startMinimized = false, EventWaitHandle? wakeEvent = null)
    {
        _startMinimized = startMinimized;
        _wakeEvent = wakeEvent;
        Text = "PalmPad";
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        ClientSize = new Size(460, 496);
        Font = new Font("Microsoft YaHei UI", 9F);
        ApplyAppIcon();

        // 配对码区
        var group = new GroupBox { Text = "配对码（首次连接时输入）", Location = new Point(16, 16), Size = new Size(428, 104) };
        _codeLabel = new Label
        {
            Text = _pairing.Code,
            Font = new Font("Consolas", 34F, FontStyle.Bold),
            ForeColor = Color.FromArgb(0x1B, 0x5E, 0x20),
            Dock = DockStyle.Fill,
            TextAlign = ContentAlignment.MiddleCenter,
        };
        group.Controls.Add(_codeLabel);
        Controls.Add(group);

        // 地址信息
        _addrLabel = new Label
        {
            Location = new Point(16, 128), Size = new Size(428, 40),
            ForeColor = Color.DimGray, Text = "",
        };
        Controls.Add(_addrLabel);

        // 已配对设备
        var devGroup = new GroupBox { Text = "已配对设备", Location = new Point(16, 176), Size = new Size(428, 120) };
        _deviceList = new ListBox { Location = new Point(8, 24), Size = new Size(284, 80) };
        var removeBtn = new Button { Text = "删除所选", Location = new Point(300, 26), Size = new Size(120, 30) };
        removeBtn.Click += RemoveBtn_Click;
        var resetBtn = new Button { Text = "重置配对码", Location = new Point(300, 62), Size = new Size(120, 30) };
        resetBtn.Click += ResetBtn_Click;
        devGroup.Controls.Add(_deviceList);
        devGroup.Controls.Add(removeBtn);
        devGroup.Controls.Add(resetBtn);
        Controls.Add(devGroup);

        // 日志
        var logGroup = new GroupBox { Text = "运行日志", Location = new Point(16, 304), Size = new Size(428, 150) };
        _logBox = new TextBox
        {
            Location = new Point(8, 24), Size = new Size(412, 118),
            Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical,
            BackColor = Color.FromArgb(0xFA, 0xFA, 0xFA),
        };
        logGroup.Controls.Add(_logBox);
        Controls.Add(logGroup);

        // 开机自启（当前用户 HKCU Run，无需管理员权限）
        _autoStartBox = new CheckBox
        {
            Text = "开机自启动（当前用户，最小化到托盘）",
            Location = new Point(16, 460), Size = new Size(320, 24),
        };
        _autoStartBox.CheckedChanged += AutoStartBox_CheckedChanged;
        Controls.Add(_autoStartBox);

        // 右下角版本号（读取程序集版本，当前为 csproj 中的 Version）
        var versionLabel = new Label
        {
            Text = "v" + (typeof(MainForm).Assembly.GetName().Version?.ToString(3) ?? "1.0.0"),
            Location = new Point(336, 460),
            Size = new Size(108, 24),
            TextAlign = ContentAlignment.MiddleRight,
            ForeColor = Color.DimGray,
            Anchor = AnchorStyles.Bottom | AnchorStyles.Right,
        };
        Controls.Add(versionLabel);

        RefreshDevices();
        Load += MainForm_Load;
        FormClosing += MainForm_FormClosing;
        Resize += MainForm_Resize;
    }

    private void MainForm_Load(object? sender, EventArgs e)
    {
        _addrLabel.Text = $"发现端口 UDP {DiscoveryServer.DiscoveryPort}  ·  控制端口 TCP {DiscoveryServer.ControlPort}  ·  蓝牙 RFCOMM SPP\n" +
                          $"配对凭证目录：{Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData)}\\PalmPad";
        _loadingAutoStart = true;
        _autoStartBox.Checked = IsAutoStartEnabled();
        _loadingAutoStart = false;
        InitTray();

        var log = new Action<string>(AppendLog);
        var router = new MessageRouter(new Win32InputInjector(), AppendLog);
        _pairing.CodeChanged = () =>
        {
            if (IsDisposed) return;
            if (InvokeRequired) BeginInvoke(new Action(() => _codeLabel.Text = _pairing.Code));
            else _codeLabel.Text = _pairing.Code;
        };
        _discovery = new DiscoveryServer(_pairing, log);
        _ws = new WsServer(_pairing, router, log);
        _bluetooth = new BluetoothServer(_pairing, router, log);
        TryStartService("局域网发现服务", () => _discovery.Start());
        TryStartService("Wi-Fi 控制服务", () => _ws.Start());
        _bluetooth.Start();

        // 再次启动 exe 时由第二个实例发事件唤醒本窗口（托盘隐藏时也能弹出）
        if (_wakeEvent is not null)
        {
            _ = Task.Run(() =>
            {
                while (!IsDisposed)
                {
                    try
                    {
                        if (!_wakeEvent.WaitOne(500)) continue;
                        if (IsDisposed) break;
                        BeginInvoke(new Action(RestoreFromTray));
                    }
                    catch (ObjectDisposedException) { break; }
                    catch (InvalidOperationException) { break; }
                    catch (Exception) { break; }
                }
            });
        }

        if (_startMinimized)
        {
            BeginInvoke(new Action(HideToTray));
        }
    }

    private void TryStartService(string name, Action start)
    {
        try
        {
            start();
        }
        catch (Exception ex)
        {
            AppendLog($"{name}启动失败: {ex.Message}");
            BeginInvoke(new Action(() => MessageBox.Show(
                this,
                $"{name}启动失败：{ex.Message}\n请检查端口是否被其他程序占用。",
                "PalmPad",
                MessageBoxButtons.OK,
                MessageBoxIcon.Warning)));
        }
    }

    private void ApplyAppIcon()
    {
        try
        {
            using var stream = typeof(MainForm).Assembly.GetManifestResourceStream("PalmPad.Desktop.app.ico");
            if (stream is null) return;
            _appIcon = new Icon(stream);
            Icon = _appIcon;
        }
        catch
        {
            // 图标加载失败不影响功能，回退系统默认图标
        }
    }

    private void InitTray()
    {
        _trayIcon = new NotifyIcon
        {
            Icon = _appIcon ?? SystemIcons.Application,
            Text = "PalmPad",
            Visible = true,
        };
        var menu = new ContextMenuStrip();
        menu.Items.Add("显示主窗口", null, (_, _) => RestoreFromTray());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("退出 PalmPad", null, (_, _) => ExitApplication());
        _trayIcon.ContextMenuStrip = menu;
        _trayIcon.DoubleClick += (_, _) => RestoreFromTray();
    }

    private void MainForm_Resize(object? sender, EventArgs e)
    {
        if (WindowState == FormWindowState.Minimized)
        {
            HideToTray();
        }
    }

    private void HideToTray()
    {
        Hide();
        ShowInTaskbar = false;
        if (!_trayTipShown && _trayIcon is not null)
        {
            _trayTipShown = true;
            _trayIcon.ShowBalloonTip(
                2500,
                "PalmPad 仍在后台运行",
                "双击托盘图标可重新打开窗口，右键托盘图标可退出。",
                ToolTipIcon.Info);
        }
    }

    private void RestoreFromTray()
    {
        Show();
        ShowInTaskbar = true;
        WindowState = FormWindowState.Normal;
        Activate();
    }

    private void ExitApplication()
    {
        _exitRequested = true;
        Close();
    }

    private void MainForm_FormClosing(object? sender, FormClosingEventArgs e)
    {
        // 关闭按钮/Alt+F4 只是最小化到托盘，服务继续在后台运行；退出请用托盘右键菜单。
        if (!_exitRequested && e.CloseReason == CloseReason.UserClosing)
        {
            e.Cancel = true;
            HideToTray();
            return;
        }
        if (_trayIcon is not null)
        {
            _trayIcon.Visible = false;
            _trayIcon.Dispose();
            _trayIcon = null;
        }
        _discovery?.Dispose();
        _ws?.Dispose();
        _bluetooth?.Dispose();
        _appIcon?.Dispose();
        _appIcon = null;
    }

    private static string ExecutableCommand()
    {
        var exe = Environment.ProcessPath ?? Application.ExecutablePath;
        return $"\"{exe}\" --tray";
    }

    private static bool IsAutoStartEnabled()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, false);
            return key?.GetValue(RunValueName) is string value && value.Length > 0;
        }
        catch
        {
            return false;
        }
    }

    private void AutoStartBox_CheckedChanged(object? sender, EventArgs e)
    {
        if (_loadingAutoStart) return;
        try
        {
            using var key = Registry.CurrentUser.CreateSubKey(RunKeyPath);
            if (_autoStartBox.Checked)
            {
                key.SetValue(RunValueName, ExecutableCommand());
                AppendLog("已开启开机自启动");
            }
            else
            {
                key.DeleteValue(RunValueName, false);
                AppendLog("已关闭开机自启动");
            }
        }
        catch (Exception ex)
        {
            AppendLog($"设置开机自启失败: {ex.Message}");
            MessageBox.Show(this, $"设置开机自启动失败：{ex.Message}", "PalmPad",
                MessageBoxButtons.OK, MessageBoxIcon.Warning);
            _loadingAutoStart = true;
            _autoStartBox.Checked = IsAutoStartEnabled();
            _loadingAutoStart = false;
        }
    }

    private void RemoveBtn_Click(object? sender, EventArgs e)
    {
        if (_deviceList.SelectedItem is not string id) return;
        _pairing.RemoveDevice(id);
        RefreshDevices();
        AppendLog($"已删除设备 {id}");
    }

    private void ResetBtn_Click(object? sender, EventArgs e)
    {
        if (MessageBox.Show("重置将清除全部已配对设备并使当前配对码失效，确定？", "确认",
                MessageBoxButtons.YesNo, MessageBoxIcon.Warning) != DialogResult.Yes) return;
        _pairing.ResetAll();
        _codeLabel.Text = _pairing.Code;
        RefreshDevices();
        AppendLog("已重置配对码，全部设备失效");
    }

    private void RefreshDevices()
    {
        _deviceList.Items.Clear();
        foreach (var id in _pairing.PairedDevices) _deviceList.Items.Add(id);
    }

    private void AppendLog(string message)
    {
        // 同时输出到控制台，便于无界面环境下诊断发现/握手流程。
        System.Diagnostics.Debug.WriteLine(message);
        Console.WriteLine($"[{DateTime.Now:HH:mm:ss}] {message}");
        if (IsDisposed) return;
        void Do()
        {
            _logBox.AppendText($"[{DateTime.Now:HH:mm:ss}] {message}{Environment.NewLine}");
        }
        if (InvokeRequired) BeginInvoke(Do); else Do();
    }
}
