#!/usr/bin/env bun
// OpenCode Watch gateway.
//
// Sits between the watch app and the local OpenCode service:
//   watch (embedded Tailscale node) --tailnet--> gateway --loopback--> opencode serve
//
// - Listens on loopback and on this machine's Tailscale address only.
// - A tailnet peer must belong to the same Tailscale user as this machine and
//   must present a device token that was approved once on this machine.
// - Proxies /api/*, /auth/*, /openapi.json (HTTP, SSE, WebSocket) to OpenCode and
//   injects the OpenCode service password, so the watch never holds it.
// - /watch/* are small helpers shaped for a watch (host status, thumbnails).

import { existsSync, mkdirSync, openSync, readSync, closeSync, readdirSync, unlinkSync, readFileSync, readlinkSync, renameSync, statSync, writeFileSync, chmodSync } from "node:fs"
import { homedir, hostname, loadavg, totalmem, freemem, uptime, cpus } from "node:os"
import { join, extname, dirname, isAbsolute, resolve } from "node:path"
import { stat } from "node:fs/promises"
import { createHash, randomBytes, randomInt, timingSafeEqual } from "node:crypto"
import type { Server, ServerWebSocket } from "bun"
import { handleDocs } from "./docs"
import { dropHands } from "./hands"
import { liveSocket, liveCount, type LiveData } from "./live"
import { gameRoute } from "./game"
import { animatedThumbnail, convert } from "./thumb"
import { mediaRoute, MEDIA_DIR } from "./media"
import { desktopRoute } from "./desktop"
import { usageRoute } from "./usage"
import { addWords, hear, listening } from "./writing"

export const VERSION = "0.1.0"

const HOME = homedir()
const STATE_DIR = process.env.OCW_STATE_DIR ?? join(HOME, ".local/state/opencode-watch")
const CONFIG_PATH = process.env.OCW_CONFIG ?? join(HOME, ".config/opencode-watch/gateway.json")
const SERVICE_JSON = process.env.OCW_OPENCODE_SERVICE ?? join(HOME, ".config/opencode/service.json")

type Config = {
  port: number
  requireSameUser: boolean
  pairingTtlSeconds: number
  thumbMaxBytes: number
  /** Terminals the watch used are closed after this long with nothing running and nobody connected. 0 = never. */
  terminalIdleMinutes: number
}

function loadConfig(): Config {
  const base: Config = { port: 29380, requireSameUser: true, pairingTtlSeconds: 600, thumbMaxBytes: 64 * 1024 * 1024, terminalIdleMinutes: 30 }
  try {
    return { ...base, ...JSON.parse(readFileSync(CONFIG_PATH, "utf8")) }
  } catch {
    return base
  }
}
const config = loadConfig()
if (process.env.OCW_PORT) config.port = Number(process.env.OCW_PORT)

mkdirSync(STATE_DIR, { recursive: true, mode: 0o700 })

function log(...parts: unknown[]) {
  console.log(new Date().toISOString(), ...parts)
}

// ---------------------------------------------------------------- state files

function writePrivate(path: string, text: string | Uint8Array) {
  const tmp = `${path}.tmp-${process.pid}`
  writeFileSync(tmp, text, { mode: 0o600 })
  renameSync(tmp, path)
  chmodSync(path, 0o600)
}

const ADMIN_KEY_PATH = join(STATE_DIR, "admin.key")
if (!existsSync(ADMIN_KEY_PATH)) writePrivate(ADMIN_KEY_PATH, randomBytes(32).toString("hex") + "\n")
const adminKey = readFileSync(ADMIN_KEY_PATH, "utf8").trim()

type Device = {
  id: string
  name: string
  model?: string
  secretHash: string
  createdAt: number
  approvedAt: number
  lastSeen?: number
  lastAddress?: string
}
type Pending = {
  id: string
  name: string
  model?: string
  secretHash: string
  code: string
  createdAt: number
  expiresAt: number
  address: string
}

const DEVICES_PATH = join(STATE_DIR, "devices.json")
let devices: Record<string, Device> = {}
try {
  devices = JSON.parse(readFileSync(DEVICES_PATH, "utf8")).devices ?? {}
} catch {}
const pending = new Map<string, Pending>()

function saveDevices() {
  writePrivate(DEVICES_PATH, JSON.stringify({ devices }, null, 1) + "\n")
}
let lastSeenDirty = false
setInterval(() => {
  if (lastSeenDirty) {
    lastSeenDirty = false
    saveDevices()
  }
}, 60_000).unref()

function sha256hex(text: string) {
  return createHash("sha256").update(text).digest("hex")
}
function safeEqualHex(a: string, b: string) {
  if (a.length !== b.length) return false
  try {
    return timingSafeEqual(Buffer.from(a, "hex"), Buffer.from(b, "hex"))
  } catch {
    return false
  }
}
/** Requests denied at the desktop prompt: deviceId -> secretHash and when the denial lapses. */
const rejected = new Map<string, { secretHash: string; until: number }>()
/** Devices whose desktop prompt is on screen right now. */
const prompting = new Set<string>()

function approvePending(id: string): Pending | undefined {
  const p = pending.get(id)
  if (!p) return undefined
  pending.delete(id)
  // A prompt answered after the request lapsed (dialog left open, machine suspended) approves nothing.
  if (p.expiresAt < Date.now()) {
    log("approval ignored: request expired", { id: p.id, name: p.name })
    return undefined
  }
  devices[p.id] = { id: p.id, name: p.name, model: p.model, secretHash: p.secretHash, createdAt: p.createdAt, approvedAt: Date.now() }
  saveDevices()
  log("device approved", { id: p.id, name: p.name })
  return p
}

/**
 * Asks the person at this computer. A window with the code and Approve / Deny is
 * harder to miss and quicker than typing a command; the CLI stays as a fallback.
 */
async function promptDesktop(p: Pending, origin: string) {
  if (process.env.OCW_NO_NOTIFY || prompting.has(p.id)) return
  prompting.add(p.id)
  try {
    const script = join(import.meta.dir, "..", "approve-dialog.py")
    const icon = join(import.meta.dir, "..", "..", "design", "icon.svg")
    const args = ["python3", "-I", script, "--code", p.code, "--name", p.name, "--origin", origin, "--expires", String(Math.max(5, Math.round((p.expiresAt - Date.now()) / 1000)))]
    if (p.model) args.push("--model", p.model)
    if (existsSync(icon)) args.push("--icon", icon)
    let code = 1
    try {
      const proc = Bun.spawn(args, { stdout: "ignore", stderr: "ignore", stdin: "ignore" })
      code = await proc.exited
    } catch {}
    const current = pending.get(p.id)
    const same = current !== undefined && current.code === p.code
    if (code === 0 && same) approvePending(p.id)
    else if (code === 3 && same) {
      pending.delete(p.id)
      rejected.set(p.id, { secretHash: p.secretHash, until: Date.now() + 10 * 60_000 })
      log("device denied at desktop prompt", { id: p.id, name: p.name })
    } else if (code !== 0 && code !== 2 && code !== 3) {
      // No usable desktop (headless session, missing GTK): fall back to a plain notification.
      void notifyDesktop("OpenCode Watch 配对请求", `${p.name}${p.model ? ` (${p.model})` : ""}\n配对码 ${p.code}\n在终端运行: opencode-watch approve ${p.code}`)
    }
  } finally {
    prompting.delete(p.id)
  }
}

function isRejected(id: string, secretHash: string) {
  const r = rejected.get(id)
  if (!r) return false
  if (r.until < Date.now()) {
    rejected.delete(id)
    return false
  }
  return safeEqualHex(r.secretHash, secretHash)
}

function prunePending() {
  const now = Date.now()
  for (const [id, p] of pending) if (p.expiresAt < now) pending.delete(id)
}

// ------------------------------------------------------------------ tailscale

async function run(cmd: string[], timeoutMs = 4000): Promise<{ ok: boolean; out: string; code: number; timedOut?: boolean }> {
  try {
    const proc = Bun.spawn(cmd, { stdout: "pipe", stderr: "ignore", stdin: "ignore" })
    let timedOut = false
    const timer = setTimeout(() => { timedOut = true; proc.kill() }, timeoutMs)
    const out = await new Response(proc.stdout).text()
    const code = await proc.exited
    clearTimeout(timer)
    return { ok: code === 0 && !timedOut, out, code, timedOut }
  } catch {
    return { ok: false, out: "", code: -1 }
  }
}

type TailscaleSelf = { ip4?: string; userID?: number; dnsName?: string; running: boolean; hostName?: string }
let tsSelf: TailscaleSelf = { running: false }

