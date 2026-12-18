using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Text;
using System.Text.Json;
using PalmPad.Desktop.Discovery;
using PalmPad.Desktop.Injection;
using PalmPad.Desktop.Net;
using PalmPad.Desktop.Pairing;

// 端到端自检：发现 -> 握手/配对/免输/ping -> move/click 注入路由（含灵敏度）。
var passed = 0;
var failed = 0;

void Check(bool ok, string label)
{
    if (ok) { passed++; Console.WriteLine($"  PASS  {label}"); }
    else { failed++; Console.WriteLine($"  FAIL  {label}"); }
}

// 不实际注入鼠标，记录注入调用供断言。
var recorder = new RecordingInjector();
var testDir = Path.Combine(Path.GetTempPath(), "palmpad-e2e-" + Guid.NewGuid().ToString("N"));
var pairing = new PairingStore(testDir);
var logs = new List<string>();
void Log(string m) { lock (logs) logs.Add(m); }
var router = new MessageRouter(recorder, Log);

var discovery = new DiscoveryServer(pairing, Log);
var ws = new WsServer(pairing, router, Log, port: 18765)
{
    SessionConfigurator = s => s.Sensitivity = 2.0, // 验证服务端灵敏度系数
};
discovery.Start();
ws.Start();
await Task.Delay(300);

Console.WriteLine("== PalmPad 端到端自检（阶段 0 全流程 + 阶段 1 注入路由） ==");

// 1) UDP 发现：向 8766 发 discover，收 discover_ack。
try
{
    using var udp = new UdpClient { Client = { ReceiveTimeout = 2000 } };
    var req = Encoding.UTF8.GetBytes("{\"type\":\"discover\",\"v\":1}");
    await udp.SendAsync(req, new IPEndPoint(IPAddress.Loopback, DiscoveryServer.DiscoveryPort));
    var reply = await udp.ReceiveAsync();
    var json = JsonDocument.Parse(reply.Buffer).RootElement;
    Check(json.GetProperty("type").GetString() == "discover_ack", "UDP discover -> discover_ack");
    Check(json.GetProperty("port").GetInt32() == 8765, "discover_ack.port = 8765（协议默认）");
    Check(!string.IsNullOrEmpty(json.GetProperty("addr").GetString()), "discover_ack.addr 非空");
    Check(json.GetProperty("pairing_required").GetBoolean(), "首次发现 pairing_required=true");
}
catch (Exception ex)
{
    Check(false, $"UDP 发现: {ex.Message}");
}

// WebSocket 客户端工具
static async Task<string> Recv(ClientWebSocket ws, CancellationToken ct)
{
    var buf = new byte[4096];
    var sb = new StringBuilder();
    WebSocketReceiveResult r;
    do
    {
        r = await ws.ReceiveAsync(buf, ct);
        sb.Append(Encoding.UTF8.GetString(buf, 0, r.Count));
    } while (!r.EndOfMessage);
    return sb.ToString();
}
static Task Send(ClientWebSocket ws, string text, CancellationToken ct)
    => ws.SendAsync(Encoding.UTF8.GetBytes(text), WebSocketMessageType.Text, true, ct);

var cts = new CancellationTokenSource(TimeSpan.FromSeconds(8));
var deviceId = "e2e-device-" + Guid.NewGuid().ToString("N");

// 2) 首次握手：hello -> 要求配对码
using (var client = new ClientWebSocket())
{
    await client.ConnectAsync(new Uri("ws://127.0.0.1:18765"), cts.Token);
    await Send(client, $"{{\"type\":\"hello\",\"version\":1,\"device_id\":\"{deviceId}\",\"device\":\"E2E\"}}", cts.Token);
    var ack = JsonDocument.Parse(await Recv(client, cts.Token)).RootElement;
    Check(!ack.GetProperty("ok").GetBoolean() && ack.GetProperty("reason").GetString() == "pairing_required",
        "未配对 hello -> pairing_required");

    // 3) 输错配对码 -> error 2002
    var wrong = pairing.Code == "000000" ? "111111" : "000000";
    await Send(client, $"{{\"type\":\"pair\",\"device_id\":\"{deviceId}\",\"code\":\"{wrong}\"}}", cts.Token);
    var err = JsonDocument.Parse(await Recv(client, cts.Token)).RootElement;
    Check(err.GetProperty("type").GetString() == "error" && err.GetProperty("code").GetInt32() == 2002,
        "错误配对码 -> error 2002");
}

await Task.Delay(150);

