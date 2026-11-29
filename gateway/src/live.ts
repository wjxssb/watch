// A window of the agent screen, live, for the watch: its picture as H.264 and its sound as Opus, on one WebSocket
// (/watch/live?card=<id>). The watch decodes both in hardware (MediaCodec), so a moving page costs it little; what
// does not change is not sent (frames equal to the last one are dropped before they are encoded); and the picture is
// only as large as the dial shows it: the watch says which part of the window it looks at and at what size, and the
// PC crops and scales to that (zoomed in, the details come at the dial's full sharpness for the same bandwidth).
//
// From the watch (text, JSON):
//   {"video": {"crop": [x, y, w, h] | null, "out": [w, h], "fps": n}}   (re)start the picture: crop in window pixels
//   {"video": null}                                                      stop the picture
//   {"audio": true | false}                                              sound on or off
//   {"ping": n}                                                          still here (every few seconds)
// To the watch:
//   text {"type": "card", "size": [w, h], "title", "url"?}              the window (again whenever it changes)
//   text {"type": "video", "gen", "out": [w, h], "crop": [x, y, w, h], "size": [w, h]}   a new picture stream
//   text {"type": "audio", "head": base64 OpusHead, "rate", "channels"}  the sound's decoder setup
//   text {"type": "error", "what": "video" | "audio", "error"}           a stream could not run
//   text {"type": "gone"}                                                the window closed
//   binary [kind u8 (1 picture, 2 sound), flags u8 (1 key frame), gen u16, ms u32] + one access unit or packet
//
// The picture is read from the agent screen's X server the way its own feed reads it (that service's --display and
// --auth); the sound from the private audio graph the agents' Chrome plays into (no device in it: nothing is heard on
// the PC). A window shown on the agent screen's stage is read from the screen, so its menus and dialogs are in it; one
// that is not, from the window itself (whole even when covered).

import type { ServerWebSocket, Subprocess } from "bun"
import { readFileSync, readdirSync, statSync } from "node:fs"
import { join } from "node:path"
import { feedCall } from "./docs"

export type LiveData = { kind: "live"; device: string; card: string; live?: Live; untrack?: () => void; closed?: boolean }

const BACKLOG_DROP = 256 * 1024 // queued bytes at which picture frames are skipped (the link is slower than the stream)
const BACKLOG_CLOSE = 6 * 1024 * 1024 // a watch that stopped reading
const SILENT_MS = 35_000 // no word from the watch for this long: it is gone
const PER_DEVICE = 2 // live windows one watch may hold at once (a newer one ends the oldest)

/** Quality steps: the first one normally; a congested link steps down, a calm one steps back up. */
const LEVELS = [
  { crf: 27, rate: 1, fps: 30 },
  { crf: 31, rate: 0.6, fps: 24 },
  { crf: 35, rate: 0.35, fps: 15 },
]

const byDevice = new Map<string, Set<Live>>()

// ---------------------------------------------------------------- where the screen and the sound are

let screenAt: { display: string; auth: string; at: number } | undefined

/** The agent screen's X server and key, from its feed service's own command line (this user's process). */
function agentScreen(): { display: string; auth: string } | undefined {
  if (screenAt && Date.now() - screenAt.at < 60_000) return screenAt
  const uid = process.getuid?.()
  for (const pid of readdirSync("/proc")) {
    if (!/^\d+$/.test(pid)) continue
    try {
      if (uid !== undefined && statSync(`/proc/${pid}`).uid !== uid) continue
      const args = readFileSync(`/proc/${pid}/cmdline`).toString().split("\0")
      if (!args.some((a) => a.endsWith("/screen_feed.py"))) continue
      const display = args[args.indexOf("--display") + 1]
      const auth = args[args.indexOf("--auth") + 1]
      if (display && /^:\d+$/.test(display) && auth?.startsWith("/")) {
        screenAt = { display, auth, at: Date.now() }
        return screenAt
      }
    } catch {}
  }
  return undefined
}