async function refreshTailscale() {
  const res = await run(["tailscale", "status", "--json", "--peers=false"])
  if (!res.ok) {
    tsSelf = { running: false }
    return
  }
  try {
    const st = JSON.parse(res.out)
    const ips: string[] = st.TailscaleIPs ?? st.Self?.TailscaleIPs ?? []
    tsSelf = {
      running: st.BackendState === "Running",
      ip4: ips.find((ip) => ip.includes(".")),
      userID: st.Self?.UserID,
      dnsName: (st.Self?.DNSName ?? "").replace(/\.$/, ""),
      hostName: st.Self?.HostName,
    }
  } catch {
    tsSelf = { running: false }
  }
}

/**
 * The watch's Tailscale starts afresh each time the app opens, and finds a direct path to this PC only lazily: until then
 * everything (a game stream too) goes through a DERP relay far away (2026-11-29: 180 MB of a stream via Los Angeles,
 * with the watch on the same home Wi-Fi). When an approved watch talks to us over Tailscale and its path is relayed, a
 * `tailscale ping` (until direct) is started in the background: the direct path is there seconds after the app opens.
 * At most once a minute per address; never blocks the request.
 */
const directNudged = new Map<string, number>()
function nudgeDirect(address: string) {
  const ip = address.replace(/^::ffff:/i, "")      // IPv4-mapped: the peer's Tailscale address is the plain IPv4 one
  if (!isTailnet(ip)) return
  const now = Date.now()
  if (now - (directNudged.get(ip) ?? 0) < 60_000) return
  directNudged.set(ip, now)
  void (async () => {
    const st = await run(["tailscale", "status", "--json"], 5000)
    let relayed = false
    try {
      const peers = Object.values((JSON.parse(st.out).Peer ?? {}) as Record<string, any>)
      const peer = peers.find((p) => Array.isArray(p.TailscaleIPs) && p.TailscaleIPs.includes(ip))
      relayed = !!peer && !peer.CurAddr
    } catch {}
    if (relayed) await run(["tailscale", "ping", "--until-direct", "-c", "20", "--timeout", "3s", ip], 70_000)
  })()
}

const whoisCache = new Map<string, { at: number; userID?: number; node?: string; tags?: string[] }>()
async function whois(ip: string) {
  const hit = whoisCache.get(ip)
  if (hit && Date.now() - hit.at < 60_000) return hit
  const res = await run(["tailscale", "whois", "--json", ip])
  let entry: { at: number; userID?: number; node?: string; tags?: string[] } = { at: Date.now() }
  if (res.ok) {
    try {
      const w = JSON.parse(res.out)
      entry = { at: Date.now(), userID: w.UserProfile?.ID, node: w.Node?.ComputedName ?? w.Node?.Name, tags: w.Node?.Tags }
    } catch {}
  }
  whoisCache.set(ip, entry)
  return entry
}

function isLoopback(ip: string) {
  return ip === "127.0.0.1" || ip === "::1" || ip === "::ffff:127.0.0.1"
}
function isTailnet(ip: string) {
  const v4 = ip.startsWith("::ffff:") ? ip.slice(7) : ip
  const m = v4.match(/^(\d+)\.(\d+)\.\d+\.\d+$/)
  if (m) return Number(m[1]) === 100 && Number(m[2]) >= 64 && Number(m[2]) <= 127
  return ip.toLowerCase().startsWith("fd7a:115c:a1e0:")
}

// ------------------------------------------------------------------- upstream

type Upstream = { port: number; password: string; mtime: number }
let upstream: Upstream | undefined
function getUpstream(): Upstream {
  const mtime = statSync(SERVICE_JSON).mtimeMs
  if (!upstream || upstream.mtime !== mtime) {
    const svc = JSON.parse(readFileSync(SERVICE_JSON, "utf8"))
    upstream = { port: Number(svc.port), password: String(svc.password ?? ""), mtime }
  }
  return upstream
}
function upstreamAuth(u: Upstream) {
  return "Basic " + Buffer.from(`opencode:${u.password}`).toString("base64")
}

const HOP_HEADERS = new Set([
  "connection",
  "keep-alive",
  "proxy-authenticate",
  "proxy-authorization",
  "te",
  "trailer",
  "transfer-encoding",
  "upgrade",
  "host",
  "authorization",
  "origin",
  "referer",
  "cookie",
  "content-length",
  "accept-encoding",
])

/**
 * How long a connection is kept for its next question, in seconds. The watch lets go of one after 90, so this ends only
 * those of a watch that went without a word (out of the network, or its app ended by Android). A limit switched off for
 * a long answer stays off for the connection, so it is switched on again with every answer: else such a connection is
 * kept for ever (61 of them after a day and a half, 2026-12-22).
 */
const IDLE_S = 120

async function proxyHttp(req: Request, url: URL, server: Server, deviceId: string): Promise<Response> {
  let u: Upstream
  try {
    u = getUpstream()
  } catch {
    return json({ error: "opencode_service_config_unreadable" }, 502)
  }
  const headers = new Headers()
  req.headers.forEach((value, key) => {
    if (!HOP_HEADERS.has(key.toLowerCase()) && !key.toLowerCase().startsWith("x-ocw-")) headers.set(key, value)
  })
  headers.set("authorization", upstreamAuth(u))
  const target = `http://127.0.0.1:${u.port}${url.pathname}${url.search}`
  const hasBody = !["GET", "HEAD"].includes(req.method)
  // Streams (SSE, long polls) must not be cut by the idle timer; it is back once the answer is through (done).
  server.timeout(req, 0)
  // Revoking the device aborts this request, including an event stream that would otherwise run on.
  const abort = new AbortController()
  let finished = false
  const done = () => {
    if (finished) return
    finished = true
    server.timeout(req, IDLE_S)
    untrack()
    req.signal.removeEventListener("abort", onClientAbort)
  }
  // What becomes of the PC's end when the watch lets go. The event stream is read on for a while (writing.ts).
  let leave = () => abort.abort()
  const onClientAbort = () => {
    leave()
    done()
  }
  req.signal.addEventListener("abort", onClientAbort)
  const untrack = trackLive(deviceId, () => abort.abort())
  try {
    const res = await fetch(target, {
      method: req.method,
      headers,
      body: hasBody ? await req.arrayBuffer() : undefined,
      redirect: "manual",
      signal: abort.signal,
      decompress: false,
    } as RequestInit)
    const out = new Headers()
    res.headers.forEach((value, key) => {
      const k = key.toLowerCase()
      if (k === "set-cookie" || k === "www-authenticate" || k === "connection" || k === "keep-alive") return
      out.set(key, value)
    })
    out.set("x-ocw-gateway", VERSION)
    // Message pages without the large files pasted into them (fetched separately when looked at).
    const listMatch = req.method === "GET" && res.ok ? url.pathname.match(MESSAGE_LIST) : null
    if (listMatch && (res.headers.get("content-type") ?? "").includes("json")) {
      const text = await res.text()
      done()
      let outText = text
      try {
        outText = JSON.stringify(slimMessages(JSON.parse(text), listMatch[1], req.headers.has("x-ocw-words")))
      } catch {}
      out.delete("content-encoding")
      out.delete("content-length")
      // Mostly text (answers, reasoning): compressed it is a fraction of the size over a relayed tailnet path.
      if (outText.length > 8192 && /\bgzip\b/.test(req.headers.get("accept-encoding") ?? "")) {
        out.set("content-encoding", "gzip")
        out.set("vary", "accept-encoding")
        return new Response(Bun.gzipSync(Buffer.from(outText)), { status: res.status, statusText: res.statusText, headers: out })
      }
      return new Response(outText, { status: res.status, statusText: res.statusText, headers: out })
    }
    // A terminal created through the gateway is the watch's own: only those are ever closed for idling.
    if (req.method === "POST" && url.pathname === "/api/pty" && res.ok) {
      const text = await res.text()
      done()
      try {
        const id = JSON.parse(text)?.data?.id
        if (typeof id === "string") touchPty(id, 0, { created: true, directory: url.searchParams.get("location[directory]") ?? undefined })
      } catch {}
      out.delete("content-encoding")
      return new Response(text, { status: res.status, statusText: res.statusText, headers: out })
    }
    if (!res.body) {
      done()
      return new Response(null, { status: res.status, statusText: res.statusText, headers: out })
    }
    // Released however the stream ends: completed, failed, or cancelled by the client.
    const events = url.pathname === "/api/event" && (res.headers.get("content-type") ?? "").includes("event-stream")
    const source = events ? slimEventStream(res.body) : res.body
    const reader = source.getReader()
    const words = events ? listening(reader, () => abort.abort()) : undefined
    if (words) leave = words.leave
    const body = new ReadableStream<Uint8Array>({
      async pull(c) {
        try {
          const { done: end, value } = await reader.read()
          if (end) {
            done()
            words?.over()
            c.close()
          } else c.enqueue(value)
        } catch (err) {
          done()
          // Nobody takes it any more: not the stream's end, when it is being read on.
          if (!req.signal.aborted) words?.over()
          c.error(err)
        }
      },
      cancel(reason) {
        done()
        return words ? words.leave() : reader.cancel(reason).catch(() => {})
      },
    })
    return new Response(body, { status: res.status, statusText: res.statusText, headers: out })
  } catch (err) {
    done()
    if (req.signal.aborted || abort.signal.aborted) return new Response(null, { status: 499 })
    return json({ error: "opencode_unreachable", detail: String(err) }, 502)
  }
}

