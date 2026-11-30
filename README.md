# OpenCode Watch

在三星 Galaxy Watch（Wear OS）上远程使用这台电脑上的 OpenCode。

```
手表应用（内嵌 Tailscale 节点） ──tailnet──▶ 电脑网关 :29380 ──回环──▶ opencode serve :29374
```

## 为什么是这个结构

- **Wear OS 没有 WebView**，所以手表端是原生应用（Kotlin + Compose for Wear OS），不是网页壳。
- **官方 Tailscale 应用在 Wear OS 上跑不起来**（系统把 VPN 授权框换成了空壳）。手表应用里内嵌了一个
  userspace Tailscale 节点（tsnet，经 gomobile 编成库），不需要 VPN 权限，只有本应用的流量走它。
- **网关**只监听回环和本机的 Tailscale 地址；要求对方是同一个 Tailscale 用户的设备，并且是在这台电脑上
  批准过的手表。OpenCode 的服务密码只留在电脑上，由网关代为注入。

## 目录

| 目录 | 内容 |
|---|---|
| `gateway/` | 电脑端网关（Bun）。`src/main.ts` 服务，`src/cli.ts` 管理命令 |
| `tsnode/` | 内嵌 Tailscale 节点（Go），编成 `wear/app/libs/tsnode.aar` |
| `wear/` | 手表应用（Android / Wear OS 工程） |
| `scripts/` | 安装到手表、模拟器截图等脚本 |
| `design/` | 图标源文件、界面截图 |
| `env.sh` | 构建环境变量（JDK、Android SDK、Go 都装在 `~/.local/opt`） |

## 日常使用

电脑端网关是用户服务，开机自启：

```bash
systemctl --user status opencode-watch-gateway
```

```bash
opencode-watch status
```

第一次用手表连接：

1. 手表上打开 **OpenCode**，用手机扫屏幕上的二维码登录 Tailscale（只需一次）。
2. 手表自动找到运行网关的电脑，显示 6 位配对码。
3. 电脑桌面会弹出确认窗口（设备名、来源、同一组配对码）。核对数字后点“批准”或“拒绝”。
   拒绝后手表上会显示被拒绝，可以在手表上重新请求（20 秒后才会再次弹窗）。

窗口被关掉或没有桌面会话时，也可以用命令批准（配对码以手表上显示的为准）：

```bash
opencode-watch approve 123456
```

撤销一块手表：`opencode-watch revoke <设备ID>`（设备 ID 见 `opencode-watch status`）。

电脑上的 Tailscale 必须在运行（`tailscale status`），否则手表在外面连不进来。

## 构建与安装

```bash
source ~/opencode-watch/env.sh
```

改了 `tsnode/` 之后重新编库（约 40 秒）：

```bash
cd ~/opencode-watch/tsnode && gomobile bind -target=android/arm,android/arm64,android/amd64 -androidapi 30 -ldflags="-s -w" -o ../wear/app/libs/tsnode.aar .
```

游戏串流用的 Moonlight 核心（moonlight-common-c 与预编译的 Opus/OpenSSL，GPL-3.0）不放进仓库，首次编译前取一次：

```bash
~/opencode-watch/scripts/fetch-moonlight.sh
```

编手表应用（发布版，每种 CPU 一个约 22 MB 的安装包）：

```bash
cd ~/opencode-watch/wear && ./gradlew :app:assembleRelease
```

装到手表（自动查找无线调试端口；Galaxy Watch8 是 32 位 ARM）：

```bash
~/opencode-watch/scripts/install-watch.sh
```

## 在模拟器上看界面

圆屏模拟器 `ocw_round` 按 Watch8 40mm 配置（438×438，340 dpi）。模拟器里用“直连 → 模拟器宿主机”，不经过 Tailscale。
调试版可以直接打开任意页面并截图（带圆形遮罩）：

```bash
~/opencode-watch/scripts/view.sh emulator-5560 /tmp/out.png hub
```

## 手表上有什么

- 会话：列表、搜索、新建（选目录/模型/代理）、实时流式转录、思考折叠、工具调用详情、图片、差异。
  正文用 OpenCode 当前主题（frost）的配色：标题、加粗、斜体、行内代码、链接各有颜色，代码按语法着色，
  表格是带表头的真网格（点开可逐行看）。
