import { expect, test } from "bun:test"
import { mkdtempSync, rmSync, statSync } from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { cacheName, frame, mediaKindOf, mediaRoute, playCommand, poster, probe, readProbe, run, MAX_SECONDS } from "./media"

function dir(): string {
  return mkdtempSync(join(tmpdir(), "media-test-"))
}

async function makeVideo(file: string, seconds = 2, size = "320x240"): Promise<string> {
  const ok = await run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
    "-f", "lavfi", "-i", `testsrc2=size=${size}:rate=25`, "-f", "lavfi", "-i", "sine=frequency=440",
    "-t", String(seconds), "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", file], 60_000)
  expect(ok).toBeDefined()
  return file
}

async function makeSound(file: string, seconds = 2): Promise<string> {
  const ok = await run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y",
    "-f", "lavfi", "-i", "sine=frequency=440", "-t", String(seconds), file], 60_000)
  expect(ok).toBeDefined()
  return file
}

test("what a file is, by its name and type", () => {
  expect(mediaKindOf("/x/clip.MP4")).toBe("video")
  expect(mediaKindOf("/x/talk.m4a")).toBe("audio")
  expect(mediaKindOf("/x/no-extension", "video/webm")).toBe("video")
  expect(mediaKindOf("/x/photo.png")).toBeUndefined()
  expect(mediaKindOf("/x/report.pdf", "application/pdf")).toBeUndefined()
})

