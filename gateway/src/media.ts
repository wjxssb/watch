// Video and sound from this machine, for the watch.
//
// A conversation can carry a recording: a screen capture the agent made, a clip the wearer attached, a voice
// note. The watch cannot decode arbitrary codecs or containers, and a 4K ProRes file would never travel over a
// relayed tailnet link, so the gateway asks ffmpeg for one small playable copy — H.264 baseline and AAC in an
// MP4 whose index sits at the front — keeps it in a cache beside the attachments, and hands it out whole. The
// watch saves it and plays it with its own hardware decoder, so it can scrub, pause and hear it.
//
//   GET /watch/media?path=<file>&op=info            what it is: picture or sound only, how long, how large
//   GET /watch/media?path=<file>&op=poster&size=N   a still from the film, or the sound drawn as a wave
//   GET /watch/media?path=<file>&op=frame&t=S&size=N  the one moment at S seconds: a film's own frame, or the
//                                                     sound of the ten seconds around it, drawn
//   GET /watch/media?path=<file>&op=play&size=N     the playable copy (video/mp4 or audio/mp4)
//
// Anything longer than [MAX_SECONDS] is refused with `too_long`: the watch then offers to open it on the PC
// instead of making the wearer wait for a transcode and a download that would not end.

import { existsSync, mkdirSync, renameSync, statSync } from "node:fs"
import { extname, join } from "node:path"
import { createHash } from "node:crypto"

/** Long edge of the playable copy: the dial is 438 px, and a little more than that keeps a zoom sharp. */
export const MAX_EDGE = 540
/** Recordings longer than this are not transcoded: the watch offers the PC instead. */
export const MAX_SECONDS = 10 * 60
/** A source this large is not even probed (a disk image named .mov). */
export const MAX_INPUT_BYTES = 8 * 1024 * 1024 * 1024

export const VIDEO_TYPES: Record<string, string> = {
  ".mp4": "video/mp4", ".m4v": "video/mp4", ".mov": "video/quicktime", ".webm": "video/webm", ".mkv": "video/x-matroska",
  ".avi": "video/x-msvideo", ".wmv": "video/x-ms-wmv", ".flv": "video/x-flv", ".mpg": "video/mpeg", ".mpeg": "video/mpeg",
  ".ts": "video/mp2t", ".3gp": "video/3gpp", ".ogv": "video/ogg",
}

export const AUDIO_TYPES: Record<string, string> = {
  ".mp3": "audio/mpeg", ".m4a": "audio/mp4", ".aac": "audio/aac", ".wav": "audio/wav", ".flac": "audio/flac",
  ".ogg": "audio/ogg", ".oga": "audio/ogg", ".opus": "audio/opus", ".wma": "audio/x-ms-wma", ".amr": "audio/amr",
  ".aiff": "audio/aiff", ".aif": "audio/aiff", ".mka": "audio/x-matroska",
}

/** "video", "audio" or undefined, by the name alone (the probe has the last word). */
export function mediaKindOf(file: string, mime = ""): "video" | "audio" | undefined {
  if (mime.startsWith("video/")) return "video"
  if (mime.startsWith("audio/")) return "audio"
  const ext = extname(file).toLowerCase()
  if (VIDEO_TYPES[ext]) return "video"
  if (AUDIO_TYPES[ext]) return "audio"
  return undefined
}

export type MediaInfo = {
  path: string
  name: string
  /** It has pictures as well as sound. */
  video: boolean
  audio: boolean
  seconds: number
  width?: number
  height?: number
  bytes: number
  mime: string
  /** Which bytes these are (inode, size, time): another version is another recording. */
  version?: string
  /** Why it cannot be played here (the watch then offers the PC): "too_long". */
  refused?: string
}

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" } })
}

/** Runs a command and gives back its stdout; undefined when it failed or took too long. */
export async function run(cmd: string[], timeoutMs: number): Promise<Uint8Array | undefined> {
  const proc = Bun.spawn(cmd, { stdin: "ignore", stdout: "pipe", stderr: "ignore" })
  const timer = setTimeout(() => proc.kill(9), timeoutMs)
  try {
    const out = new Uint8Array(await new Response(proc.stdout).arrayBuffer())
    const code = await proc.exited
    return code === 0 ? out : undefined
  } catch {
    return undefined
  } finally {
    clearTimeout(timer)
  }
}