- 链接：转录、文档、网页里的网址、文件路径、`opencode://file` 链接都能点。网页先以重排后的阅读视图打开，
  一键切到实时页面；文件按类型打开（见“工作台”）。
- 输入：语音或键盘；运行中可“立即插入”或“排队”；斜杠命令、技能、@文件、@子代理、终端命令模式、快捷回复。
- 许可与提问：代理要你确认时全屏弹出（拒绝 / 更多 / 允许），离开应用时走通知并震动。
- 会话操作：切模型与推理强度、切代理、撤销/重做、时间线、分叉、压缩、排队指令、转后台、目标、子会话、
  文件改动、上下文占用、重命名、换目录、导出、删除。
- 工作台（OpenCode 原生侧栏的对应物，用的是同一套服务端机制）：
  - 文件：浏览、搜索，任意文件点开即看。
  - 文档：PDF / Word / PPT 等由 OpenCode 的工作台渲染成页面。竖版页面自动裁掉白边、连续滚动；
    幻灯片逐张居中；点任意一页可平移缩放；“文字”把整份文档重排成适合表盘阅读的纯文本；可查找、跳页。
  - 表格：Excel / CSV 按工作表分页显示。
  - 应用与网页：列出电脑上的应用（带图标），在电脑的“代理屏幕”上打开，画面实时传到手表；
    点按即点击、转表圈滚动、可输入文字、后退/刷新/改网址、调网页字号。
    画面是实时视频（H.264，手表硬件解码），网页里放的视频也能在手表上看，**声音从手表出来**（扬声器或耳机，
    “⋯ → 声音”可关）。电脑只发变了的画面（静止的页面几乎不占流量），只发表盘正在看的那一块、按表盘的清晰度
    发（放大看细节时同样清楚，流量不变）；网络慢时自动降清晰度。抬腕看着视频时屏幕常亮；屏幕熄灭就不再传画面
    （正在出声则声音继续）。
    每个窗口只出自己的声音（按窗口所属程序的进程把声音分开，网页、QQ音乐、微信不会串在一起）。
    应用按电脑桌面的大小打开（1600×1000，整个画面装进表盘再放大），电脑上已经开着的程序
    （微信、Claude、Blender…）不会再开一份，而是镜像那个窗口，操作、标记都一样。
    “⊞ 按键”：复制（用程序自己的复制键，终端是 Ctrl+Shift+C；确认剪贴板真的变了才算）、粘贴
    （单行直接输入；带换行等控制字符的用程序自己的粘贴键；终端里多行要再点一次确认）、回车、退格、
    删除、Esc、Tab、行首/行尾、翻页、方向键，普通程序还有全选/撤销/重做，终端换成 ^C/^D/^L。
    “剪贴板”：复制过的内容按时间保存在手表上（30 条），点一条直接粘贴，✎ 修改，左滑删除。
- 电脑：负载/内存/显卡（环形仪表）、Git 改动、工作树（分支图）、MCP 开关、插件、技能、服务商与凭据、
  已保存的许可、用量统计（柱状图与占比条）、辅助模型（子代理/研究/审查）。
- 终端：电脑上的普通命令行。屏幕是一个完全落在表盘内的圆角卡片，不会被圆边切掉。
  点一下弹出 8 个大键（Esc、Ctrl-C、Tab、回车、↑、↓、键盘/语音、更多）。
  终端列表列出这台电脑的 OpenCode 里所有终端（不管是手表还是电脑开的），标明“有程序在跑 / 空闲多久”，
  **左滑即可关闭**。已退出的自动清掉；手表用过的终端如果没有程序在跑、又 30 分钟没人连，网关会自动关闭
  （`~/.config/opencode-watch/gateway.json` 里的 `terminalIdleMinutes`，0 为不自动关）。
- 工作台里“打开的窗口”同样左滑关闭。只有你（或电脑侧栏）打开的窗口可以关，代理自己的窗口不提供关闭。