function pulseServer() {
  const run = process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid?.() ?? 1000}`
  return process.env.OCW_LIVE_PULSE || `unix:${join(run, "opencode-browser-audio", "pulse", "native")}`
}

// ---------------------------------------------------------------- stream parsing

/** H.264 Annex B from x264 with access-unit delimiters: one message per access unit. */
export class AccessUnits {
  private buf = new Uint8Array(0)
  private timer: ReturnType<typeof setTimeout> | undefined
  constructor(private emit: (au: Uint8Array) => void) {}

  push(chunk: Uint8Array) {
    const joined = new Uint8Array(this.buf.length + chunk.length)
    joined.set(this.buf)
    joined.set(chunk, this.buf.length)
    this.buf = joined
    // Every delimiter after the first byte starts the next unit: what is before it is whole.
    let start = 0
    for (let i = 1; i + 4 < this.buf.length; i++) {
      if (this.buf[i] === 0 && this.buf[i + 1] === 0 && this.buf[i + 2] === 0 && this.buf[i + 3] === 1 && (this.buf[i + 4] & 0x1f) === 9) {
        if (i > start) this.emit(this.buf.slice(start, i))
        start = i
        i += 4
      }
    }
    this.buf = this.buf.slice(start)
    // The last unit has no delimiter after it until the next frame, which may be long in coming (a still page):
    // ffmpeg writes a unit in one go, so a short pause means it is whole.
    if (this.timer) clearTimeout(this.timer)
    if (this.buf.length) this.timer = setTimeout(() => this.flush(), 3)
  }

  flush() {
    if (this.timer) clearTimeout(this.timer)
    this.timer = undefined
    if (this.buf.length) this.emit(this.buf)
    this.buf = new Uint8Array(0)
  }
}

export function isKey(au: Uint8Array) {
  for (let i = 0; i + 3 < au.length; i++) {
    if (au[i] === 0 && au[i + 1] === 0 && au[i + 2] === 1) {
      const t = au[i + 3] & 0x1f
      if (t === 5 || t === 7) return true
      i += 2
    }
  }
  return false
}

/** Ogg pages to packets (Opus: the first is OpusHead, the second OpusTags, then sound). */
export class OggPackets {
  private buf = new Uint8Array(0)
  private partial: Uint8Array[] = []
  constructor(private emit: (packet: Uint8Array) => void) {}

  push(chunk: Uint8Array) {
    const joined = new Uint8Array(this.buf.length + chunk.length)
    joined.set(this.buf)
    joined.set(chunk, this.buf.length)
    this.buf = joined
    let at = 0
    while (this.buf.length - at >= 27) {
      if (this.buf[at] !== 0x4f || this.buf[at + 1] !== 0x67 || this.buf[at + 2] !== 0x67 || this.buf[at + 3] !== 0x53) {
        at++ // out of step: find the next page
        continue
      }
      const segments = this.buf[at + 26]
      if (this.buf.length - at < 27 + segments) break
      const lacing = this.buf.subarray(at + 27, at + 27 + segments)
      let size = 0
      for (const l of lacing) size += l
      if (this.buf.length - at < 27 + segments + size) break
      let p = at + 27 + segments
      for (const l of lacing) {
        this.partial.push(this.buf.slice(p, p + l))
        p += l
        if (l < 255) {
          const total = this.partial.reduce((n, x) => n + x.length, 0)
          const packet = new Uint8Array(total)
          let o = 0
          for (const x of this.partial) {
            packet.set(x, o)
            o += x.length
          }
          this.partial = []
          this.emit(packet)
        }
      }
      at = p
    }
    this.buf = this.buf.slice(at)
  }
}

async function pump(stream: ReadableStream<Uint8Array>, take: (chunk: Uint8Array) => void) {
  const reader = stream.getReader()
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) return
      if (value?.length) take(value)
    }
  } catch {}
}

async function tail(stream: ReadableStream<Uint8Array>): Promise<string> {
  try {
    return (await new Response(stream).text()).trim().split("\n").slice(-3).join(" ").slice(0, 300)
  } catch {
    return ""
  }
}

// ---------------------------------------------------------------- one live window

type Card = { xid: number; box: [number, number, number, number]; size: [number, number]; onStage: boolean; title: string; url?: string }
type Want = { crop: [number, number, number, number] | null; out: [number, number]; fps: number }

function cardOf(c: any): Card | undefined {
  if (!c || typeof c.xid !== "number" || !Array.isArray(c.box) || c.box.length !== 4) return undefined
  const box = c.box.map((n: any) => Math.round(Number(n) || 0)) as Card["box"]
  return { xid: c.xid, box, size: [box[2], box[3]], onStage: !!c.on_stage, title: String(c.title ?? ""), url: typeof c.url === "string" ? c.url : undefined }
}

const even = (n: number) => Math.max(16, Math.round(n / 2) * 2)

export class Live {
  private card?: Card
  private screen: [number, number] = [0, 0]
  private want?: Want
  private video?: Subprocess
  private audio?: Subprocess
  private gen = 0
  private level = 0
  private dropping = false
  private calmSince = Date.now()
  private restartAt = 0
  private heard = Date.now()
  private ended = false
  private t0 = Date.now()
  private ticker: ReturnType<typeof setInterval>

  constructor(private ws: ServerWebSocket<LiveData>, private device: string, readonly cardId: string) {
    let mine = byDevice.get(device)
    if (!mine) byDevice.set(device, (mine = new Set()))
    // A watch holds few live windows: the oldest one goes (a screen that was left without saying so).
    while (mine.size >= PER_DEVICE) [...mine][0].end(4000, "replaced")
    mine.add(this)
    this.ticker = setInterval(() => this.tick(), 1000)
    void this.follow()
  }

  private text(body: unknown) {
    if (!this.ended) this.ws.send(JSON.stringify(body))
  }

  private binary(kind: number, flags: number, payload: Uint8Array) {
    if (this.ended) return
    const out = new Uint8Array(8 + payload.length)
    const ms = (Date.now() - this.t0) >>> 0
    out[0] = kind
    out[1] = flags
    out[2] = (this.gen >> 8) & 0xff
    out[3] = this.gen & 0xff
    out[4] = (ms >>> 24) & 0xff
    out[5] = (ms >>> 16) & 0xff
    out[6] = (ms >>> 8) & 0xff
    out[7] = ms & 0xff
    out.set(payload, 8)
    this.ws.send(out)
  }

  /** The watch's words. */
  message(raw: string | Buffer) {
    this.heard = Date.now()
    if (typeof raw !== "string") return
    let m: any
    try {
      m = JSON.parse(raw)
    } catch {
      return
    }
    if ("video" in m) {
      const v = m.video
      if (!v) {
        this.want = undefined
        this.stopVideo()
      } else {
        const out = Array.isArray(v.out) ? v.out.map(Number) : []
        if (out.length !== 2 || !out.every((n: number) => n >= 16 && n <= 2400)) return this.text({ type: "error", what: "video", error: "bad size" })
        const crop = Array.isArray(v.crop) && v.crop.length === 4 && v.crop.every((n: any) => Number.isFinite(Number(n))) ? (v.crop.map((n: any) => Math.round(Number(n))) as Want["crop"]) : null
        this.want = { crop, out: [even(out[0]), even(out[1])], fps: Math.min(30, Math.max(5, Math.round(Number(v.fps) || 30))) }
        this.startVideo()
      }
    }
    if ("audio" in m) {
      if (m.audio) this.startAudio()
      else this.stopAudio()
    }
  }

  end(code = 1000, reason = "") {
    if (this.ended) return
    this.ended = true
    clearInterval(this.ticker)
    this.stopVideo()
    this.stopAudio()
    byDevice.get(this.device)?.delete(this)
    if (byDevice.get(this.device)?.size === 0) byDevice.delete(this.device)
    try {
      this.ws.close(code, reason)
    } catch {}
  }

  private tick() {
    if (Date.now() - this.heard > SILENT_MS) return this.end(4001, "watch silent")
    const backlog = this.ws.getBufferedAmount()
    if (backlog > BACKLOG_CLOSE) return this.end(1013, "watch not reading")
    // A link that kept up for a while gets the better picture back.
    if (!this.dropping && backlog < 32 * 1024 && this.level > 0 && Date.now() - this.calmSince > 20_000 && Date.now() - this.restartAt > 20_000) {
      this.level--
      this.calmSince = Date.now()
      if (this.want) this.startVideo()
    }
  }

  /** The window's place and size, followed while the stream runs: a move or resize restarts the picture. */
  private async follow() {
    let since: number | undefined
    let failures = 0
    while (!this.ended) {
      try {
        const { reply } = await feedCall({ op: "cards", ...(since !== undefined ? { since, wait: 20 } : {}) }, 30_000)
        if (this.ended) return
        failures = 0
        if (reply?.ok === false) throw new Error(String(reply.error ?? "feed"))
        since = Number(reply.stamp) || since
        if (Array.isArray(reply.screen)) this.screen = [Number(reply.screen[0]) || 0, Number(reply.screen[1]) || 0]
        if (!Array.isArray(reply.cards)) continue // unchanged
        const c = cardOf(reply.cards.find((x: any) => x?.id === this.cardId))
        if (!c) {
          this.text({ type: "gone" })
          return this.end(4004, "window closed")
        }
        const before = this.card
        this.card = c
        if (!before || before.size[0] !== c.size[0] || before.size[1] !== c.size[1] || before.title !== c.title || before.url !== c.url) {
          this.text({ type: "card", size: c.size, title: c.title, ...(c.url ? { url: c.url } : {}) })
        }
        const moved = before && (before.xid !== c.xid || before.onStage !== c.onStage || before.box.some((n, i) => n !== c.box[i]))
        if (moved && this.want) this.startVideo()
        else if (!before && this.want) this.startVideo()
      } catch (err) {
        if (this.ended) return
        if (++failures >= 3) {
          this.text({ type: "error", what: "video", error: `窗口服务没有回应（${String((err as Error)?.message ?? err).slice(0, 80)}）` })
          return this.end(1011, "feed unavailable")
        }
        await Bun.sleep(1500)
      }
    }
  }

  // ---------------------------------------------------------------- picture

  private stopVideo() {
    const v = this.video
    this.video = undefined
    try {
      v?.kill("SIGKILL")
    } catch {}
  }

  private startVideo() {
    const want = this.want
    const card = this.card
    if (!want || !card || this.ended) return
    const screen = agentScreen()
    if (!screen) return this.text({ type: "error", what: "video", error: "找不到代理屏幕" })
    this.stopVideo()
    this.restartAt = Date.now()
    this.dropping = false
    const [W, H] = card.size
    // What part of the window: the watch's crop, kept inside the window, at least a few pixels.
    let [cx, cy, cw, ch] = want.crop ?? [0, 0, W, H]
    cx = Math.max(0, Math.min(W - 16, cx))
    cy = Math.max(0, Math.min(H - 16, cy))
    cw = Math.max(16, Math.min(W - cx, cw))
    ch = Math.max(16, Math.min(H - cy, ch))
    const level = LEVELS[this.level]
    const fps = Math.min(want.fps, level.fps)
    // Never larger than the part itself (the watch enlarges better than a stream of invented pixels).
    let [ow, oh] = want.out
    const shrink = Math.min(1, cw / ow, ch / oh)
    ow = even(ow * shrink)
    oh = even(oh * shrink)
    const bits = Math.round(Math.min(4_000_000, Math.max(150_000, ow * oh * fps * 0.12 * level.rate)))
    // On the stage the window is on top: read from the screen, so its menus and dialogs are in the picture.
    const [bx, by] = card.box
    const onScreen = card.onStage && this.screen[0] > 0 && bx + cx >= 0 && by + cy >= 0 && bx + cx + cw <= this.screen[0] && by + cy + ch <= this.screen[1]
    const input = onScreen
      ? ["-video_size", `${cw}x${ch}`, "-i", `${screen.display}+${bx + cx},${by + cy}`]
      : ["-window_id", String(card.xid), "-i", screen.display]
    const filters = [
      ...(onScreen ? [] : [`crop=${cw}:${ch}:${cx}:${cy}`]),
      `scale=${ow}:${oh}:flags=area`,
      // Frames like the one before are not encoded at all (a still page costs nothing); at least two a second go,
      // so the last small change (the end of a scroll) is never held back for long.
      `mpdecimate=max=${Math.max(1, Math.floor(fps / 2))}`,
      "format=yuv420p",
    ]
    const args = [
      "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error",
      "-f", "x11grab", "-draw_mouse", "0", "-framerate", String(fps), ...input,
      "-vf", filters.join(","), "-fps_mode", "vfr",
      "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-profile:v", "main",
      "-crf", String(level.crf), "-maxrate", String(bits), "-bufsize", String(Math.round(bits / 2)),
      "-x264-params", "repeat-headers=1:aud=1:keyint=infinite:scenecut=0:rc-lookahead=0",
      "-flush_packets", "1", "-f", "h264", "pipe:1",
    ]
    const gen = (this.gen = (this.gen + 1) & 0xffff)
    let proc: Subprocess<"ignore", "pipe", "pipe">
    try {
      proc = Bun.spawn(args, { stdin: "ignore", stdout: "pipe", stderr: "pipe", env: { PATH: "/usr/bin:/bin", DISPLAY: screen.display, XAUTHORITY: screen.auth } })
    } catch (err) {
      return this.text({ type: "error", what: "video", error: String(err).slice(0, 200) })
    }
    this.video = proc
    this.text({ type: "video", gen, out: [ow, oh], crop: [cx, cy, cw, ch], size: [W, H] })
    const units = new AccessUnits((au) => {
      if (this.video !== proc || this.ended) return
      const key = isKey(au)
      const backlog = this.ws.getBufferedAmount()
      if (backlog > BACKLOG_DROP && !key) {
        // The link is behind: skip frames until a whole new picture, and ask for a lighter stream.
        if (!this.dropping) {
          this.dropping = true
          if (this.level < LEVELS.length - 1) this.level++
          this.calmSince = Date.now()
          setTimeout(() => this.video === proc && this.startVideo(), 0) // a new stream begins with a key frame
        }
        return
      }
      this.binary(1, key ? 1 : 0, au)
    })
    void pump(proc.stdout, (c) => units.push(c)).then(() => units.flush())
    void (async () => {
      const why = await tail(proc.stderr)
      const code = await proc.exited
      if (this.video === proc && !this.ended) {
        this.video = undefined
        this.text({ type: "error", what: "video", error: why || `ffmpeg ${code}` })
      }
    })()
  }

  // ---------------------------------------------------------------- sound

  private stopAudio() {
    const a = this.audio
    this.audio = undefined
    try {
      a?.kill("SIGKILL")
    } catch {}
  }

  private startAudio() {
    if (this.audio || this.ended) return
    const args = [
      "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error",
      "-f", "pulse", "-server", pulseServer(), "-name", "opencode-watch", "-fragment_size", "3840", "-i", "auto_null.monitor",
      // Mono at 40 kb/s in 40 ms frames: clear on a watch speaker or earbuds, 25 messages a second.
      "-ac", "1", "-c:a", "libopus", "-b:a", "40k", "-vbr", "on", "-application", "audio", "-frame_duration", "40",
      "-f", "ogg", "-page_duration", "40000", "-flush_packets", "1", "pipe:1",
    ]
    let proc: Subprocess<"ignore", "pipe", "pipe">
    try {
      proc = Bun.spawn(args, { stdin: "ignore", stdout: "pipe", stderr: "pipe", env: { PATH: "/usr/bin:/bin" } })
    } catch (err) {
      return this.text({ type: "error", what: "audio", error: String(err).slice(0, 200) })
    }
    this.audio = proc
    let n = 0
    const packets = new OggPackets((p) => {
      if (this.audio !== proc || this.ended) return
      n++
      if (n === 1) return this.text({ type: "audio", head: Buffer.from(p).toString("base64"), rate: 48000, channels: 1 })
      if (n === 2) return // OpusTags
      // Digital silence (nothing playing) is a packet of a few bytes: not worth a message each; the watch plays
      // silence for what does not come.
      if (p.length <= 3) return
      if (this.ws.getBufferedAmount() > BACKLOG_CLOSE / 4) return
      this.binary(2, 0, p)
    })
    void pump(proc.stdout, (c) => packets.push(c))
    void (async () => {
      const why = await tail(proc.stderr)
      const code = await proc.exited
      if (this.audio === proc && !this.ended) {
        this.audio = undefined
        this.text({ type: "error", what: "audio", error: why || `ffmpeg ${code}` })
      }
    })()
  }
}

// ---------------------------------------------------------------- the socket

export const liveSocket = {
  open(ws: ServerWebSocket<LiveData>) {
    ws.data.live = new Live(ws, ws.data.device, ws.data.card)
  },
  message(ws: ServerWebSocket<LiveData>, message: string | Buffer) {
    ws.data.live?.message(message)
  },
  close(ws: ServerWebSocket<LiveData>) {
    ws.data.closed = true
    ws.data.untrack?.()
    ws.data.live?.end()
  },
}

/** Live windows open now (for the gateway's state). */
export function liveCount() {
  let n = 0
  for (const s of byDevice.values()) n += s.size
  return n
}
