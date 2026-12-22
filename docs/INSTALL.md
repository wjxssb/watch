# 安装 OpenCode Watch

OpenCode Watch 让你在三星 Galaxy Watch（Wear OS）上使用自己电脑上的 OpenCode：会话、终端、工作台窗口、文件、
游戏与整个桌面。它由三部分组成：

| 部分 | 在哪 | 怎么装 |
|---|---|---|
| 手表应用 `io.ocwatch.app` | 手表 | 下载 APK，用无线调试装上（第 3 节） |
| 电脑端：网关、`opencode-watch` 命令、游戏/声音脚本 | 电脑，你自己的用户下 | `scripts/install-pc.sh`（第 2 节） |
| OpenCode 服务、agent-screens 窗口服务、工作台 | 电脑 | 由 OpenCode 整套安装提供，不在本仓库 |

```
手表应用（内嵌 Tailscale 节点） ──tailnet──▶ 电脑网关 :29380 ──回环──▶ opencode serve（端口见 service.json）
                                                  └──▶ Sunshine（游戏与桌面串流，可选）
```

目录：
[1 需要什么](#1-需要什么) ·
[2 电脑端](#2-电脑端) ·
[3 装到手表](#3-装到手表) ·
[4 第一次打开：登录与配对](#4-第一次打开登录与配对) ·
[5 游戏与整个桌面（Sunshine）](#5-游戏与整个桌面sunshine) ·
[6 故障排查](#6-故障排查) ·
[7 从源码构建](#7-从源码构建)

## 1 需要什么

### 手表

- 三星 Galaxy Watch，**Wear OS 5 及以上**（开发和测试用的是 Galaxy Watch8 40mm，Wear OS 6 / Android 16）。
  应用最低要求 Android 11（API 30），更早的 Wear OS 没有测试过。
- Galaxy Watch 的系统是 32 位的，装 **armeabi-v7a** 版本。别的手表可以先查一下：
  `adb shell getprop ro.product.cpu.abilist`，第一个是 `arm64-v8a` 才装 arm64 版。
- 手表能连 Wi-Fi（安装时手表和电脑要在同一个 Wi-Fi；平时在外面用手表自己的网络或手机的网络都行）。
- 一部能扫二维码的手机（登录 Tailscale 用一次）。

### 账号

- 一个 **Tailscale** 账号（个人免费版就够）。手表和电脑必须登录**同一个 Tailscale 用户**：网关只接受同一用户的设备，
  并且每块手表还要在电脑上批准一次。

### 电脑

- Linux x86_64，systemd 用户会话（开发和测试用的是 Ubuntu 24.04 + GNOME，X11 桌面）。Wayland 桌面下网关也能用，
  但工作台里的桌面窗口只能看不能从手表打开（读窗口列表用的是 X11）。
- OpenCode（整套安装里的版本，以服务方式运行：`opencode serve --service` 会把端口和密码写进
  `~/.config/opencode/service.json`，网关从这里读）。手表上的应用窗口、网页、文档页面还需要整套安装里的
  agent-screens 窗口服务和 OpenCode 工作台；没有它们，会话、终端、文件等其余功能照常。
- 下列软件（Ubuntu/Debian 包名）：

| 用途 | 需要 |
|---|---|
| 网关 | [Bun](https://bun.sh) ≥ 1.2（测试用 1.4.2）：`curl -fsSL https://bun.sh/install \| bash` |
| 手表连进来 | [Tailscale](https://tailscale.com/download/linux)，`sudo tailscale up` 登录 |
| 脚本 | `python3`（必须在 `/usr/bin/python3`） |
| 电脑上的配对确认窗口 | `python3-gi gir1.2-gtk-4.0 gir1.2-adw-1`（没有就改用通知 + 命令批准） |
| 缩略图、文档页面、录像转码 | `ffmpeg imagemagick` |
| 桌面窗口列表、游戏是否已全屏 | `python3-xlib x11-utils` |
| 通知、打开文件 | `libnotify-bin xdg-utils` |
| 游戏与桌面串流（可选） | Sunshine（见第 5 节），`pipewire-bin wireplumber`，玩 Steam 游戏要 Steam |

一行装齐（不含 Bun、Tailscale、Sunshine）：

```bash
sudo apt install python3 python3-gi gir1.2-gtk-4.0 gir1.2-adw-1 python3-xlib x11-utils ffmpeg imagemagick \
  libnotify-bin xdg-utils pipewire-bin wireplumber util-linux procps adb avahi-utils
```

## 2 电脑端

```bash
git clone https://github.com/wjxssb/watch.git opencode-watch
cd opencode-watch
scripts/install-pc.sh --check     # 只检查，不改任何东西
scripts/install-pc.sh             # 安装或更新
```

`install-pc.sh` 装给**运行它的用户**，不需要 root，也不写死任何用户名、路径或显示器：

| 装了什么 | 位置 |
|---|---|
| 网关与脚本（一份拷贝） | `~/.local/share/opencode-watch/app/`（`--in-place` 时直接用这份代码） |
| 网关服务 | `~/.config/systemd/user/opencode-watch-gateway.service`（开机自启，`MemoryMax=1200M`） |
| 声音路由服务（游戏/桌面串流） | `~/.config/systemd/user/opencode-watch-stream-audio.service` |
| 管理命令 | `~/.local/bin/opencode-watch`（`status` / `approve <配对码>` / `revoke <设备ID>`） |
| Sunshine 配置（只在还没有时写） | `~/.config/sunshine/sunshine.conf`、`apps.json` |
| 安装记录 | `~/.local/share/opencode-watch/install.env` |

然后它 `daemon-reload`、启用并启动两个服务，并让 Sunshine 随桌面会话启动。

| 参数 | 作用 |
|---|---|
| `--check` | 只读检查：必需组件、可选组件、安装和运行状态；缺必需的返回 1 |
| `--no-games` | 不装游戏/桌面串流部分（声音路由、Sunshine 配置和服务） |
| `--in-place` | 服务直接运行这份代码（开发用；改了代码要 `systemctl --user restart opencode-watch-gateway`） |
| `--sunshine-config` | 已有 Sunshine 配置也换成模板（旧的先备份） |
| `--no-enable` | 只写文件，不调用 systemctl |
| `--dry-run` | 只说会做什么，什么都不改 |
| `--uninstall [--purge]` | 卸载；`--purge` 连已配对的手表、设置和缓存一起删（`~/.local/state/opencode-watch`、`~/.config/opencode-watch`、`~/.cache/opencode-watch`） |

- **可以重复运行**：内容相同的文件不动；不同的先备份成 `<文件>.bak-<时间>` 再替换，程序目录整体备份成 `app.bak-<时间>`。
  更新就是 `git pull` 后再运行一次（文件有变化时会重启对应服务，手表会自己重连）。
- 想改服务的设置，用 drop-in（`systemctl --user edit opencode-watch-gateway`），不要直接改装好的文件。
- **开机就能用**（不必先在电脑上登录）：`loginctl enable-linger $USER`。Sunshine 要截屏，所以它总是随桌面会话启动；
  想开机后不登录也能玩，需要在显示管理器里开自动登录。
- 网关的设置（可选）在 `~/.config/opencode-watch/gateway.json`：

```json
{ "port": 29380, "requireSameUser": true, "pairingTtlSeconds": 600, "terminalIdleMinutes": 30 }
```

  `terminalIdleMinutes`：手表用过的终端没有程序在跑、又这么久没人连就关掉，0 为不自动关。
- 已配对的手表和网关自己的密钥在 `~/.local/state/opencode-watch/`（卸载时默认保留）。
- 环境变量（写在服务的 drop-in 里，或 Sunshine `apps.json` 的 `env` 里）：`OCW_OPENCODE_SERVICE`（service.json 的位置）、
  `OCW_PORT`、`OCW_GPU_MODE`（gpu-mode 的位置）、`OCW_NEXUS_APP`（没有 gpu-mode 时 Nexus 启动器的位置）。

## 3 装到手表

APK 在 GitHub Release 里（`opencode-watch-<版本>-armeabi-v7a.apk`，同时有 `SHA256SUMS`）。先核对：

```bash
sha256sum -c SHA256SUMS --ignore-missing
```

Wear OS 没有应用商店以外的安装入口，用 adb 的**无线调试**装（电脑上要有 `adb`，Ubuntu 包名 `adb`）：

1. **打开开发者选项**：手表上 设置 → 关于手表 → 软件信息，连续点「软件版本」约 7 次，直到提示开发者模式已打开。
2. **打开无线调试**：设置 → 开发者选项 → 打开「ADB 调试」，再打开「无线调试」（第一次会问是否允许，选允许）。
   手表要连上 Wi-Fi，并且和电脑在同一个网络里。
3. **配对（每台电脑一次）**：在「无线调试」里点「配对新设备」，手表显示一个 6 位配对码和 `IP:端口`（这是**配对端口**）。
   在电脑上：

   ```bash
   adb pair 192.168.1.23:37155        # 换成手表上显示的 IP:配对端口，然后输入配对码
   ```

4. **连接**：连接用的端口和配对端口不同，而且每次重新打开无线调试都会变。可以在「无线调试」页面上看「IP 地址和端口」，
   或者让电脑自己找：

   ```bash
   avahi-browse -rtp _adb-tls-connect._tcp
   # 以 = 开头的那一行里，第 8、9 个字段（用 ; 分隔）就是 IP 和端口，例如：
   # =;wlan0;IPv4;adb-XXXXXXXX-xxxxxx;_adb-tls-connect._tcp;local;adb-....local;192.168.1.23;41623;
   adb connect 192.168.1.23:41623
   ```

5. **安装并启动**：

   ```bash
   adb -s 192.168.1.23:41623 install -r opencode-watch-1.6.14-armeabi-v7a.apk
   adb -s 192.168.1.23:41623 shell am start -n io.ocwatch.app/.MainActivity
   ```

   也可以用仓库里的脚本，它会自己找手表的端口（mDNS，找不到时扫描本机所在网段，需要 `nmap`）：

   ```bash
   scripts/install-watch.sh ~/Downloads/opencode-watch-1.6.14-armeabi-v7a.apk
   ```

6. 装好后可以把「无线调试」关掉（省电）。以后更新重复第 4、5 步。

注意：

- Release 里的 APK 用作者的调试密钥签名。如果手表上装的是别人（或你自己）编译、签名不同的版本，安装会报
  `INSTALL_FAILED_UPDATE_INCOMPATIBLE`：先 `adb uninstall io.ocwatch.app` 再装（Tailscale 登录和配对要重新做一次）。
- 手表锁屏放在充电座上时经常会断开 Wi-Fi，`adb` 找不到它：点亮手表再试。
- `adb` 报 `CERTIFICATE_UNKNOWN` 或一直 `offline`：手表忘了这台电脑，回到第 3 步重新配对；或者 `adb disconnect` 后再 `adb connect`。

## 4 第一次打开：登录与配对

1. 打开手表上的 **OpenCode**。第一次会显示 **Scan with a phone to sign in to Tailscale** 和一个二维码。
   用手机扫码，在手机浏览器里登录**和电脑相同的 Tailscale 账号**。
   如果你的 tailnet 要求新设备审批，手表会显示 *Waiting for approval*：到 Tailscale 管理后台批准这块手表。
2. 建议在 Tailscale 管理后台给这块手表**关闭密钥过期**（Disable key expiry），否则默认 180 天后要重新登录。
3. 手表列出 tailnet 里运行着网关的电脑（*Pick a PC*，显示 *The OpenCode gateway is ready*），点你的电脑。
4. 手表显示 6 位配对码；**电脑桌面同时弹出确认窗口**（设备名、来源、同一组配对码）。核对数字一致后点「批准」。
   拒绝后手表会显示被拒绝，可以在手表上重新请求（20 秒后才会再次弹窗）。
5. 没有弹窗（电脑上没有登录桌面、没有 GTK）时，用命令批准，配对码以手表上显示的为准：

   ```bash
   opencode-watch status          # 网关、Tailscale、已配对设备和待批准的请求
   opencode-watch approve 123456
   ```

撤销一块手表：`opencode-watch revoke <设备ID>`（设备 ID 见 `opencode-watch status`）。手表重装应用后配对仍然有效
（只要没有卸载数据）。

## 5 游戏与整个桌面（Sunshine）

手表里内置了 Moonlight 协议（来自 moonlight-android，GPL-3.0），电脑上跑 [Sunshine](https://github.com/LizardByte/Sunshine)。
画面在电脑的 GPU 上缩到手表要的大小再编码，流量走手表应用自己的 Tailscale 节点（在家是局域网直连，在外面也能用）。
配对是自动的：网关替手表在 Sunshine 里输入 PIN，你不用打开 Sunshine 的网页。

### 安装 Sunshine

Sunshine 不放进本仓库，用 LizardByte 官方的 `.deb`。开发和测试用的是 **v2026.914.233613**（Ubuntu 24.04 的包）：

```bash
# 从 https://github.com/LizardByte/Sunshine/releases 下载与你的系统对应的 .deb，例如 sunshine-ubuntu-24.04-amd64.deb
sudo apt install ./sunshine-ubuntu-24.04-amd64.deb
scripts/install-pc.sh            # 再运行一次：写 Sunshine 配置（还没有时），让它随桌面会话启动
```

- `.deb` 会给 sunshine 加上 KMS 截屏需要的 `cap_sys_admin`。如果 `--check` 后 Sunshine 截不到屏：
  `sudo setcap cap_sys_admin+p "$(readlink -f "$(command -v sunshine)")"`。
- 安装器写的 `sunshine.conf`：网页界面只在本机（`origin_web_ui_allowed = pc`）、不开 UPnP、录音设备
  `audio_sink = opencode-watch-stream`。截屏/编码器由 Sunshine 自己选；桌面跑在 AMD/Intel 核显上的电脑，
  改成 `capture = kms`、`encoder = vaapi`、`adapter_name = /dev/dri/renderD128`（换成驱动桌面那块 GPU 的设备）
  可以在 GPU 上直接编码，不经 CPU（作者的机器上每帧 2.5 ms，Sunshine 只占 5% 的一个核）。
- 网关第一次需要时会给 Sunshine 建一个它自己用的网页登录（只在 Sunshine 还没有登录时），并重启 Sunshine 一次让它生效；
  你在网页里设过的登录不会被替换。
- **保留端口**（推荐）：Sunshine 的 47984 在系统的临时端口范围里，开机时偶尔被别的连接先占了，之后 Sunshine 虽然在运行
  却不监听任何端口（手表上的游戏和桌面连不上）：

  ```bash
  echo 'net.ipv4.ip_local_reserved_ports = 47984-48010' | sudo tee /etc/sysctl.d/60-sunshine-ports.conf
  sudo sysctl --system
  ```

### 应用列表（`~/.config/sunshine/apps.json`）

安装器只放一个「Desktop」（整个桌面，1920×1080）。加一个 Steam 游戏（AppID 在商店网址里，例如 GTA V 是 3240220）：

```json
{
  "name": "GTA V",
  "detached": ["/home/<你>/.local/share/opencode-watch/app/scripts/game-launch.sh \"GTA V\" game steam://rungameid/3240220"],
  "image-path": "/home/<你>/.config/sunshine/covers/gta5.png",
  "prep-cmd": [{
    "do": "/usr/bin/python3 -I /home/<你>/.local/share/opencode-watch/app/scripts/stream-audio.py start game steam:3240220",
    "undo": "/usr/bin/python3 -I /home/<你>/.local/share/opencode-watch/app/scripts/stream-audio.py stop"
  }]
}
```

（路径换成 `install-pc.sh --check` 里显示的安装位置；`--in-place` 时是这份代码的 `scripts/`。）改完重启 Sunshine：
`systemctl --user restart app-dev.lizardbyte.app.Sunshine.service`（不要在串流时重启）。

经 `game-launch.sh` 启动的才算「游戏」：手表上显示加载画面直到游戏真正全屏，一次只开一个，可以在工作台里退出游戏
（`scripts/game-ctl.sh`），状态记录在 `scripts/game-state.py`。Xodus Nexus 的游戏写 `game-launch.sh "<游戏名>" nexus`，
需要 `gpu-mode`，或者在 `apps.json` 的 `env` 里设 `OCW_NEXUS_APP` 指向 Nexus 启动器。

`gpu-mode`（可选，不在本仓库）是作者用来在本地大模型和游戏之间切换 N 卡的脚本：有它时，显卡在跑模型时第一次点游戏
只提示，再点一次才切换。没有它时游戏直接启动。

### 声音

只有打开的那个游戏（或整个桌面）的声音传到手表，电脑上照常播放。由常驻的 `opencode-watch-stream-audio.service`
（`scripts/stream-audio.py`）负责：它建一个虚拟输出 `opencode-watch-stream` 给 Sunshine 录，把当前应用的声音送进去，
并在 Sunshine 每次开串流把电脑默认输出抢走时立刻换回来（那一瞬间电脑的声音可能断一下）。需要 PipeWire + WirePlumber。

## 6 故障排查

先跑一遍 `scripts/install-pc.sh --check`，再看日志：`journalctl --user -u opencode-watch-gateway -n 100`。

| 现象 | 原因与办法 |
|---|---|
| 手表上 *No watch gateway running* / 列表里没有电脑 | 网关没在运行（`systemctl --user status opencode-watch-gateway`）；电脑上 Tailscale 没连（`tailscale status`）；手表和电脑不是同一个 Tailscale 用户。 |
| 手表一直连接中，或会话列表是空的 | OpenCode 服务没在运行，或 `service.json` 不对：`--check` 里的「OpenCode 服务」一行。 |
| 电脑上没有弹出配对窗口 | 没有登录桌面或缺 GTK4/libadwaita：`opencode-watch status` 看配对码，`opencode-watch approve <配对码>`。 |
| **很慢、延迟大、游戏画面糊** | 手表和电脑之间走了 Tailscale 的 DERP 中继而不是直连。手表应用里的 Tailscale 节点每次随应用启动，直连是慢慢找到的；网关在手表连上时会自动 `tailscale ping --until-direct` 一次。查看：`tailscale status`（手表那一行写 `relay "xxx"` 是中继，`direct` 是直连）或 `tailscale ping <手表的名字>`。让电脑防火墙放行 UDP 41641，家里的路由器不要隔离 Wi-Fi 客户端。 |
| 游戏/桌面：*Sunshine on the PC did not answer*，或电脑重启后连不上 | `journalctl --user -u app-dev.lizardbyte.app.Sunshine.service` 里有 `Couldn't start http server on ports [47984] … address in use`：开机时端口被占了。`systemctl --user restart app-dev.lizardbyte.app.Sunshine.service`，并按第 5 节保留端口。 |
| 游戏画面卡顿、信号点变黄或变红 | 默认画质是 1080P 每秒 30 帧（手表的硬件解码跟不上 1080p60）；在「Apps」页的 +（*Pick an app*）里把画质换成 *Smooth*（640×360）或 *Sharp*（960×540）。手表 Wi-Fi 信号弱或走了 DERP 中继（见上）时也会这样。 |
| 串流没有声音 | `sunshine.conf` 里要有 `audio_sink = opencode-watch-stream`；`systemctl --user status opencode-watch-stream-audio`；网页里的视频常常自己是静音的；手表媒体音量为 0 时在窗口的 ⋯ 里调。 |
| **手柄 / 键盘配对失败** | 手表的蓝牙芯片和不少 LE（低功耗蓝牙）HID 设备在配对后开启加密时失败（系统日志里是 `LE authentication failed with reason 105`，同意或输入数字之后超时），系统自带的蓝牙设置里也一样，是手表固件的限制，应用里没法修。应用会自动重试最多 4 次，偶尔能成功；成功后手柄开机会自己重连。不行就把手柄和键盘连到电脑上用（游戏画面里照样能操作）。手柄同时和电脑配对过时，它会优先连电脑：在手表的设备页里点 ↻ 重新配对。 |
| 手表上的应用窗口、网页打不开 | 需要整套安装里的 agent-screens 窗口服务（`--check` 里那一行）。 |
| 应用/网页窗口有画面没声音 | 代理 Chrome 播放到一个没有默认输出的私有音频图里：OpenCode 配置里 `web` 的 `BROWSER_AGENT_CHROME_ENV` 要含 `"PULSE_SINK": "auto_null"`（整套安装默认已设），改后代理 Chrome 下次启动生效。 |
| adb 找不到手表 | 点亮手表（锁屏充电时会断网）；无线调试每次打开端口都变，用 `avahi-browse -rtp _adb-tls-connect._tcp` 重新找；`CERTIFICATE_UNKNOWN` 要重新配对。 |
| 应用闪退 | 手表上 `adb shell cat /sdcard/Android/data/io.ocwatch.app/files/crash/crash-previous.txt`（Tailscale 节点的崩溃报告），以及 `adb logcat -b crash`。 |

## 7 从源码构建

能编过的工具链版本（`env.sh` 默认都在 `~/.local/opt`，可用 `OCW_OPT=…` 换位置）：

| 组件 | 版本 |
|---|---|
| JDK | 17（测试用 17.0.21） |
| Android Gradle Plugin | 9.5.3（Gradle 9.9.3，wrapper 自带） |
| Kotlin | 2.4.21 |
| Wear Compose（material3 / foundation / navigation） | 1.7.2 |
| Android SDK | compileSdk 37.2（`platforms;android-37.2`），build-tools 37.0.0，targetSdk 36，minSdk 30 |
| NDK | 28.2.13676358 |
| Go | 1.27.4 |
| gomobile | `golang.org/x/mobile` v0.0.0-20261117202452-47699113848a |
| Tailscale（tsnet，`tsnode/go.mod`） | v1.106.1 |

```bash
# 1. 工具链（只需一次；装到 ~/.local/opt，与 env.sh 一致）
export OCW_OPT=~/.local/opt
#   JDK 17 → $OCW_OPT/jdk-17；Go → $OCW_OPT/go；Android 命令行工具 → $OCW_OPT/android-sdk/cmdline-tools/latest
source env.sh
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" "ndk;28.2.13676358"
go install golang.org/x/mobile/cmd/gomobile@v0.0.0-20261117202452-47699113848a
go install golang.org/x/mobile/cmd/gobind@v0.0.0-20261117202452-47699113848a
gomobile init
echo "sdk.dir=$ANDROID_HOME" > wear/local.properties

# 2. 内嵌 Tailscale 节点 → wear/app/libs/tsnode.aar（约 40 秒；不在 git 里，每个检出都要编一次）。
#    slim-tags.txt 列的是手表用不到、不编进去的 Tailscale 部件（出口节点、SSH、Taildrop、网页管理……），库小约五分之一。
(cd tsnode && gomobile bind -target=android/arm,android/arm64,android/amd64 -androidapi 30 -tags "$(paste -sd, slim-tags.txt)" -ldflags="-s -w" -o ../wear/app/libs/tsnode.aar .)

# 3. 游戏串流的 Moonlight 核心（moonlight-common-c 与预编译的 Opus/OpenSSL，固定版本，GPL-3.0；不在 git 里）
scripts/fetch-moonlight.sh

# 4. 编译（发布版，每种 CPU 一个约 25–28 MB 的 APK）。编译很吃内存，可以限制在 8 GB 里：
cd wear && systemd-run --user --scope -p MemoryMax=8G ./gradlew --no-daemon :app:assembleRelease
ls app/build/outputs/apk/release/      # app-armeabi-v7a-release.apk、app-arm64-v8a-release.apk、app-x86_64-release.apk
```

- 单元测试：`./gradlew :app:testDebugUnitTest`；网关测试：`cd gateway && bun test`；
  电脑端脚本测试：`tests/install-pc.sh`（临时 HOME 里装、卸载、清除）、`tests/check-hevc-crop-device.sh`、
  `tests/game-state.sh`、`tests/game-identity.sh`、`tests/game-launch-direct.sh`、
  `python3 -m unittest tests/test_desktop_windows.py`（游戏的几项会起替身进程并结束它们，建议在独立的 PID 命名空间里跑：
  `unshare -Upf --map-current-user --mount-proc bash tests/game-state.sh`）。
- 发布版开了 R8 压缩：Moonlight（`com.limelight.**`）靠名字/反射加载，`wear/app/proguard-rules.pro` 整个保留了它；
  只在模拟器上测调试版时看不出漏保留的问题，改规则后要检查发布版。
- `wear/app/src/main/baselineProfiles/` 是启动和常用页面会跑到的代码清单：安装时手表据此预先编译，编译发布版时把启动要用的代码排在一起。
  界面大改之后用 `scripts/record-profile.sh <会话 id>` 在已配对的模拟器上重录一次。
- 发布版用本机的调试密钥（`~/.android/debug.keystore`）签名，所以自己编的版本不能直接覆盖 Release 里的版本（见第 3 节）。
- `tsnode` 只能编成 Android 程序，它的测试在模拟器上跑（命令见 README）。