// ------------------------------------------------------------------ terminals

// Terminals opened from a watch are easy to forget: the wearer lowers the wrist and the shell stays.
// The gateway sees every terminal the watch creates and every connection it makes, so it knows which
// terminals are the watch's own and when they were last touched, and can close the ones doing nothing.
//
// Only terminals the watch itself created are ever closed for being idle. A terminal that was opened
// elsewhere (the desktop) and merely looked at from the watch is never closed automatically: OpenCode
// does not tell us who else is attached to it, so its owner decides.
type PtySeen = { lastActive: number; attached: number; created: boolean; directory?: string }
const PTYS_PATH = join(STATE_DIR, "ptys.json")
const ptySeen = new Map<string, PtySeen>()
try {
  for (const [id, v] of Object.entries(JSON.parse(readFileSync(PTYS_PATH, "utf8")) as Record<string, any>)) {
    // Older files stored only a timestamp: those terminals are treated as not created by the watch.
    if (typeof v === "number") ptySeen.set(id, { lastActive: v, attached: 0, created: false })
    else if (v && typeof v.lastActive === "number") ptySeen.set(id, { lastActive: v.lastActive, attached: 0, created: v.created === true, directory: typeof v.directory === "string" ? v.directory : undefined })
  }
} catch {}
let ptysDirty = false
function touchPty(id: string, attach = 0, extra?: { created?: boolean; directory?: string }) {
  const p = ptySeen.get(id) ?? { lastActive: 0, attached: 0, created: false }
  p.lastActive = Date.now()
  p.attached = Math.max(0, p.attached + attach)
  if (extra?.created) p.created = true
  if (extra?.directory) p.directory = extra.directory
  ptySeen.set(id, p)
  ptysDirty = true
}
setInterval(() => {
  if (!ptysDirty) return
  ptysDirty = false
  writePrivate(PTYS_PATH, JSON.stringify(Object.fromEntries([...ptySeen].map(([id, p]) => [id, { lastActive: p.lastActive, created: p.created, directory: p.directory }]))))
}, 30_000).unref()

const SHELLS = /(^|\/)(ba|z|fi|da)?sh$/

/**
 * Whether something is running in the terminal: a shell with a child process, or any program that is
 * not a shell. Undefined when that cannot be established (pgrep missing, timed out, failed): callers
 * must then leave the terminal alone.
 */
async function ptyBusy(pty: any): Promise<boolean | undefined> {
  if (pty.status !== "running") return false
  const args: string[] = pty.args ?? []
  const plainShell = SHELLS.test(String(pty.command ?? "")) && !args.includes("-c") && !args.includes("-lc")
  if (!plainShell) return true
  if (!Number.isInteger(pty.pid) || pty.pid <= 1) return undefined
  const res = await run(["pgrep", "-P", String(pty.pid)], 2000)
  if (res.timedOut) return undefined
  if (res.code === 0) return res.out.trim().length > 0
  if (res.code === 1) return false // pgrep: no process matched
  return undefined
}

/**
 * Terminals of the default location and of the given directories. With `strict`, any listing that
 * fails makes the whole call fail, so a caller never mistakes an outage for "no terminals".
 */
async function listPtys(dirs: string[], strict = false): Promise<any[]> {
  const u = getUpstream()
  const seen = new Map<string, any>()
  for (const dir of [undefined, ...new Set(dirs)]) {
    try {
      const res = await fetch(`http://127.0.0.1:${u.port}/api/pty${dir ? `?location[directory]=${encodeURIComponent(dir)}` : ""}`, { headers: { authorization: upstreamAuth(u) }, signal: AbortSignal.timeout(5000) })
      if (!res.ok) throw new Error(`pty list HTTP ${res.status}`)
      const body: any = await res.json()
      if (!Array.isArray(body?.data)) throw new Error("pty list: unexpected reply")
      for (const p of body.data) if (!seen.has(p.id)) seen.set(p.id, { ...p, directory: body.location?.directory ?? dir })
    } catch (err) {
      if (strict) throw err
    }
  }
  return [...seen.values()]
}

/** Closes a terminal. Throws when OpenCode did not confirm it, and keeps tracking it so it is retried. */
async function deletePty(pty: any) {
  const u = getUpstream()
  const q = pty.directory ? `?location[directory]=${encodeURIComponent(pty.directory)}` : ""
  const res = await fetch(`http://127.0.0.1:${u.port}/api/pty/${encodeURIComponent(pty.id)}${q}`, { method: "DELETE", headers: { authorization: upstreamAuth(u) }, signal: AbortSignal.timeout(5000) })
  if (!res.ok && res.status !== 404) throw new Error(`pty delete HTTP ${res.status}`)
  ptySeen.delete(pty.id)
  ptysDirty = true
}

/**
 * When anyone last used the terminal: its shell's terminal device records every read and write, whichever
 * client caused it (the watch, the desktop, a script), which is how `w` tells a terminal's idle time.
 * Undefined when that cannot be read; the caller then leaves the terminal alone.
 */
function ptyLastUse(pty: any): number | undefined {
  if (!Number.isInteger(pty.pid) || pty.pid <= 1) return undefined
  try {
    const dev = readlinkSync(`/proc/${pty.pid}/fd/0`)
    if (!dev.startsWith("/dev/pts/")) return undefined
    const st = statSync(dev)
    return Math.max(st.atimeMs, st.mtimeMs)
  } catch {
    return undefined
  }
}

/**
 * Whether the shell is sitting at its own prompt: line editing (readline, zle) puts the terminal in
 * non-canonical mode and reads every key at once, so typing there always shows in the timestamps. In any
 * other state (a builtin `read`, hidden password entry, input waiting for a newline) typed text can sit
 * unread and unrecorded, so such a terminal is never taken as idle. Unknown counts as not at the prompt.
 */
async function atPrompt(pty: any): Promise<boolean> {
  if (!Number.isInteger(pty.pid) || pty.pid <= 1) return false
  let dev: string
  try {
    dev = readlinkSync(`/proc/${pty.pid}/fd/0`)
  } catch {
    return false
  }
  if (!/^\/dev\/pts\/\d+$/.test(dev)) return false
  const res = await run(["python3", "-I", "-c", "import os,sys,termios\nfd=os.open(sys.argv[1],os.O_RDONLY|os.O_NOCTTY|os.O_NONBLOCK)\ntry:\n a=termios.tcgetattr(fd)\n print(int(a[3]&termios.ICANON!=0), termios.tcgetattr(fd)[3])\nfinally:\n os.close(fd)", dev], 2000)
  return res.ok && res.out.trim().startsWith("0")
}

/** Terminals being closed right now: a connection to one of them is refused until it is gone. */
const reaping = new Set<string>()

/**
 * Closes the watch's terminals that have exited, and the ones the watch created that nobody has used for
 * the configured time. "Used" is measured on the terminal itself, so a desktop that types into a shell the
 * watch opened keeps it alive. A terminal open but untouched by everyone for that long is closed: that is
 * the point of the setting (`terminalIdleMinutes`, 0 turns it off).
 */
async function reapPtys() {
  if (ptySeen.size === 0) return
  let ptys: any[]
  try {
    ptys = await listPtys([...ptySeen.values()].map((p) => p.directory).filter((d): d is string => !!d), true)
  } catch {
    return // OpenCode unreachable: change nothing, try again next round
  }
  const live = new Set(ptys.map((p) => p.id))
  for (const id of [...ptySeen.keys()]) if (!live.has(id) && Date.now() - ptySeen.get(id)!.lastActive > 60_000) { ptySeen.delete(id); ptysDirty = true }
  const limit = config.terminalIdleMinutes * 60_000
  for (const p of ptys) {
    const s = ptySeen.get(p.id)
    if (!s) continue
    // Idle = no input or output from anyone for the whole period: the watch's own traffic as the gateway
    // sees it, and the terminal device's timestamps for everyone else. Linux refreshes those at most every
    // 8 seconds while a terminal is in use, far finer than a limit counted in minutes. A watch that is
    // connected but idle is no exception: that is a forgotten terminal too.
    const idle = () => {
      const used = ptyLastUse(p)
      return used !== undefined && Date.now() - Math.max(s.lastActive, used) > limit
    }
    try {
      if (p.status !== "running") {
        if (s.attached > 0) continue // the watch is showing "exited"; it goes when the wearer leaves
        await deletePty(p)
        log("terminal removed (exited)", { id: p.id, title: p.title })
        continue
      }
      if (limit <= 0 || Date.now() - s.lastActive <= limit || !idle()) continue
      if ((await ptyBusy(p)) !== false) continue
      if (!(await atPrompt(p))) continue
      // Decide again with nothing awaited in between, and hold off new connections while it closes.
      if (Date.now() - s.lastActive <= limit || !idle()) continue
      reaping.add(p.id)
      try {
        await deletePty(p)
      } finally {
        reaping.delete(p.id)
      }
      log("terminal closed (idle)", { id: p.id, title: p.title, idleMinutes: Math.round((Date.now() - s.lastActive) / 60_000) })
    } catch (err) {
      log("terminal cleanup failed; will retry", { id: p.id, error: String(err) })
    }
  }
}

