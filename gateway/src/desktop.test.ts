import { expect, test } from "bun:test"
import { desktopRoute } from "./desktop"

test("lists the desktop's windows as JSON, read only", async () => {
  const r = await desktopRoute("/watch/desktop/windows", new Request("http://x/watch/desktop/windows"))
  expect(r?.status).toBe(200)
  const body: any = await r!.json()
  expect(typeof body.known).toBe("boolean")
  expect(Array.isArray(body.windows)).toBe(true)
  for (const w of body.windows) {
    expect(w.window).toMatch(/^0x[0-9a-f]+$/)
    expect(typeof w.openable).toBe("boolean")
  }
})

test("refuses a window that is not a window id", async () => {
  const r = await desktopRoute("/watch/desktop/activate", new Request("http://x/", { method: "POST", body: JSON.stringify({ window: "; rm -rf /" }) }))
  expect(r?.status).toBe(400)
})

test("leaves other paths to the rest of the gateway", async () => {
  expect(await desktopRoute("/watch/desktop/other", new Request("http://x/"))).toBeNull()
})

test("opens nothing for a malformed window or program", async () => {
  for (const body of [{ window: "0xZZ", app: "x" }, { window: "0x1", app: "a b; rm" }, {}]) {
    const r = await desktopRoute("/watch/desktop/open", new Request("http://x/", { method: "POST", body: JSON.stringify(body) }))
    expect(r?.status).toBe(400)
  }
})