test("a film is read as pictures with sound, a recording of a voice as sound alone", async () => {
  const d = dir()
  try {
    const film = await probe(await makeVideo(join(d, "clip.mp4")))
    expect(film?.video).toBe(true)
    expect(film?.audio).toBe(true)
    expect(film?.width).toBe(320)
    expect(film?.height).toBe(240)
    expect(film!.seconds).toBeGreaterThan(1.5)
    expect(film!.seconds).toBeLessThan(2.6)
    expect(film?.refused).toBeUndefined()
    const sound = await probe(await makeSound(join(d, "voice.wav")))
    expect(sound?.video).toBe(false)
    expect(sound?.audio).toBe(true)
    expect(sound?.mime).toBe("audio/wav")
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
})

test("a picture inside a sound file is a cover, not a film", () => {
  const probeText = JSON.stringify({
    format: { duration: "61.5" },
    streams: [
      { codec_type: "video", codec_name: "mjpeg", width: 600, height: 600, disposition: { attached_pic: 1 } },
      { codec_type: "audio", codec_name: "mp3" },
    ],
  })
  const info = readProbe(probeText, "/music/song.mp3", 2_000_000)!
  expect(info.video).toBe(false)
  expect(info.audio).toBe(true)
  expect(info.seconds).toBe(61.5)
  expect(info.mime).toBe("audio/mpeg")
})

test("what is film and what is a cover, and how large the picture is seen to be", () => {
  const probeText = (streams: unknown[], duration = "4.0") => JSON.stringify({ format: { duration }, streams })
  // A real Motion JPEG recording is film: only the file's own "this is cover art" says otherwise (Codex on #1).
  const mjpeg = readProbe(probeText([{ codec_type: "video", codec_name: "mjpeg", width: 640, height: 480, disposition: { attached_pic: 0 } }]), "/x/a.avi", 10)
  expect(mjpeg?.video).toBe(true)
  expect(mjpeg?.width).toBe(640)
  const cover = readProbe(probeText([
    { codec_type: "video", codec_name: "mjpeg", width: 600, height: 600, disposition: { attached_pic: 1 } },
    { codec_type: "audio", codec_name: "mp3" },
  ]), "/x/a.mp3", 10)
  expect(cover?.video).toBe(false)
  expect(cover?.audio).toBe(true)
  // A portrait recording kept as landscape with a quarter turn is reported the way it is shown.
  const turned = readProbe(probeText([
    { codec_type: "video", codec_name: "h264", width: 1920, height: 1080, disposition: { attached_pic: 0 }, side_data_list: [{ rotation: -90 }] },
  ]), "/x/a.mp4", 10)
  expect([turned?.width, turned?.height]).toEqual([1080, 1920])
  const tagged = readProbe(probeText([
    { codec_type: "video", codec_name: "h264", width: 1920, height: 1080, disposition: { attached_pic: 0 }, tags: { rotate: "270" } },
  ]), "/x/a.mov", 10)
  expect([tagged?.width, tagged?.height]).toEqual([1080, 1920])
  const upright = readProbe(probeText([
    { codec_type: "video", codec_name: "h264", width: 1920, height: 1080, disposition: { attached_pic: 0 }, side_data_list: [{ rotation: 180 }] },
  ]), "/x/a.mp4", 10)
  expect([upright?.width, upright?.height]).toEqual([1920, 1080])
})

test("a recording says which bytes it is, so the watch never plays an older copy of it", async () => {
  const d = dir()
  try {
    const clip = await makeVideo(join(d, "clip.mp4"))
    const first = await probe(clip)
    expect(first?.version).toMatch(/^[0-9a-f]+-[0-9a-f]+-[0-9a-f]+$/)
    await new Promise((r) => setTimeout(r, 1100))
    await makeVideo(clip, 3)                               // the same path, other bytes
    const second = await probe(clip)
    expect(second?.version).not.toBe(first?.version)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 180_000)

test("a recording longer than the limit is refused here, so the watch can offer the PC", () => {
  const long = readProbe(JSON.stringify({ format: { duration: String(MAX_SECONDS + 30) }, streams: [{ codec_type: "video", codec_name: "h264", width: 1920, height: 1080 }] }), "/x/long.mp4", 9)!
  expect(long.refused).toBe("too_long")
  const short = readProbe(JSON.stringify({ format: { duration: "12" }, streams: [{ codec_type: "video", codec_name: "h264", width: 1920, height: 1080 }] }), "/x/short.mp4", 9)!
  expect(short.refused).toBeUndefined()
})

test("something that is neither pictures nor sound is not a recording", () => {
  expect(readProbe(JSON.stringify({ streams: [] }), "/x/a.bin", 9)).toBeUndefined()
  expect(readProbe("not json", "/x/a.bin", 9)).toBeUndefined()
})

test("the playable copy is H.264 and AAC, shrunk to the dial, with its index in front", async () => {
  const d = dir()
  try {
    const out = join(d, "out.mp4")
    const ok = await run(playCommand(await makeVideo(join(d, "big.mp4"), 2, "1280x720"), out, 540, true), 120_000)
    expect(ok).toBeDefined()
    const info = await probe(out)
    expect(info?.video).toBe(true)
    expect(info?.audio).toBe(true)
    expect(info?.width).toBe(540)
    expect(info!.width! % 2).toBe(0)
    expect(info!.height! % 2).toBe(0)
    const streams = JSON.parse(new TextDecoder().decode((await run(["ffprobe", "-v", "quiet", "-print_format", "json", "-show_streams", out], 20_000))!))
    expect(streams.streams.find((s: any) => s.codec_type === "video").codec_name).toBe("h264")
    expect(streams.streams.find((s: any) => s.codec_type === "video").profile).toBe("Constrained Baseline")
    expect(streams.streams.find((s: any) => s.codec_type === "audio").codec_name).toBe("aac")
    // The copy is small enough to travel: a two-second clip well under a megabyte.
    expect(statSync(out).size).toBeLessThan(1_000_000)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 180_000)

test("a sound file's playable copy has no pictures in it", async () => {
  const d = dir()
  try {
    const out = join(d, "out.m4a")
    expect(await run(playCommand(await makeSound(join(d, "voice.wav")), out, 540, false), 60_000)).toBeDefined()
    const info = await probe(out)
    expect(info?.video).toBe(false)
    expect(info?.audio).toBe(true)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 120_000)

test("a film gives a still, a sound file gives its wave", async () => {
  const d = dir()
  try {
    const film = (await probe(await makeVideo(join(d, "clip.mp4"))))!
    const still = await poster(film, 240)
    expect(still.headers.get("content-type")).toBe("image/jpeg")
    expect((await still.bytes()).byteLength).toBeGreaterThan(500)
    const sound = (await probe(await makeSound(join(d, "voice.wav"))))!
    const wave = await poster(sound, 240)
    expect(wave.headers.get("content-type")).toBe("image/png")
    expect((await wave.bytes()).byteLength).toBeGreaterThan(200)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 120_000)

test("the moment the wearer stopped at comes from the file itself, at the size asked for", async () => {
  const d = dir()
  try {
    // A film whose halves differ: the frame at 3 s must not be the frame at 0 s.
    const film = join(d, "halves.mp4")
    expect(await run([
      "ffmpeg", "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=black:s=320x240:r=10:d=2",
      "-f", "lavfi", "-i", "color=c=white:s=320x240:r=10:d=2", "-filter_complex", "[0:v][1:v]concat=n=2:v=1",
      "-c:v", "libx264", "-pix_fmt", "yuv420p", film,
    ], 120_000)).toBeDefined()
    const info = (await probe(film))!
    const dark = await frame(info, 0.5, 240)
    const light = await frame(info, 3.0, 240)
    expect(dark.headers.get("content-type")).toBe("image/jpeg")
    const a = await dark.bytes(); const b = await light.bytes()
    expect(a.byteLength).toBeGreaterThan(300)
    expect(Buffer.from(a).equals(Buffer.from(b))).toBe(false)
    // past the end it still answers (the last moment), and a sound file draws the seconds around the moment
    expect((await frame(info, 99, 240)).status).toBe(200)
    const sound = (await probe(await makeSound(join(d, "voice.wav"), 12)))!
    const wave = await frame(sound, 8, 240)
    expect(wave.headers.get("content-type")).toBe("image/png")
    expect((await wave.bytes()).byteLength).toBeGreaterThan(200)
    // and through the route, with the moment as a query
    const res = (await mediaRoute(new URL(`http://x/watch/media?op=frame&t=1.5&size=200&path=${encodeURIComponent(film)}`)))!
    expect(res.status).toBe(200)
    expect(res.headers.get("content-type")).toBe("image/jpeg")
    expect((await mediaRoute(new URL(`http://x/watch/media?op=frame&path=${encodeURIComponent(film)}`)))!.status).toBe(400)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 180_000)

test("one name per file in one shape: other bytes, another size, another name", () => {
  const st = { ino: 7, size: 1000, mtimeMs: 42 }
  const a = cacheName("/x/a.mp4", 540, st, true)
  expect(a).toBe(cacheName("/x/a.mp4", 540, { ...st }, true))
  expect(a).not.toBe(cacheName("/x/a.mp4", 320, st, true))
  expect(a).not.toBe(cacheName("/x/a.mp4", 540, { ...st, mtimeMs: 43 }, true))
  expect(a).not.toBe(cacheName("/x/b.mp4", 540, st, true))
  expect(a.endsWith(".mp4")).toBe(true)
  expect(cacheName("/x/a.wav", 540, st, false).endsWith(".m4a")).toBe(true)
})

test("the route answers only for real files on this machine", async () => {
  expect(await mediaRoute(new URL("http://x/watch/thumb?path=/a.mp4"))).toBeUndefined()
  expect((await mediaRoute(new URL("http://x/watch/media?path=relative.mp4")))!.status).toBe(400)
  expect((await mediaRoute(new URL("http://x/watch/media?path=/nowhere/at/all.mp4")))!.status).toBe(404)
  const d = dir()
  try {
    const clip = await makeVideo(join(d, "clip.mp4"))
    const info = await (await mediaRoute(new URL(`http://x/watch/media?op=info&path=${encodeURIComponent(clip)}`)))!.json()
    expect(info.video).toBe(true)
    expect(info.name).toBe("clip.mp4")
    const text = join(d, "notes.mp4")
    await Bun.write(text, "this is not a film")
    expect((await mediaRoute(new URL(`http://x/watch/media?path=${encodeURIComponent(text)}`)))!.status).toBe(400)
  } finally {
    rmSync(d, { recursive: true, force: true })
  }
}, 120_000)