转圈滚动：会话、列表等所有能上下滑的地方，手指从表盘最外圈（约 28 dp 宽，左边缘返回条除外）**顺着表圈转**：
顺时针往下、逆时针往上，转多少滚多少（一圈约 1.6 屏），每 20° 轻震一下，松手时还在转
就顺势滑一段（停住再松手就停在那里）。位置看表圈（会话里）或列表自己的位置条。第一下移动就决定：沿表圈走是转圈，朝里/朝外或从别处开始是普通滑动，
不会滑到一半被接管；转圈算作你自己的滚动，往上看时正在输出的回答不会把画面拉回末尾。

为圆屏做的排版规则：阅读类页面一段一行，靠近上下边缘时沿表盘弧度缩小淡出而不是被切掉；代码自动换行
（点开可看不换行的原样）；会话里的表圈只做一件事：整圈是整段对话（从 12 点顺时针读），亮的一段是屏幕上正在看的部分，它之前读过的部分淡淡填满，
到末尾就是满圈；转圈滚动时亮段跟着手指走。上下文占用在会话的“选项”里（第三行，百分比与用量）。

网关为此提供的转发（都在 `gateway/src/docs.ts`）：`/watch/wb/page` 取工作台渲染的页面并转成 JPEG（可裁白边），
`/watch/feed` 转发应用窗口套接字，`/watch/web/read` 把网页精简成 Markdown，`/watch/web/image` 取网页图片；
`/watch/live`（`gateway/src/live.ts`）是窗口的实时画面与声音：画面用 ffmpeg 从代理屏幕（与窗口服务同一个
X 显示）截取并编码，声音取自代理 Chrome 播放进去的私有音频图（没有任何设备，电脑上听不到）。代理 Chrome
需要知道往哪个静音输出播放：OpenCode 配置里 `web` 的 `BROWSER_AGENT_CHROME_ENV` 要含 `"PULSE_SINK": "auto_null"`
（该私有音频图没有“默认输出”，不指定时 Chrome 的声音无处可去）；改后代理 Chrome 下次启动生效。

## 游戏与整个桌面（Sunshine + Moonlight）

工作台 → 应用里，游戏（GTA V、Forza Horizon 6）和「桌面」以海报显示在最前面，点开就玩。电脑上跑 Sunshine
（`~/.config/sunshine`：用核显 AMD VCN 截屏并硬件编码，N 卡不参与；网页界面只在本机），手表内置 Moonlight 协议
（`com.limelight.*`，来自 moonlight-android）。画面在电脑的 GPU 上缩到手表要的大小（游戏 640×360 或 960×540、
桌面 1920×1080），电脑本身的 4K 不变。全部流量走应用内的 Tailscale 中转（`tsnode/forward.go`，Sunshine 的端口映射到
手表的 127.0.0.1）：在家直连局域网，外面也能玩。配对自动完成：网关在 Sunshine 里替手表输入 PIN（`gateway/src/game.ts`）。

- 要 N 卡的游戏（经 `scripts/game-launch.sh` 和 `gpu-mode`）：显卡在跑本地模型时，第一次点只提示，再点一次才切换；
  电脑上的启动脚本只认手表 60 秒内针对这个游戏的确认，用一次就作废。
- 手柄、键盘、鼠标配对到手表后原样传给电脑（Sunshine 建虚拟 Xbox 手柄）；手柄只用于游戏。按住 Start+Select、
  按两次返回键或点屏幕上的「退出」离开。
- 桌面：一指点击 / 长按右键 / 拖动；双指、Ctrl+滚轮、Ctrl+拖动、表圈在手表上缩放和移动画面；手表键盘输入文字。
- 手表自身的界面也能用手柄（摇杆、十字键移动，A 确定，B 返回）和键盘操作。
- 应用列表只显示保留的应用（默认：游戏、Claude、Chrome、微信、QQ 音乐），+ 里添加，长按移除。

本仓库因内含 moonlight-android 的代码而以 GPL-3.0 发布（`LICENSE`）。

## 已知边界

- 记忆（Memory）模型在手表上只读显示；要改请在电脑上的 OpenCode 里改。
- 需要浏览器登录的服务商（OAuth）要在电脑上完成；手表上只支持 API Key 方式接入。
- 没有做表盘小组件（Tile / Complication）。