// ------------------------------------------------------------- live connections

// Every long-lived connection (event streams, terminals) belongs to a device, so revoking the device
// can cut them at once instead of leaving them authorised until they happen to close.
const liveByDevice = new Map<string, Set<() => void>>()
function trackLive(deviceId: string, close: () => void): () => void {
  let set = liveByDevice.get(deviceId)
  if (!set) liveByDevice.set(deviceId, (set = new Set()))
  set.add(close)
  return () => {
    set!.delete(close)
    if (set!.size === 0 && liveByDevice.get(deviceId) === set) liveByDevice.delete(deviceId)
  }
}
function closeDeviceConnections(deviceId: string) {
  dropHands(deviceId) // a mouse button it held on a window is let go of
  const set = liveByDevice.get(deviceId)
  liveByDevice.delete(deviceId)
  for (const close of set ?? []) {
    try {
      close()
    } catch {}
  }
  return set?.size ?? 0
}

// ------------------------------------------------------------------ websocket

const WS_QUEUE_MAX_BYTES = 1024 * 1024
/** Data allowed to pile up in either direction before a connection is judged stuck and closed. */
const WS_BUFFER_MAX_BYTES = 8 * 1024 * 1024
const WS_CONNECT_TIMEOUT_MS = 15_000

type ProxyData = {
  kind?: undefined
  target: string
  auth: string
  device: string
  up?: WebSocket
  queue: (string | Uint8Array)[]
  queued: number
  closed?: boolean
  pty?: string
  ptyDir?: string
  lastTouch?: number
  untrack?: () => void
  connectTimer?: ReturnType<typeof setTimeout>
}

type WsData = ProxyData | LiveData

function closeBoth(ws: ServerWebSocket<ProxyData>, code: number, reason: string) {
  const data = ws.data
  if (data.closed) return
  data.closed = true
  if (data.connectTimer) clearTimeout(data.connectTimer)
  data.queue.length = 0
  data.queued = 0
  try {
    ws.close(code, reason)
  } catch {}
  try {
    data.up?.close()
  } catch {}
}

const proxySocket = {
  open(ws: ServerWebSocket<ProxyData>) {
    const data = ws.data
    if (data.pty) touchPty(data.pty, +1, { directory: data.ptyDir })
    data.untrack = trackLive(data.device, () => closeBoth(ws, 4401, "device revoked"))
    const up = new WebSocket(data.target, { headers: { authorization: data.auth } } as any)
    up.binaryType = "arraybuffer"
    data.up = up
    // An upstream that never answers must not hold the client (and its queued input) forever.
    data.connectTimer = setTimeout(() => closeBoth(ws, 1011, "upstream connect timeout"), WS_CONNECT_TIMEOUT_MS)
    up.onopen = () => {
      if (data.connectTimer) clearTimeout(data.connectTimer)
      if (data.closed) return
      for (const m of data.queue) up.send(m as any)
      data.queue.length = 0
      data.queued = 0
    }
    up.onmessage = (ev) => {
      if (data.closed) return
      // A watch that stopped reading (wrist down, link gone) must not make output pile up here.
      if (ws.send(ev.data as any) === 0 || ws.getBufferedAmount() > WS_BUFFER_MAX_BYTES) closeBoth(ws, 1013, "client not reading")
    }
    up.onclose = (ev) => {
      if (!data.closed) closeBoth(ws, ev.code >= 1000 && ev.code < 5000 && ev.code !== 1005 && ev.code !== 1006 ? ev.code : 1011, ev.reason)
    }
    up.onerror = () => {
      if (!data.closed) closeBoth(ws, 1011, "upstream error")
    }
  },
  message(ws: ServerWebSocket<ProxyData>, message: string | Buffer) {
    const data = ws.data
    if (data.closed) return
    // What the wearer types counts as activity (at most one note per 10 s).
    if (data.pty && Date.now() - (data.lastTouch ?? 0) > 10_000) { data.lastTouch = Date.now(); touchPty(data.pty) }
    const payload = typeof message === "string" ? message : new Uint8Array(message)
    if (data.up && data.up.readyState === WebSocket.OPEN) {
      if (data.up.bufferedAmount > WS_BUFFER_MAX_BYTES) {
        closeBoth(ws, 1013, "upstream not reading")
        return
      }
      data.up.send(payload as any)
      return
    }
    // Still connecting upstream: hold a bounded amount, then give up rather than buffer without limit.
    const size = typeof payload === "string" ? Buffer.byteLength(payload) : payload.byteLength
    if (data.queued + size > WS_QUEUE_MAX_BYTES) {
      closeBoth(ws, 1013, "upstream not ready")
      return
    }
    data.queue.push(payload)
    data.queued += size
  },
  close(ws: ServerWebSocket<ProxyData>) {
    const data = ws.data
    if (data.pty) touchPty(data.pty, -1)
    data.untrack?.()
    if (data.connectTimer) clearTimeout(data.connectTimer)
    data.closed = true
    data.queue.length = 0
    try {
      data.up?.close()
    } catch {}
  },
}

/** One socket handler for both kinds: OpenCode's sockets relayed, and live windows. */
const websocket = {
  idleTimeout: 0,
  maxPayloadLength: 16 * 1024 * 1024,
  // A live window sends far more than it receives; Bun keeps what the link has not taken yet (see live.ts).
  backpressureLimit: 8 * 1024 * 1024,
  open(ws: ServerWebSocket<WsData>) {
    if (ws.data.kind === "live") {
      const live = ws as ServerWebSocket<LiveData>
      live.data.untrack = trackLive(live.data.device, () => live.data.live?.end(4401, "device revoked"))
      return liveSocket.open(live)
    }
    proxySocket.open(ws as ServerWebSocket<ProxyData>)
  },
  message(ws: ServerWebSocket<WsData>, message: string | Buffer) {
    if (ws.data.kind === "live") return liveSocket.message(ws as ServerWebSocket<LiveData>, message)
    proxySocket.message(ws as ServerWebSocket<ProxyData>, message)
  },
  close(ws: ServerWebSocket<WsData>) {
    if (ws.data.kind === "live") return liveSocket.close(ws as ServerWebSocket<LiveData>)
    proxySocket.close(ws as ServerWebSocket<ProxyData>)
  },
}

// -------------------------------------------------------------------- helpers

function json(body: unknown, status = 200, extra?: Record<string, string>) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...extra },
  })
}

async function readJson(req: Request): Promise<any> {
  try {
    return await req.json()
  } catch {
    return undefined
  }
}

function bearer(req: Request): { id: string; secret: string } | undefined {
  const h = req.headers.get("authorization") ?? ""
  const m = h.match(/^Bearer\s+([A-Za-z0-9_-]{8,64})\.([A-Za-z0-9_-]{20,128})$/)
  return m ? { id: m[1], secret: m[2] } : undefined
}

function authorizedDevice(req: Request, address: string): Device | undefined {
  const b = bearer(req)
  if (!b) return undefined
  const dev = devices[b.id]
  if (!dev) return undefined
  if (!safeEqualHex(sha256hex(b.secret), dev.secretHash)) return undefined
  const now = Date.now()
  if (!dev.lastSeen || now - dev.lastSeen > 30_000 || dev.lastAddress !== address) {
    dev.lastSeen = now
    dev.lastAddress = address
    lastSeenDirty = true
  }
  return dev
}

async function notifyDesktop(title: string, body: string) {
  if (process.env.OCW_NO_NOTIFY) return
  await run(["notify-send", "-a", "OpenCode Watch", "-u", "critical", title, body], 3000)
}

async function gpuSummary() {
  const res = await run(
    ["nvidia-smi", "--query-gpu=name,utilization.gpu,memory.used,memory.total,temperature.gpu", "--format=csv,noheader,nounits"],
    2500,
  )
  if (!res.ok) return []
  return res.out
    .trim()
    .split("\n")
    .filter(Boolean)
    .map((line) => {
      const [name, util, used, total, temp] = line.split(",").map((s) => s.trim())
      return { name, util: Number(util), memUsedMiB: Number(used), memTotalMiB: Number(total), tempC: Number(temp) }
    })
}

