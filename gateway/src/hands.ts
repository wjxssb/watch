// A watch's mouse button held on a window: its down, its moves and its up go through one connection to the
// agent-screens feed kept for that watch and window. The feed lets go of everything a connection held the moment the
// connection closes (screen_feed.py, Handler.finish), so a "down" sent on a connection of its own (feedCall) would be
// undone at once. The connection is closed after handsTuning.idleMs (15 s) with nothing sent on it, and that closing lets go of
// whatever is still held: a watch that went away in the middle of a drag never leaves a button down for long.

import { connect, type Socket } from "node:net"

/** How long a held connection stays with nothing sent on it (changed by tests only). */
export const handsTuning = { idleMs: 15_000 }

type Waiting = { done: (reply: any) => void; fail: (err: Error) => void; timer: ReturnType<typeof setTimeout> }
type Hands = { sock: Socket; buf: Buffer; waiting: Waiting[]; idle?: ReturnType<typeof setTimeout>; closed: boolean; end: (err: Error) => void }

const byKey = new Map<string, Hands>()

function open(key: string, socketPath: string): Hands {
  const sock = connect(socketPath)
  const h: Hands = { sock, buf: Buffer.alloc(0), waiting: [], closed: false, end: () => {} }
  h.end = (err: Error) => {
    if (h.closed) return
    h.closed = true
    if (byKey.get(key) === h) byKey.delete(key)
    clearTimeout(h.idle)
    for (const w of h.waiting.splice(0)) {
      clearTimeout(w.timer)
      w.fail(err)
    }
    sock.destroy()
  }
  sock.on("data", (chunk: Buffer) => {
    h.buf = h.buf.length ? Buffer.concat([h.buf, chunk]) : chunk
    let nl: number
    // One JSON line answers each request, in order (pointer answers carry no bytes after them).
    while ((nl = h.buf.indexOf(10)) >= 0) {
      const line = h.buf.subarray(0, nl)
      h.buf = h.buf.subarray(nl + 1)
      const w = h.waiting.shift()
      if (!w) continue
      clearTimeout(w.timer)
      try {
        w.done(JSON.parse(line.toString("utf8")))
      } catch {
        w.fail(new Error("feed_bad_reply"))
      }
    }
  })
  sock.on("error", (err) => h.end(err instanceof Error ? err : new Error(String(err))))
  sock.on("close", () => h.end(new Error("feed_closed")))
  return h
}

/** The ops that may go on a held connection (one JSON line back, no bytes after it). */
export const HANDS_OPS = new Set(["pointer", "key", "text"])

/** Sends [request] on the held connection of [device] for its window (opened when there is none), and its answer. */
export function handsCall(device: string, request: Record<string, unknown>, timeoutMs: number, socketPath: string): Promise<any> {
  const key = `${device}\u0000${String(request.card ?? "")}`
  let h = byKey.get(key)
  if (!h || h.closed) byKey.set(key, (h = open(key, socketPath)))
  const hands = h
  clearTimeout(hands.idle)
  return new Promise<any>((done, fail) => {
    // No answer in time: the connection is given up (which lets go of what it held), never left half-read.
    const timer = setTimeout(() => hands.end(new Error("feed_timeout")), timeoutMs)
    hands.waiting.push({
      done: (reply) => {
        if (!hands.closed && hands.waiting.length === 0) hands.idle = setTimeout(() => hands.end(new Error("idle")), handsTuning.idleMs)
        done(reply)
      },
      fail,
      timer,
    })
    hands.sock.write(JSON.stringify(request) + "\n")
  })
}

// ------------------------------------------------------------------ one input line per watch and window
// A watch's input to a window comes over its live socket (live.ts) or, when that socket is not up, as requests
// (docs.ts). Both go into one line per watch and window, put on one at a time, each once the one before is done, in
// the order they came: nothing overtakes a click taken earlier, whichever way it came, across reconnects too. Input
// taken is done even after the watch left the window; withdrawing the watch's access empties its lines.
// A button's press or release (what makes a double-click) goes on as far after the last one as it was made, up to
// INPUT_GAP_MS, counted from when that one was done (the feed may take a while over a press, staging its window: the
// clicks after it are not squeezed together). Moves, keys and text go on as they come; a move with a newer move right
// behind it is skipped (answered), so a drag never falls behind.

/** The longest pause kept between two button presses/releases that arrived together (a double-click's are closer). */
export const INPUT_GAP_MS = 600

