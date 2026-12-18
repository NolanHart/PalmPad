# PalmPad

[![License](https://img.shields.io/badge/license-MIT-green.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%208%2B%20%7C%20Windows%2010%2B-blue.svg)](#环境要求)
[![Version](https://img.shields.io/badge/version-v1.0.1-orange.svg)](https://github.com/NolanHart/PalmPad)
[![Languages](https://img.shields.io/badge/Kotlin%20%2B%20C%23-.NET%208-purple.svg)](#技术栈)

> **把 Android 手机变成 Windows 电脑的无线遥控器**：通用触控板 + 键盘，并为电脑浏览器刷**抖音网页版**做了专属优化（上下滑切视频、双击点赞、单指长按快进、音量键调电脑音量）。

PalmPad 是一个自研的局域网/蓝牙远程输入工具：手机采集触摸与按键，通过 **Wi-Fi（WebSocket）** 或 **经典蓝牙（RFCOMM SPP）** 发送到电脑端的 `PalmPad`，电脑端调用 Windows `SendInput` 注入真实的鼠标/键盘/音量事件。手机无需 root，电脑无需安装驱动，同一 Wi-Fi 或已配对蓝牙即可使用。

- 自动发现局域网内运行 PalmPad 的电脑（同时支持手机开热点给电脑用的场景），点选即可连接；
- **首次连接需输入电脑端显示的 6 位配对码**，配对成功后记住设备、后续免输；
- 连接页 WiFi / 蓝牙左右分栏，只显示正在运行 PalmPad 的电脑名称；
- 双模式：**触控板模式**（通用鼠标/键盘/滚动）与**抖音模式**（全屏盲操手势），共享同一条连接，切换不重连。

## 功能特性

- **双传输通道**
  - Wi-Fi：UDP 广播自动发现 + WebSocket 控制，低延迟；
  - 经典蓝牙：RFCOMM SPP 透传，同一套 JSON 协议，无需路由器/同一 Wi-Fi；Wi-Fi 不可用或 PC 蓝牙未开启时自动降级。
- **安全连接**
  - 6 位一次性配对码（每次启动刷新、仅内存）+ `device_id` 白名单持久化；
  - 未配对设备无法注入任何输入；电脑端支持删除单个设备/重置配对码。
- **触控板模式**
  - 单指相对移动、轻触左键（双击=双击）、长按右键、双指自然滚动；
  - 右侧可调宽抖音滑动条（12%–50%，最大半屏，宽度持久化）；
  - 顶部锁图标一键锁定全部触控输入，防止躺着/手持误触；锁定状态下设置与鼠标灵敏度也不可调节；
  - 返回图标与系统返回键均需 2 秒内连点两次，锁定时禁用。
- **键盘输入**
  - 文本输入框实时同步（支持中文输入法上屏文本与退格）；
  - Esc/Tab/方向键/回车/退格；复制/粘贴/剪切/撤销/全选（Ctrl 组合键）、Alt+Tab。
- **抖音模式（为盲操设计）**
  - 单指上/下滑切视频，单击暂停/播放，双击点赞/取消点赞（`Z`），单指长按快进（按住连续发送 `→`，松开停止）；
  - 双指双击推荐/取消推荐（`P`，严格判定间隔/位移），双指长按解锁内嵌触控板，再次双指长按重新上锁；
  - 手机物理音量键仅在抖音模式接管电脑音量；
  - 模式默认上锁，防止误触切回触控板模式或断开连接；
  - 触觉反馈区分点赞/取消/推荐/解锁，不依赖看屏幕。
- **桌面端体验**
  - WinForms 界面（标题 `PalmPad`，右下角显示版本号）、系统托盘、关闭/最小化到后台、开机自启（当前用户免管理员）；
  - 单实例保护：重复启动会唤醒已运行窗口；端口冲突时友好提示不崩溃；
  - 自包含单文件 exe（无需预先安装 .NET 运行时）。
- **其他**
  - 应用内 RTT 延迟显示（≤60ms 青色，否则橙色）；
  - 蓝牙通道 Move 合并、批量写入与高频保活优化；
  - 暗色主题界面，夜间使用不刺眼。

## 环境要求

| 端 | 要求 |
|---|---|
| 手机 | Android 8.0（API 26）及以上；需要 Wi-Fi 或经典蓝牙（可选）；权限见[权限与隐私](#权限与隐私说明) |
| 电脑 | Windows 10（推荐 2004/19041 及以上）/ Windows 11，x64；使用发布版单文件 exe 无需安装 .NET 运行时 |
| 蓝牙（可选） | 手机与电脑需先在系统蓝牙中配对；电脑需有经典蓝牙适配器并开启蓝牙 |
| 构建电脑端 | .NET SDK 8.0 及以上（实测 .NET SDK 10 可编译 `net8.0-windows10.0.19041.0`）；Windows 桌面 |
| 构建手机端 | JDK 17+（实测 Java 21 Temurin）、Android SDK Platform 35、Build-Tools；Gradle Wrapper 8.11.1、AGP 8.7.2、Kotlin 2.2.10 |
| 运行 E2E | .NET SDK，且运行前需先停止已启动的桌面端（端口冲突） |

> 手机端不要求 Google 服务；不需要 root。部分 ROM（如 ColorOS）的系统双指长按识屏会与抖音模式手势冲突，见 [FAQ](#常见问题-faq)。

## 安装与构建

### 直接使用（推荐）

1. **电脑端**：从 [GitHub Releases](https://github.com/NolanHart/PalmPad/releases/latest) 下载 Windows 版本（三种包**功能完全相同**，只是打包方式不同，按需任选其一）：

   | 发布文件（v1.0.1） | 体积 | 需要 .NET 运行时 | 适合谁 |
   |---|---|---|---|
   | `PalmPad-v1.0.1-windows-x64-standalone-compressed.exe` | 约 75 MB | 否（自包含，已压缩） | **推荐大多数人**：体积与易用性均衡，下载后直接运行；首次启动会先解压，略慢几秒 |
   | `PalmPad-v1.0.1-windows-x64-standalone.exe` | 约 179 MB | 否（自包含，未压缩） | 磁盘空间充足、希望**启动最快**的用户 |
   | `PalmPad-v1.0.1-windows-x64-framework-dependent.exe` | 约 25 MB | 是：需已安装 [.NET 8 Desktop Runtime (x64)](https://dotnet.microsoft.com/download/dotnet/8.0) | 开发者或电脑上已经装了 .NET 8 的用户，追求最小体积 |

   > 不确定选哪个？选 **standalone-compressed**（约 75 MB）即可：不依赖 .NET 运行时，体积适中。

   - 双击运行，Windows 防火墙弹窗时请允许“专用/公用网络”访问（放行 UDP 8766 入站与 TCP 8765）。
2. **手机端**：安装 APK：
   - 正式签名版：`android/app/build/outputs/apk/release/app-release.apk`（v1.0.1）
   - 调试版：`android/app/build/outputs/apk/debug/app-debug.apk`
   - 两者签名不同，覆盖安装需先卸载旧版本（会清空应用内配对/设置数据）。

```powershell
# 通过 ADB 安装（示例）
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r android\app\build\outputs\apk\release\app-release.apk
```

### 从源码构建桌面端

```powershell
cd desktop
dotnet build                 # 编译 Debug 版
dotnet run --no-build        # 启动（也可以运行 bin\Debug\...\PalmPad.exe）

# 发布自包含单文件 exe（未压缩，约 179 MB，启动最快，无需 .NET）
dotnet publish -c Release -r win-x64 --self-contained true `
  -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:DebugType=None

# 发布自包含压缩单文件 exe（约 75 MB，推荐，无需 .NET）
dotnet publish -c Release -r win-x64 --self-contained true `
  -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:DebugType=None `
  -p:EnableCompressionInSingleFile=true

# 发布框架依赖单文件 exe（约 25 MB，目标机需安装 .NET 8 Desktop Runtime x64）
dotnet publish -c Release -r win-x64 --self-contained false `
  -p:PublishSingleFile=true -p:DebugType=None
```

### 从源码构建 Android 端

```powershell
cd android
.\gradlew assembleDebug --no-daemon     # 调试 APK
.\gradlew assembleRelease --no-daemon   # 正式签名 Release APK
```

正式 Release 签名读取本地 `android/keystore.properties`（**不入库**）；没有该文件时自动回退 debug 签名。需要自行签名时，在该文件中写入：

```properties
storeFile=your-release.jks
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
```

> 仓库作者本地已生成 `android/palmpad-release.jks`（alias `palmpad`），与 `keystore.properties` 一起被 `.gitignore` 忽略；发布/升级 Release APK 时需保留同一 keystore，否则无法覆盖安装。

### 运行端到端自检（桌面端）

```powershell
# 运行前必须先停掉正在运行的 PalmPad 进程（占用 TCP 8765 / UDP 8766）
cd tests\PalmPad.E2E
dotnet run
# 预期输出：结果: 17 通过, 0 失败
```

## 快速开始

1. **启动电脑端**：运行 `PalmPad.exe`，窗口会显示绿色 6 位配对码与局域网监听信息；关闭窗口/最小化会隐藏到系统托盘并继续在后台运行。需要开机自启可勾选“开机自启动（当前用户，最小化到托盘）”。
2. **手机连接电脑**：
   - **WiFi**：打开 App 自动扫描，左列会列出正在运行 PalmPad 的电脑名称，点选后首次输入电脑端显示的 6 位配对码；
   - **蓝牙**：先在系统蓝牙中让手机与电脑配对并保持电脑端运行、电脑蓝牙开启；右列通过 SPP 探测确认运行中的电脑后显示名称，点选连接（首次同样需要配对码）；
   - **手动兜底**：右上角 `+` 输入 `电脑IP:8765`（电脑开热点时可用电脑热点网卡 IP，如 `192.168.43.x:8765`）。
3. **开始控制**：连接成功后进入控制页，默认触控板模式；顶部标签可切换到抖音模式，两模式共享连接不重连。
4. **抖音模式准备**：电脑浏览器打开并登录 `douyin.com`，确保页面焦点在视频区域；手机切到「抖音模式」，按下方手势表操作即可。

## 手势与按键操作速查表

### 触控板模式

| 操作 | 作用 | 说明 |
|---|---|---|
| 单指滑动 | 移动电脑指针 | 灵敏度滑块 0.25x–2.0x |
| 轻触一下 | 鼠标左键点击（连续轻触两次=双击） | 位移 < 8dp 且 < 400ms |
| 单指长按约 400ms | 鼠标右键 | 按住期间不移动指针 |
| 双指上/下滑 | 网页/文档滚动 | 自然滚动：手指下滑页面下移 |
| 右侧滑动条 `▲` / 向上滑 | 下一个视频 | 发送 `scroll +1` |
| 右侧滑动条 `▼` / 向下滑 | 上一个视频 | 发送 `scroll -1` |
| 拖动中间分隔条 | 调节右侧滑动条宽度 | 12%–50%，默认 18%（最大半屏），自动保存 |
| 顶部锁图标 | 锁定/解锁触控输入 | 锁定后触控板、侧边条、分隔条、鼠标键、键盘以及设置里的指针灵敏度全部禁用 |
| 左上角 `<` | 返回连接页 | 2 秒内连点两次；锁定时禁用 |
| 系统返回键 | 控制页同返回逻辑；连接页退出桌面 | 控制页遵循返回/锁定规则；连接页 2 秒内连点两次才退出到桌面 |
| 底部「左键 / 中键 / 右键」 | 鼠标左键 / 中键 / 右键点击 | 锁定后不可用 |
| 工具栏 `▸` 图标 | 收起/展开底部鼠标三键 | |
| 工具栏键盘图标 / `Ctrl` | 展开键盘面板 | `Ctrl` 同时提示常用组合键 |

### 键盘面板

| 按键 | 作用 |
|---|---|
| 文本输入框 | 打字实时同步到电脑（中文输入法组词上屏后发送；删除发送退格） |
| `Esc` / `Tab` | 发送 ESC / TAB |
| `←` `↑` `↓` `→` | 方向键 |
| `回车` / `退格` | ENTER / BACKSPACE |
| `复制` / `粘贴` / `剪切` / `撤销` / `全选` | Ctrl+C / Ctrl+V / Ctrl+X / Ctrl+Z / Ctrl+A |
| `Alt+Tab` | 切换电脑窗口 |

### 抖音模式（盲操）

| 手势 / 按键 | 作用 | 电脑侧按键 / 震动反馈 |
|---|---|---|
| 单指上滑 | 下一个视频 | `Scroll +1` |
| 单指下滑 | 上一个视频 | `Scroll -1` |
| 单击 | 暂停 / 播放 | 空格（延迟 280ms 判定，避免与双击冲突） |
| 双击 | 点赞 / 取消点赞（toggle） | `Z`；两短震=已点赞，一长震=已取消 |
| 单指长按约 500ms（按住不放） | 快进（连续发送方向键 `→`，松开即停） | 每 300ms 发送一次 `ARROW_RIGHT`；触发时轻震一次；松手、第二根手指按下或切出抖音模式立即停止 |
| 双指双击 | 推荐 / 取消推荐（toggle） | `P`；单次点按 ≤250ms、位移 ≤12dp；两次间隔 ≤350ms、位置差 ≤40dp；中震=推荐，两中短震=取消 |
| 单指左滑或右滑（避开屏幕左右边缘 10% 起滑） | 打开 / 关闭评论区 | `X`；轻震；位移 ≥60dp、横向占优、400ms 内；打开后鼠标自动移到评论区（`move_to`），单指上/下滑滚动评论；再次左滑或右滑关闭后鼠标移回视频区 |
| 双指左滑 | 分享 | `V`；轻震；仅发送快捷键，不移动鼠标 |
| 双指下滑 | 进入作者主页 | `F`；轻震；打开后鼠标自动移到作者主页主内容区，单指上/下滑即可浏览作品 |
| 双指长按约 600ms | 解锁内嵌触控板 | 解锁震动；期间位移超过 30dp 或手指变化则取消 |
| 内嵌触控板内双指长按约 600ms | 重新上锁回到手势区 | 一记短震 |
| 解锁后的内嵌触控板 | 单指移动 / 轻触点击 / 双击 / 长按右键 / 双指滚动 | 人眼观察状态下操作评论区、收藏、分享等 |
| 手机音量 `+` / `-` / 静音键 | 调大 / 调小 / 静音电脑系统音量 | 仅抖音模式拦截，手机自身音量不变 |
| 顶部锁图标 | 模式锁：锁定 / 解锁切回触控板模式 | 进入抖音模式默认上锁；解锁后才可切换模式或返回连接页 |
| 左上角 `<` / 系统返回键 | 返回连接页 | 解锁模式锁后，2 秒内连点两次 |

### 抖音网页版快捷键参考

| 键 | 功能 | 手机端映射 |
|---|---|---|
| `Z` | 赞 / 取消赞 | 双击（点赞/取消点赞切换） |
| `P` | 推荐给朋友 | 双指双击（推荐/取消推荐） |
| `X` | 评论 | 单指左滑或右滑（打开评论区后鼠标自动进入评论区，单指滑动浏览评论） |
| `V` | 分享 | 双指左滑（保持现状，无额外汇标移动） |
| `J` | 清屏 | 解锁内嵌触控板点击 |
| `R` | 不感兴趣 | 无专用手势（可解锁内嵌触控板点击页面按钮） |
| `F` | 进入作者主页 | 双指下滑（打开后鼠标自动移到作者主页内容区，单指滑动浏览） |
| `→` | 快进 | 单指长按（按住期间每 300ms 发送一次，松开停止） |
| `空格` | 暂停 / 播放 | 单击 |

### 连接与桌面端

| 操作 | 作用 |
|---|---|
| 连接页点电脑名称（WiFi / 蓝牙列） | 连接该电脑；首次连接弹出配对码输入框 |
| 连接页右上角 `+` | 手动输入 `IP:端口` 连接 |
| 连接页顶部菜单图标 | 重新扫描 WiFi + 蓝牙 |
| 手机顶部 `xxms` | RTT 延迟显示（≤60ms 青色，否则橙色） |
| 电脑端关闭按钮 / 最小化 | 隐藏到系统托盘，服务继续在后台运行 |
| 系统托盘图标双击 / 右键 | 双击恢复主窗口 / 右键菜单（显示主窗口、退出 PalmPad） |
| 再次打开 PalmPad | 单实例保护：不会启动第二套服务，会唤醒已运行的窗口（含托盘隐藏状态） |
| 电脑端「开机自启动」复选框 | 写入当前用户启动项，以 `--tray` 启动后最小化到托盘 |

## 常用命令与配置说明

### 常用命令

```powershell
# 桌面端
cd desktop
dotnet build
dotnet run --no-build
dotnet publish -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:DebugType=None

# 端到端自检（先停桌面端进程）
cd tests\PalmPad.E2E
dotnet run

# Android
cd android
.\gradlew assembleDebug --no-daemon
.\gradlew assembleRelease --no-daemon

# 安装与查看日志
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" install -r app\build\outputs\apk\debug\app-debug.apk
& "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" logcat -s PalmPad DiscoveryClient InputClient
```

### 配置与数据位置

| 配置项 | 默认值 | 存储位置 |
|---|---|---|
| 指针灵敏度 | 70%（0.7x），范围 25%–200% | 手机 `SharedPreferences`（`palmpad_settings`） |
| 右侧抖音滑动区宽度 | 18%，范围 12%–50% | 手机 `SharedPreferences`（`palmpad_settings`） |
| 手机设备 ID / 已配对电脑标记 | 自动生成 UUID | 手机 `SharedPreferences`（`palmpad_pairing`） |
| 电脑端监听端口 | UDP 发现 8766 / TCP 控制 8765 / 蓝牙 RFCOMM SPP | 固定 |
| 电脑端配对码 | 每次启动随机 6 位 | 仅内存，不落盘 |
| 电脑端已配对白名单 | — | `%APPDATA%\PalmPad\paired.json` |
| 开机自启动 | 关闭 | `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` 值 `PalmPad`（`"PalmPad.exe" --tray`） |
| 蓝牙服务 UUID | `00001101-0000-1000-8000-00805F9B34FB` | 固定（手机/电脑一致） |

> 手机端灵敏度与服务端 `Session.Sensitivity` 不要同时调为非 1，否则会双重放大；服务端默认 1.0。

## 常见问题 FAQ

**Q：手机扫不到电脑怎么办？**
1. 确认电脑端 `PalmPad.exe` 正在运行（可能隐藏在系统托盘），按 `Ctrl+Shift+Esc` 或托盘图标查看；
2. 检查 Windows 防火墙是否放行 UDP 8766 入站与 TCP 8765（网络为“公用”时也要允许）；
3. 关闭路由器的 AP 隔离；手机开热点给电脑用时，确认手机与电脑都在同一热点网段；
4. 仍不行时，在连接页点右上角 `+`，手动输入电脑 IP:端口（电脑热点场景可用 `ipconfig` 查看热点网卡 IP）。

**Q：首次连接为什么要配对码？**
为了防止同一局域网/附近任意设备都能控制你的电脑。配对码显示在电脑端窗口、每次启动刷新、仅内存保存；配对成功后写入白名单，下次免输。电脑端可删除单个设备或重置配对码使全部失效。

**Q：蓝牙列看不到电脑？**
1. 手机与电脑必须先在**系统蓝牙**中完成配对；电脑蓝牙需开启，电脑端 PalmPad 需运行；
2. Windows 若无法被连接，请在蓝牙设置中勾选“允许蓝牙设备查找此电脑”；
3. Android 12+ 首次点击蓝牙列的“需要蓝牙权限”授权；
4. 蓝牙列显示“正在查找运行 PalmPad 的电脑…”时请稍等几秒（离线已配对电脑有约 5 秒探测等待）；未找到可点击提示重试。

**Q：双指长按没有反应 / 触发了系统功能？**
ColorOS（OPPO/realme/一加）默认会触发“识屏/智慧识屏”，请到「设置 → 小布助手（或便捷工具/特色功能）→ 识屏/智慧识屏」关闭。其他系统请检查华为/荣耀“智慧识屏”、小米/澎湃“小爱识屏/三指截屏”、vivo“智慧识屏/超级截屏”、三星“动作与手势”等是否占用双指长按；本应用不使用三指手势（避免 ColorOS 小布记忆/截屏冲突）。

**Q：抖音模式手势没反应？**
- 点赞/取消点赞使用网页快捷键 `Z`，推荐/取消推荐使用 `P`，需要**已登录抖音**且页面焦点在视频区域；若焦点在搜索框/评论输入框，`Z`/`P` 会变成输入字符，请先用解锁后的内嵌触控板点一下视频区域。
- 蓝牙连接延迟高于 Wi-Fi（已优化）；若偶发高延迟可尝试关闭电脑蓝牙适配器的省电选项。

**Q：抖音模式为什么切不回触控板模式？**
抖音模式默认上锁，防止躺着误触切回；点顶部锁图标解锁后再切换。触控板模式也可用同一锁图标锁定全部触控输入。

**Q：锁定状态下为什么点「设置」没反应 / 调不了灵敏度？**
触控板模式锁定或抖音模式锁定期间，设置对话框与指针灵敏度调节会被禁用，防止误触修改；先点顶部锁图标解锁即可调节。

**Q：抖音模式单指长按快进怎么用？**
按住屏幕约 500ms 后开始连续发送方向键 `→` 快进（每 300ms 一次），松开手指、第二根手指按下或切出抖音模式会立即停止；取消点赞请使用双击 `Z` 切换。

**Q：电脑端窗口关掉后连不上了？**
关闭按钮/最小化只是隐藏到系统托盘，服务仍在后台；请双击托盘中的 PalmPad 图标恢复窗口。要真正退出请用托盘右键「退出 PalmPad」。

**Q：Windows 三个发布包怎么选？**
它们功能完全一样，只是打包方式不同：`standalone-compressed.exe`（约 75 MB，推荐）不需要装 .NET，下载即用；`standalone.exe`（约 179 MB）未压缩、启动最快；`framework-dependent.exe`（约 25 MB）体积最小，但电脑必须先装 .NET 8 Desktop Runtime (x64)。拿不准就选压缩自包含版。

**Q：再次双击 exe 没反应 / 端口被占用？**
PalmPad 是单实例的：再次启动会把已有窗口（即使隐藏在托盘）唤到前台。若提示端口被占用，请检查是否被其他程序占用 TCP 8765 / UDP 8766。

**Q：手机开热点给电脑用能用吗？**
可以。手机和电脑仍在同一局域网；App 自动发现会枚举热点 AP 网卡（默认网络为蜂窝数据时也能发现），找不到时手动输入电脑热点 IP（如 `192.168.43.x:8765`）。

**Q：正式版 APK 能直接覆盖安装调试版吗？**
不能：Release 与 Debug 签名不同，需要先卸载旧版再安装；卸载会清空 App 内配对与设置数据。

## 权限与隐私说明

### 隐私承诺

- **无账号、无云端、无遥测**：PalmPad 不注册、不登录、不上传任何使用数据，不嵌入统计/广告 SDK；
- **仅本地通信**：手机与电脑通过局域网 WebSocket 或经典蓝牙 RFCOMM 直接通信；配对码、输入事件只在本机与你的电脑之间传输；
- **不读取无关数据**：不访问通讯录、短信、照片、麦克风、摄像头、位置信息或文件存储；文本输入仅发送你在键盘面板里实际输入的内容；
- **本机存储**：手机端仅保存设备 ID、已配对标记、灵敏度与滑动区宽度；电脑端仅保存已配对设备白名单 `%APPDATA%\PalmPad\paired.json`，开启开机自启时写入当前用户启动项；
- **安全边界**：首次连接强制 6 位配对码认证 + 白名单，未配对设备无法注入输入；传输未额外加密（局域网/蓝牙链路本身），建议仅在可信网络中使用，公共 Wi-Fi 下请配合配对码与系统防火墙使用。

### Android 权限清单

| 权限 | 用途 | 说明 |
|---|---|---|
| `INTERNET` | 连接电脑 WebSocket | 局域网通信 |
| `ACCESS_WIFI_STATE` / `ACCESS_NETWORK_STATE` | UDP 广播发现、获取本机 Wi-Fi 状态 | 不用于定位 |
| `VIBRATE` | 点赞/解锁/上锁等触觉反馈 | 可在系统设置关闭 |
| `BLUETOOTH` / `BLUETOOTH_ADMIN`（Android 11 及以下） | 蓝牙连接与已配对设备列表 | 仅旧版本系统使用 |
| `BLUETOOTH_CONNECT`（Android 12+） | 读取已配对蓝牙设备并发起 RFCOMM 连接 | 连接页蓝牙列点击授权；不申请蓝牙扫描/定位权限 |

> 电脑端仅访问 `%APPDATA%\PalmPad` 保存配对白名单，并在用户主动勾选开机自启时读写 `HKCU\Software\Microsoft\Windows\CurrentVersion\Run` 的 `PalmPad` 项；不安装系统服务/驱动。

## 技术栈

| 端 | 语言 / 框架 | 关键库 |
|---|---|---|
| 手机 | Kotlin + Android View | OkHttp（WebSocket）、Coroutines、Material |
| 电脑 | C# / .NET 8 + WinForms | `System.Net.WebSockets`、`user32.dll` P/Invoke、`InTheHand.Net.Bluetooth`（32feet 4.2.2，蓝牙 RFCOMM） |
| 传输 | Wi-Fi WebSocket over TCP / 经典蓝牙 RFCOMM（SPP） | JSON 文本帧；蓝牙按换行分帧 |

## 项目结构

```
PalmPad/
├── README.md
├── LICENSE
├── docs/                  # 需求、架构、协议、开发计划、风险、交接文档
├── android/               # Android Studio 工程（Kotlin）
├── desktop/               # .NET 8 WinForms 工程（C#）
└── tests/PalmPad.E2E/     # 桌面端端到端自检
```

相关文档：[需求规格](docs/01-需求规格.md) · [架构设计](docs/02-架构设计.md) · [通信协议](docs/03-通信协议.md) · [开发计划](docs/04-开发计划.md) · [风险与决策记录](docs/05-风险与决策记录.md) · [交接文档](docs/06-交接文档.md)

## 工作状态

- [x] 阶段 0-2：发现/配对/握手、指针移动与点击、双指滚动、长按右键、暗色双页 UI 与可调抖音滑动条
- [x] 阶段 3：键盘输入（电脑端 Unicode 文本 + 虚拟键码注入，手机端键盘面板与常用组合键）
- [x] 阶段 4-5：触控板 / 抖音双模式切换（共享连接）；抖音模式全屏盲操手势；音量键调电脑音量；防误触锁定
- [x] 阶段 6-7：桌面端托盘/最小化后台/开机自启/单实例、单文件 exe、RTT 延迟显示、蓝牙 RFCOMM 连接与延迟优化、热点发现兼容、正式签名 Release APK（v1.0.0）
- [x] 真机自动回归（WiFi 发现/连接/控制页/RTT/系统返回防误触/蓝牙连接）与桌面端 E2E 17/17
- [x] 抖音模式网页动作手势扩展：单指左/右滑评论 `X`、双指左滑分享 `V`、双指下滑作者主页 `F`；移除「不感兴趣」手势；打开评论区/作者主页后自动把鼠标移入对应区域，单指上下滑浏览评论或作者作品；分享保持仅发 `V`
- [x] GitHub Release v1.0.0 发布（Android APK + Windows 三种发布包）
- [x] v1.0.1：锁定状态下禁用设置与灵敏度调节；抖音模式单指长按快进（→ 键连续发送），取消点赞统一为双击切换

> 详细进度、文件地图、构建与排查记录见 [docs/06-交接文档.md](docs/06-交接文档.md)。

## 欢迎贡献代码

欢迎任何人参与改进 PalmPad！仓库允许所有人 Fork，`main` 分支已开启保护，所有外部提交需经审核后合并：

1. **Fork 本仓库**，并在自己的分支上修改；
2. 完成后向 `NolanHart/PalmPad` 的 `main` 分支**提交 Pull Request**；
3. 维护者在 PR 中**审核代码**（可要求修改），**批准后由维护者合并**；
4. **未通过审核的提交无法合入 `main`**。

贡献建议：
- 提交前尽量在本地跑通构建与检查：桌面端 `dotnet build`、`cd tests/PalmPad.E2E && dotnet run`（需先停桌面服务），Android `cd android && .\gradlew assembleDebug`；
- 一个 PR 尽量只做一件事，说明改动目的、影响范围与验证方式；涉及协议变更时请同步更新 `docs/03-通信协议.md`；
- 请勿在代码、日志或提交中提交个人密钥、keystore、配对文件等敏感信息。

## 许可证

本项目基于 [MIT License](LICENSE) 开源，Copyright (c) 2026 NolanHart。

## 联系方式

- 邮箱：nolanhart@yeah.net
- GitHub：[@NolanHart](https://github.com/NolanHart)
- 问题反馈：欢迎提交 [Issue](https://github.com/NolanHart/PalmPad/issues) 或 Pull Request。
