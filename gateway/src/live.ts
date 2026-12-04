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
//   {"input": {"op": "pointer" | "key" | "text", ..., "n", "t"}}         input to the window, in order, never awaited
//                                                                        (on the watch's held connection, hands.ts);
//                                                                        t: when it was made (ms, the watch's clock)
// To the watch:
//   text {"type": "card", "size": [w, h], "title", "url"?}              the window (again whenever it changes)
//   text {"type": "video", "gen", "out": [w, h], "crop": [x, y, w, h], "size": [w, h], "step"}   a new picture stream
//   text {"type": "audio", "head": base64 OpusHead, "rate", "channels"}  the sound's decoder setup
//   text {"type": "error", "what": "video" | "audio", "error"}           a stream could not run
//   text {"type": "gone"}                                                the window closed
//   text {"type": "input", "n", "error"?, "code"?}                       each input answered, in order (error: refused)
//   binary [kind u8 (1 picture, 2 sound), flags u8 (1 key frame), gen u16, ms u32] + one access unit or packet
//
// The picture is read from the agent screen's X server the way its own feed reads it (that service's --display and
// --auth); the sound from the private audio graph the agents' Chrome plays into (no device in it: nothing is heard on
// the PC). A window shown on the agent screen's stage is read from the screen, so its menus and dialogs are in it; one
// that is not, from the window itself (whole even when covered).

import type { ServerWebSocket, Subprocess } from "bun"
import { existsSync, readFileSync, readdirSync, statSync } from "node:fs"
import { join } from "node:path"
import { feedCall, feedSocket } from "./docs"
import { HANDS_OPS, handsCall, trackLane } from "./hands"
import { Tap, sourceOf } from "./sound"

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
/** The longest pause kept between two button presses/releases that arrived together (a double-click's are closer). */
const INPUT_GAP_MS = 600

/**
 * How long a button press/release made at [made] (the watch's clock) waits before going on, the last one having been
 * made at [lastMade] and done at [lastDone] (here, at [now]): as far after it as it was made, up to INPUT_GAP_MS.
 */
export function buttonWait(made: number, lastMade: number, lastDone: number, now: number): number {
  return Math.max(0, lastDone + Math.min(INPUT_GAP_MS, Math.max(0, made - lastMade)) - now)
}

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

// ---------------------------------------------------------------- stream parsing

/**
 * H.264 over RTP (RFC 6184) from ffmpeg on this machine, back into whole access units (Annex B), one per message. The
 * marker bit ends a frame, so a frame is never cut by timing however ffmpeg's writes are scheduled. A lost packet
 * (out of sequence) damages the frame it belongs to: that frame is dropped and [lost] is told (the stream must start
 * again from a key frame).
 */
export class RtpFrames {
  private nals: Uint8Array[] = []
  private fu: Uint8Array[] | null = null
  private seq = -1
  private damaged = false
  constructor(private emit: (au: Uint8Array) => void, private lost: () => void) {}

  packet(p: Uint8Array) {
    if (p.length < 13 || p[0] >> 6 !== 2 || (p[1] & 0x7f) !== 96) return
    const seq = (p[2] << 8) | p[3]
    if (this.seq >= 0 && seq !== ((this.seq + 1) & 0xffff)) this.damaged = true
    this.seq = seq
    let at = 12 + (p[0] & 0x0f) * 4
    if (p[0] & 0x10) {
      if (p.length < at + 4) return
      at += 4 + ((p[at + 2] << 8) | p[at + 3]) * 4
    }
    const end = p[0] & 0x20 ? p.length - p[p.length - 1] : p.length
    if (end <= at) return
    const payload = p.subarray(at, end)
    const type = payload[0] & 0x1f
    if (type >= 1 && type <= 23) this.nals.push(payload.slice())
    else if (type === 24) {
      // STAP-A: several small units in one packet, each with its length.
      for (let i = 1; i + 2 <= payload.length; ) {
        const n = (payload[i] << 8) | payload[i + 1]
        i += 2
        if (n === 0 || i + n > payload.length) break
        this.nals.push(payload.slice(i, i + n))
        i += n
      }
    } else if (type === 28 && payload.length > 2) {
      // FU-A: one unit in pieces; its own header is rebuilt from the first piece.
      const fu = payload[1]
      if (fu & 0x80) this.fu = [new Uint8Array([(payload[0] & 0xe0) | (fu & 0x1f)])]
      else if (!this.fu) this.damaged = true
      this.fu?.push(payload.slice(2))
      if (fu & 0x40 && this.fu) {
        this.nals.push(concat(this.fu))
        this.fu = null
      }
    }
    if (p[1] & 0x80) {
      const nals = this.nals
      const damaged = this.damaged || this.fu !== null
      this.nals = []
      this.fu = null
      this.damaged = false
      if (damaged) return this.lost()
      if (nals.length) this.emit(annexB(nals))
    }
  }
}

