// Animated pictures for the watch: a GIF or animated WebP stays animated, shrunk to an animated WebP the watch
// plays with ImageDecoder. Anything that cannot be made small enough returns undefined, and the caller sends
// the still thumbnail instead.
import { closeSync, openSync, readSync } from "node:fs"

/** Long edge of an animated picture for the watch: its frames are decoded live, so they stay near screen size. */
export const ANIMATED_MAX_EDGE = 640
/** Bytes an animated thumbnail may take; above this it is made smaller once, then given up for a still. */
export const ANIMATED_MAX_BYTES = 1_500_000

/** "gif" for any GIF, "webp" for a WebP whose VP8X header sets the animation flag (it carries an ANIM chunk). */
export function animatedKind(head: Uint8Array): "gif" | "webp" | undefined {
  const s = (a: number, b: number) => (head.length >= b ? Buffer.from(head.subarray(a, b)).toString("latin1") : "")
  if (s(0, 4) === "GIF8") return "gif"
  if (s(0, 4) === "RIFF" && s(8, 12) === "WEBP" && s(12, 16) === "VP8X" && head.length > 20 && (head[20] & 0x02) !== 0) return "webp"
  return undefined
}

/** The first bytes of a file (enough for [animatedKind]); empty when it cannot be read. */
export function fileHead(file: string, n = 32): Uint8Array {
  let fd: number | undefined
  try {
    fd = openSync(file, "r")
    const b = Buffer.alloc(n)
    return b.subarray(0, readSync(fd, b, 0, n, 0))
  } catch {
    return new Uint8Array()
  } finally {
    if (fd !== undefined) closeSync(fd)
  }
}

/** Runs a converter on a file or on bytes fed through stdin; its stdout, or undefined if it failed or took too long. */
export async function convert(cmd: string[], bytes?: Uint8Array, timeoutMs = 15_000): Promise<Uint8Array | undefined> {
  const proc = Bun.spawn(cmd, { stdin: bytes ? "pipe" : "ignore", stdout: "pipe", stderr: "ignore" })
  if (bytes && proc.stdin) {
    ;(proc.stdin as any).write(bytes)
    ;(proc.stdin as any).end()
  }
  const timer = setTimeout(() => proc.kill(), timeoutMs)
  try {
    const out = new Uint8Array(await new Response(proc.stdout).arrayBuffer())
    const code = await proc.exited
    return code === 0 && out.byteLength > 0 ? out : undefined
  } catch {
    return undefined
  } finally {
    clearTimeout(timer)
  }
}

function animatedCommand(kind: "gif" | "webp", source: { path?: string; bytes?: Uint8Array }, edge: number): string[] {
  if (kind === "gif") {
    // ffmpeg streams the frames (little memory for a long GIF) and keeps each frame's own delay; frames are only shrunk.
    return ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-f", "gif", "-i", source.path ? `file:${source.path}` : "pipe:0",
      "-vf", `scale='min(${edge},iw)':'min(${edge},ih)':force_original_aspect_ratio=decrease:flags=bicubic`,
      "-c:v", "libwebp_anim", "-loop", "0", "-quality", "70", "-compression_level", "4", "-f", "webp", "pipe:1"]
  }
  // ffmpeg cannot read animated WebP; ImageMagick can, bounded in memory (it spills to disk past the limit).
  return ["convert", "-limit", "memory", "256MiB", "-limit", "map", "512MiB", source.path ? `webp:${source.path}` : "webp:-",
    "-coalesce", "-resize", `${edge}x${edge}>`, "-quality", "70", "webp:-"]
}

/**
 * An animated WebP no larger than `size` (and [ANIMATED_MAX_EDGE]) on its long edge, for an animated source;
 * undefined when the source is not animated or no animated result fits [ANIMATED_MAX_BYTES].
 */
export async function animatedThumbnail(source: { path?: string; bytes?: Uint8Array }, size: number): Promise<Uint8Array | undefined> {
  const kind = animatedKind(source.bytes ? source.bytes.subarray(0, 32) : source.path ? fileHead(source.path) : new Uint8Array())
  if (!kind) return undefined
  let edge = Math.min(size, ANIMATED_MAX_EDGE)
  for (let attempt = 0; attempt < 2; attempt++) {
    const out = await convert(animatedCommand(kind, source, edge), source.path ? undefined : source.bytes)
    if (!out) return undefined
    if (out.byteLength <= ANIMATED_MAX_BYTES) return out
    edge = Math.max(120, Math.floor(edge / 2))
  }
  return undefined
}