/** What ffprobe says about a file, as the watch needs it; undefined when it is not a recording at all. */
export function readProbe(text: string, file: string, bytes: number, version = ""): MediaInfo | undefined {
  let probe: any
  try {
    probe = JSON.parse(text)
  } catch {
    return undefined
  }
  const streams: any[] = Array.isArray(probe?.streams) ? probe.streams : []
  // A cover picture inside an MP3 is one "video" stream of a single frame: that is sound, not film. It says so
  // itself (disposition.attached_pic); the codec does not, and a real Motion JPEG recording is film (Codex on #1).
  // The first video stream, which is the one -map 0:v:0 plays and marks: not the largest one ffmpeg would pick.
  const picture = streams.find((s) => s?.codec_type === "video" && s.disposition?.attached_pic !== 1)
  const sound = streams.find((s) => s?.codec_type === "audio")
  if (!picture && !sound) return undefined
  const seconds = Number(probe?.format?.duration ?? picture?.duration ?? sound?.duration ?? 0)
  const ext = extname(file).toLowerCase()
  return {
    path: file,
    name: file.substring(file.lastIndexOf("/") + 1),
    video: Boolean(picture),
    audio: Boolean(sound),
    seconds: Number.isFinite(seconds) && seconds > 0 ? Math.round(seconds * 10) / 10 : 0,
    // As it will be seen, not as it is stored: ffmpeg rotates by the file's own metadata (-autorotate is on by
    // default), so a portrait recording kept as 1920x1080 with a quarter turn is 1080x1920 here too (Codex on #1).
    ...(picture?.width ? rotated(picture) : {}),
    bytes,
    mime: (picture ? VIDEO_TYPES[ext] : AUDIO_TYPES[ext]) ?? (picture ? "video/mp4" : "audio/mpeg"),
    ...(version ? { version } : {}),
    ...(Number.isFinite(seconds) && seconds > MAX_SECONDS ? { refused: "too_long" } : {}),
  }
}

/** The picture's size the way it is shown: a quarter or three-quarter turn swaps the sides. */
function rotated(picture: any): { width: number; height: number } {
  const side = (value: unknown) => Math.abs(Number(value ?? 0)) % 180
  const tag = picture?.side_data_list?.find?.((d: any) => d?.rotation !== undefined)?.rotation
  const turn = tag !== undefined ? side(tag) : side(picture?.tags?.rotate)
  const width = Number(picture.width), height = Number(picture.height)
  return turn === 90 ? { width: height, height: width } : { width, height }
}

export async function probe(file: string): Promise<MediaInfo | undefined> {
  let st
  try {
    st = statSync(file)
  } catch {
    return undefined
  }
  if (!st.isFile() || st.size === 0 || st.size > MAX_INPUT_BYTES) return undefined
  const out = await run(["ffprobe", "-v", "quiet", "-print_format", "json", "-show_format", "-show_streams", file], 20_000)
  if (!out) return undefined
  // Which bytes these are: the watch keeps its own copy of a recording, and a recording written again at the same
  // path must not be played from the old one (Codex on #1).
  const version = `${st.ino.toString(16)}-${st.size.toString(16)}-${Math.round(st.mtimeMs).toString(16)}`
  return readProbe(new TextDecoder().decode(out), file, st.size, version)
}

// ------------------------------------------------------------------ the playable copy

const MEDIA_DIR = join(process.env.XDG_CACHE_HOME || join(process.env.HOME ?? "/tmp", ".cache"), "opencode-watch", "media")

/** One name for one file in one shape: any change to the bytes (or the size asked for) is another name. */
export function cacheName(file: string, size: number, st: { ino: number; size: number; mtimeMs: number }, video: boolean): string {
  const key = createHash("sha256").update(`${file}\0${st.ino}-${st.size}-${st.mtimeMs}\0${size}`).digest("hex").slice(0, 24)
  return `${key}${video ? ".mp4" : ".m4a"}`
}

