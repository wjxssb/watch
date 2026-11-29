// Game streaming: Sunshine (GPL-3.0 game-stream host) runs on this PC, the watch is a Moonlight client. The gateway
// does what the watch cannot do alone: says whether Sunshine is there and where to reach it on the local network,
// starts it, enters the pairing PIN the watch made up (so the wearer never types one), and switches the NVIDIA cards
// between the local models and games (gpu-mode), which the wearer confirms on the watch first.
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs"
import { join } from "node:path"
import { randomBytes } from "node:crypto"

const HOME = process.env.HOME ?? "/home/" + (process.env.USER ?? "")
const SUNSHINE_UNIT = "app-dev.lizardbyte.app.Sunshine.service"
const SUNSHINE_BIN = "/usr/bin/sunshine"
const GPU_MODE = join(HOME, ".local/bin/gpu-mode")
const SUNSHINE_STATE = join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/sunshine_state.json")
// The ports Sunshine uses by default (port = 47989): HTTP 47989, HTTPS 47984, web UI 47990 (this PC only).
const HTTP_PORT = 47989
const HTTPS_PORT = 47984
const WEB_PORT = 47990

type Json = Record<string, unknown>
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } })

async function run(cmd: string[], timeoutMs = 4000): Promise<{ ok: boolean; out: string }> {
  try {
    const p = Bun.spawn(cmd, { stdout: "pipe", stderr: "pipe", stdin: "ignore" })
    const timer = setTimeout(() => p.kill(), timeoutMs)
    const out = await new Response(p.stdout).text()
    const code = await p.exited
    clearTimeout(timer)
    return { ok: code === 0, out }
  } catch {
    return { ok: false, out: "" }
  }
}

/** This PC's addresses on the local network (the interface of the default route, then any other private LAN one). */
async function lanAddresses(): Promise<string[]> {
  const out: string[] = []
  const route = await run(["ip", "-4", "-o", "route", "get", "1.1.1.1"])
  const src = /\bsrc (\d+\.\d+\.\d+\.\d+)/.exec(route.out)?.[1]
  if (src) out.push(src)
  const all = await run(["ip", "-4", "-o", "addr", "show", "scope", "global"])
  for (const line of all.out.split("\n")) {
    const m = /^\d+:\s+(\S+)\s+inet (\d+\.\d+\.\d+\.\d+)\//.exec(line)
    if (!m) continue
    const [, dev, ip] = m
    // Containers' bridges and VPN tunnels are not where the watch is.
    if (/^(docker|br-|veth|virbr|tailscale|engmem|lo)/.test(dev)) continue
    if (!out.includes(ip)) out.push(ip)
  }
  return out
}

async function sunshineState(): Promise<"missing" | "running" | "stopped"> {
  if (!existsSync(SUNSHINE_BIN)) return "missing"
  const active = await run(["systemctl", "--user", "is-active", SUNSHINE_UNIT])
  if (active.out.trim() === "active") return "running"
  const proc = await run(["pgrep", "-u", String(process.getuid?.() ?? 1000), "-x", "sunshine"])
  return proc.ok ? "running" : "stopped"
}

/** gpu-mode status: which way the NVIDIA cards are used now ("model", "game", or "switching"). */
async function gpuMode(): Promise<{ mode: string; gameRunning: boolean }> {
  if (!existsSync(GPU_MODE)) return { mode: "none", gameRunning: false }
  const s = await run([GPU_MODE, "status"], 6000)
  const line = s.out.split("\n").find((l) => l.startsWith("模式")) ?? ""
  const mode = /游戏/.test(line) ? "game" : /模型/.test(line) ? "model" : /切换|腾出/.test(line) ? "switching" : "unknown"
  const game = await run(["pgrep", "-u", String(process.getuid?.() ?? 1000), "-f", "^[^ ]*/reaper SteamLaunch AppId=[0-9]+ -- "])
  return { mode, gameRunning: game.ok }
}

// The web UI's own login, made by the gateway for itself the first time it is needed (only when Sunshine has none
// yet: credentials the user set in the web UI are never replaced). Kept with the gateway's private state.
function webCredentials(stateDir: string): { user: string; pass: string } | null {
  const path = join(stateDir, "sunshine-web.json")
  try {
    const c = JSON.parse(readFileSync(path, "utf8"))
    if (typeof c.user === "string" && typeof c.pass === "string") return c
  } catch {}
  return null
}

async function ensureCredentials(stateDir: string): Promise<{ user: string; pass: string } | null> {
  const have = webCredentials(stateDir)
  if (have) return have
  let state: Json = {}
  try { state = JSON.parse(readFileSync(SUNSHINE_STATE, "utf8")) } catch {}
  if (typeof state.username === "string" && state.username) return null // the user's own: not ours to change
  const c = { user: "opencode-watch", pass: randomBytes(18).toString("base64url") }
  const r = await run([SUNSHINE_BIN, "--creds", c.user, c.pass], 15000)
  if (!r.ok) return null
  writeFileSync(join(stateDir, "sunshine-web.json"), JSON.stringify(c), { mode: 0o600 })
  return c
}

