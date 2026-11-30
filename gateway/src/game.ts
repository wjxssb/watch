// Game streaming: Sunshine (GPL-3.0 game-stream host) runs on this PC, the watch is a Moonlight client. The gateway
// does what the watch cannot do alone: says whether Sunshine is there and where to reach it on the local network,
// starts it, enters the pairing PIN the watch made up (so the wearer never types one), and switches the NVIDIA cards
// between the local models and games (gpu-mode), which the wearer confirms on the watch first.
import { statSync, closeSync, existsSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, rmSync, writeFileSync, writeSync } from "node:fs"
import { dirname, join } from "node:path"
import { randomBytes } from "node:crypto"
import { feedCall } from "./docs"

const HOME = process.env.HOME ?? "/home/" + (process.env.USER ?? "")
const SUNSHINE_UNIT = "app-dev.lizardbyte.app.Sunshine.service"
const SUNSHINE_BIN = "/usr/bin/sunshine"
const GPU_MODE = join(HOME, ".local/bin/gpu-mode")
const SUNSHINE_STATE = join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/sunshine_state.json")
// The ports Sunshine uses by default (port = 47989): HTTP 47989, HTTPS 47984, web UI 47990 (this PC only).
const WATCH_DEVICE = "ocwatch" // the device name the watch's pairing requests carry (NvHTTP.DEVICE_NAME)
const HTTP_PORT = 47989
const HTTPS_PORT = 47984
const WEB_PORT = 47990

type Json = Record<string, unknown>
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } })

