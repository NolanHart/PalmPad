using System;
using System.Drawing;
using System.Windows.Forms;
using PalmPad.Desktop.Discovery;
using PalmPad.Desktop.Injection;
using PalmPad.Desktop.Net;
using PalmPad.Desktop.Pairing;

namespace PalmPad.Desktop;

internal sealed class MainForm : Form
{
    private readonly PairingStore _pairing = new();
    private readonly Label _codeLabel;
    private readonly Label _addrLabel;
    private readonly ListBox _deviceList;
    private readonly TextBox _logBox;
    private DiscoveryServer? _discovery;
    private WsServer? _ws;

    public MainForm()
    {
        Text = "PalmPad 服务端";
        StartPosition = FormStartPosition.CenterScreen;
        FormBorderStyle = FormBorderStyle.FixedDialog;
        MaximizeBox = false;
        ClientSize = new Size(460, 470);
        Font = new Font("Microsoft YaHei UI", 9F);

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

        RefreshDevices();
        Load += MainForm_Load;
        FormClosing += MainForm_FormClosing;
    }

    private void MainForm_Load(object? sender, EventArgs e)
    {
        _addrLabel.Text = $"发现端口 UDP {DiscoveryServer.DiscoveryPort}  ·  控制端口 TCP {DiscoveryServer.ControlPort}\n" +
                          $"配对凭证目录：{Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData)}\\PalmPad";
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
        _discovery.Start();
        _ws.Start();
    }

    private void MainForm_FormClosing(object? sender, FormClosingEventArgs e)
    {
        _discovery?.Dispose();
        _ws?.Dispose();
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