/**
 * How long a button press/release made at [made] (the watch's clock) waits before going on, the last one having been
 * made at [lastMade] and done at [lastDone] (here, at [now]): as far after it as it was made, up to INPUT_GAP_MS.
 */
export function buttonWait(made: number, lastMade: number, lastDone: number, now: number): number {
  return Math.max(0, lastDone + Math.min(INPUT_GAP_MS, Math.max(0, made - lastMade)) - now)
}

type Item = { body: Record<string, unknown>; made: number; answer: (reply: any) => void }
type Lane = { key: string; device: string; queue: Item[]; pumping: boolean; dead: boolean; lastButtonMade?: number; lastButtonDone: number; waiters: (() => void)[] }
const lanes = new Map<string, Lane>()

function laneOf(device: string, card: unknown): Lane {
  const key = `${device}\u0000${String(card ?? "")}`
  let lane = lanes.get(key)
  if (!lane) lanes.set(key, (lane = { key, device, queue: [], pumping: false, dead: false, lastButtonDone: 0, waiters: [] }))
  return lane
}

/**
 * Puts [body] (a pointer action, a key, text) for its window in [device]'s line; [answer] gets the feed's reply, or
 * {ok: false, error} when it could not be done. [made]: when the watch made it (its clock; NaN: not known, not paced).
 */
export function laneInput(device: string, body: Record<string, unknown>, made: number, answer: (reply: any) => void, socketPath: string) {
  const lane = laneOf(device, body.card)
  lane.queue.push({ body, made, answer })
  if (!lane.pumping) void pump(lane, socketPath)
}

/** The same, waiting for its reply (a request). */
export function laneCall(device: string, body: Record<string, unknown>, socketPath: string): Promise<any> {
  return new Promise((answer) => laneInput(device, body, NaN, answer, socketPath))
}

async function pump(lane: Lane, socketPath: string) {
  lane.pumping = true
  try {
    while (lane.queue.length && !lane.dead) {
      const { body, made, answer } = lane.queue.shift()!
      const isMove = (b: any) => b?.op === "pointer" && b.action === "move"
      if (isMove(body) && isMove(lane.queue[0]?.body)) { answer({ ok: true, skipped: true }); continue }
      const button = body.op === "pointer" && (body.action === "down" || body.action === "up" || body.action === "click")
      if (button && Number.isFinite(made) && lane.lastButtonMade !== undefined) {
        const wait = buttonWait(made, lane.lastButtonMade, lane.lastButtonDone, Date.now())
        if (wait > 0) await Bun.sleep(wait)
      }
      if (lane.dead) { answer({ ok: false, error: "device_gone" }); break }
      try {
        answer(await handsCall(lane.device, body, 20_000, socketPath))
      } catch (err) {
        answer({ ok: false, error: String((err as Error)?.message ?? err) })
      }
      if (button && Number.isFinite(made)) { lane.lastButtonMade = made; lane.lastButtonDone = Date.now() }
    }
  } finally {
    lane.pumping = false
    if (lane.dead) for (const item of lane.queue.splice(0)) item.answer({ ok: false, error: "device_gone" })
    if (!lane.queue.length) {
      for (const r of lane.waiters.splice(0)) r()
      // An idle line is forgotten (its pacing too: the next click starts afresh).
      if (lanes.get(lane.key) === lane) lanes.delete(lane.key)
    }
  }
}

/** Waits until the input in [device]'s line for window [card] is done (false: still not after [timeoutMs]). */
export async function laneDrained(device: string, card: unknown, timeoutMs: number): Promise<boolean> {
  const lane = lanes.get(`${device}\u0000${String(card ?? "")}`)
  if (!lane || (!lane.pumping && !lane.queue.length)) return true
  let timer: ReturnType<typeof setTimeout> | undefined
  const late = new Promise<false>((r) => (timer = setTimeout(() => r(false), timeoutMs)))
  const done = new Promise<true>((r) => lane.waiters.push(() => r(true)))
  try {
    return await Promise.race([done, late])
  } finally {
    clearTimeout(timer)
  }
}

/** Closes every held connection of [device] (its access withdrawn): what they held is let go of. */
export function dropHands(device: string) {
  // Its lines first (nothing queued goes on, nor anything still waiting to), then its connections.
  for (const [key, lane] of lanes) if (key.startsWith(`${device}\u0000`)) {
    lane.dead = true
    if (!lane.pumping) for (const item of lane.queue.splice(0)) item.answer({ ok: false, error: "device_gone" })
    lanes.delete(key)
  }
  for (const [key, h] of byKey) if (key.startsWith(`${device}\u0000`)) h.end(new Error("device_gone"))
}