async function run(cmd: string[], timeoutMs = 4000): Promise<{ ok: boolean; out: string; code: number; timedOut?: boolean }> {
  try {
    const p = Bun.spawn(cmd, { stdout: "pipe", stderr: "pipe", stdin: "ignore" })
    let timedOut = false
    const timer = setTimeout(() => { timedOut = true; p.kill() }, timeoutMs)
    const out = await new Response(p.stdout).text()
    const code = await p.exited
    clearTimeout(timer)
    return { ok: code === 0 && !timedOut, out, code, timedOut }
  } catch {
    return { ok: false, out: "", code: -1 }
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
/**
 * The mode is read with `gpu-mode status` (about 0.35 s); the watch asks every 1.2 s while a game loads. The last answer
 * is reused for 3 s by those polls only (a launch is decided on a fresh one), never while a switch (asked here, or reported by gpu-mode) is under way.
 */
let gpuSeen: { at: number; value: { mode: string; gameRunning: boolean } } | null = null
async function gpuMode(reuse = false): Promise<{ mode: string; gameRunning: boolean }> {
  if (reuse && gpuSeen && switching === null && gpuSeen.value.mode !== "switching" && Date.now() - gpuSeen.at < 3000) return gpuSeen.value
  const value = await gpuModeNow()
  gpuSeen = { at: Date.now(), value }
  return value
}
async function gpuModeNow(): Promise<{ mode: string; gameRunning: boolean }> {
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
    if (typeof c.user === "string" && typeof c.pass === "string" && c.applied !== false) return { user: c.user, pass: c.pass }
  } catch {}
  return null
}

// Everything about Sunshine's login and its running happens in one serialized step (prepare): two first requests
// never make two logins, and a login is never saved without the running Sunshine having read it.
let credInit: Promise<unknown> = Promise.resolve()
function once<T>(job: () => Promise<T>): Promise<T> {
  const next = credInit.then(job, job)
  credInit = next.catch(() => {})
  return next
}

/**
 * Sunshine running (started when [start]) with a web login the gateway holds: made only when Sunshine has none
 * (the user's own is never replaced), after which a running Sunshine is restarted to read it. The login is checked
 * against the running Sunshine before it is used. null when there is no usable login (the user's own, or a failure).
 */
function prepare(stateDir: string, start: boolean): Promise<{ user: string; pass: string } | null> {
  return once(async () => {
    // A login the running Sunshine has not read yet (just made, or a restart that failed before) is marked until it
    // is verified, so the restart is tried again on the next request rather than never.
    const pendingPath = join(stateDir, "sunshine-web.pending")
    let c = webCredentials(stateDir)
    if (!c) {
      // The intent first, then the login: interrupted anywhere in between, the next request still restarts Sunshine.
      writeFileSync(pendingPath, "1", { mode: 0o600 })
      c = await ensureCredentials(stateDir)
      if (!c && !webCredentials(stateDir)) rmSync(pendingPath, { force: true }) // no login made (the user's own)
    }
    const state = await sunshineState()
    if (state === "missing") return null
    if (state === "running" && c && existsSync(pendingPath)) await run(["systemctl", "--user", "restart", SUNSHINE_UNIT], 20000)
    else if (state !== "running" && start) await run(["systemctl", "--user", "start", SUNSHINE_UNIT], 20000)
    if ((await sunshineState()) !== "running") return null
    await waitForWeb()
    if (!c) return null
    try {
      const probe = await sunshineApi(c, "/api/pin")
      if (probe.status !== 200) return null
      rmSync(pendingPath, { force: true })
      return c
    } catch {
      return null
    }
  })
}

/** Written whole to a temporary file, synced, then renamed over the old one: never a half-written login. */
function durableWrite(path: string, data: string) {
  const tmp = path + ".tmp"
  const bytes = Buffer.from(data)
  const fd = openSync(tmp, "w", 0o600)
  try {
    let at = 0
    while (at < bytes.length) at += writeSync(fd, bytes, at) // all of it, however the writes come
    fsyncSync(fd)
  } finally {
    closeSync(fd)
  }
  renameSync(tmp, path)
  // The rename itself made durable: the folder's entry synced too (a power loss keeps either the old or the new).
  const dir = openSync(dirname(path), "r")
  try { fsyncSync(dir) } finally { closeSync(dir) }
}

async function ensureCredentials(stateDir: string): Promise<{ user: string; pass: string } | null> {
  const path = join(stateDir, "sunshine-web.json")
  let saved: { user?: string; pass?: string; applied?: boolean } | null = null
  try { saved = JSON.parse(readFileSync(path, "utf8")) } catch {}
  let c: { user: string; pass: string }
  if (saved && typeof saved.user === "string" && typeof saved.pass === "string") {
    if (saved.applied !== false) return { user: saved.user, pass: saved.pass }
    c = { user: saved.user, pass: saved.pass } // made before, interrupted before Sunshine took it: the same again
  } else {
    let state: Json = {}
    try { state = JSON.parse(readFileSync(SUNSHINE_STATE, "utf8")) } catch {}
    if (typeof state.username === "string" && state.username) return null // the user's own: not ours to change
    c = { user: "opencode-watch", pass: randomBytes(18).toString("base64url") }
    // Saved before Sunshine is told, so an interruption in between can always finish the same login.
    durableWrite(path, JSON.stringify({ ...c, applied: false }))
  }
  const r = await run([SUNSHINE_BIN, "--creds", c.user, c.pass], 15000)
  if (!r.ok) return null // kept as not applied: tried again next time
  durableWrite(path, JSON.stringify({ ...c, applied: true }))
  return c
}

/** Sunshine's web API on this PC (self-signed TLS on localhost). */
async function sunshineApi(c: { user: string; pass: string }, path: string, body?: Json, method?: string, cancel?: AbortSignal): Promise<{ status: number; body: Json }> {
  const res = await fetch(`https://127.0.0.1:${WEB_PORT}${path}`, {
    method: method ?? (body ? "POST" : "GET"),
    headers: { authorization: "Basic " + Buffer.from(`${c.user}:${c.pass}`).toString("base64"), "content-type": "application/json" },
    body: body ? JSON.stringify(body) : undefined,
    redirect: "manual", // a wrong login is answered with a redirect to the login page: seen as such, never followed
    // @ts-ignore Bun's fetch option: the web UI's certificate is Sunshine's own, made on this PC
    tls: { rejectUnauthorized: false },
    signal: cancel ? AbortSignal.any([AbortSignal.timeout(5000), cancel]) : AbortSignal.timeout(5000),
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
// The game on the PC (scripts/game-ctl.sh: the running Windows game program, or ending it). Next to this gateway.
const GAME_CTL = join(import.meta.dir, "../../scripts/game-ctl.sh")
/** The game program running now ("" none) and whether that was found out (false: the scan failed or timed out). */
async function runningGameKnown(): Promise<{ game: string; known: boolean }> {
  const r = await run([GAME_CTL, "running"], 4000)
  if (r.ok) return { game: r.out.trim().split("\n")[0].slice(0, 120), known: true }
  return { game: "", known: r.code === 1 && !r.timedOut }        // exit 1: looked, none running
}
async function runningGame(): Promise<string> {
  return (await runningGameKnown()).game
}

const CLOSE_PY = join(import.meta.dir, "../../scripts/sunshine-close.py")
// The one record of what a game on the PC is doing and why (scripts/game-state.py), brought in line with what runs.
const GAME_STATE = join(import.meta.dir, "../../scripts/game-state.py")
async function gameState(): Promise<Json | null> {
  // 4 s at most: the loading screen gives the whole /watch/game answer 5 s (it runs beside the other checks).
  const r = await run(["/usr/bin/python3", "-I", GAME_STATE, "get"], 4000)
  if (!r.ok) return null
  try { return JSON.parse(r.out) as Json } catch { return null }
}
const GAME_SHOWN = join(import.meta.dir, "../../scripts/game-shown.py")
const PROGRAM_QUIT = join(import.meta.dir, "../../scripts/program-quit.sh")
/** The Sunshine app whose game a launcher is still preparing (a process of it, not yet its own program), "" none:
 * also one started in Steam or Nexus itself, so the watch shows it and can quit it. */
async function preparingApp(): Promise<string> {
  try {
    const apps = JSON.parse(readFileSync(join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/apps.json"), "utf8")).apps ?? []
    // A confirmed match first (any app); an app not known to be it only when it is the one such app.
    const unknown: string[] = []
    for (const a of apps) {
      const id = gameIdentity(String(a.name ?? ""))
      if (!id) continue
      const r = await run([GAME_CTL, "pids", id], 4000)
      if (r.out.trim() !== "") return String(a.name)
      if (r.code === 3) unknown.push(String(a.name))
    }
    return unknown.length === 1 ? unknown[0] : ""
  } catch {}
  return ""
}
/** The Sunshine app whose game is running on the PC now ("" none). */
async function gameApp(): Promise<string> {
  try {
    const apps = JSON.parse(readFileSync(join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/apps.json"), "utf8")).apps ?? []
    // Up for sure first (any app). Else an app not known to be it (its shortcut cannot be read), only when it is the
    // one such app: shown, so the watch keeps a way to quit it (the quit then says plainly if it could not confirm).
    const unknown: string[] = []
    for (const a of apps) {
      const id = gameIdentity(String(a.name ?? ""))
      if (!id) continue
      const r = await run([GAME_CTL, "has", id], 4000)
      if (r.ok) return String(a.name)
      if (r.code === 3) unknown.push(String(a.name))
    }
    return unknown.length === 1 ? unknown[0] : ""
  } catch {}
  return ""
}
/**
 * Which processes are a Sunshine app's game, from how it is started (apps.json): steam:<appid>, nexus:<folder>, "" (none:
 * not a game started through game-launch.sh), or null when apps.json could not be read now (not known: never taken as none).
 */
function gameIdentity(app: string): string | null {
  try {
    const apps = JSON.parse(readFileSync(join(process.env.XDG_CONFIG_HOME || join(HOME, ".config"), "sunshine/apps.json"), "utf8")).apps
    // No list, or not this app in it (replaced or edited meanwhile): not known, never "no game".
    const found = Array.isArray(apps) ? apps.find((a: Json) => a && a.name === app) : undefined
    if (!found) return null
    const cmd = String((Array.isArray(found.detached) ? found.detached[0] : "") ?? "")
    if (!cmd.includes("game-launch.sh")) return ""
    const steam = /steam:\/\/rungameid\/(\d+)/.exec(cmd)
    if (steam) return "steam:" + steam[1]
    if (/\snexus(\s|$)/.test(cmd)) {
      // One Nexus game by its own folder (its name with dashes: Forza-Horizon-6), so another Nexus game never counts.
      const folder = app.trim().replace(/\s+/g, "-")
      // Always this app's own (a folder that is not there is never found, so never shown): never all Nexus games.
      return "nexus:" + folder
    }
  } catch {
    return null
  }
  return ""
}

/** agent-screens' cards (card.json says whether a card shows a desktop window, mirror, or has a screen of its own). */
const CARDS_DIR = join(process.env.XDG_STATE_HOME || join(HOME, ".local/state"), "opencode-agent-screens", "cards")

const ALLOW_DIR = join(process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid?.() ?? 1000}`, "opencode-watch")
const ALLOW_PATH = join(ALLOW_DIR, "game-allow")
/** Seconds since boot (the uptime clock: never set back, unlike the wall clock). */
function uptimeSeconds(): number { return Math.floor(Number(readFileSync("/proc/uptime", "utf8").split(" ")[0])) }
/** Age in seconds of a launch claim: from the uptime its line 4 holds (its mtime, on the wall clock, if it has none). */
function claimAge(path: string, lines: string[]): number {
  const t = Number(lines[3])
  return lines[3] && Number.isFinite(t) ? uptimeSeconds() - t : (Date.now() - statSync(path).mtimeMs) / 1000
}

/** Whether a launch claim's worker (its line 5, "pid:start": game-launch.sh, then gpu-mode) is still that very process:
 *  while it is, the launch can still start its game (a GPU switch can take minutes), whatever the claim's age. */
function claimWorkerAlive(lines: string[]): boolean {
  const m = /^(\d+):(\d+)$/.exec(lines[4] ?? "")
  if (!m) return false
  try {
    const stat = readFileSync(`/proc/${m[1]}/stat`, "utf8")
    return stat.slice(stat.lastIndexOf(")") + 2).split(" ")[19] === m[2]
  } catch { return false }
}

/** Until Sunshine's web API answers (after a start or restart), at most 10 s. */
async function waitForWeb() {
  for (let i = 0; i < 40; i++) {
    try {
      await fetch(`https://127.0.0.1:${WEB_PORT}/`, {
        // @ts-ignore Bun's fetch option
        tls: { rejectUnauthorized: false }, signal: AbortSignal.timeout(500),
      })
      return
    } catch {}
    await Bun.sleep(250)
  }
}

let switching: Promise<unknown> | null = null

/** Routes under /watch/game; null when the path is not one of them. The caller has checked the device already. */
/**
 * Kept in line while nobody asks (the user, 2026-11-30: after a game the watch started, the cards must go back to the
 * local models even when the game is quit on the PC with the watch away). Every 10 s the record file is read (no scan);
 * only while a game is going or a hand-back is owed is the record brought in line with what runs (game-state.py get),
 * and an owed hand-back tried again (game-ctl.sh to-models: it refuses by itself while a game runs or starts) until done.
 */
let handbackTried = 0
/** The mode asked for while a switch was under way: applied once it has finished (the latest ask wins). */
let queued: "game" | "model" | null = null
const switchLockHeld = async () => (await run(["flock", "-n", join(ALLOW_DIR, "gpu-switch.lock"), "true"], 3000)).code !== 0
function startSwitch(cmd: string[]) {
  gpuSeen = null
  switching = run(cmd, 300_000).finally(() => {
    switching = null; gpuSeen = null
    const q = queued; queued = null
    if (q) applyQueued(q).catch(() => {})
  })
}
/** A queued ask: games at once; the models as an owed hand-back, tried on the next tick and retried until done (a game
 *  started meanwhile refuses it for now, and it is never lost). */
async function applyQueued(q: "game" | "model") {
  if (q === "game") { await applyMode("game"); return }
  await run(["/usr/bin/python3", "-I", GAME_STATE, "handback", "pending"], 3000)
  handbackTried = 0
}
/** Starts the switch to [mode] now: null when started, else why not (its HTTP answer). */
async function applyMode(mode: "game" | "model"): Promise<Response | null> {
  // game: free the cards and start Steam. model: back to the local models (scripts/game-ctl.sh to-models: only while no
  // game runs or starts; it closes the idle Nexus launcher, and gpu-mode closes Steam gracefully and starts the models).
  if (mode === "model") {
    const check = await run([GAME_CTL, "to-models", "check"], 8000)
    if (check.code !== 0) return json({ error: "busy", message: check.out.trim() || "现在不能切回本地模型" }, 409)
    // Owed from now until the models have the cards (or games are asked for): retried if this attempt fails.
    await run(["/usr/bin/python3", "-I", GAME_STATE, "handback", "pending"], 3000)
    handbackTried = Date.now()
    startSwitch([GAME_CTL, "to-models"])
  } else {
    // Games wanted now: a hand-back still owed is no longer wanted (the lock held by flock itself, -o: never passed on
    // to Steam, which would keep it for as long as it stays open).
    await run(["/usr/bin/python3", "-I", GAME_STATE, "handback", "clear"], 3000)
    startSwitch(["flock", "-n", "-o", join(ALLOW_DIR, "gpu-switch.lock"), GPU_MODE, "game"])
  }
  return null
}
async function keepInLine() {
  // A mode asked for during a switch the gateway did not start itself (a hand-back after a quit): applied once free.
  if (queued && !switching && !(await switchLockHeld())) { const q = queued; queued = null; await applyQueued(q) }
  let st: Json
  try { st = JSON.parse(readFileSync(join(ALLOW_DIR, "game-state.json"), "utf8")) } catch { return }
  const going = ["launching", "preparing", "running", "quitting", "quit_failed"].includes(st.phase)
  if (!going && st.handback !== "pending") return
  const now = (await run(["/usr/bin/python3", "-I", GAME_STATE, "get"], 8000)).out
  let rec: Json = {}
  try { rec = JSON.parse(now) } catch {}
  if (rec.handback !== "pending" || switching) return
  // Owed until the cards are with the models or games are asked for again (never dropped): once a minute for the first
  // 30 minutes, then every 5 (a game running for hours keeps refusing it, and that costs a scan each time).
  const late = Date.now() / 1000 - Number(rec.handback_since || 0) > 1800
  if (Date.now() - handbackTried < (late ? 300_000 : 60_000)) return
  handbackTried = Date.now()
  gpuSeen = null
  startSwitch([GAME_CTL, "to-models"])
}
let keeping = false
setInterval(() => {
  if (keeping) return
  keeping = true
  keepInLine().catch(() => {}).finally(() => { keeping = false })
}, 10_000).unref?.()

export async function gameRoute(path: string, req: Request, stateDir: string, address: string): Promise<Response | null> {
  // The record alone (4 s at most), for the loading screen: never held up by the slower checks of /watch/game.
  if (path === "/watch/game/state" && req.method === "GET") return json({ state: await gameState() })
  if (path === "/watch/game" && req.method === "GET") {
    const statePromise = gameState()          // the record, read first and beside everything else (4 s at most)
    // The web login the gateway enters pairing PINs with is made before any pairing starts: Sunshine reads its
    // login only when it starts, so it is restarted once, right after the login is made.
    if ((await sunshineState()) === "running" && !webCredentials(stateDir)) await prepare(stateDir, false)
    // The loading screen's polls (?app=) may reuse a GPU mode up to 3 s old; anything a launch is decided on reads it fresh.
    const polling = new URL(req.url).searchParams.has("app")
    const [sunshine, gpu, hosts, seen] = await Promise.all([sunshineState(), gpuMode(polling), lanAddresses(), runningGameKnown()])
    const game = seen.game
    const app = game ? await gameApp() : ""
    // Not up, but a launcher preparing one of the apps' games: named, so the watch can show and quit it. And, apart
    // from any name, whether any launcher on the PC is preparing a game (prepBusy) and whether that was found out
    // (prepKnown): a session is taken for gone only on a scan that worked and found none.
    const preparing = app ? "" : await preparingApp()
    const prep = await run([GAME_CTL, "preparing"], 4000)
    let prepBusy = prep.ok, prepKnown = prep.ok || (prep.code === 1 && !prep.timedOut)
    // Nothing preparing: the running scan once more (a game may have come up between the two scans).
    if (!prepBusy && prepKnown && !game) {
      const again = await runningGameKnown()
      if (again.game || !again.known) { prepBusy = !!again.game; prepKnown = again.known }
    }
    // A launch still starting on the PC (game-launch.sh's claim, fresh for 150 s): its game is not up yet.
    let launching = ""
    // launchRecent: a launch began less than 150 s ago and its game has not come up yet. claimKnown: the claim was read, or is known to be absent.
    let launchRecent = false, claimKnown = true
    try {
      const claim = join(ALLOW_DIR, "game-launching")
      const lines = readFileSync(claim, "utf8").split("\n")
      const fresh = claimAge(claim, lines) < 150
      launchRecent = (fresh || claimWorkerAlive(lines)) && lines[2] !== "up"      // a game that came up and is gone again ended: never "still starting"
      // The claimed game is up: the claim is marked so (kept: a quit can still cancel that launch until it ends).
      if (game && app && lines[0] === app && lines[2] !== "up") await run([GAME_CTL, "mark-up", app], 6000)
      else if (lines[2] !== "up" && fresh) launching = lines[0].slice(0, 200)
    } catch (e: any) {
      if (e?.code !== "ENOENT") claimKnown = false
    }
    // The game's own window up and filling a monitor (scripts/game-shown.py): the watch's loading screen waits for it.
    // For the app the watch is loading (?app=), and only that one; null: this app's window cannot be told (not a game
    // started by game-launch.sh): the watch then lifts its loading screen when the stream runs.
    const asked = new URL(req.url).searchParams.get("app") ?? ""
    const shownId = asked ? gameIdentity(asked) : ""
    // null only for an app that is not a game launched through game-launch.sh (lifted when the stream runs); an apps.json
    // that cannot be read now is not known, so it stays covered (false).
    const shown = !asked || shownId === null ? false : shownId ? (await run(["python3", "-I", GAME_SHOWN, shownId], 6000)).ok : null
    // The game confirmed on the PC's screen: the record says it runs from now (a crash right after then ends it the
    // usual way, never left as a launch that "never started").
    if (shown === true && asked) {
      const rec = await statePromise
      if (rec && rec.app === asked && (rec.phase === "launching" || rec.phase === "preparing"))
        // Only if the record is still that very step (compare-and-set under its lock): a quit's outcome meanwhile wins.
        await run(["/usr/bin/python3", "-I", GAME_STATE, "confirm", String(rec.seq), asked], 3000)
    }
    // A quit still at work on the PC (its worker alive): that game is being closed, not failing to close.
    let cancelling = ""
    try {
      const [who] = readFileSync(join(ALLOW_DIR, "game-cancelling"), "utf8").split("\n")
      // Its worker still that very process (pid and start time): a mark left by a worker that died is not a quit.
      if ((await run(["/usr/bin/python3", "-I", GAME_STATE, "quit-alive"], 3000)).ok) cancelling = who.slice(0, 200)
    } catch {}
    // game: the Windows game program running on the PC right now ("" none): the watch keeps its starting screen until it is up.
    // gameKnown: false when the scan for a running game failed ("game" empty then means "not known", never "none").
    // A quit that could not be confirmed (game-ctl.sh stop exit 5), for 10 minutes: which game.
    let quitFailed = ""
    try {
      const [who, at] = readFileSync(join(ALLOW_DIR, "game-quit-failed"), "utf8").split("\n")
      if (Date.now() / 1000 - Number(at) < 600) quitFailed = who.slice(0, 200)
    } catch {}
    return json({ sunshine, hosts, httpPort: HTTP_PORT, httpsPort: HTTPS_PORT, gpu: gpu.mode, gameRunning: gpu.gameRunning, gpuApps: gpuApps(), switching: switching !== null, game, gameKnown: seen.known, gameApp: app, launching, launchRecent, claimKnown, cancelling, shown, quitFailed, preparing, prepBusy, prepKnown, state: await statePromise })
  }
  if (path === "/watch/game/start" && req.method === "POST") {
    if ((await sunshineState()) === "missing") return json({ error: "sunshine_missing" }, 409)
    const c = await prepare(stateDir, true)
    if ((await sunshineState()) !== "running") return json({ error: "start_failed" }, 500)
    // Running, and whether the gateway can enter pairing PINs (false: Sunshine's login is the user's own, or the new
    // one is not active yet — the PIN is then typed in Sunshine's page).
    return json({ ok: true, login: c !== null })
  }
  // Before pairing: pairing requests from this watch still waiting in Sunshine (an attempt that was left half-way)
  // are cancelled, or Sunshine refuses the new one ("a pairing session with this uniqueid already exists").
  if (path === "/watch/game/pin" && req.method === "DELETE") {
    const c = await prepare(stateDir, false)
    // Sunshine's login is the user's own: the gateway cannot look (the watch says to cancel it in Sunshine's page).
    if (!c) return json({ error: "web_login" }, 409)
    try {
      const list = await sunshineApi(c, "/api/pin")
      if (list.status !== 200) return json({ error: "web_login" }, 409)
      const waiting = (Array.isArray(list.body.pairings) ? list.body.pairings : []) as Json[]
      // The watch's own requests carry its device name (NvHTTP.DEVICE_NAME), from whatever address it came.
      for (const p of waiting.filter((p) => (p.name === WATCH_DEVICE || p.address === address) && typeof p.id === "string")) {
        const r = await sunshineApi(c, "/api/pin", { pairing_id: p.id }, "DELETE")
        if (r.status !== 200 || r.body.status !== true) return json({ error: "cleanup_refused" }, 409)
      }
    } catch {
      return json({ error: "sunshine_unreachable" }, 502)
    }
    return json({ ok: true })
  }
  // The watch started pairing (Moonlight's PIN exchange) and waits for the PIN to be entered on the PC: entered here.
  if (path === "/watch/game/pin" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const pin = typeof b.pin === "string" ? b.pin : ""
    if (!/^\d{4}$/.test(pin)) return json({ error: "bad_pin" }, 400)
    const name = (typeof b.name === "string" ? b.name : "watch").replace(/[^\w .-]/g, "").slice(0, 40) || "watch"
    const c = await prepare(stateDir, false)
    if (!c) return json({ error: "no_credentials", message: "Sunshine 的网页登录是你自己设的：请在 Sunshine 网页里输入 PIN " + pin }, 409)
    // The PIN goes to the pairing request Sunshine is holding for this watch: the one from the watch's address (as
    // the relay reaches the PC), else the only one waiting. The request may still be on its way: looked for again.
    for (let i = 0; i < 20; i++) {
      // The watch gave up (left, cancelled): this PIN must not go into a later pairing.
      if (req.signal.aborted) return json({ error: "cancelled" }, 499)
      try {
        const list = await sunshineApi(c, "/api/pin", undefined, undefined, req.signal)
        if (list.status === 401 || list.status === 403 || list.status === 307) return json({ error: "web_login" }, 409)
        const waiting = (Array.isArray(list.body.pairings) ? list.body.pairings : []) as Json[]
        const mine = waiting.filter((p) => p.name === WATCH_DEVICE || p.address === address)
        const target = mine.length === 1 ? mine[0] : waiting.length === 1 ? waiting[0] : null
        if (target && typeof target.id === "string") {
          // Checked again right before the PIN goes: a watch that gave up meanwhile sends nothing.
          if (req.signal.aborted) return json({ error: "cancelled" }, 499)
          const r = await sunshineApi(c, "/api/pin", { pin, name, pairing_id: target.id }, undefined, req.signal)
          if (r.status === 200 && r.body.status === true) return json({ ok: true })
          return json({ error: "pin_refused", message: String(r.body.error ?? "") }, 409)
        }
      } catch {}
      await Bun.sleep(500)
    }
    return json({ error: "pin_not_taken" }, 504)
  }
  // The wearer confirmed game mode for the app about to start (scripts/game-launch.sh uses it once, within 60 s).
  if (path === "/watch/game/allow" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const app = typeof b.app === "string" ? b.app.slice(0, 200) : ""
    if (!app) return json({ error: "bad_request" }, 400)
    mkdirSync(ALLOW_DIR, { recursive: true, mode: 0o700 })
    // Written whole, then renamed into place: the launch script never reads half a confirmation.
    // The app and the uptime it was given at (line 2): its 60 s are judged on the uptime clock, never the wall clock.
    writeFileSync(ALLOW_PATH + ".new", app + "\n" + uptimeSeconds() + "\n", { mode: 0o600 })
    renameSync(ALLOW_PATH + ".new", ALLOW_PATH)
    return json({ ok: true })
  }
  // 关闭游戏 on the watch (held to confirm there): the game on the PC is ended, not only its stream (asked to close,
  // then made to after 15 s). Says what was ended.
  if (path === "/watch/game/stop" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const app = typeof b.app === "string" ? b.app.slice(0, 200) : ""
    const id = gameIdentity(app)
    // The run the wearer confirmed (the record's gen shown on the watch): a stop delayed or sent twice, arriving after
    // that run ended and the game was started again, never ends the newer run.
    // Required (epoch + gen): a stop that cannot say which run it is for ends nothing. Checked here for a quick answer, and
    // again by the quit worker under the launch lock (nothing can start between that check and the quit).
    if (typeof b.gen !== "number" || typeof b.epoch !== "string") return json({ error: "no_run" }, 409)
    // (is-run looks at what runs first, up to 3 s: a game closed and opened again since is a new run.)
    const isRun = await run(["/usr/bin/python3", "-I", GAME_STATE, "is-run", b.epoch, String(b.gen), app], 7000)
    if (isRun.timedOut) return json({ error: "busy" }, 503)
    if (isRun.code !== 0) return json({ error: "stale" }, 409)
    // Only the game that was confirmed, and only while it runs (or is still starting): anything else is refused.
    let starting = false
    try {
      const cl = join(ALLOW_DIR, "game-launching"), ls = readFileSync(cl, "utf8").split("\n")
      starting = ls[0] === app && (claimAge(cl, ls) < 150 || claimWorkerAlive(ls))
    } catch {}
    // Running, or still being prepared by its launcher (also one started in Steam or Nexus itself): any process of it;
    // a scan that failed is not "none": the quit is tried (it ends only what is that game's).
    const procs = id ? await run([GAME_CTL, "pids", id], 4000) : null
    // Or a stuck Nexus launcher still owed a close by an earlier quit of a Nexus game (the retry closes it).
    const owed = id?.startsWith("nexus") ? (await run(["/usr/bin/python3", "-I", GAME_STATE, "owed"], 3000)).out.trim() : ""
    if (!id || !(starting || owed === "launcher" || !procs!.ok || procs!.out.trim() !== "")) return json({ error: "not_running" }, 409)
    // Done here, whatever the watch does next (it may sleep or leave): only that game's processes; one still
    // starting is waited for. Sunshine's session is left alone (the watch lets a session whose game is gone give way).
    // The worker takes the launch it cancels under the launch lock at once (and marks the quit, so this game does not
    // start again meanwhile); it stops cancelling when a newer launch replaces that one.
    // The launch there now (its token, "-" none): the worker never ends another one.
    const token = (await run([GAME_CTL, "token", app], 4000)).out.trim() || "-"
    Bun.spawn(["setsid", "-f", GAME_CTL, "stop", id, app, token, b.epoch, String(b.gen)], { stdout: "ignore", stderr: "ignore", stdin: "ignore" })
    return json({ ok: true }, 202)
  }
  // 工作台: swipe a window left and confirm twice: the program is quit on the PC completely (resources freed), not
  // only its window: the card goes (its host ends), then every process GNOME started for that program
  // (scripts/program-quit.sh); an agent's card is closed through agent-screens, which ends its program.
  if (path === "/watch/program/quit" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const cardId = typeof b.card === "string" ? b.card : ""
    let card: any = null
    try { card = ((await feedCall({ op: "cards" }, 5000)).reply?.cards ?? []).find((c: any) => c.id === cardId) } catch {}
    if (!card) return json({ error: "no_card" }, 404)
    if (card.kind === "desktop") return json({ error: "desktop" }, 409)
    // An agent's card (a window or a device it opened, 2026-11-30: a watch emulator kept running for hours): closed
    // the way the side panel closes it, and agent-screens ends the program behind it (its window's program, or the
    // emulator), so closing is closing, from the panel or from the watch alike.
    if (card.owner !== "user" && card.source !== "panel") {
      try {
        const r = (await feedCall({ op: "close", card: cardId, force: true }, 15000)).reply
        // agent-screens 0.9.14 (2026-11-30): {closed, ended}; ended: its program no longer runs; false: the window closed
        // but its program runs on (not one an agent started). NO_CARD: gone already, so closed. Ended only when it says so.
        if (r?.ok === false && r?.code === "NO_CARD") return json({ ok: true, card: true, program: false, agent: true, running: false })
        return r?.closed ? json({ ok: true, card: true, program: r?.ended === true, agent: true, running: r?.ended === false })
          : json({ error: r?.code === "NOT_ENDABLE" ? "not_endable" : "still_open" }, 500)
      } catch { return json({ error: "close_failed" }, 502) }
    }
    // A web page is a page, not the browser: it is closed, the user's browser stays.
    if (card.kind === "web") {
      try {
        const r = (await feedCall({ op: "close", card: cardId, force: true }, 15000)).reply
        return r?.closed ? json({ ok: true, card: true, program: false }) : json({ error: "still_open" }, 500)
      } catch { return json({ error: "close_failed" }, 502) }
    }
    // A program that runs in a card's own screen (opened there before every user open went to the desktop, or an agent's
    // that was handed over): it lives and ends with that card, so closing the card for good ends it, nothing else.
    // Which kind it is, as agent-screens wrote it: not readable now is not known, and nothing is ended on a guess.
    let mirror: boolean
    try { mirror = JSON.parse(readFileSync(join(CARDS_DIR, cardId.replace(/[^A-Za-z0-9_-]/g, ""), "card.json"), "utf8")).mirror === true } catch { return json({ error: "card_unknown" }, 409) }
    if (!mirror) {
      try {
        const r = (await feedCall({ op: "close", card: cardId, force: true }, 15000)).reply
        return r?.closed ? json({ ok: true, card: true, program: true, inCard: true }) : json({ error: "still_open" }, 500)
      } catch { return json({ error: "close_failed" }, 502) }
    }
    const program = String(card.program?.id ?? "")
    // Found first (nothing is closed when the program is not where it can be ended), then the window, then the
    // program, and checked that it is gone.
    if (!program || !(await run([PROGRAM_QUIT, program, "--check"], 5000)).ok) return json({ error: "no_program" }, 404)
    try { await feedCall({ op: "close", card: cardId, force: true }, 15000) } catch {}
    const r = await run([PROGRAM_QUIT, program], 20000)
    // 1: nothing of it left after its window closed (it ended with its window): gone, as asked. 3: still running.
    const gone = r.ok || r.code === 1
    return json({ ok: gone, card: true, program: gone, ended: r.out.split("\n").map((l) => l.trim()).filter(Boolean).slice(0, 10) }, gone ? 200 : 500)
  }
  // Game mode (the NVIDIA cards to games: the local models stop) or back to the models. Confirmed on the watch.
  if (path === "/watch/game/mode" && req.method === "POST") {
    let b: Json = {}
    try { b = (await req.json()) as Json } catch {}
    const mode = b.mode === "game" ? "game" : b.mode === "model" ? "model" : ""
    if (!mode) return json({ error: "bad_mode" }, 400)
    if (!existsSync(GPU_MODE)) return json({ error: "no_gpu_mode" }, 409)
    // A switch under way (asked here, or a hand-back after a quit): this ask is kept and applied once it has finished
    // (the latest wins). Games asked for: an owed hand-back stops being retried at once.
    if (switching || (await switchLockHeld())) {
      queued = mode
      if (mode === "game") await run(["/usr/bin/python3", "-I", GAME_STATE, "handback", "clear"], 3000)
      return json({ ok: true, mode, queued: true }, 202)
    }
    const why = await applyMode(mode)
    return why ?? json({ ok: true, mode }, 202)
  }
  return null
}
