// The windows open on the PC's own desktop (scripts/desktop-windows.py): the watch's 工作台 lists them all, not only the
// ones it has opened, and opens one into the side panel (which shows that very window, never a second copy).
import { join } from "node:path"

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

/** One listing at a time, shared by every caller that asks while it runs, and kept for a second. */
let listing: { at: number; body: Promise<unknown> } | null = null

export async function desktopWindows(): Promise<unknown> {
  const now = Date.now()
  if (listing && now - listing.at < 1000) return listing.body
  const body = run([], 5000).then(({ code, out }) => {
    try {
      const r = JSON.parse(out)
      if (code === 0 && r && Array.isArray(r.windows)) return r
    } catch {}
    return { known: false, windows: [] }
  })
  listing = { at: now, body }
  return body
}

export async function desktopRoute(path: string, req: Request): Promise<Response | null> {
  if (path === "/watch/desktop/windows" && req.method === "GET") return json(await desktopWindows())
  if (path === "/watch/desktop/activate" && req.method === "POST") {
    let window = ""
    try { window = String(((await req.json()) as any)?.window ?? "") } catch {}
    if (!/^0x[0-9a-f]{1,8}$/i.test(window)) return json({ ok: false, error: "bad_window" }, 400)
    const { code } = await run(["activate", window], 3000)
    listing = null                                   // the order changed: the next listing is a fresh one
    return json({ ok: code === 0 }, code === 0 ? 200 : 409)
  }
  return null
}
