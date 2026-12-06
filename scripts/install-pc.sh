#!/usr/bin/env bash
# install-pc.sh — installs the PC side of OpenCode Watch for the user who runs it (no root, no fixed paths).
#
#   scripts/install-pc.sh               install or update: gateway, `opencode-watch` command, user units, game scripts,
#                                       Sunshine config (only when there is none yet); enables and starts the units
#   scripts/install-pc.sh --check       read only: what is there, what is missing, what is installed and running
#   scripts/install-pc.sh --uninstall   removes what the installer put in place (pairings and Sunshine are kept)
#
# Options:
#   --no-games            no game/desktop streaming part (sound router unit, Sunshine config and unit)
#   --in-place            run the gateway from this checkout instead of a copy in $XDG_DATA_HOME/opencode-watch/app
#   --sunshine-config     write sunshine.conf/apps.json even when they exist (the old ones are backed up)
#   --no-enable           write files only, never call systemctl (also implied when $HOME is not your login home)
#   --dry-run             say what would be done, change nothing
#   --purge               with --uninstall: also delete pairings and settings (~/.local/state, ~/.config opencode-watch)
#
# Idempotent: a file that is already the same is left alone; one that differs is kept as <file>.bak-<time> first.
# Docs: docs/INSTALL.md.
set -euo pipefail

REPO=$(cd "$(dirname "$0")/.." && pwd)
ACTION=install GAMES=1 ENABLE=1 DRY=0 INPLACE=0 SUNCONF=auto PURGE=0
for arg in "$@"; do
  case $arg in
    --check) ACTION=check ;;
    --uninstall) ACTION=uninstall ;;
    --no-games) GAMES=0 ;;
    --in-place) INPLACE=1 ;;
    --sunshine-config) SUNCONF=force ;;
    --no-enable) ENABLE=0 ;;
    --dry-run) DRY=1 ;;
    --purge) PURGE=1 ;;
    -h|--help) sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) echo "install-pc.sh: 不认识的参数 $arg（--help 看用法）" >&2; exit 2 ;;
  esac
done

[ "$(id -u)" -ne 0 ] || { echo "install-pc.sh: 请用普通用户运行（装给当前用户，不需要 root）" >&2; exit 2; }
: "${HOME:?HOME is not set}"
CONFIG=${XDG_CONFIG_HOME:-$HOME/.config}
DATA=${XDG_DATA_HOME:-$HOME/.local/share}
# Where the gateway keeps its pairings and settings: the very defaults of gateway/src/main.ts and cli.ts (they read
# OCW_STATE_DIR / OCW_CONFIG, not the XDG variables), and its regenerable caches (media.ts, main.ts: XDG_CACHE_HOME).
GW_STATE=${OCW_STATE_DIR:-$HOME/.local/state/opencode-watch}
GW_CONFIG=${OCW_CONFIG:-$HOME/.config/opencode-watch/gateway.json}
GW_CACHE=${XDG_CACHE_HOME:-$HOME/.cache}/opencode-watch
RUNDIR=${XDG_RUNTIME_DIR:-/run/user/$(id -u)}
UNIT_DIR=$CONFIG/systemd/user
BIN_DIR=$HOME/.local/bin
OWN=$DATA/opencode-watch
MANIFEST=$OWN/install.env
TS=$(date +%Y%m%d-%H%M%S)
UNITS=(opencode-watch-gateway.service opencode-watch-stream-audio.service)
RUNTIME_SCRIPTS=(desktop-windows.py game-ctl.sh game-launch.sh game-procs.py game-shown.py game-state.py program-quit.sh
                 stream-audio.py sunshine-close.py)
SUNSHINE_UNIT=app-dev.lizardbyte.app.Sunshine.service
MARK="# Installed by OpenCode Watch scripts/install-pc.sh"

