import { expect, test } from "bun:test"
import { mkdtempSync, writeFileSync, rmSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { animatedKind, animatedThumbnail, convert } from "./thumb"

async function make(args: string[]): Promise<Uint8Array> {
  const out = await convert(["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", ...args])
  expect(out).toBeDefined()
  return out!
}

const gif = () => make(["-f", "lavfi", "-i", "testsrc2=size=900x600:rate=10", "-frames:v", "12", "-f", "gif", "pipe:1"])

/** Frames and canvas of a WebP, as ImageMagick reads it. */
async function frames(webp: Uint8Array): Promise<{ count: number; w: number; h: number }> {
  const out = new TextDecoder().decode(await convert(["identify", "-format", "%W %H\\n", "webp:-"], webp))
  const lines = out.trim().split("\n")
  const [w, h] = lines[0].split(" ").map(Number)
  return { count: lines.length, w, h }
}

test("GIF and animated WebP are told apart from still pictures by their first bytes", async () => {
  const g = await gif()
  expect(animatedKind(g)).toBe("gif")
  const anim = (await animatedThumbnail({ bytes: g }, 480))!
  expect(animatedKind(anim)).toBe("webp")
  const still = await make(["-f", "lavfi", "-i", "testsrc2=size=64x64", "-frames:v", "1", "-c:v", "libwebp", "-f", "webp", "pipe:1"])
  expect(animatedKind(still)).toBeUndefined()
  const png = await make(["-f", "lavfi", "-i", "testsrc2=size=64x64", "-frames:v", "1", "-f", "image2pipe", "-c:v", "png", "pipe:1"])
  expect(animatedKind(png)).toBeUndefined()
  expect(await animatedThumbnail({ bytes: png }, 480)).toBeUndefined()
})

test("a GIF becomes an animated WebP with all its frames, shrunk to the size asked", async () => {
  const out = (await animatedThumbnail({ bytes: await gif() }, 300))!
  const f = await frames(out)
  expect(f.count).toBe(12)
  expect(Math.max(f.w, f.h)).toBe(300)
})

test("a small GIF is not enlarged, and a file on disk works like posted bytes", async () => {
  const dir = mkdtempSync(join(tmpdir(), "thumb-test-"))
  try {
    const small = await make(["-f", "lavfi", "-i", "testsrc2=size=120x80:rate=10", "-frames:v", "5", "-f", "gif", "pipe:1"])
    const file = join(dir, "a b,c.gif")
    writeFileSync(file, small)
    const f = await frames((await animatedThumbnail({ path: file }, 480))!)
    expect(f).toEqual({ count: 5, w: 120, h: 80 })
  } finally {
    rmSync(dir, { recursive: true, force: true })
  }
})

test("an animated WebP stays animated and is shrunk", async () => {
  const webp = (await animatedThumbnail({ bytes: await gif() }, 640))!
  const out = (await animatedThumbnail({ bytes: webp }, 200))!
  expect(animatedKind(out)).toBe("webp")
  const f = await frames(out)
  expect(f.count).toBe(12)
  expect(Math.max(f.w, f.h)).toBe(200)
})

test("bytes that are not a picture give no animated result (the still path answers)", async () => {
  expect(await animatedThumbnail({ bytes: new TextEncoder().encode("GIF89a but not really a picture") }, 480)).toBeUndefined()
})