// 4) 正确配对码 -> 成功；5) ping -> pong
using (var client = new ClientWebSocket())
{
    await client.ConnectAsync(new Uri("ws://127.0.0.1:18765"), cts.Token);
    await Send(client, $"{{\"type\":\"hello\",\"version\":1,\"device_id\":\"{deviceId}\",\"device\":\"E2E\"}}", cts.Token);
    await Recv(client, cts.Token); // pairing_required
    await Send(client, $"{{\"type\":\"pair\",\"device_id\":\"{deviceId}\",\"code\":\"{pairing.Code}\"}}", cts.Token);
    var ok = JsonDocument.Parse(await Recv(client, cts.Token)).RootElement;
    Check(ok.GetProperty("ok").GetBoolean(), "正确配对码 -> hello_ack ok=true");
    Check(pairing.IsPaired(deviceId), "配对后写入白名单");

    var t = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
    await Send(client, $"{{\"type\":\"ping\",\"t\":{t}}}", cts.Token);
    var pong = JsonDocument.Parse(await Recv(client, cts.Token)).RootElement;
    Check(pong.GetProperty("type").GetString() == "pong" && pong.GetProperty("t").GetInt64() == t,
        "ping -> pong 回显时间戳");

    // 6) 输入注入路由：move 应用灵敏度系数 2.0 -> (10,-6)；click/scroll 原样透传。
    await Send(client, "{\"type\":\"move\",\"dx\":5,\"dy\":-3}", cts.Token);
    await Send(client, "{\"type\":\"click\",\"button\":\"left\",\"action\":\"tap\"}", cts.Token);
    await Send(client, "{\"type\":\"scroll\",\"lines\":1}", cts.Token);
    await Send(client, "{\"type\":\"click\",\"button\":\"right\",\"action\":\"tap\"}", cts.Token);
    // 阶段 3 键盘：组合键按 down/tap/up 逐条路由，text 原样透传。
    await Send(client, "{\"type\":\"key\",\"code\":\"CTRL\",\"action\":\"down\"}", cts.Token);
    await Send(client, "{\"type\":\"key\",\"code\":\"C\",\"action\":\"tap\"}", cts.Token);
    await Send(client, "{\"type\":\"key\",\"code\":\"CTRL\",\"action\":\"up\"}", cts.Token);
    await Send(client, "{\"type\":\"text\",\"text\":\"你好 PalmPad 123\"}", cts.Token);
    // 阶段 5 抖音增强：音量 up/down/mute 路由。
    await Send(client, "{\"type\":\"volume\",\"action\":\"up\"}", cts.Token);
    await Send(client, "{\"type\":\"volume\",\"action\":\"down\"}", cts.Token);
    await Send(client, "{\"type\":\"volume\",\"action\":\"mute\"}", cts.Token);
    await Send(client, "{\"type\":\"move_to\",\"x\":0.82,\"y\":0.5}", cts.Token);
    await Task.Delay(150);
    var move = recorder.Moves.LastOrDefault();
    Check(move == (10, -6), $"move 经灵敏度注入 -> (10,-6)，实际 {move}");
    var click = recorder.Clicks.FirstOrDefault();
    Check(click == ("left", "tap"), $"click 透传 -> (left,tap)，实际 {click}");
    Check(recorder.Scrolls.LastOrDefault() == 1, $"scroll 透传 -> lines=1，实际 {recorder.Scrolls.LastOrDefault()}");
    Check(recorder.Clicks.LastOrDefault() == ("right", "tap"), $"右键 click 透传 -> (right,tap)，实际 {recorder.Clicks.LastOrDefault()}");
    Check(recorder.Keys.SequenceEqual(new[] { ("CTRL", "down"), ("C", "tap"), ("CTRL", "up") }),
        $"组合键路由 -> CTRL down/C tap/CTRL up，实际 {string.Join(",", recorder.Keys)}");
    Check(recorder.Texts.LastOrDefault() == "你好 PalmPad 123",
        $"text 透传中文/空格/数字，实际 {recorder.Texts.LastOrDefault()}");
    Check(recorder.Volumes.SequenceEqual(new[] { "up", "down", "mute" }),
        $"volume 路由 -> up/down/mute，实际 {string.Join(",", recorder.Volumes)}");
    var moveTo = recorder.MovesTo.LastOrDefault();
    Check(recorder.MovesTo.Count == 1 && Math.Abs(moveTo.Item1 - 0.82) < 1e-9 && Math.Abs(moveTo.Item2 - 0.5) < 1e-9,
        $"move_to 路由 -> (0.82, 0.5)，实际 {moveTo}");
}

await Task.Delay(150);

// 6) 免输：已配对设备重新 hello 直接通过
using (var client = new ClientWebSocket())
{
    await client.ConnectAsync(new Uri("ws://127.0.0.1:18765"), cts.Token);
    await Send(client, $"{{\"type\":\"hello\",\"version\":1,\"device_id\":\"{deviceId}\",\"device\":\"E2E\"}}", cts.Token);
    var ack = JsonDocument.Parse(await Recv(client, cts.Token)).RootElement;
    Check(ack.GetProperty("ok").GetBoolean(), "已配对设备重连免输");
}

discovery.Dispose();
ws.Dispose();
try { Directory.Delete(testDir, true); } catch { }

Console.WriteLine($"\n结果: {passed} 通过, {failed} 失败");
return failed == 0 ? 0 : 1;

// 记录型注入器：仅收集调用，不触碰真实输入系统。
sealed class RecordingInjector : IInputInjector
{
    public readonly List<(int, int)> Moves = new();
    public readonly List<(string, string)> Clicks = new();
    public readonly List<int> Scrolls = new();
    public readonly List<(string, string)> Keys = new();
    public readonly List<string> Texts = new();
    public readonly List<string> Volumes = new();
    public readonly List<(double, double)> MovesTo = new();
    public void Move(int dx, int dy) { lock (Moves) Moves.Add((dx, dy)); }
    public void MoveTo(double x, double y) { lock (MovesTo) MovesTo.Add((x, y)); }
    public void Click(string button, string action) { lock (Clicks) Clicks.Add((button, action)); }
    public void Scroll(int lines) { lock (Scrolls) Scrolls.Add(lines); }
    public void Key(string code, string action) { lock (Keys) Keys.Add((code, action)); }
    public void Text(string text) { lock (Texts) Texts.Add(text); }
    public void Volume(string action) { lock (Volumes) Volumes.Add(action); }
}