# systemctl --user talks to the login's own manager, which reads units from the login home only: with another HOME
# (a test, a container) or XDG_CONFIG_HOME, the files written here are not the ones it would load, so it is left alone.
LOGIN_HOME=$(getent passwd "$(id -u)" | cut -d: -f6)
SYSTEMD=1
if [ "$ENABLE" -eq 0 ] || [ "$DRY" -eq 1 ]; then SYSTEMD=0
elif [ "$HOME" != "$LOGIN_HOME" ] || [ "$UNIT_DIR" != "$LOGIN_HOME/.config/systemd/user" ]; then
  SYSTEMD=0; NOTE_SYSTEMD="HOME/XDG_CONFIG_HOME 不是登录用户自己的：不调用 systemctl"
elif ! systemctl --user show-environment >/dev/null 2>&1; then
  SYSTEMD=0; NOTE_SYSTEMD="连不上 systemd 用户实例：不调用 systemctl"
fi

# ---------------------------------------------------------------------------------------------------- small helpers
if [ -t 1 ]; then G=$'\033[32m' R=$'\033[31m' Y=$'\033[33m' N=$'\033[0m'; else G='' R='' Y='' N=''; fi
say()  { printf '%s\n' "$*"; }
ok()   { printf '  %sok%s    %s\n' "$G" "$N" "$*"; }
miss() { printf '  %s缺少%s  %s\n' "$R" "$N" "$*"; }
warn() { printf '  %s注意%s  %s\n' "$Y" "$N" "$*"; }
info() { printf '  ·     %s\n' "$*"; }
run()  { if [ "$DRY" -eq 1 ]; then info "（演练）$*"; else "$@"; fi; }