/**
 * ffmpeg's command for the playable copy. Baseline H.264 and AAC are what every Wear OS decoder has;
 * `+faststart` puts the index first, so playing can begin while the rest is still being saved; even
 * dimensions are required by the encoder. The pictures are capped at `edge` on their long side.
 */
export function playCommand(file: string, out: string, edge: number, video: boolean): string[] {
  const common = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-y", "-i", file]
  if (!video) {
    return [...common, "-vn", "-c:a", "aac", "-b:a", "72k", "-ac", "1", "-ar", "44100", "-movflags", "+faststart", "-f", "mp4", out]
  }
  return [
    ...common,
    "-map", "0:v:0", "-map", "0:a:0?",
    "-vf", `scale='min(${edge},iw)':'min(${edge},ih)':force_original_aspect_ratio=decrease:flags=bicubic,scale=trunc(iw/2)*2:trunc(ih/2)*2`,
    "-c:v", "libx264", "-profile:v", "baseline", "-level", "3.1", "-preset", "veryfast", "-crf", "30",
    "-maxrate", "900k", "-bufsize", "1800k", "-r", "24", "-g", "48", "-pix_fmt", "yuv420p",
    "-c:a", "aac", "-b:a", "72k", "-ac", "1", "-ar", "44100",
    "-movflags", "+faststart", "-f", "mp4", out,
  ]
}

/** Transcodes under way, by their cache name: a second watch (or a second tap) waits for the first one's work. */
const making = new Map<string, Promise<string | undefined>>()

/**
 * One transcode at a time. ffmpeg runs in this service's own cgroup, and scaling a 4K recording down to the dial
 * peaks at about half a gigabyte of it (measured 2026-12-03: 531 MB for 4K, 214 MB for 1080p). Two at once would
 * double that and could have the kernel kill the gateway itself, so a second recording waits for the first.
 */
let queue: Promise<unknown> = Promise.resolve()
function queued<T>(work: () => Promise<T>): Promise<T> {
  const next = queue.then(work, work)
  queue = next.then(() => undefined, () => undefined)
  return next
}

/** The playable copy of [info], made if it is not in the cache yet; undefined when ffmpeg could not make one. */
export async function playable(info: MediaInfo, size: number): Promise<string | undefined> {
  const st = statSync(info.path)
  const edge = Math.min(MAX_EDGE, Math.max(160, size))
  const name = cacheName(info.path, edge, { ino: st.ino, size: st.size, mtimeMs: st.mtimeMs }, info.video)
  const out = join(MEDIA_DIR, name)
  if (existsSync(out)) return out
  const already = making.get(name)
  if (already) return already
  // A whole minute of film takes a few seconds to encode; the watch waits with its download ring showing.
  const work = queued(async () => {
    mkdirSync(MEDIA_DIR, { recursive: true, mode: 0o700 })
    const temp = `${out}.${process.pid}.part`
    const ok = await run(playCommand(info.path, temp, edge, info.video), 10 * 60_000)
    if (!ok || !existsSync(temp)) return undefined
    renameSync(temp, out)
    return out
  }).finally(() => making.delete(name))
  making.set(name, work)
  return work
}

/**
 * One moment of a recording, from the file itself and not from the small copy: the film's own frame at [at]
 * seconds, or the sound of the ten seconds around it drawn as a wave. This is what the wearer marks up for the
 * agent, so it must be the sharpest the source has — and it must be the moment they stopped at, to the tenth.
 */