const IMAGE_TYPES: Record<string, string> = {
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".webp": "image/webp",
  ".gif": "image/gif",
  ".bmp": "image/bmp",
  ".svg": "image/svg+xml",
}

// Returns a JPEG no larger than `size` px on its long edge. The watch decodes
// a 480 px image far faster than a full screenshot and it travels in one or two
// packets over a relayed tailnet path. A GIF or animated WebP comes back as an
// animated WebP (thumb.ts), or as this still when that cannot be made.
async function thumbnail(source: { path?: string; bytes?: Uint8Array }, size: number): Promise<Response> {
  const headers = { "cache-control": "private, max-age=3600" }
  const animated = await animatedThumbnail(source, size)
  if (animated) return new Response(animated, { headers: { ...headers, "content-type": "image/webp" } })
  const arg = source.path ? `${source.path}[0]` : "-"
  const out = await convert(
    ["convert", arg, "-auto-orient", "-background", "#101014", "-flatten", "-resize", `${size}x${size}>`, "-quality", "82", "jpeg:-"],
    source.path ? undefined : source.bytes,
  )
  if (!out) return json({ error: "thumbnail_failed" }, 422)
  return new Response(out, { headers: { ...headers, "content-type": "image/jpeg" } })
}

/** Whether a file starts like a picture (PNG, JPEG, GIF, WebP, BMP). */
function looksLikeImage(file: string): boolean {
  let fd: number | undefined
  try {
    fd = openSync(file, "r")
    const b = Buffer.alloc(12)
    const n = readSync(fd, b, 0, 12, 0)
    if (n < 4) return false
    return (b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47) || (b[0] === 0xff && b[1] === 0xd8) ||
      b.subarray(0, 4).toString("latin1") === "GIF8" || (b.subarray(0, 4).toString("latin1") === "RIFF" && b.subarray(8, 12).toString("latin1") === "WEBP") ||
      (b[0] === 0x42 && b[1] === 0x4d)
  } catch {
    return false
  } finally {
    if (fd !== undefined) closeSync(fd)
  }
}

// ---------------------------------------------------------------- attachments

// Files pasted into a message travel inside it as base64: a screenshot is ~150 KB, a PDF can be 15 MB.
// The watch must not download those with every page of the transcript, so the gateway replaces large ones
// with a reference and hands them out on request, shrunk for a picture or saved as a file for a document.
const INLINE_KEEP = 24 * 1024 // base64 characters left in place (small previews)
const MESSAGE_LIST = /^\/api\/session\/(ses_[A-Za-z0-9]+)\/message(?:\/(msg_[A-Za-z0-9]+))?$/
const ATTACH_DIR = join(process.env.XDG_CACHE_HOME || join(HOME, ".cache"), "opencode-watch", "attachments")

/** Tool result files: each gets a reference (so it can be opened as a file); large ones lose their bytes. */
function slimToolContent(items: any[], sessionId: string, messageId: string, callId: unknown, part?: number) {
  items.forEach((c: any, item: number) => {
    if (c?.type !== "file" || typeof c.uri !== "string" || !c.uri.startsWith("data:")) return
    c.ocw = typeof callId === "string" && callId ? { session: sessionId, message: messageId, call: callId, item } : { session: sessionId, message: messageId, part, item }
    c.size = Math.floor(((c.uri.length - c.uri.indexOf(",") - 1) * 3) / 4)
    if (c.uri.length > INLINE_KEEP) c.uri = ""
  })
}

/**
 * The live event stream gets the same treatment: a tool that just produced a screenshot or a document
 * sends a reference to the watch, not megabytes of base64. Lines are passed on as soon as they are whole.
 */
function slimEventStream(body: ReadableStream<Uint8Array>): ReadableStream<Uint8Array> {
  const decoder = new TextDecoder()
  const encoder = new TextEncoder()
  let carry = ""
  const slimLine = (line: string) => {
    hear(line)
    // Only tool results with an embedded file are touched (cheap test first); small ones still get a reference.
    if (!line.startsWith("data:") || !line.includes("session.tool.") || !line.includes('"uri":"data:')) return line
    try {
      const ev = JSON.parse(line.slice(line[5] === " " ? 6 : 5))
      const d = ev?.data
      if (typeof ev?.type === "string" && ev.type.startsWith("session.tool.") && Array.isArray(d?.content)) {
        slimToolContent(d.content, String(d.sessionID ?? ""), String(d.assistantMessageID ?? ""), d.id)
        return "data: " + JSON.stringify(ev)
      }
    } catch {}
    return line
  }
  return body.pipeThrough(new TransformStream<Uint8Array, Uint8Array>({
    transform(chunk, controller) {
      carry += decoder.decode(chunk, { stream: true })
      const cut = carry.lastIndexOf("\n")
      if (cut < 0) return
      const whole = carry.slice(0, cut + 1)
      carry = carry.slice(cut + 1)
      controller.enqueue(encoder.encode(whole.split("\n").map(slimLine).join("\n")))
    },
    flush(controller) {
      carry += decoder.decode()
      if (carry) controller.enqueue(encoder.encode(slimLine(carry)))
    },
  }))
}

/** [words]: with those of a paragraph still being written, for a watch app that knows them (1.6.19): an older one adds them twice. */
function slimMessages(body: any, sessionId: string, words: boolean) {
  const list = Array.isArray(body?.data) ? body.data : body?.data && typeof body.data === "object" ? [body.data] : []
  if (words) addWords(list)
  for (const msg of list) {
    // Tool results (a page rendered as a picture, a screenshot) carry files as data: URIs the same way.
    if (msg?.type === "assistant" && Array.isArray(msg.content)) {
      msg.content.forEach((p: any, part: number) => {
        // The agent's own file in its answer carries its bytes as a data: URI and nothing else: without a
        // reference the watch could neither open it nor quote it into a question (Codex on #1).
        if (p?.type === "file" && typeof p.uri === "string" && p.uri.startsWith("data:")) {
          p.ocw = { session: sessionId, message: msg.id, part }
          p.size = Math.floor(((p.uri.length - p.uri.indexOf(",") - 1) * 3) / 4)
          if (p.uri.length > INLINE_KEEP) p.uri = ""
          return
        }
        const items = p?.type === "tool" ? p.state?.content : undefined
        if (!Array.isArray(items)) return
        slimToolContent(items, sessionId, msg.id, p.id, part)
      })
      continue
    }
    if (!msg || msg.type !== "user" || !Array.isArray(msg.files)) continue
    msg.files.forEach((f: any, index: number) => {
      if (!f || typeof f.data !== "string") return
      // Every embedded file gets a reference (to open it as a file); only large ones lose their bytes here.
      f.ocw = { session: sessionId, message: msg.id, index }
      f.size = Math.floor((f.data.length * 3) / 4)
      if (f.data.length > INLINE_KEEP) delete f.data
    })
  }
  return body
}

const EXT_BY_MIME: Record<string, string> = {
  "application/pdf": ".pdf", "image/png": ".png", "image/jpeg": ".jpg", "image/gif": ".gif", "image/webp": ".webp",
  "text/plain": ".txt", "text/markdown": ".md", "text/csv": ".csv", "application/json": ".json",
  "application/vnd.openxmlformats-officedocument.wordprocessingml.document": ".docx",
  "application/vnd.openxmlformats-officedocument.presentationml.presentation": ".pptx",
  "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet": ".xlsx",
  // Recordings: a saved copy must keep an extension ffprobe and the watch can go by (media.ts).
  "video/mp4": ".mp4", "video/quicktime": ".mov", "video/webm": ".webm", "video/x-matroska": ".mkv",
  "audio/mpeg": ".mp3", "audio/mp4": ".m4a", "audio/aac": ".aac", "audio/wav": ".wav", "audio/x-wav": ".wav",
  "audio/ogg": ".ogg", "audio/opus": ".opus", "audio/flac": ".flac", "audio/webm": ".weba",
}

/** Saved attachments and marks are a cache: files not opened for a week are removed (checked at most hourly). */
const prunedAt = new Map<string, number>()
function pruneAttachments() {
  pruneDir(ATTACH_DIR)
}
function pruneDir(dirPath: string) {
  if (Date.now() - (prunedAt.get(dirPath) ?? 0) < 3_600_000) return
  prunedAt.set(dirPath, Date.now())
  try {
    for (const name of readdirSync(dirPath)) {
      const p = join(dirPath, name)
      const st = statSync(p)
      if (st.isFile() && Date.now() - Math.max(st.atimeMs, st.mtimeMs) > 7 * 86_400_000) unlinkSync(p)
    }
  } catch {}
}

