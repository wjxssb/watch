// The windows open on the PC's own desktop (scripts/desktop-windows.py): the watch's 工作台 lists them all, not only the
// ones it has opened, and opens one into the side panel (which shows that very window, never a second copy).
import { join } from "node:path"
import { readFileSync } from "node:fs"
import { homedir } from "node:os"
import { feedCall } from "./docs"

const SCRIPT = join(import.meta.dir, "../../scripts/desktop-windows.py")
const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } })

async function run(args: string[], timeoutMs: number): Promise<{ code: number; out: string }> {
  try {
    const p = Bun.spawn(["/usr/bin/python3", "-I", SCRIPT, ...args], { stdout: "pipe", stderr: "ignore", stdin: "ignore" })
    const timer = setTimeout(() => p.kill(), timeoutMs)
    const out = await new Response(p.stdout).text()
    const code = await p.exited
    clearTimeout(timer)
    return { code, out }
  } catch {
    return { code: -1, out: "" }
  }
}

/** One listing at a time: every caller while it runs shares it, and its answer is kept for a second after it came. */
let inflight: Promise<unknown> | null = null
let kept: { at: number; body: unknown } | null = null

export async function desktopWindows(): Promise<unknown> {
  if (kept && Date.now() - kept.at < 1000) return kept.body
  if (inflight) return inflight
  inflight = run([], 5000).then(({ code, out }) => {
    try {
      const r = JSON.parse(out)
      if (code === 0 && r && Array.isArray(r.windows)) return r
    } catch {}
    return { known: false, windows: [] }
  }).then((body) => {
    kept = { at: Date.now(), body }
    return body
  }).finally(() => { inflight = null })
  return inflight
}

const CARDS_DIR = join(process.env.XDG_STATE_HOME || join(homedir(), ".local/state"), "opencode-agent-screens", "cards")

/** The desktop window a side-panel card mirrors ("0x…"), "" when it shows none or is not known. */
function mirroredWindow(card: string): string {
  if (!/^[A-Za-z0-9_.:-]{1,80}$/.test(card)) return ""
  try {
    const w = JSON.parse(readFileSync(join(CARDS_DIR, card, "card.json"), "utf8"))?.desktop_window
    return typeof w === "number" ? "0x" + w.toString(16) : ""
  } catch { return "" }
}

/**
 * Opens one window of the desktop in the side panel: it is made the active window (so the panel, which takes a program's
 * active window, takes this one; a window gone since the list was read fails here and nothing is opened in its place),
 * the program is opened as the wearer's own, and the card that came back is checked against the window asked for.
 * `exact: false` says the panel showed another window of the program (focus moved on the PC in between).
 */
async function openWindow(body: any): Promise<Response> {
  const window = String(body?.window ?? "").toLowerCase()
  const app = String(body?.app ?? "")
  const width = Number(body?.width), height = Number(body?.height)
  if (!/^0x[0-9a-f]{1,8}$/.test(window) || !/^[A-Za-z0-9_.@+-]{1,200}$/.test(app)) return json({ error: "bad_request", message: "No such window" }, 400)
  const activated = await run(["activate", window], 3000)
  kept = null
  if (activated.code !== 0) return json({ error: "gone", message: "That window is no longer open on the PC" }, 409)
  let reply: any
  try {
    reply = (await feedCall({
      op: "open_app", desktop_id: app, opener: "user",
      ...(Number.isInteger(width) && width >= 200 && width <= 4096 ? { width } : {}),
      ...(Number.isInteger(height) && height >= 200 && height <= 4096 ? { height } : {}),
      ...(typeof body?.session === "string" && body.session ? { session: body.session } : {}),
    }, 45_000)).reply
  } catch (e) {
    return json({ error: "feed", message: "The side panel did not answer" }, 502)
  }
  const card = reply?.card
  if (!reply?.ok || typeof card?.id !== "string") return json({ error: reply?.code || "refused", message: reply?.error || "The side panel did not open it" }, 409)
  const shown = mirroredWindow(card.id)
  return json({ ok: true, card, exact: shown === "" || shown === window, attached: reply.attached === true })
}

export async function desktopRoute(path: string, req: Request): Promise<Response | null> {
  if (path === "/watch/desktop/windows" && req.method === "GET") return json(await desktopWindows())
  if (path === "/watch/desktop/open" && req.method === "POST") {
    let body: any = null
    try { body = await req.json() } catch {}
    return openWindow(body)
  }
  if (path === "/watch/desktop/activate" && req.method === "POST") {
    let window = ""
    try { window = String(((await req.json()) as any)?.window ?? "") } catch {}
    if (!/^0x[0-9a-f]{1,8}$/i.test(window)) return json({ ok: false, error: "bad_window" }, 400)
    const { code } = await run(["activate", window], 3000)
    kept = null                                      // the order changed: the next listing is a fresh one
    return json({ ok: code === 0 }, code === 0 ? 200 : 409)
  }
  return null
}
