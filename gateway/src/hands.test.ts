import { afterAll, expect, test } from "bun:test"
import { createServer, type Socket } from "node:net"
import { mkdtempSync, rmSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { HANDS_OPS, dropHands, handsCall, handsTuning, laneCall, laneDrained, laneInput } from "./hands"

// A stand-in for the agent-screens feed: one JSON line per request, answered in order (a request may ask to be slow);
// what a connection holds is let go of when it closes (as screen_feed.py does).
const dir = mkdtempSync(join(tmpdir(), "ocw-hands-"))
const path = join(dir, "feed.sock")
let connections = 0
const held = new Set<string>()
const log: { what: string; at: number }[] = []
const server = createServer((sock: Socket) => {
  const id = ++connections
  const mine = new Set<string>()
  let buf = ""
  let busy: Promise<void> = Promise.resolve()
  sock.on("data", (d) => {
    buf += d.toString()
    let nl: number
    while ((nl = buf.indexOf("\n")) >= 0) {
      const req = JSON.parse(buf.slice(0, nl))
      buf = buf.slice(nl + 1)
      busy = busy.then(async () => {
        if (req.slow) await Bun.sleep(req.slow)
        const key = `${req.card}:${req.button ?? 1}`
        if (req.action === "down") { held.add(key); mine.add(key) }
        if (req.action === "up") { held.delete(key); mine.delete(key) }
        log.push({ what: req.tag ?? req.action ?? req.op, at: Date.now() })
        if (!sock.destroyed) sock.write(JSON.stringify({ ok: true, conn: id }) + "\n")
      })
    }
  })
  // As the feed: the request being done finishes, then what the connection held is let go of.
  sock.on("close", () => { busy = busy.then(() => { for (const k of mine) held.delete(k) }) })
})
await new Promise<void>((r) => server.listen(path, r))
afterAll(() => { server.close(); rmSync(dir, { recursive: true, force: true }) })

const p = (action: string, card = "c1", more: Record<string, unknown> = {}) => ({ op: "pointer", card, action, x: 0.5, y: 0.5, unit: "fraction", button: 1, ...more })
const after = (n: number) => log.slice(n).map((e) => e.what)

test("pointer, keys and text are the input that goes in a window's line; pictures do not", () => {
  expect(HANDS_OPS.has("pointer") && HANDS_OPS.has("key") && HANDS_OPS.has("text")).toBe(true)
  expect(HANDS_OPS.has("card") || HANDS_OPS.has("navigate")).toBe(false)
})

test("a held button stays held across requests: down, moves and up go on one connection", async () => {
  const a = await laneCall("w1", p("down"), path)
  expect(held.has("c1:1")).toBe(true)
  const b = await laneCall("w1", p("move"), path)
  expect(held.has("c1:1")).toBe(true)                 // a connection per request would have let go here
  const c = await laneCall("w1", p("up"), path)
  expect(held.has("c1:1")).toBe(false)
  expect(new Set([a.conn, b.conn, c.conn]).size).toBe(1)
  dropHands("w1")
})

test("one line per watch and window: what came first is done first, whichever way it came", async () => {
  const start = log.length
  const answers: string[] = []
  laneInput("w2", { ...p("down", "c2"), tag: "A", slow: 150 }, NaN, () => answers.push("A"), path)   // the socket's, slow
  laneInput("w2", { op: "key", card: "c2", key: "x", tag: "B" }, NaN, () => answers.push("B"), path)
  const c = laneCall("w2", { op: "text", card: "c2", text: "y", tag: "C" }, path)                  // a request after
  expect(await laneDrained("w2", "c2", 20)).toBe(false)                                            // still being done
  await c
  expect(after(start)).toEqual(["A", "B", "C"])
  expect(await laneDrained("w2", "c2", 100)).toBe(true)
  dropHands("w2")
})

test("a move with a newer move behind it is skipped (a drag never falls behind); presses never are", async () => {
  const start = log.length
  const done: Promise<any>[] = []
  done.push(laneCall("w3", { ...p("down", "c3"), slow: 80 }, path))
  for (let i = 0; i < 10; i++) done.push(laneCall("w3", p("move", "c3", { tag: `m${i}` }), path))
  done.push(laneCall("w3", p("up", "c3"), path))
  await Promise.all(done)
  expect(after(start)).toEqual(["down", "m9", "up"])
  dropHands("w3")
})

test("button presses that arrive bunched keep the spacing they were made with", async () => {
  const start = log.length
  const answers: Promise<void>[] = []
  const t0 = 1_000_000
  for (const [i, a] of ["down", "up", "down", "up"].entries())
    answers.push(new Promise((r) => laneInput("w4", p(a, "c4"), t0 + i * 60, () => r(), path)))
  await Promise.all(answers)
  const at = log.slice(start).map((e) => e.at)
  for (let i = 1; i < at.length; i++) expect(at[i] - at[i - 1]).toBeGreaterThanOrEqual(50)
  dropHands("w4")
})

test("withdrawing a watch empties its lines: nothing queued goes on", async () => {
  const start = log.length
  const answers: any[] = []
  laneInput("w5", { ...p("down", "c5"), tag: "first", slow: 100 }, NaN, (r) => answers.push(r), path)
  laneInput("w5", { ...p("up", "c5"), tag: "second" }, NaN, (r) => answers.push(r), path)
  await Bun.sleep(20)
  dropHands("w5")
  await Bun.sleep(200)
  expect(after(start)).not.toContain("second")
  expect(answers.some((r) => r.ok === false)).toBe(true)
  expect(held.has("c5:1")).toBe(false)
})

test("a watch gone mid-drag: the idle connection closes and lets go of the button", async () => {
  handsTuning.idleMs = 150
  await handsCall("w6", p("down", "c6"), 2000, path)
  expect(held.has("c6:1")).toBe(true)
  await Bun.sleep(400)
  expect(held.has("c6:1")).toBe(false)
  handsTuning.idleMs = 15_000
  dropHands("w6")
})