/** A file part as an attachment: its bytes out of the data: URI, or the file on this machine it names. */
function fileOfUri(c: any) {
  const m = c.uri.match(/^data:([^;,]*)(;base64)?,/)
  if (m) return { name: c.name, mime: c.mime || m[1], data: m[2] ? c.uri.slice(m[0].length) : Buffer.from(decodeURIComponent(c.uri.slice(m[0].length))).toString("base64") }
  return c.uri.startsWith("file://") ? { name: c.name, mime: c.mime, source: { type: "uri", uri: c.uri } } : undefined
}

async function attachment(url: URL): Promise<Response> {
  const session = url.searchParams.get("session") ?? ""
  const message = url.searchParams.get("message") ?? ""
  const index = Number(url.searchParams.get("index") ?? "-1")
  const part = Number(url.searchParams.get("part") ?? "-1")
  const item = Number(url.searchParams.get("item") ?? "-1")
  const call = url.searchParams.get("call") ?? ""
  // part without item: the agent's own file part, which is the file itself rather than a tool's result.
  const own = !call && !url.searchParams.has("item") && url.searchParams.has("part")
  const tool = !own && (url.searchParams.has("part") || url.searchParams.has("call"))
  if (!/^ses_[A-Za-z0-9]+$/.test(session) || !/^msg_[A-Za-z0-9]+$/.test(message)) return json({ error: "invalid_request" }, 400)
  if (call && !/^[A-Za-z0-9_.:-]{1,128}$/.test(call)) return json({ error: "invalid_request" }, 400)
  if (own ? !(Number.isInteger(part) && part >= 0)
    : tool ? !((call || (Number.isInteger(part) && part >= 0)) && Number.isInteger(item) && item >= 0)
      : !(Number.isInteger(index) && index >= 0)) return json({ error: "invalid_request" }, 400)
  const u = getUpstream()
  const res = await fetch(`http://127.0.0.1:${u.port}/api/session/${session}/message/${message}`, { headers: { authorization: upstreamAuth(u) }, signal: AbortSignal.timeout(20_000) })
  if (!res.ok) return json({ error: "not_found" }, res.status === 404 ? 404 : 502)
  const msg: any = ((await res.json()) as any)?.data
  let f: any
  if (own) {
    const c = msg?.content?.[part]
    if (c?.type === "file" && typeof c.uri === "string") f = fileOfUri(c)
  } else if (tool) {
    // A tool result's file: the same fields as a pasted one, with the bytes in a data: URI.
    const owner = call && Array.isArray(msg?.content) ? msg.content.find((p: any) => p?.type === "tool" && p.id === call) : msg?.content?.[part]
    const c = owner?.state?.content?.[item]
    if (c?.type === "file" && typeof c.uri === "string") f = fileOfUri(c)
  } else f = Array.isArray(msg?.files) ? msg.files[index] : undefined
  if (!f) return json({ error: "not_found" }, 404)
  const mime = String(f.mime ?? "application/octet-stream")
  const sourcePath = f.source?.type === "uri" && typeof f.source.uri === "string" && f.source.uri.startsWith("file://") ? filePathOfUrl(f.source.uri) : undefined
  const bytes = typeof f.data === "string" && f.data.length > 0 ? new Uint8Array(Buffer.from(f.data, "base64")) : undefined
  const size = Number(url.searchParams.get("size") ?? "0")
  if (size > 0 && mime.startsWith("image/")) {
    const px = Math.min(1600, Math.max(64, size))
    // The bytes kept in the message are what was sent; the original file may have changed or gone since.
    if (bytes) return thumbnail({ bytes }, px)
    if (sourcePath && existsSync(sourcePath)) return thumbnail({ path: sourcePath }, px)
    return json({ error: "not_found" }, 404)
  }
  if (url.searchParams.get("save") === "1") {
    // A document is opened by path on the watch (pages rendered by the workbench), so give it one.
    if (!bytes) {
      if (sourcePath && existsSync(sourcePath)) return json({ path: sourcePath, name: f.name, mime })
      return json({ error: "not_found" }, 404)
    }
    // The exact original name is part of the identity: equal bytes under different names (which may sanitize
    // to the same file name) are different attachments, each with its own saved copy.
    const digest = createHash("sha256").update(bytes).update("\0").update(String(f.name ?? "")).digest("hex").slice(0, 24)
    const base = String(f.name ?? "").replace(/[^\p{L}\p{N}._-]+/gu, "_").replace(/^\.+/, "").slice(0, 60)
    const ext = extname(base) || EXT_BY_MIME[mime] || ""
    mkdirSync(ATTACH_DIR, { recursive: true, mode: 0o700 })
    const file = join(ATTACH_DIR, `${digest}-${(base || "attachment").replace(/\.[^.]*$/, "")}${ext}`)
    if (!existsSync(file)) writePrivate(file, bytes)
    pruneAttachments()
    return json({ path: file, name: f.name, mime })
  }
  if (!bytes) return json({ error: "not_found" }, 404)
  return new Response(bytes, { headers: { "content-type": mime, "cache-control": "private, max-age=3600" } })
}

const EXPLAINER_MAX_BYTES = 4 * 1024 * 1024

/**
 * The file a file:// URL names, by the watch's rules: query, fragment and a ":line" suffix come off while still
 * encoded, then %XX is decoded (a "%23" or "%3A" in the name stays in the name). Undefined if it is not decodable.
 */
function filePathOfUrl(u: string): string | undefined {
  const raw = u.slice("file://".length).split("?")[0].split("#")[0].replace(/:\d+(:\d+)?$/, "")
  try {
    return decodeURIComponent(raw)
  } catch {
    return undefined
  }
}

/** A file's identity by content: changes whenever its bytes do (a timestamp-preserving copy included). */
function contentVersion(bytes: Uint8Array): string {
  return createHash("sha256").update(bytes).digest("hex").slice(0, 20)
}

// Digests already computed, keyed by what any write to the file changes (ctime cannot be preserved by a copy or
// touch; inode, size and mtime catch replacement), so reopening an explainer hashes nothing that did not change.
const digestCache = new Map<string, string>()
const EXPLAINER_HASH_BUDGET = 128 * 1024 * 1024 // bytes hashed for one explainer at most; frames beyond go unversioned

/** A frame's content version, read and hashed off the event loop's critical path; "" when over the budget. */
async function frameVersion(file: string, budget: { left: number }): Promise<string> {
  const st = await stat(file)
  if (!st.isFile() || st.size > config.thumbMaxBytes) return "unsupported"
  const key = `${file}\0${st.ino}-${st.size}-${st.mtimeMs}-${st.ctimeMs}`
  const known = digestCache.get(key)
  if (known) return known
  if (st.size > budget.left) return "" // served as it is now, without a version check
  budget.left -= st.size
  const v = contentVersion(new Uint8Array(await Bun.file(file).arrayBuffer()))
  digestCache.set(key, v)
  if (digestCache.size > 512) digestCache.delete(digestCache.keys().next().value!)
  return v
}

async function explainer(file: string): Promise<Response> {
  if (!file.startsWith("/") || !file.toLowerCase().endsWith(".explainer.json")) return json({ error: "unsupported" }, 400)
  let st
  try {
    st = statSync(file)
  } catch {
    return json({ error: "not_found" }, 404)
  }
  if (!st.isFile() || st.size > EXPLAINER_MAX_BYTES) return json({ error: "unsupported" }, 400)
  let manifest: any
  let raw: Buffer
  try {
    raw = readFileSync(file)
    manifest = JSON.parse(raw.toString("utf8"))
  } catch {
    return json({ error: "invalid" }, 422)
  }
  if (!manifest || typeof manifest !== "object") return json({ error: "invalid" }, 422)
  const dir = dirname(file)
  const frames: Record<string, string> = {}
  const steps = [
    ...(Array.isArray(manifest.steps) ? manifest.steps : []),
    ...(Array.isArray(manifest.variants) ? manifest.variants.flatMap((v: any) => (Array.isArray(v?.steps) ? v.steps : [])) : []),
  ]
  const wanted = [...new Set(steps.map((s: any) => (typeof s?.frame === "string" ? s.frame : "")).filter(Boolean).map((f: string) => (isAbsolute(f) ? f : resolve(dir, f))))].slice(0, 400) as string[]
  // Bounded: at most 400 frames, a byte budget for hashing, and four files read at a time.
  const budget = { left: EXPLAINER_HASH_BUDGET }
  let next = 0
  await Promise.all(Array.from({ length: Math.min(4, wanted.length) }, async () => {
    while (next < wanted.length) {
      const abs = wanted[next++]
      frames[abs] = await frameVersion(abs, budget).catch(() => "missing")
    }
  }))
  // Only what the watch draws: the page's own HTML stays on the PC.
  const { html: _html, ...rest } = manifest
  return json({ path: file, version: contentVersion(raw), manifest: rest, frames })
}

// --------------------------------------------------------------------- routes