/** Sunshine's web API on this PC (self-signed TLS on localhost). */
async function sunshineApi(c: { user: string; pass: string }, path: string, body?: Json): Promise<{ status: number; body: Json }> {
  const res = await fetch(`https://127.0.0.1:${WEB_PORT}${path}`, {
    method: body ? "POST" : "GET",
    headers: { authorization: "Basic " + Buffer.from(`${c.user}:${c.pass}`).toString("base64"), "content-type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
    // @ts-ignore Bun's fetch option: the web UI's certificate is Sunshine's own, made on this PC
    tls: { rejectUnauthorized: false },
    signal: AbortSignal.timeout(5000),
  })
  let parsed: Json = {}
  try { parsed = (await res.json()) as Json } catch {}
  return { status: res.status, body: parsed }
}

/**
 * Sunshine's apps that take the NVIDIA cards (their command goes through scripts/game-launch.sh or gpu-mode game): the
 * watch asks before those. null when the app list cannot be read: the watch then asks before every app.
 */
function gpuApps(): string[] | null {
  try {
    const conf = JSON.parse(readFileSync(join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/apps.json"), "utf8"))
    if (!Array.isArray(conf.apps)) return null
    return conf.apps.filter((a: Json) => /game-launch\.sh|gpu-mode["']?\s+game/.test(JSON.stringify([a.cmd, a.detached, a["prep-cmd"]]))).map((a: Json) => String(a.name))
  } catch {
    return null
  }
}

// The wearer's confirmation for game mode, used once by scripts/game-launch.sh within 60 s.
const ALLOW_DIR = join(process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid?.() ?? 1000}`, "opencode-watch")
const ALLOW_PATH = join(ALLOW_DIR, "game-allow")

let switching: Promise<unknown> | null = null

/** Routes under /watch/game; null when the path is not one of them. The caller has checked the device already. */
export async function gameRoute(path: string, req: Request, stateDir: string): Promise<Response | null> {
  if (path === "/watch/game" && req.method === "GET") {
    const [sunshine, gpu, hosts] = await Promise.all([sunshineState(), gpuMode(), lanAddresses()])
    return json({ sunshine, hosts, httpPort: HTTP_PORT, httpsPort: HTTPS_PORT, gpu: gpu.mode, gameRunning: gpu.gameRunning, gpuApps: gpuApps(), switching: switching !== null })
  }
  if (path === "/watch/game/start" && req.method === "POST") {
    if ((await sunshineState()) === "missing") return json({ error: "sunshine_missing" }, 409)
    const r = await run(["systemctl", "--user", "start", SUNSHINE_UNIT], 20000)
    return r.ok ? json({ ok: true }) : json({ error: "start_failed" }, 500)
  }
  // The watch started pairing (Moonlight's PIN exchange) and waits for the PIN to be entered on the PC: entered here.
  if (path === "/watch/game/pin" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const pin = typeof b.pin === "string" ? b.pin : ""
    if (!/^\d{4}$/.test(pin)) return json({ error: "bad_pin" }, 400)
    const name = (typeof b.name === "string" ? b.name : "watch").replace(/[^\w .-]/g, "").slice(0, 40) || "watch"
    const c = await ensureCredentials(stateDir)
    if (!c) return json({ error: "no_credentials", message: "Sunshine 的网页登录是你自己设的：请在 Sunshine 网页里输入 PIN " + pin }, 409)
    // The PIN is accepted only while Sunshine waits for one: the watch's request may still be on its way.
    for (let i = 0; i < 20; i++) {
      try {
        const r = await sunshineApi(c, "/api/pin", { pin, name })
        if (r.status === 200 && r.body.status !== false && r.body.status !== "false") return json({ ok: true })
        if (r.status === 401) return json({ error: "web_login" }, 409)
      } catch {}
      await Bun.sleep(500)
    }
    return json({ error: "pin_not_taken" }, 504)
  }
  // The wearer confirmed game mode for the app about to start (scripts/game-launch.sh uses it once, within 60 s).
  if (path === "/watch/game/allow" && req.method === "POST") {
    mkdirSync(ALLOW_DIR, { recursive: true, mode: 0o700 })
    writeFileSync(ALLOW_PATH, String(Date.now()), { mode: 0o600 })
    return json({ ok: true })
  }
  // Game mode (the NVIDIA cards to games: the local models stop) or back to the models. Confirmed on the watch.
  if (path === "/watch/game/mode" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const mode = b.mode === "game" ? "game" : b.mode === "model" ? "model" : ""
    if (!mode) return json({ error: "bad_mode" }, 400)
    if (!existsSync(GPU_MODE)) return json({ error: "no_gpu_mode" }, 409)
    if (switching) return json({ error: "busy" }, 409)
    // game: free the cards and start Steam (gpu-mode restores the models by itself once Steam and its games quit).
    const cmd = mode === "game" ? [GPU_MODE, "game"] : [GPU_MODE, "model"]
    switching = run(cmd, 300_000).finally(() => { switching = null })
    return json({ ok: true, mode }, 202)
  }
  return null
}