function concat(parts: Uint8Array[]) {
  const out = new Uint8Array(parts.reduce((n, x) => n + x.length, 0))
  let o = 0
  for (const x of parts) {
    out.set(x, o)
    o += x.length
  }
  return out
}

function annexB(nals: Uint8Array[]) {
  const out = new Uint8Array(nals.reduce((n, x) => n + 4 + x.length, 0))
  let o = 0
  for (const x of nals) {
    out.set([0, 0, 0, 1], o)
    out.set(x, o + 4)
    o += 4 + x.length
  }
  return out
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

type Card = { xid: number; box: [number, number, number, number]; size: [number, number]; onStage: boolean; title: string; url?: string; kind: string; program: string }
type Want = { crop: [number, number, number, number] | null; out: [number, number]; fps: number }

function cardOf(c: any): Card | undefined {
  if (!c || typeof c.xid !== "number" || !Array.isArray(c.box) || c.box.length !== 4) return undefined
  const box = c.box.map((n: any) => Math.round(Number(n) || 0)) as Card["box"]
  return { xid: c.xid, box, size: [box[2], box[3]], onStage: !!c.on_stage, title: String(c.title ?? ""), url: typeof c.url === "string" ? c.url : undefined, kind: String(c.kind ?? ""), program: String(c.program?.name ?? "") }
}

const even = (n: number) => Math.max(16, Math.round(n / 2) * 2)

/** ffmpeg dies with the gateway (also one started by hand and killed): it writes to no pipe that would tell it. */
/** Without it a capture could outlive the gateway: then none is started at all (said to the watch). */
// The guard is set before the shell runs; the shell then checks its parent is still this gateway (one that died in the
// moment before the guard was set has left the child to another parent: then nothing is started).
const WITH_PARENT = ["/usr/bin/setpriv", "--pdeathsig", "KILL", "/bin/sh", "-c", '[ "$PPID" = "$0" ] && exec "$@"', String(process.pid)]
const NO_PARENT_GUARD = "这台电脑缺少 setpriv（util-linux），无法安全地截取画面和声音"

export class Live {
  private card?: Card
  private screen: [number, number] = [0, 0]
  private want?: Want
  private video?: { proc: Subprocess; udp: { close(): void } }
  private videoToken = 0
  private audio?: { enc: Subprocess; tap: Tap }
  private audioToken = 0
  private wantAudio = false
  private unknownSaid = false
  private gen = 0
  private level = 0
  private dropping = false
  /** Window input from the watch waiting to be put on (see pump); when its last button press/release was made and done. */
  private queued: { n: unknown; made: number; body: any }[] = []
  private pumping = false
  /** The watch's access was withdrawn: nothing more of its input is put on. */
  private revoked = false
  /** Waiting for the queue to be done (requests for this window wait on it: hands.ts trackLane). */
  private drainWaiters: (() => void)[] = []
  private untrackLane: () => void = () => {}
  private lastButtonMade?: number
  private lastButtonDone = 0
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
    this.untrackLane = trackLane(device, cardId, () => this.drained())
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

  /**
   * Puts the window input on, one at a time, each once the one before is done, in order, each answered. A button's
   * press or release (what makes a double-click) goes on as far after the last one as it was made, up to
   * INPUT_GAP_MS, counted from when that one was done (the feed may take a while over a press, staging its window:
   * the clicks after it are not squeezed together). Moves, keys and text go on as they come; a move with a newer move
   * right behind it is skipped (answered), so a drag never falls behind. Input already taken is done even after the
   * watch has left the window (as the requests of old were): it is on the watch's own lasting connection (hands.ts).
   */
  private async pump() {
    this.pumping = true
    try {
      while (this.queued.length && !this.revoked) {
        const { n, made, body } = this.queued.shift()!
        const move = body.op === "pointer" && body.action === "move"
        if (move && this.queued[0]?.body?.op === "pointer" && this.queued[0].body.action === "move") {
          this.text({ type: "input", n })
          continue
        }
        const button = body.op === "pointer" && (body.action === "down" || body.action === "up" || body.action === "click")
        if (button && Number.isFinite(made) && this.lastButtonMade !== undefined) {
          const wait = buttonWait(made, this.lastButtonMade, this.lastButtonDone, Date.now())
          if (wait > 0) await Bun.sleep(wait)
        }
        if (this.revoked) break
        try {
          const reply = await handsCall(this.device, { ...body, card: this.cardId }, 20_000, feedSocket())
          this.text(reply?.ok === false ? { type: "input", n, error: String(reply.error ?? "refused"), code: reply.code } : { type: "input", n })
        } catch (err) {
          this.text({ type: "input", n, error: String((err as Error)?.message ?? err) })
        }
        if (button && Number.isFinite(made)) { this.lastButtonMade = made; this.lastButtonDone = Date.now() }
      }
    } finally {
      this.pumping = false
      if (this.revoked) this.queued.length = 0
      if (!this.queued.length) this.settle()
    }
  }

  /** Resolves once nothing of this window's input is queued or being put on. */
  private drained(): Promise<void> {
    if (!this.pumping && !this.queued.length) return Promise.resolve()
    return new Promise((r) => this.drainWaiters.push(r))
  }

  /** The queue is done: whoever waited goes on; a stream already ended stops being waited for. */
  private settle() {
    for (const r of this.drainWaiters.splice(0)) r()
    if (this.ended) this.untrackLane()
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
    // Input to the window: queued and put on in order by pump().
    if (m.input && typeof m.input === "object" && HANDS_OPS.has(String(m.input.op)) && !this.ended) {
      const { n, t, ...body } = m.input
      this.queued.push({ n, made: Number(t), body })
      if (!this.pumping) void this.pump()
    }
    if ("audio" in m) {
      if (m.audio) this.startAudio()
      else {
        this.wantAudio = false
        this.stopAudio()
      }
    }
  }

  end(code = 1000, reason = "") {
    if (this.ended) return
    this.ended = true
    // Access withdrawn: its queued input is dropped and nothing more goes on. Otherwise what was taken is still done.
    if (code === 4401) { this.revoked = true; this.queued.length = 0 }
    if (!this.pumping && !this.queued.length) this.settle()
    clearInterval(this.ticker)
    this.stopVideo()
    this.stopAudio()
    byDevice.get(this.device)?.delete(this)
    if (byDevice.get(this.device)?.size === 0) byDevice.delete(this.device)
    try {
      this.ws.close(code, reason)
    } catch {}
  }

  /**
   * agent-screens' card hosts copy pixels only while someone looks at the card (its card_watch.py): this stream grabs
   * the card's window itself, so the feed is told while it runs (every 2 s; at its start too). Never waits on it.
   */
  private lastWatching = 0
  private sayWatching() {
    this.lastWatching = Date.now()
    void feedCall({ op: "watching", card: this.cardId }, 3000).catch(() => {})
  }

  private tick() {
    if (this.video && !this.ended && Date.now() - this.lastWatching >= 2000) this.sayWatching()
    if (Date.now() - this.heard > SILENT_MS) return this.end(4001, "watch silent")
    const backlog = this.ws.getBufferedAmount()
    if (backlog > BACKLOG_CLOSE) return this.end(1013, "watch not reading")
    // Frames were skipped: once the queue has gone out, a new (lighter) stream starts with a whole picture.
    if (this.dropping && backlog < 64 * 1024 && this.want) return this.startVideo()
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
        if (reply?.ok === false) throw new Error(String(reply.error ?? "feed"))
        failures = 0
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
        if (!before || before.size[0] !== c.size[0] || before.size[1] !== c.size[1] || before.title !== c.title || before.url !== c.url || before.program !== c.program || before.xid !== c.xid) {
          this.text({ type: "card", size: c.size, title: c.title, program: c.program, window: c.xid, ...(c.url ? { url: c.url } : {}) })
        }
        if (!before && this.wantAudio && !this.audio) this.startAudio()
        // Another window (or kind) under this card: its sound is found again, never the old window's kept.
        else if (before && this.wantAudio && (before.xid !== c.xid || before.kind !== c.kind)) {
          this.stopAudio()
          this.startAudio()
        }
        const moved = before && (before.xid !== c.xid || before.onStage !== c.onStage || before.box.some((n, i) => n !== c.box[i]))
        if (moved && this.want) this.startVideo()
        else if (!before && this.want) this.startVideo()
      } catch (err) {
        if (this.ended) return
        // The window service is not answering: the connection ends (the watch connects again later and shows
        // still pictures meanwhile); not a failure of the picture itself.
        if (++failures >= 3) return this.end(1011, "feed unavailable")
        await Bun.sleep(1500)
      }
    }
  }

  // ---------------------------------------------------------------- picture

  private stopVideo() {
    const v = this.video
    this.video = undefined
    this.videoToken++
    try {
      v?.proc.kill("SIGKILL")
    } catch {}
    try {
      v?.udp.close()
    } catch {}
  }

  private startVideo() {
    if (this.want && this.card && !this.ended) this.sayWatching()      // the host draws the window as it is now
    const want = this.want
    const card = this.card
    if (!want || !card || this.ended) return
    if (!existsSync(WITH_PARENT[0])) return this.text({ type: "error", what: "video", error: NO_PARENT_GUARD })
    const screen = agentScreen()
    if (!screen) return this.text({ type: "error", what: "video", error: "找不到代理屏幕" })
    this.stopVideo()
    const token = this.videoToken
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
    const gen = (this.gen = (this.gen + 1) & 0xffff)
    // step: the quality step this link is on (0 full; higher after the link fell behind), for the watch's signal dots.
    const meta = { type: "video", gen, out: [ow, oh], crop: [cx, cy, cw, ch], size: [W, H], step: this.level }
    void (async () => {
      // ffmpeg sends RTP to a socket of this process on the loopback: each frame's end is marked.
      let source: number | undefined
      const frames = new RtpFrames(
        (au) => this.frame(token, au),
        () => token === this.videoToken && this.restartSoon(token),
      )
      let udp: Awaited<ReturnType<typeof Bun.udpSocket>>
      try {
        udp = await Bun.udpSocket({
          hostname: "127.0.0.1",
          port: 0,
          socket: {
            data(_s, buf, port, address) {
              // Only the ffmpeg this socket was made for (the first sender) is heard.
              if (address !== "127.0.0.1") return
              if (source === undefined) source = port
              if (port === source) frames.packet(new Uint8Array(buf))
            },
          },
        })
      } catch (err) {
        return this.text({ type: "error", what: "video", error: String(err).slice(0, 200) })
      }
      if (token !== this.videoToken || this.ended) return udp.close()
      const args = [
        ...WITH_PARENT, "ffmpeg", "-hide_banner", "-nostdin", "-loglevel", "error",
        "-f", "x11grab", "-draw_mouse", "0", "-framerate", String(fps), ...input,
        "-vf", filters.join(","), "-fps_mode", "vfr",
        "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-profile:v", "main",
        "-crf", String(level.crf), "-maxrate", String(bits), "-bufsize", String(Math.round(bits / 2)),
        // A key frame starts each stream; another every 30 s heals whatever a decoder may have got wrong.
        "-x264-params", "repeat-headers=1:keyint=infinite:scenecut=0:rc-lookahead=0", "-force_key_frames", "expr:gte(t,n_forced*30)",
        "-f", "rtp", "-payload_type", "96", "-rtpflags", "skip_rtcp", `rtp://127.0.0.1:${udp.port}?pkt_size=16384`,
      ]
      let proc: Subprocess<"ignore", "ignore", "pipe">
      try {
        proc = Bun.spawn(args, { stdin: "ignore", stdout: "ignore", stderr: "pipe", env: { PATH: "/usr/bin:/bin", DISPLAY: screen.display, XAUTHORITY: screen.auth } })
      } catch (err) {
        udp.close()
        return this.text({ type: "error", what: "video", error: String(err).slice(0, 200) })
      }
      this.video = { proc, udp }
      this.text(meta)
      const why = await tail(proc.stderr)
      const code = await proc.exited
      if (token === this.videoToken && !this.ended) {
        this.stopVideo()
        this.text({ type: "error", what: "video", error: why || `ffmpeg ${code}` })
      }
    })()
  }

  /** One frame of the stream [token]: to the watch, unless the link is behind. */
  private frame(token: number, au: Uint8Array) {
    if (token !== this.videoToken || this.ended) return
    if (this.dropping) return // until the link has caught up and the stream starts again (tick)
    const key = isKey(au)
    if (this.ws.getBufferedAmount() > BACKLOG_DROP && !key) {
      // The link is behind: nothing more of this stream; a lighter one starts once what is queued has gone out.
      this.dropping = true
      if (this.level < LEVELS.length - 1) this.level++
      this.calmSince = Date.now()
      return
    }
    this.binary(1, key ? 1 : 0, au)
  }

  /** A frame of stream [token] was damaged on its way here: a new stream (it begins with a key frame). */
  private restartSoon(token: number) {
    if (Date.now() - this.restartAt < 1000) return void setTimeout(() => token === this.videoToken && this.startVideo(), 1000)
    this.startVideo()
  }

  // ---------------------------------------------------------------- sound

  private stopAudio() {
    const a = this.audio
    this.audio = undefined
    this.audioToken++
    a?.tap.stop()
    try {
      a?.enc.kill("SIGKILL")
    } catch {}
  }

  /** The window's own sound only (sound.ts): its programs' streams, linked to a recorder of this session. */
  private startAudio() {
    this.wantAudio = true
    if (this.audio || this.ended) return
    if (!existsSync(WITH_PARENT[0])) return this.text({ type: "error", what: "audio", error: NO_PARENT_GUARD })
    const card = this.card
    if (!card) return // known in a moment (follow): started then
    const token = ++this.audioToken
    void (async () => {
      const source = await sourceOf(this.cardId, card.kind, agentScreen(), card.xid).catch(() => undefined)
      // Looked up for a window that is no longer this card's: given up (a new lookup is under way).
      if (token !== this.audioToken || this.ended || !this.wantAudio || this.card?.xid !== card.xid) return
      if (!source) {
        // Not (yet) to be told (a window just opening, its program not up): said once, and looked for again shortly
        // while the same window is wanted with sound.
        if (!this.unknownSaid) {
          this.unknownSaid = true
          this.text({ type: "error", what: "audio", error: "分不出这个窗口自己的声音" })
        }
        setTimeout(() => {
          if (token === this.audioToken && this.wantAudio && !this.audio && !this.ended && this.card?.xid === card.xid) this.startAudio()
        }, 3000)
        return
      }
      this.unknownSaid = false
      const args = [
        ...WITH_PARENT, "ffmpeg", "-hide_banner", "-loglevel", "error",
        "-f", "s16le", "-ar", "48000", "-ac", "1", "-i", "pipe:0",
        // Mono at 40 kb/s in 40 ms frames: clear on a watch speaker or earbuds, 25 messages a second.
        "-c:a", "libopus", "-b:a", "40k", "-vbr", "on", "-application", "audio", "-frame_duration", "40",
        "-f", "ogg", "-page_duration", "40000", "-flush_packets", "1", "pipe:1",
      ]
      let enc: Subprocess<"pipe", "pipe", "pipe">
      try {
        enc = Bun.spawn(args, { stdin: "pipe", stdout: "pipe", stderr: "pipe", env: { PATH: "/usr/bin:/bin" } })
      } catch (err) {
        return this.text({ type: "error", what: "audio", error: String(err).slice(0, 200) })
      }
      const tap = new Tap(
        source, WITH_PARENT,
        (pcm) => {
          if (this.audio?.enc !== enc) return
          try {
            enc.stdin.write(pcm)
            enc.stdin.flush()
          } catch {}
        },
        (why) => {
          if (this.audio?.enc === enc && !this.ended) {
            this.stopAudio()
            this.text({ type: "error", what: "audio", error: why })
            // Tried again in a while, whose the sound is found anew (one bad moment does not silence the window for good).
            setTimeout(() => { if (this.wantAudio && !this.audio && !this.ended) this.startAudio() }, 5000)
          }
        },
      )
      this.audio = { enc, tap }
      try {
        tap.start()
      } catch (err) {
        // No recorder (pw-record missing, no process to be had): nothing of this sound is left running.
        this.stopAudio()
        return this.text({ type: "error", what: "audio", error: `录音开不起来：${String(err).slice(0, 160)}` })
      }
      let n = 0
      const packets = new OggPackets((p) => {
        if (this.audio?.enc !== enc || this.ended) return
        n++
        if (n === 1) return this.text({ type: "audio", head: Buffer.from(p).toString("base64"), rate: 48000, channels: 1 })
        if (n === 2) return // OpusTags
        // Digital silence (nothing playing) is a packet of a few bytes (measured: 5 at 40 ms; even a -70 dB tone is
        // 95 and up): not sent; the watch plays silence for what does not come.
        if (p.length <= 12) return
        if (this.ws.getBufferedAmount() > BACKLOG_CLOSE / 4) return
        this.binary(2, 0, p)
      })
      void pump(enc.stdout, (c) => packets.push(c))
      const why = await tail(enc.stderr)
      const code = await enc.exited
      if (this.audio?.enc === enc && !this.ended) {
        this.stopAudio()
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