async function handle(req: Request, server: Server): Promise<Response | undefined> {
  const url = new URL(req.url)
  const address = server.requestIP(req)?.address ?? ""
  const local = isLoopback(address)
  const path = url.pathname

  if (!local && !isTailnet(address)) return json({ error: "forbidden_network" }, 403)

  // Unauthenticated discovery: lets the watch find which tailnet machine runs a gateway.
  if (path === "/watch/hello" && req.method === "GET") {
    return json({ app: "opencode-watch-gateway", version: VERSION, host: hostname() })
  }

  // Local administration (CLI on this machine).
  if (path.startsWith("/admin/")) {
    if (!local) return json({ error: "forbidden" }, 403)
    const key = req.headers.get("x-ocw-admin") ?? ""
    if (key.length !== adminKey.length || !timingSafeEqual(Buffer.from(key), Buffer.from(adminKey))) return json({ error: "forbidden" }, 403)
    return admin(req, path)
  }

  // Same-user check for tailnet peers.
  if (!local && config.requireSameUser) {
    const who = await whois(address)
    if (who.userID === undefined || tsSelf.userID === undefined || who.userID !== tsSelf.userID) {
      return json({ error: "forbidden_tailnet_user" }, 403)
    }
  }

  // Pairing.
  if (path === "/watch/pair" && req.method === "POST") {
    const body = await readJson(req)
    const id = String(body?.deviceId ?? "")
    const secretHash = String(body?.secretHash ?? "").toLowerCase()
    const name = String(body?.name ?? "Watch").slice(0, 48)
    const model = body?.model ? String(body.model).slice(0, 48) : undefined
    if (!/^[A-Za-z0-9_-]{8,64}$/.test(id) || !/^[0-9a-f]{64}$/.test(secretHash)) return json({ error: "invalid_request" }, 400)
    const existing = devices[id]
    if (existing && safeEqualHex(existing.secretHash, secretHash)) return json({ state: "approved" })
    if (isRejected(id, secretHash)) {
      // The wearer may ask again, but not in a tight loop that would keep popping the prompt.
      const r = rejected.get(id)!
      if (body?.retry === true && Date.now() > r.until - 10 * 60_000 + 20_000) rejected.delete(id)
      else return json({ state: "rejected" })
    }
    prunePending()
    const again = pending.get(id)
    if (again && safeEqualHex(again.secretHash, secretHash)) {
      return json({ state: "pending", code: again.code, expiresIn: Math.max(0, Math.round((again.expiresAt - Date.now()) / 1000)) })
    }
    if (pending.size >= 8) return json({ error: "too_many_pending" }, 429)
    const code = String(randomInt(0, 1_000_000)).padStart(6, "0")
    const now = Date.now()
    pending.set(id, { id, name, model, secretHash, code, createdAt: now, expiresAt: now + config.pairingTtlSeconds * 1000, address })
    log("pairing requested", { id, name, model, address, code })
    const node = local ? "" : (await whois(address)).node ?? ""
    const origin = local ? "本机回环（模拟器或本机测试）" : `${node ? node.replace(/\..*$/, "") + " · " : ""}${address}（Tailscale）`
    // Loopback requests come from this machine itself (an emulator or a local test): no window for
    // those, they are approved with `opencode-watch approve`. The window is for real devices.
    if (!local) void promptDesktop(pending.get(id)!, origin)
    return json({ state: "pending", code, expiresIn: config.pairingTtlSeconds })
  }
  if (path === "/watch/pair" && req.method === "GET") {
    const b = bearer(req)
    if (!b) return json({ state: "unknown" })
    const dev = devices[b.id]
    if (dev && safeEqualHex(sha256hex(b.secret), dev.secretHash)) return json({ state: "approved" })
    if (isRejected(b.id, sha256hex(b.secret))) return json({ state: "rejected" })
    prunePending()
    const p = pending.get(b.id)
    if (p && safeEqualHex(sha256hex(b.secret), p.secretHash)) {
      return json({ state: "pending", code: p.code, expiresIn: Math.max(0, Math.round((p.expiresAt - Date.now()) / 1000)) })
    }
    return json({ state: "unknown" })
  }

  // Everything below needs an approved device.
  const device = authorizedDevice(req, address)
  if (!device) return json({ error: "unauthorized" }, 401)
  if (!local) nudgeDirect(address)

  if (path === "/watch/status" && req.method === "GET") {
    let opencode: unknown = null
    try {
      const u = getUpstream()
      const res = await fetch(`http://127.0.0.1:${u.port}/api/info`, { headers: { authorization: upstreamAuth(u) }, signal: AbortSignal.timeout(3000) })
      if (res.ok) {
        const info: any = await res.json()
        opencode = { version: info.version, pid: info.pid }
      }
    } catch {}
    return json({
      gateway: VERSION,
      host: hostname(),
      device: { id: device.id, name: device.name },
      opencode,
      system: {
        load: loadavg(),
        cpus: cpus().length,
        memTotal: totalmem(),
        memFree: freemem(),
        uptime: uptime(),
        gpus: await gpuSummary(),
      },
      tailscale: { running: tsSelf.running, ip4: tsSelf.ip4, dnsName: tsSelf.dnsName },
      time: Date.now(),
    })
  }

  // Every terminal on this machine's OpenCode, with what the watch needs to decide what to keep:
  // is something running in it, is anyone connected, how long since it was last touched.
  if (path === "/watch/ptys" && req.method === "GET") {
    const dirs = url.searchParams.getAll("dir").filter((d) => d.startsWith("/")).slice(0, 12)
    const ptys = await listPtys(dirs)
    const now = Date.now()
    const out = []
    for (const p of ptys) {
      const s = ptySeen.get(p.id)
      // Exited terminals hold nothing worth keeping: drop the ones the watch used right away.
      if (p.status !== "running" && s && s.attached === 0) {
        try {
          await deletePty(p)
          continue
        } catch {}
      }
      const busy = await ptyBusy(p)
      out.push({ ...p, busy: busy !== false, attached: s?.attached ?? 0, fromWatch: !!s, createdByWatch: !!s?.created, idleSeconds: s ? Math.round((now - s.lastActive) / 1000) : null })
    }
    return json({ data: out, idleMinutes: config.terminalIdleMinutes })
  }
  if (path.startsWith("/watch/ptys/") && req.method === "DELETE") {
    const id = path.slice("/watch/ptys/".length)
    const pty = (await listPtys(url.searchParams.getAll("dir"))).find((p) => p.id === id)
    if (!pty) return json({ error: "not_found" }, 404)
    try {
      await deletePty(pty)
    } catch (err) {
      return json({ error: "close_failed", detail: String(err) }, 502)
    }
    log("terminal closed from watch", { id, title: pty.title })
    return json({ closed: id })
  }

  // Memory chip (read-only). The TUI reads these two local files directly; a remote
  // client cannot, so the gateway relays the same facts: pinned model and health.
  if (path === "/watch/memory" && req.method === "GET") {
    const config = process.env.XDG_CONFIG_HOME || join(HOME, ".config")
    const state = process.env.XDG_STATE_HOME || join(HOME, ".local/state")
    let model = ""
    let status = "未知"
    let healthy = false
    try {
      const controls = JSON.parse(readFileSync(join(config, "opencode/memory/controls.json"), "utf8"))
      if (typeof controls.model === "string") model = controls.model
    } catch {}
    try {
      const sel = JSON.parse(readFileSync(join(state, "engineering-memory/model-selection.json"), "utf8"))
      const fresh = typeof sel.expiresAtUnixMs !== "number" || sel.expiresAtUnixMs > Date.now() - 120_000
      const h = sel.health?.state
      healthy = fresh && h === "ok" && sel.availability === "AVAILABLE"
      status = !fresh
        ? "状态已过期"
        : h === "ok"
          ? sel.availability === "AVAILABLE" ? "正常" : String(sel.availability ?? "不可用")
          : h === "backlog" ? `积压 ${sel.health?.backlog ?? ""}`.trim()
          : h === "verifying" ? "校验中"
          : h === "unverified" ? "未校验"
          : h === "error" ? `异常 ${sel.health?.reason ?? ""}`.trim()
          : "未知"
      if (!model && typeof sel.authorization?.model === "string") model = sel.authorization.model
    } catch {}
    return json({ model, status, healthy })
  }

  if (path === "/watch/attachment" && req.method === "GET") return attachment(url)

  // A picture the wearer marked up (circles, boxes) to show the agent: kept as a file the message can attach.
  if (path === "/watch/mark" && req.method === "POST") {
    const bytes = new Uint8Array(await req.arrayBuffer())
    const png = bytes[0] === 0x89 && bytes[1] === 0x50
    const jpg = bytes[0] === 0xff && bytes[1] === 0xd8
    if (bytes.byteLength === 0 || bytes.byteLength > 8 * 1024 * 1024 || (!png && !jpg)) return json({ error: "unsupported" }, 400)
    const dir = join(ATTACH_DIR, "..", "marks")
    mkdirSync(dir, { recursive: true, mode: 0o700 })
    const stamp = new Date().toISOString().replace(/[:.]/g, "-")
    const file = join(dir, `mark-${stamp}-${randomBytes(3).toString("hex")}${png ? ".png" : ".jpg"}`)
    writePrivate(file, bytes)
    pruneDir(dir)
    return json({ path: file })
  }

  // Thumbnail of a file on this machine (images that sessions reference by path).
  if (path === "/watch/thumb" && req.method === "GET") {
    const file = url.searchParams.get("path") ?? ""
    const size = Math.min(1600, Math.max(64, Number(url.searchParams.get("size") ?? 480) || 480))
    // Content-addressed stores keep pictures without an extension: look at the first bytes instead.
    if (!file.startsWith("/") || (!IMAGE_TYPES[extname(file).toLowerCase()] && !looksLikeImage(file))) return json({ error: "unsupported" }, 400)
    try {
      const st = statSync(file)
      if (!st.isFile() || st.size > config.thumbMaxBytes) return json({ error: "unsupported" }, 400)
    } catch {
      return json({ error: "not_found" }, 404)
    }
    // Asked for a particular version (an explainer frame): the bytes served are exactly that version, or the
    // watch is told it changed (and fetches the explainer again), so old and new pixels never share a version.
    const want = url.searchParams.get("v")
    if (want) {
      // One snapshot of the bytes is both checked and drawn: the picture sent is exactly the version asked for.
      const bytes = new Uint8Array(await Bun.file(file).arrayBuffer())
      if (contentVersion(bytes) !== want) return json({ error: "changed" }, 409)
      return thumbnail({ bytes }, size)
    }
    return thumbnail({ path: file }, size)
  }
  // A recording on this machine: what it is, a still (or its sound drawn), and one small playable copy (media.ts).
  if (path === "/watch/media" && req.method === "GET") {
    server.timeout(req, 0) // a transcode of a long clip takes longer than the default request budget
    pruneDir(MEDIA_DIR)
    const res = await mediaRoute(url)
    server.timeout(req, IDLE_S)
    if (res) return res
  }

  // Thumbnail of posted image bytes (data: URIs inside messages).
  // An OpenCode step-by-step explainer, read whole (the text reader truncates long lines) with a version for
  // the manifest and each frame, so the watch can tell a regenerated explainer from the one it has.
  if (path === "/watch/explainer" && req.method === "GET") return explainer(url.searchParams.get("path") ?? "")
  if (path === "/watch/thumb" && req.method === "POST") {
    const size = Math.min(1024, Math.max(64, Number(url.searchParams.get("size") ?? 480) || 480))
    const bytes = new Uint8Array(await req.arrayBuffer())
    if (bytes.byteLength === 0 || bytes.byteLength > config.thumbMaxBytes) return json({ error: "unsupported" }, 400)
    return thumbnail({ bytes }, size)
  }

  // Usage per agent (usage.ts): OpenCode's stats have totals and models, the sessions say which agent did the work.
  if (path === "/watch/usage/agents" && req.method === "GET") {
    const r = await usageRoute(path, url, () => { const u = getUpstream(); return { port: u.port, auth: upstreamAuth(u) } })
    if (r) return r
  }

  // The windows open on the PC's desktop (desktop.ts): every one, for 工作台.
  if (path.startsWith("/watch/desktop/")) {
    const r = await desktopRoute(path, req)
    if (r) return r
  }

  // Game streaming through Sunshine on this PC (game.ts): status, pairing PIN, game/model mode.
  if (path === "/watch/game" || path.startsWith("/watch/game/") || path === "/watch/program/quit") {
    const r = await gameRoute(path, req, STATE_DIR, address)
    if (r) return r
  }

  // A window of the agent screen, live: picture and sound on one socket (live.ts).
  if (path === "/watch/live") {
    const card = url.searchParams.get("card") ?? ""
    if ((req.headers.get("upgrade") ?? "").toLowerCase() !== "websocket" || !/^[A-Za-z0-9_.:-]{1,80}$/.test(card)) return json({ error: "bad_request" }, 400)
    const data: LiveData = { kind: "live", device: device.id, card }
    if (server.upgrade(req, { data })) return undefined
    return json({ error: "upgrade_failed" }, 400)
  }

  if (path.startsWith("/watch/wb/") || path === "/watch/feed" || path.startsWith("/watch/web/") || path === "/watch/open") {
    server.timeout(req, 0)
    const res = await handleDocs(req, url, () => {
      const u = getUpstream()
      return { port: u.port, auth: upstreamAuth(u) }
    }, device.id)
    server.timeout(req, IDLE_S)
    if (res) return res
  }

  if (path.startsWith("/api/") || path.startsWith("/auth/") || path === "/openapi.json") {
    if ((req.headers.get("upgrade") ?? "").toLowerCase() === "websocket") {
      let u: Upstream
      try {
        u = getUpstream()
      } catch {
        return json({ error: "opencode_service_config_unreadable" }, 502)
      }
      const ptyId = path.match(/^\/api\/pty\/(pty_[^/]+)\/connect$/)?.[1]
      if (ptyId && reaping.has(ptyId)) return json({ error: "terminal_closing" }, 409)
      const data: ProxyData = {
        target: `ws://127.0.0.1:${u.port}${path}${url.search}`,
        auth: upstreamAuth(u),
        device: device.id,
        queue: [],
        queued: 0,
        pty: ptyId,
        ptyDir: url.searchParams.get("location[directory]") ?? undefined,
      }
      if (server.upgrade(req, { data })) return undefined
      return json({ error: "upgrade_failed" }, 400)
    }
    return proxyHttp(req, url, server, device.id)
  }

  return json({ error: "not_found" }, 404)
}

