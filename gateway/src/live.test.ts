import { expect, test } from "bun:test"
import { OggPackets, RtpFrames, isKey } from "./live"
import { buttonWait } from "./hands"

async function ffmpeg(args: string[]): Promise<Uint8Array> {
  const p = Bun.spawn(["ffmpeg", "-hide_banner", "-loglevel", "error", ...args], { stdout: "pipe", stderr: "pipe" })
  const out = new Uint8Array(await new Response(p.stdout).arrayBuffer())
  expect(await p.exited).toBe(0)
  return out
}

async function rtpFrames(frames: number, size: string) {
  const units: Uint8Array[] = []
  let lost = 0
  const rtp = new RtpFrames((u) => units.push(u), () => lost++)
  const udp = await Bun.udpSocket({ hostname: "127.0.0.1", port: 0, socket: { data(_s, buf) { rtp.packet(new Uint8Array(buf)) } } })
  const p = Bun.spawn(["ffmpeg", "-hide_banner", "-loglevel", "error", "-re",
    "-f", "lavfi", "-i", `testsrc2=size=${size}:rate=30`, "-frames:v", String(frames),
    "-c:v", "libx264", "-preset", "veryfast", "-tune", "zerolatency",
    "-x264-params", "repeat-headers=1:keyint=infinite:scenecut=0",
    "-f", "rtp", "-payload_type", "96", "-rtpflags", "skip_rtcp", `rtp://127.0.0.1:${udp.port}?pkt_size=16384`], { stdout: "ignore", stderr: "pipe" })
  expect(await p.exited).toBe(0)
  await Bun.sleep(50)
  udp.close()
  return { units, lost }
}

test("RTP from ffmpeg becomes one whole frame per message, the first a key frame", async () => {
  const { units, lost } = await rtpFrames(30, "640x480")
  expect(lost).toBe(0)
  expect(units.length).toBe(30)
  expect(isKey(units[0])).toBe(true)
  expect(units.slice(1).filter(isKey).length).toBe(0)
  // Annex B: every frame starts with a start code.
  for (const u of units) expect([...u.subarray(0, 4)]).toEqual([0, 0, 0, 1])
})

test("frames larger than one packet are put together (FU-A), and a lost piece is reported, not sent", async () => {
  const { units } = await rtpFrames(3, "1920x1080")
  expect(units.length).toBe(3)
  expect(units[0].length).toBeGreaterThan(16384)
  // Replay a big frame's packets with one missing: nothing is emitted for it, the loss is told.
  const packets: Uint8Array[] = []
  const udp = await Bun.udpSocket({ hostname: "127.0.0.1", port: 0, socket: { data(_s, buf) { packets.push(new Uint8Array(buf)) } } })
  const p = Bun.spawn(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc2=size=1920x1080:rate=30", "-frames:v", "1",
    "-c:v", "libx264", "-preset", "veryfast", "-f", "rtp", "-payload_type", "96", "-rtpflags", "skip_rtcp", `rtp://127.0.0.1:${udp.port}?pkt_size=16384`], { stdout: "ignore", stderr: "ignore" })
  await p.exited
  await Bun.sleep(50)
  udp.close()
  expect(packets.length).toBeGreaterThan(2)
  const out: Uint8Array[] = []
  let lost = 0
  const rtp = new RtpFrames((u) => out.push(u), () => lost++)
  packets.forEach((pk, i) => i !== 1 && rtp.packet(pk))
  expect(out.length).toBe(0)
  expect(lost).toBe(1)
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

test("button presses that arrive bunched keep the spacing they were made with (a double-click stays one)", () => {
  // Made 80 ms apart, the last one done just now: this one waits the 80 ms.
  expect(buttonWait(1080, 1000, 5000, 5000)).toBe(80)
  // The feed took a while over the last one (done 300 ms after it arrived): still 80 ms after it was done.
  expect(buttonWait(1080, 1000, 5300, 5300)).toBe(80)
  // Arriving later than its spacing: at once.
  expect(buttonWait(1080, 1000, 5000, 5200)).toBe(0)
  // A long pause between them is not kept beyond 0.6 s (nothing hangs on it).
  expect(buttonWait(9000, 1000, 5000, 5000)).toBe(600)
  // A clock that went backwards: no wait.
  expect(buttonWait(900, 1000, 5000, 5000)).toBe(0)
})
