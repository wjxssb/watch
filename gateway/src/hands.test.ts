import { afterAll, expect, test } from "bun:test"
import { createServer, type Socket } from "node:net"
import { mkdtempSync, rmSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { HANDS_OPS, dropHands, handsCall, handsTuning, hasHands, holdsHands, laneDrained, trackLane } from "./hands"

// A stand-in for the agent-screens feed: one JSON line per request, answered in order; what a connection holds is let
// go of when it closes (as screen_feed.py does).
const dir = mkdtempSync(join(tmpdir(), "ocw-hands-"))
const path = join(dir, "feed.sock")
let connections = 0
const held = new Set<string>()
const log: string[] = []
const server = createServer((sock: Socket) => {
  const id = ++connections
  const mine = new Set<string>()
  let buf = ""
  sock.on("data", (d) => {
    buf += d.toString()
    let nl: number
    while ((nl = buf.indexOf("\n")) >= 0) {
      const req = JSON.parse(buf.slice(0, nl))
      buf = buf.slice(nl + 1)
      const key = `${req.card}:${req.button ?? 1}`
      if (req.action === "down") { held.add(key); mine.add(key) }
      if (req.action === "up") { held.delete(key); mine.delete(key) }
      log.push(`${id} ${req.action}`)
      sock.write(JSON.stringify({ ok: true, at: [req.x, req.y], conn: id }) + "\n")
    }
  })
  sock.on("close", () => { for (const k of mine) { held.delete(k); log.push(`${id} let-go ${k}`) } })
})
await new Promise<void>((r) => server.listen(path, r))
afterAll(() => { server.close(); rmSync(dir, { recursive: true, force: true }) })

const p = (action: string, card = "c1", x = 0.5) => ({ op: "pointer", card, action, x, y: 0.5, unit: "fraction", button: 1 })

test("only down, move and up of the pointer share the held connection", () => {
  expect(holdsHands(p("down"))).toBe(true)
  expect(holdsHands(p("move"))).toBe(true)
  expect(holdsHands(p("up"))).toBe(true)
  expect(holdsHands(p("click"))).toBe(false)
  expect(holdsHands(p("scroll"))).toBe(false)
  expect(holdsHands({ op: "key", card: "c1", key: "a" })).toBe(false)
})

test("a held button stays held across requests: down, moves and up go on one connection", async () => {
  const a = await handsCall("w1", p("down"), 2000, path)
  expect(held.has("c1:1")).toBe(true)
  const b = await handsCall("w1", p("move", "c1", 0.6), 2000, path)
  expect(held.has("c1:1")).toBe(true)                 // a connection per request would have let go here
  const c = await handsCall("w1", p("up", "c1", 0.7), 2000, path)
  expect(held.has("c1:1")).toBe(false)
  expect(new Set([a.conn, b.conn, c.conn]).size).toBe(1)
})

test("another watch or another window has a connection of its own", async () => {
  const a = await handsCall("w1", p("down", "c2"), 2000, path)
  const b = await handsCall("w2", p("down", "c2"), 2000, path)
  const c = await handsCall("w1", p("down", "c3"), 2000, path)
  expect(new Set([a.conn, b.conn, c.conn]).size).toBe(3)
  dropHands("w1"); dropHands("w2")
  await Bun.sleep(50)
})

test("a watch gone mid-drag: the idle connection closes and lets go of the button", async () => {
  handsTuning.idleMs = 150
  await handsCall("w3", p("down", "c4"), 2000, path)
  expect(held.has("c4:1")).toBe(true)
  await Bun.sleep(400)
  expect(held.has("c4:1")).toBe(false)
  // The next press opens a fresh connection and works.
  const r = await handsCall("w3", p("down", "c4"), 2000, path)
  expect(r.ok).toBe(true)
  expect(held.has("c4:1")).toBe(true)
  dropHands("w3")
  await Bun.sleep(50)
  expect(held.has("c4:1")).toBe(false)
  handsTuning.idleMs = 15_000
})

test("while a watch holds a window's connection, its keys follow on it (in order with the mouse)", async () => {
  expect(hasHands("w4", "c5")).toBe(false)
  const a = await handsCall("w4", p("down", "c5"), 2000, path)
  expect(hasHands("w4", "c5")).toBe(true)
  expect(hasHands("w4", "c6")).toBe(false)
  expect(HANDS_OPS.has("key") && HANDS_OPS.has("text") && !HANDS_OPS.has("card")).toBe(true)
  const k = await handsCall("w4", { op: "key", card: "c5", key: "Escape" }, 2000, path)
  expect(k.conn).toBe(a.conn)
  await handsCall("w4", p("up", "c5"), 2000, path)
  dropHands("w4")
  await Bun.sleep(50)
  expect(hasHands("w4", "c5")).toBe(false)
})

test("a request for a window waits until the input queued for it is done (never overtaking it)", async () => {
  expect(await laneDrained("w5", "c7", 100)).toBe(true)          // nothing queued: at once
  let finish = () => {}
  const queue = new Promise<void>((r) => (finish = r))
  const untrack = trackLane("w5", "c7", () => queue)
  expect(await laneDrained("w5", "c8", 100)).toBe(true)          // another window: not held
  expect(await laneDrained("w5", "c7", 80)).toBe(false)          // still queued: not yet
  const waiting = laneDrained("w5", "c7", 2000)
  setTimeout(finish, 50)
  expect(await waiting).toBe(true)
  untrack()
  expect(await laneDrained("w5", "c7", 50)).toBe(true)
})
