using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;
using PalmPad.Desktop.Pairing;
using PalmPad.Desktop.Protocol;

namespace PalmPad.Desktop.Discovery;

/// <summary>
/// UDP 发现服务：监听 8766，收到 discover 广播后向源地址单播 discover_ack。
/// 对应 docs/03-通信协议.md 第 2 节。发现只解决「电脑在哪」，鉴权由配对机制负责。
/// 关键修复：discover_ack.addr 取「能到达手机源 IP 的同网段网卡地址」，
/// 而非固定的第一块网卡（多网卡/虚拟网卡会选错，导致手机连不上或列表异常）。
/// </summary>
public sealed class DiscoveryServer : IDisposable
{
    public const int DiscoveryPort = 8766;
    public const int ControlPort = 8765;

    private readonly UdpClient _udp;
    private readonly PairingStore _pairing;
    private readonly string _deviceName;
    private readonly CancellationTokenSource _cts = new();
    private readonly Action<string>? _log;
    private readonly string[] _lanAddresses;

    public DiscoveryServer(PairingStore pairing, Action<string>? log = null)
    {
        _pairing = pairing;
        _log = log;
        _deviceName = Environment.MachineName;
        _lanAddresses = FindLanAddresses();
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, DiscoveryPort));
    }

    public void Start() => _ = Task.Run(ListenAsync);

    private async Task ListenAsync()
    {
        _log?.Invoke($"发现服务已启动 UDP {DiscoveryPort}，局域网地址: [{string.Join(", ", _lanAddresses)}]");
        while (!_cts.IsCancellationRequested)
        {
            try
            {
                var result = await _udp.ReceiveAsync(_cts.Token);
                var text = Encoding.UTF8.GetString(result.Buffer);
                var remoteIp = result.RemoteEndPoint.Address;
                var ack = Handle(text, remoteIp);
                if (ack is null) continue;

                var bytes = Encoding.UTF8.GetBytes(Proto.ToJson(ack));
                await _udp.SendAsync(bytes, result.RemoteEndPoint);
                _log?.Invoke($"发现请求 <- {result.RemoteEndPoint}，应答 addr={ack.Addr} port={ack.Port}");
            }
            catch (OperationCanceledException) { break; }
            catch (SocketException ex) { _log?.Invoke($"发现服务套接字错误: {ex.Message}"); }
            catch (Exception ex) { _log?.Invoke($"发现服务异常: {ex.Message}"); }
        }
    }

    private DiscoverAckMsg? Handle(string text, IPAddress remoteIp)
    {
        if (Proto.Parse(text) is not DiscoverMsg msg || msg.V != 1)
        {
            _log?.Invoke($"忽略不匹配的发现请求: {text}");
            return null;
        }
        return new DiscoverAckMsg
        {
            Addr = PickAddressFor(remoteIp),
            Port = ControlPort,
            Device = _deviceName,
            PairingRequired = !HasAnyPairedDevice(),
        };
    }

    private bool HasAnyPairedDevice() => _pairing.PairedDevices.Count > 0;

    /// <summary>选出与手机源 IP 同子网的局域网地址；没有匹配则退回第一个可用地址。</summary>
    private string PickAddressFor(IPAddress remoteIp)
    {
        try
        {
            var remoteBytes = remoteIp.GetAddressBytes();
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ua in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ua.Address.AddressFamily != AddressFamily.InterNetwork ||
                        IPAddress.IsLoopback(ua.Address)) continue;
                    if (InSameSubnet(remoteBytes, ua.Address.GetAddressBytes(), ua.PrefixLength))
                        return ua.Address.ToString();
                }
            }
        }
        catch (Exception ex) { _log?.Invoke($"选择网卡地址失败: {ex.Message}"); }
        return _lanAddresses.FirstOrDefault() ?? "127.0.0.1";
    }

    private static bool InSameSubnet(byte[] a, byte[] b, int prefixLength)
    {
        if (a.Length != 4 || b.Length != 4) return false;
        var full = prefixLength / 8;
        var bits = prefixLength % 8;
        for (var i = 0; i < full; i++)
            if (a[i] != b[i]) return false;
        if (bits > 0)
        {
            var mask = (byte)(0xFF << (8 - bits));
            if ((a[full] & mask) != (b[full] & mask)) return false;
        }
        return true;
    }

    /// <summary>取所有可用的非回环 IPv4（排除常见虚拟网卡段），用于启动日志与兜底。</summary>
    private static string[] FindLanAddresses()
    {
        var result = new List<string>();
        try
        {
            foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
            {
                if (ni.OperationalStatus != OperationalStatus.Up) continue;
                foreach (var ip in ni.GetIPProperties().UnicastAddresses)
                {
                    if (ip.Address.AddressFamily == AddressFamily.InterNetwork &&
                        !IPAddress.IsLoopback(ip.Address))
                        result.Add(ip.Address.ToString());
                }
            }
        }
        catch (Exception) { }
        return result.ToArray();
    }

    public void Dispose()
    {
        _cts.Cancel();
        _udp.Dispose();
        _cts.Dispose();
    }
}
