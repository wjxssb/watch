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

/** The pointer actions that must share one connection (a button held from one request to the next). */
export function holdsHands(body: any): boolean {
  return body?.op === "pointer" && (body.action === "down" || body.action === "move" || body.action === "up")
}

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

/**
 * Whether [device] has a held connection for [card] now: its keys, text and other pointer actions then go on it too,
 * in order with the mouse (the feed refuses input from another connection while this one holds a button, so Escape
 * could not cancel a drag).
 */
export function hasHands(device: string, card: unknown): boolean {
  const h = byKey.get(`${device}\u0000${String(card ?? "")}`)
  return !!h && !h.closed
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

/** Closes every held connection of [device] (its access withdrawn): what they held is let go of. */
export function dropHands(device: string) {
  for (const [key, h] of byKey) if (key.startsWith(`${device}\u0000`)) h.end(new Error("device_gone"))
}
