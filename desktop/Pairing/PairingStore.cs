using System.Text.Json;

namespace PalmPad.Desktop.Pairing;

/// <summary>
/// 配对状态：6 位配对码（仅内存，每次启动刷新）+ 已配对 device_id 白名单（持久化）。
/// 对应 docs/02-架构设计.md 3.11 与 docs/03-通信协议.md 2.5。
/// </summary>
public sealed class PairingStore
{
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };

    private readonly object _gate = new();
    private readonly string _storePath;
    private HashSet<string> _paired = new(StringComparer.OrdinalIgnoreCase);

    public string Code { get; private set; } = "";

    /// <summary>配对码刷新时的回调（用于 UI 更新）。</summary>
    public Action? CodeChanged { get; set; }

    public PairingStore() : this(Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "PalmPad"))
    {
    }

    /// <summary>可注入存储目录，便于测试隔离。目录不存在会创建。</summary>
    public PairingStore(string dir)
    {
        Directory.CreateDirectory(dir);
        _storePath = Path.Combine(dir, "paired.json");
        Load();
        ResetCode();
    }

    /// <summary>该设备是否已在白名单（免输配对码）。</summary>
    public bool IsPaired(string deviceId)
    {
        if (string.IsNullOrWhiteSpace(deviceId)) return false;
        lock (_gate) return _paired.Contains(deviceId);
    }

    /// <summary>校验配对码；正确则把设备写入白名单并持久化。</summary>
    public bool TryPair(string deviceId, string code)
    {
        if (string.IsNullOrWhiteSpace(deviceId)) return false;
        lock (_gate)
        {
            if (!FixedTimeEquals(code, Code)) return false;
            if (_paired.Add(deviceId)) Save();
            return true;
        }
    }

    public IReadOnlyList<string> PairedDevices
    {
        get { lock (_gate) return _paired.OrderBy(x => x).ToList(); }
    }

    public void RemoveDevice(string deviceId)
    {
        lock (_gate)
        {
            if (_paired.Remove(deviceId)) Save();
        }
    }

    /// <summary>重置配对码使全部已配对设备失效。</summary>
    public void ResetAll()
    {
        lock (_gate)
        {
            _paired.Clear();
            Save();
            ResetCode();
        }
    }

    /// <summary>刷新配对码（不清除白名单）。</summary>
    public void RefreshCode()
    {
        lock (_gate) ResetCode();
    }

    private void ResetCode()
    {
        var bytes = new byte[4];
        System.Security.Cryptography.RandomNumberGenerator.Fill(bytes);
        var n = (uint)BitConverter.ToInt32(bytes, 0) % 1_000_000;
        Code = n.ToString("D6");
        CodeChanged?.Invoke();
    }

    private static bool FixedTimeEquals(string? a, string b)
    {
        if (a is null || a.Length != 6) return false;
        int diff = 0;
        for (var i = 0; i < 6; i++) diff |= a[i] ^ b[i];
        return diff == 0;
    }

    private void Load()
    {
        try
        {
            if (!File.Exists(_storePath)) return;
            var list = JsonSerializer.Deserialize<List<string>>(File.ReadAllText(_storePath));
            if (list is not null)
                _paired = new HashSet<string>(list.Where(x => !string.IsNullOrWhiteSpace(x)),
                    StringComparer.OrdinalIgnoreCase);
        }
        catch (Exception)
        {
            // 损坏文件不阻塞启动，视为空白名单。
            _paired = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        }
    }

    private void Save()
    {
        try
        {
            File.WriteAllText(_storePath, JsonSerializer.Serialize(_paired.ToList(), JsonOptions));
        }
        catch (Exception)
        {
            // 持久化失败仅影响重启后的免输，不影响本次会话。
        }
    }
}
