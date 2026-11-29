import { expect, test } from "bun:test"
import { AccessUnits, OggPackets, isKey } from "./live"

async function ffmpeg(args: string[]): Promise<Uint8Array> {
  const p = Bun.spawn(["ffmpeg", "-hide_banner", "-loglevel", "error", ...args], { stdout: "pipe", stderr: "pipe" })
  const out = new Uint8Array(await new Response(p.stdout).arrayBuffer())
  expect(await p.exited).toBe(0)
  return out
}

test("H.264 with delimiters splits into one message per frame, the first a key frame", async () => {
  const raw = await ffmpeg([
    "-f", "lavfi", "-i", "testsrc2=size=320x240:rate=30", "-frames:v", "45",
    "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency",
    "-x264-params", "repeat-headers=1:aud=1:keyint=infinite:scenecut=0", "-f", "h264", "pipe:1",
  ])
  const units: Uint8Array[] = []
  const au = new AccessUnits((u) => units.push(u))
  // Arbitrary chunking, as a pipe delivers it.
  for (let i = 0; i < raw.length; i += 1777) au.push(raw.subarray(i, i + 1777))
  au.flush()
  expect(units.length).toBe(45)
  expect(isKey(units[0])).toBe(true)
  expect(units.slice(1).filter(isKey).length).toBe(0)
  expect(units.reduce((n, u) => n + u.length, 0)).toBe(raw.length)
})

test("the last frame is sent after a short pause, without waiting for the next one", async () => {
  const raw = await ffmpeg([
    "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=30", "-frames:v", "2",
    "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency", "-x264-params", "aud=1", "-f", "h264", "pipe:1",
  ])
  const units: Uint8Array[] = []
  const au = new AccessUnits((u) => units.push(u))
  au.push(raw)
  expect(units.length).toBe(1)
  await Bun.sleep(20)
  expect(units.length).toBe(2)
})

test("Ogg Opus pages give the header, the tags, then sound packets", async () => {
  const raw = await ffmpeg([
    "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000", "-t", "1",
    "-ac", "1", "-c:a", "libopus", "-b:a", "48k", "-frame_duration", "20", "-f", "ogg", "-page_duration", "20000", "pipe:1",
  ])
  const packets: Uint8Array[] = []
  const ogg = new OggPackets((p) => packets.push(p))
  for (let i = 0; i < raw.length; i += 333) ogg.push(raw.subarray(i, i + 333))
  expect(new TextDecoder().decode(packets[0].subarray(0, 8))).toBe("OpusHead")
  expect(new TextDecoder().decode(packets[1].subarray(0, 8))).toBe("OpusTags")
  // One second of 20 ms frames.
  expect(packets.length - 2).toBeGreaterThanOrEqual(49)
  expect(packets.length - 2).toBeLessThanOrEqual(51)
})