export async function frame(info: MediaInfo, at: number, size: number): Promise<Response> {
  const edge = Math.min(1600, Math.max(120, size))
  const when = Math.max(0, Math.min(at, Math.max(0, info.seconds - 0.05)))
  if (!info.video) {
    const from = Math.max(0, when - 5)
    const width = edge
    const height = Math.max(60, Math.round(edge * 0.45))
    const wave = await run([
      "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-ss", from.toFixed(2), "-t", "10", "-i", info.path,
      "-filter_complex", `[0:a:0]showwavespic=s=${width}x${height}:colors=0xFAB283:split_channels=0`,
      "-frames:v", "1", "-f", "image2pipe", "-c:v", "png", "pipe:1",
    ], 45_000)
    if (!wave) return json({ error: "frame_failed" }, 422)
    return new Response(wave, { headers: { "content-type": "image/png", "cache-control": "private, max-age=600" } })
  }
  // -ss before -i seeks to the nearest keyframe at or before the moment and decodes from there, so the frame is
  // the one the wearer is looking at; the scale keeps the source's own pixels up to the asked-for edge.
  // The same stream the copy is made from (-map 0:v:0): with two video streams ffmpeg would otherwise take the
  // larger one, and the marked frame would be from a track the wearer never watched (Codex on #1, round 2).
  const still = await run([
    "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-ss", when.toFixed(2), "-i", info.path,
    "-map", "0:v:0", "-frames:v", "1", "-vf", `scale='min(${edge},iw)':'min(${edge},ih)':force_original_aspect_ratio=decrease`,
    "-q:v", "2", "-f", "image2pipe", "-c:v", "mjpeg", "pipe:1",
  ], 60_000)
  if (!still) return json({ error: "frame_failed" }, 422)
  return new Response(still, { headers: { "content-type": "image/jpeg", "cache-control": "private, max-age=600" } })
}

/** A still from the middle of the opening of a film, or the sound drawn as one wave: what the row shows. */
export async function poster(info: MediaInfo, size: number): Promise<Response> {
  const edge = Math.min(1024, Math.max(96, size))
  if (!info.video) {
    const width = edge
    const height = Math.max(40, Math.round(edge * 0.32))
    const wave = await run([
      "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-i", info.path,
      "-filter_complex", `[0:a:0]showwavespic=s=${width}x${height}:colors=0xFAB283:split_channels=0`,
      "-frames:v", "1", "-f", "image2pipe", "-c:v", "png", "pipe:1",
    ], 45_000)
    if (!wave) return json({ error: "poster_failed" }, 422)
    return new Response(wave, { headers: { "content-type": "image/png", "cache-control": "private, max-age=3600" } })
  }
  // A recording often opens on black; a tenth of the way in is a frame that says something.
  const at = Math.max(0, Math.min(info.seconds * 0.1, 10))
  const still = await run([
    "ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-ss", at.toFixed(2), "-i", info.path,
    "-map", "0:v:0", "-frames:v", "1", "-vf", `scale='min(${edge},iw)':'min(${edge},ih)':force_original_aspect_ratio=decrease`,
    "-q:v", "4", "-f", "image2pipe", "-c:v", "mjpeg", "pipe:1",
  ], 45_000)
  if (!still) return json({ error: "poster_failed" }, 422)
  return new Response(still, { headers: { "content-type": "image/jpeg", "cache-control": "private, max-age=3600" } })
}

/** Handles /watch/media. Returns undefined for other paths. */
export async function mediaRoute(url: URL): Promise<Response | undefined> {
  if (url.pathname !== "/watch/media") return undefined
  const file = url.searchParams.get("path") ?? ""
  const op = url.searchParams.get("op") ?? "info"
  const size = Number(url.searchParams.get("size") ?? "480") || 480
  if (!file.startsWith("/")) return json({ error: "invalid_request" }, 400)
  if (!existsSync(file)) return json({ error: "not_found" }, 404)
  const info = await probe(file)
  if (!info) return json({ error: "unsupported" }, 400)
  if (op === "info") return json(info)
  if (op === "poster") return poster(info, size)
  if (op === "frame") {
    // The moment is the whole of the request: without it there is no frame to take, and "the first one" would be
    // a picture of something the wearer never stopped at.
    const asked = url.searchParams.get("t")
    const at = Number(asked)
    if (asked === null || asked.trim() === "" || !Number.isFinite(at) || at < 0) return json({ error: "invalid_request" }, 400)
    return frame(info, at, size)
  }
  if (op !== "play") return json({ error: "invalid_request" }, 400)
  if (info.refused) return json({ error: info.refused, seconds: info.seconds }, 413)
  const out = await playable(info, size)
  if (!out) return json({ error: "transcode_failed" }, 422)
  return new Response(Bun.file(out), {
    headers: {
      "content-type": info.video ? "video/mp4" : "audio/mp4",
      "content-length": String(statSync(out).size),
      "cache-control": "private, max-age=3600",
    },
  })
}

export { MEDIA_DIR }