async function admin(req: Request, path: string): Promise<Response> {
  if (path === "/admin/state" && req.method === "GET") {
    prunePending()
    return json({
      version: VERSION,
      port: config.port,
      listening: [...listeners.keys()],
      live: liveCount(),
      tailscale: tsSelf,
      devices: Object.values(devices).map(({ secretHash, ...d }) => d),
      pending: [...pending.values()].map(({ secretHash, ...p }) => p),
    })
  }
  if (path === "/admin/approve" && req.method === "POST") {
    const body = await readJson(req)
    prunePending()
    const code = String(body?.code ?? "")
    const match = [...pending.values()].filter((p) => p.code === code)
    if (match.length !== 1) return json({ error: "no_pending_request_with_that_code" }, 404)
    const p = approvePending(match[0].id)
    if (!p) return json({ error: "request_expired" }, 410)
    return json({ approved: { id: p.id, name: p.name, model: p.model } })
  }
  if (path === "/admin/revoke" && req.method === "POST") {
    const body = await readJson(req)
    const id = String(body?.deviceId ?? "")
    if (!devices[id]) return json({ error: "unknown_device" }, 404)
    const name = devices[id].name
    delete devices[id]
    saveDevices()
    const cut = closeDeviceConnections(id)
    log("device revoked", { id, name, closedConnections: cut })
    return json({ revoked: { id, name } })
  }
  return json({ error: "not_found" }, 404)
}

// ------------------------------------------------------------------ listeners

const listeners = new Map<string, Server>()

function listen(host: string) {
  if (listeners.has(host)) return
  try {
    const server = Bun.serve<WsData, {}>({
      hostname: host,
      port: config.port,
      idleTimeout: IDLE_S,
      maxRequestBodySize: 64 * 1024 * 1024,
      async fetch(req, srv) {
        try {
          return await handle(req, srv)
        } catch (err) {
          log("handler error", String(err))
          return json({ error: "internal" }, 500)
        }
      },
      websocket: websocket as any,
    })
    listeners.set(host, server)
    log(`listening on ${host}:${config.port}`)
  } catch (err) {
    log(`cannot listen on ${host}:${config.port}: ${String(err)}`)
  }
}
function unlisten(host: string) {
  const s = listeners.get(host)
  if (!s) return
  s.stop(true)
  listeners.delete(host)
  log(`stopped listening on ${host}`)
}

async function syncListeners() {
  await refreshTailscale()
  const want = new Set<string>(["127.0.0.1"])
  if (tsSelf.running && tsSelf.ip4) want.add(tsSelf.ip4)
  for (const host of [...listeners.keys()]) if (!want.has(host)) unlisten(host)
  for (const host of want) listen(host)
}

if (import.meta.main) {
  log(`opencode-watch gateway ${VERSION} starting`)
  await syncListeners()
  setInterval(() => void syncListeners(), 10_000)
  setInterval(() => void reapPtys(), 5 * 60_000)
  const stop = () => {
    if (lastSeenDirty) saveDevices()
    for (const s of listeners.values()) s.stop(true)
    process.exit(0)
  }
  process.on("SIGTERM", stop)
  process.on("SIGINT", stop)
}