find_bun() {
  local b
  for b in "$(command -v bun 2>/dev/null || true)" "$HOME/.bun/bin/bun" "$HOME/.local/bin/bun"; do
    [ -n "$b" ] && [ -x "$b" ] && { printf '%s\n' "$b"; return 0; }
  done
  return 1
}
find_opencode() {
  local b
  for b in "$(command -v opencode 2>/dev/null || true)" "$HOME/.local/bin/opencode" "$HOME/.opencode/bin/opencode"; do
    [ -n "$b" ] && [ -x "$b" ] && { printf '%s\n' "$b"; return 0; }
  done
  return 1
}
# A path as a unit file writes it: under the home as %h/…, quoted when it has spaces.
unit_path() {
  local p=$1
  case $p in "$HOME"/*) p="%h/${p#"$HOME"/}" ;; esac
  case $p in *' '*) printf '"%s"\n' "$p" ;; *) printf '%s\n' "$p" ;; esac
}
# Paths that would need escaping in a unit, a JSON string or a shell line are refused rather than half-escaped.
plain_path() { case $1 in *[%\"\\\$\`]*|*$'\n'*) return 1 ;; esac; return 0; }
render() {   # render <template> <out> KEY=VALUE…  (@KEY@ replaced literally)
  local tpl=$1 out=$2; shift 2
  /usr/bin/python3 -I - "$tpl" "$out" "$@" <<'PY'
import re, sys
tpl, out, pairs = sys.argv[1], sys.argv[2], sys.argv[3:]
text = open(tpl, encoding='utf-8').read()
for pair in pairs:
    key, _, value = pair.partition('=')
    text = text.replace('@' + key + '@', value)
left = sorted(set(re.findall(r'@[A-Z_]+@', text)))
if left:
    sys.exit('unrendered placeholders in %s: %s' % (tpl, ' '.join(left)))
open(out, 'w', encoding='utf-8').write(text)
PY
}
CHANGED=()
# put <src> <dst> <mode>: same → left alone; different → old kept as .bak-<time>, then replaced.
put() {
  local src=$1 dst=$2 mode=$3
  if [ -e "$dst" ] && cmp -s "$src" "$dst"; then info "不变  $dst"; return 0; fi
  if [ "$DRY" -eq 1 ]; then info "（演练）写入 $dst"; [ -e "$dst" ] && info "（演练）旧文件留作 $dst.bak-$TS"; return 0; fi
  mkdir -p "$(dirname "$dst")"
  if [ -e "$dst" ]; then cp -p "$dst" "$dst.bak-$TS"; info "备份  $dst.bak-$TS"; fi
  install -m "$mode" "$src" "$dst.tmp-$$" && mv -f "$dst.tmp-$$" "$dst"
  info "写入  $dst"
  CHANGED+=("$dst")
}
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT

# ----------------------------------------------------------------------------------------------------------- check
check() {
  local need=0 bun oc svc port v
  say "OpenCode Watch 电脑端检查（$(id -un)，HOME=$HOME）"
  say "必需"
  if bun=$(find_bun); then ok "bun $("$bun" --version 2>/dev/null)  $bun"; else miss "bun（curl -fsSL https://bun.sh/install | bash）"; need=1; fi
  if command -v python3 >/dev/null && [ -x /usr/bin/python3 ]; then ok "python3 $(/usr/bin/python3 -c 'import sys;print(sys.version.split()[0])')"; else miss "/usr/bin/python3"; need=1; fi
  if oc=$(find_opencode); then ok "opencode  $oc"; else miss "opencode（整套安装里的 OpenCode）"; need=1; fi
  svc=${OCW_OPENCODE_SERVICE:-$CONFIG/opencode/service.json}
  if port=$(/usr/bin/python3 -I -c 'import json,sys; d=json.load(open(sys.argv[1])); assert d.get("password"); print(int(d["port"]))' "$svc" 2>/dev/null); then
    if timeout 2 bash -c "exec 3<>/dev/tcp/127.0.0.1/$port" 2>/dev/null; then ok "OpenCode 服务在 127.0.0.1:$port 应答（$svc）"
    else warn "OpenCode 服务没在 127.0.0.1:$port 应答：先启动它（systemctl --user start opencode）"; fi
  else miss "$svc（OpenCode 以服务方式运行时写下端口和密码；网关从这里读）"; need=1; fi
  if command -v tailscale >/dev/null; then
    v=$(tailscale status --json --peers=false 2>/dev/null | /usr/bin/python3 -I -c 'import json,sys; d=json.load(sys.stdin); print(d.get("BackendState",""), (d.get("Self") or {}).get("TailscaleIPs",[""])[0])' 2>/dev/null || true)
    case $v in Running*) ok "Tailscale 已连接 ${v#Running }" ;; *) warn "Tailscale 没在运行（sudo tailscale up）：手表连不进来，网关只听本机回环" ;; esac
  else miss "tailscale（https://tailscale.com/download/linux）"; need=1; fi
  say "网关用到的程序"
  /usr/bin/python3 -I -c 'import gi; gi.require_version("Gtk","4.0"); gi.require_version("Adw","1"); from gi.repository import Gtk, Adw' 2>/dev/null \
    && ok "GTK4 + libadwaita（电脑上的配对确认窗口）" || warn "没有 GTK4/libadwaita 的 Python 绑定（python3-gi gir1.2-gtk-4.0 gir1.2-adw-1）：配对改用通知 + opencode-watch approve"
  for t in ffmpeg:ffmpeg convert:imagemagick notify-send:libnotify-bin xprop:x11-utils flock:util-linux setsid:util-linux pgrep:procps xdg-open:xdg-utils; do
    command -v "${t%%:*}" >/dev/null && ok "${t%%:*}" || warn "${t%%:*}（apt 包 ${t#*:}）"
  done
  /usr/bin/python3 -I -c 'import Xlib' 2>/dev/null && ok "python3-xlib（桌面窗口列表、游戏是否已全屏）" || warn "python3-xlib（apt 包 python3-xlib）：工作台列不出桌面窗口"
  [ -S "${OPENCODE_AGENT_FEED_SOCKET:-$RUNDIR/opencode-agent-screens/feed.sock}" ] && ok "agent-screens 窗口服务（应用/网页窗口、实时画面）" \
    || warn "agent-screens 窗口服务没在运行：手表上的应用/网页窗口要靠整套安装里的 agent-screens"
  if [ "$GAMES" -eq 1 ]; then
    say "游戏与桌面串流（可选，--no-games 不装）"
    for t in pw-dump pw-cli pw-link pw-metadata pw-record wpctl; do
      command -v "$t" >/dev/null && ok "$t" || warn "$t（apt 包 pipewire-bin / wireplumber）"
    done
    if command -v sunshine >/dev/null; then
      v=$(dpkg-query -W -f='${Version}' sunshine 2>/dev/null || true)
      ok "Sunshine ${v:-（不是 deb 安装）}"
      [ -f "/usr/lib/systemd/user/$SUNSHINE_UNIT" ] || warn "没有 $SUNSHINE_UNIT（用 LizardByte 的 .deb 安装 Sunshine）"
      grep -qE '^[[:space:]]*audio_sink[[:space:]]*=[[:space:]]*opencode-watch-stream' "$CONFIG/sunshine/sunshine.conf" 2>/dev/null \
        && ok "sunshine.conf: audio_sink = opencode-watch-stream" || warn "sunshine.conf 没有 audio_sink = opencode-watch-stream：手表串流听不到声音"
      if pgrep -u "$(id -u)" -x sunshine >/dev/null; then
        if grep -qiE '^ *[0-9]+: [0-9A-F]+:(BB70|BB75) [0-9A-F]+:0000 0A' /proc/net/tcp /proc/net/tcp6 2>/dev/null; then ok "Sunshine 在运行并监听 47984/47989"
        else warn "Sunshine 在运行但没监听 47984/47989（开机时端口被占：systemctl --user restart $SUNSHINE_UNIT，见 docs/INSTALL.md）"; fi
      else info "Sunshine 没在运行（桌面会话里会自动启动）"; fi
      grep -q 47984 /proc/sys/net/ipv4/ip_local_reserved_ports 2>/dev/null && ok "47984-48010 已保留（开机不会被占）" \
        || info "建议保留 Sunshine 端口：echo 'net.ipv4.ip_local_reserved_ports = 47984-48010' | sudo tee /etc/sysctl.d/60-sunshine-ports.conf && sudo sysctl --system"
    else warn "没有 Sunshine：游戏与桌面串流不可用（见 docs/INSTALL.md 安装）"; fi
    command -v steam >/dev/null && ok "steam" || info "没有 steam（只有 Steam/Nexus 游戏需要）"
    [ -x "${OCW_GPU_MODE:-$HOME/.local/bin/gpu-mode}" ] && ok "gpu-mode（显卡在本地模型和游戏之间切换）" || info "没有 gpu-mode：游戏直接启动，不切换显卡"
  fi
  say "安装状态"
  if [ -f "$MANIFEST" ]; then ok "已安装：$(sed -n 's/^APP_DIR=//p' "$MANIFEST")（$(sed -n 's/^VERSION=//p' "$MANIFEST")）"; else info "还没用本脚本安装过"; fi
  [ -x "$BIN_DIR/opencode-watch" ] && ok "命令 $BIN_DIR/opencode-watch" || info "没有 $BIN_DIR/opencode-watch"
  local u
  for u in "${UNITS[@]}"; do
    [ "$u" = opencode-watch-stream-audio.service ] && [ "$GAMES" -eq 0 ] && continue
    if [ ! -f "$UNIT_DIR/$u" ]; then info "没有 $UNIT_DIR/$u"; continue; fi
    if [ "$SYSTEMD" -eq 1 ]; then
      info "$u: $(systemctl --user is-enabled "$u" 2>/dev/null || true), $(systemctl --user is-active "$u" 2>/dev/null || true)"
    else info "$u: 已写入（${NOTE_SYSTEMD:-未查询 systemd}）"; fi
  done
  if [ "$SYSTEMD" -eq 1 ] && [ "$(loginctl show-user "$(id -un)" -p Linger --value 2>/dev/null)" != yes ]; then
    info "开机即启动（不用先登录）：loginctl enable-linger $(id -un)"
  fi
  [ "$need" -eq 0 ] && say "必需的都在。" || say "缺少必需的组件（见上面的 缺少）。"
  return "$need"
}

# --------------------------------------------------------------------------------------------------------- install
copy_app() {   # the files the PC side runs, as one tree (the gateway finds scripts/ and design/ beside it)
  local stage=$TMP/app
  mkdir -p "$stage/gateway" "$stage/design"
  cp -r "$REPO/gateway/src" "$REPO/gateway/approve-dialog.py" "$REPO/gateway/package.json" "$stage/gateway/"
  [ -f "$REPO/gateway/bun.lock" ] && cp "$REPO/gateway/bun.lock" "$stage/gateway/"
  # Only what runs on the PC (the gateway, Sunshine's apps.json and the sound router call these, and they call each other).
  mkdir -p "$stage/scripts"
  for f in "${RUNTIME_SCRIPTS[@]}"; do cp -p "$REPO/scripts/$f" "$stage/scripts/"; done
  find "$stage/gateway/src" -name '*.test.ts' -delete
  cp "$REPO/design/icon.svg" "$stage/design/"
  cp "$REPO/LICENSE" "$stage/"
  printf '%s\n' "$VERSION" > "$stage/VERSION"
  if [ -d "$APP_DIR" ] && diff -rq -x node_modules "$stage" "$APP_DIR" >/dev/null 2>&1; then info "不变  $APP_DIR"; return 0; fi
  if [ "$DRY" -eq 1 ]; then info "（演练）安装程序文件到 $APP_DIR"; return 0; fi
  mkdir -p "$(dirname "$APP_DIR")"
  if [ -d "$APP_DIR" ]; then mv "$APP_DIR" "$APP_DIR.bak-$TS"; info "备份  $APP_DIR.bak-$TS"; fi
  cp -r "$stage" "$APP_DIR"
  info "写入  $APP_DIR"
  CHANGED+=("$APP_DIR")
}

install_all() {
  local bun py=/usr/bin/python3 hostname_ t
  bun=$(find_bun) || { echo "没有 bun：curl -fsSL https://bun.sh/install | bash，然后重新运行" >&2; exit 1; }
  [ -x "$py" ] || { echo "没有 /usr/bin/python3" >&2; exit 1; }
  find_opencode >/dev/null || warn "没找到 opencode：网关会装好，但要等 OpenCode 装好并以服务方式运行后手表才有内容"
  command -v tailscale >/dev/null || warn "没找到 tailscale：手表只能经 Tailscale 连进来"
  if [ "$INPLACE" -eq 1 ]; then APP_DIR=$REPO; else APP_DIR=$OWN/app; fi
  for t in "$APP_DIR" "$bun" "$HOME"; do plain_path "$t" || { echo "路径里有 % \" \\ \$ \` 或换行，无法写进服务文件：$t" >&2; exit 1; }; done
  # The app's own version (the watch shows the same) and, in a git checkout, the commit.
  VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' "$REPO/wear/app/build.gradle.kts" | head -1)
  t=$(git -C "$REPO" describe --always --dirty --abbrev=7 --exclude='*' 2>/dev/null || true)
  [ -n "$t" ] && VERSION="${VERSION:-unknown}+$t"
  say "安装 OpenCode Watch 电脑端（$VERSION）到 $(id -un) 的用户目录"
  [ -n "${NOTE_SYSTEMD:-}" ] && warn "$NOTE_SYSTEMD"

  say "程序文件"
  if [ "$INPLACE" -eq 1 ]; then info "就地运行：$APP_DIR（改了这里的代码后：systemctl --user restart opencode-watch-gateway）"; else copy_app; fi
  if [ "$DRY" -eq 0 ]; then
    (cd "$APP_DIR/gateway" && "$bun" install --frozen-lockfile --production >/dev/null) || { echo "bun install 失败" >&2; exit 1; }
    info "bun install --frozen-lockfile（gateway）"
  fi

  say "用户服务与命令"
  render "$REPO/deploy/opencode-watch-gateway.service.in" "$TMP/gw" BUN="$(unit_path "$bun")" APP="$(unit_path "$APP_DIR")"
  put "$TMP/gw" "$UNIT_DIR/opencode-watch-gateway.service" 644
  render "$REPO/deploy/opencode-watch.in" "$TMP/cli" BUN_ABS="$bun" APP_ABS="$APP_DIR"
  put "$TMP/cli" "$BIN_DIR/opencode-watch" 755
  case ":$PATH:" in *":$BIN_DIR:"*) ;; *) warn "$BIN_DIR 不在 PATH 里：把它加进 ~/.profile，或用全路径运行 opencode-watch" ;; esac

  if [ "$GAMES" -eq 1 ]; then
    say "游戏与桌面串流"
    render "$REPO/deploy/opencode-watch-stream-audio.service.in" "$TMP/sa" APP="$(unit_path "$APP_DIR")"
    put "$TMP/sa" "$UNIT_DIR/opencode-watch-stream-audio.service" 644
    if command -v sunshine >/dev/null || [ "$SUNCONF" = force ]; then
      hostname_=$(hostname -s 2>/dev/null || hostname)
      for t in sunshine.conf apps.json; do
        render "$REPO/deploy/sunshine/$t.in" "$TMP/$t" HOSTNAME="$hostname_" APP_ABS="$APP_DIR"
        if [ -e "$CONFIG/sunshine/$t" ] && [ "$SUNCONF" != force ]; then
          cmp -s "$TMP/$t" "$CONFIG/sunshine/$t" && info "不变  $CONFIG/sunshine/$t" \
            || info "保留你已有的 $CONFIG/sunshine/$t（要换成模板：--sunshine-config；模板见 deploy/sunshine/$t.in）"
        else
          put "$TMP/$t" "$CONFIG/sunshine/$t" 600
        fi
      done
      grep -qE '^[[:space:]]*audio_sink[[:space:]]*=[[:space:]]*opencode-watch-stream' "$CONFIG/sunshine/sunshine.conf" 2>/dev/null || [ "$DRY" -eq 1 ] \
        || warn "sunshine.conf 里加一行 audio_sink = opencode-watch-stream，否则手表串流没有声音"
    else
      warn "没装 Sunshine：游戏与桌面串流先跳过（装好后重新运行本脚本，见 docs/INSTALL.md）"
    fi
  fi

  if [ "$DRY" -eq 0 ]; then
    mkdir -p "$OWN"
    printf 'APP_DIR=%s\nIN_PLACE=%s\nGAMES=%s\nVERSION=%s\nBUN=%s\nINSTALLED=%s\n' "$APP_DIR" "$INPLACE" "$GAMES" "$VERSION" "$bun" "$TS" > "$MANIFEST.tmp-$$"
    mv -f "$MANIFEST.tmp-$$" "$MANIFEST"
  fi

  say "启动"
  if [ "$SYSTEMD" -eq 1 ]; then
    systemctl --user daemon-reload
    local units=(opencode-watch-gateway.service) u
    [ "$GAMES" -eq 1 ] && units+=(opencode-watch-stream-audio.service)
    for u in "${units[@]}"; do
      systemctl --user enable "$u" >/dev/null 2>&1
      # Running with old files: restarted to take the new ones (a watch connected right now reconnects by itself).
      if systemctl --user is-active --quiet "$u"; then
        if printf '%s\n' "${CHANGED[@]}" | grep -qxF -e "$APP_DIR" -e "$UNIT_DIR/$u"; then systemctl --user restart "$u"; info "重启  $u"
        else info "在运行  $u"; fi
      else systemctl --user start "$u"; info "已启用并启动  $u"; fi
    done
    if [ "$GAMES" -eq 1 ] && [ -f "/usr/lib/systemd/user/$SUNSHINE_UNIT" ]; then
      # Sunshine belongs to the desktop session (it captures the screen): wanted by graphical-session.target.
      systemctl --user enable "$SUNSHINE_UNIT" >/dev/null 2>&1 && info "Sunshine 随桌面会话启动（$SUNSHINE_UNIT）"
      if printf '%s\n' "${CHANGED[@]}" | grep -q '/sunshine/' && pgrep -u "$(id -u)" -x sunshine >/dev/null; then
        info "Sunshine 配置有变：不在串流时运行 systemctl --user restart $SUNSHINE_UNIT"
      fi
    fi
    [ "$(loginctl show-user "$(id -un)" -p Linger --value 2>/dev/null)" = yes ] \
      || info "要开机就能连（不用先登录桌面）：loginctl enable-linger $(id -un)"
  else
    info "没有调用 systemctl。自己启用：systemctl --user daemon-reload && systemctl --user enable --now opencode-watch-gateway$([ "$GAMES" -eq 1 ] && printf ' opencode-watch-stream-audio')"
  fi

  cat <<EOF

配对一块手表：
  1. 手表上装好 OpenCode Watch（docs/INSTALL.md「装到手表」），打开它。
  2. 首次打开会显示 Tailscale 登录二维码：用手机扫码，登录和这台电脑同一个 Tailscale 账号。
  3. 手表找到这台电脑后显示 6 位配对码；电脑桌面弹出确认窗口，核对数字后点「批准」。
     没有弹窗（没有桌面会话）时：opencode-watch status 看待批准的请求，再 opencode-watch approve <配对码>。
  4. 检查：$0 --check
EOF
}

# ------------------------------------------------------------------------------------------------------- uninstall
uninstall() {
  local app_dir="" in_place=0 f u
  if [ -f "$MANIFEST" ]; then app_dir=$(sed -n 's/^APP_DIR=//p' "$MANIFEST"); in_place=$(sed -n 's/^IN_PLACE=//p' "$MANIFEST"); fi
  say "卸载 OpenCode Watch 电脑端（$(id -un)）"
  if [ "$SYSTEMD" -eq 1 ]; then
    for u in "${UNITS[@]}"; do
      [ -f "$UNIT_DIR/$u" ] && { systemctl --user disable --now "$u" >/dev/null 2>&1 || true; info "已停止并停用  $u"; }
    done
  else [ -n "${NOTE_SYSTEMD:-}" ] && warn "$NOTE_SYSTEMD"; fi
  # Files this installer wrote (its mark) go; anything else by those names is kept as .bak-<time>.
  for f in "$UNIT_DIR/opencode-watch-gateway.service" "$UNIT_DIR/opencode-watch-stream-audio.service" "$BIN_DIR/opencode-watch"; do
    [ -e "$f" ] || continue
    if grep -qF "$MARK" "$f"; then run rm -f "$f"; info "删除  $f"
    else run mv "$f" "$f.bak-$TS"; info "不是本脚本写的，留作 $f.bak-$TS"; fi
  done
  [ "$SYSTEMD" -eq 1 ] && systemctl --user daemon-reload
  if [ -n "$app_dir" ] && [ "$in_place" != 1 ] && [ "$app_dir" = "$OWN/app" ] && [ -d "$app_dir" ]; then run rm -rf "$app_dir"; info "删除  $app_dir"; fi
  run rm -f "$MANIFEST"
  if [ "$PURGE" -eq 1 ]; then
    # The gateway's own folders only: its settings file alone when OCW_CONFIG names one elsewhere, and never a folder
    # that is the home itself or above it.
    for f in "$GW_STATE" "$GW_CACHE"; do
      case $f in /|"$HOME"|"$HOME"/) warn "不删除 $f"; continue ;; esac
      [ -e "$f" ] && { run rm -rf "$f"; info "删除  $f"; }
    done
    if [ -n "${OCW_CONFIG:-}" ]; then
      [ -e "$GW_CONFIG" ] && { run rm -f "$GW_CONFIG"; info "删除  $GW_CONFIG"; }
    elif [ -e "$HOME/.config/opencode-watch" ]; then
      run rm -rf "$HOME/.config/opencode-watch"; info "删除  $HOME/.config/opencode-watch"
    fi
  else
    info "保留配对和设置：$GW_STATE、$GW_CONFIG（--purge 一并删除）"
  fi
  info "Sunshine 和它的配置（$CONFIG/sunshine）没有动；不再需要时：systemctl --user disable --now $SUNSHINE_UNIT"
  ls -d "$OWN"/app.bak-* >/dev/null 2>&1 && info "旧版本备份：$OWN/app.bak-*（可删）"
  return 0
}

case $ACTION in
  check) check ;;
  install) install_all ;;
  uninstall) uninstall ;;
esac
