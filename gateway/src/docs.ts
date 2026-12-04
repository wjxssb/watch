// Workbench relay and web reading for the watch.
//
// OpenCode's own workbench does the rendering (PDF, office files, tables, images) and its
// agent-screens feed shows and drives application and web windows. The TUI reaches the feed
// through a local unix socket, which a remote client cannot open, so the gateway relays it.
// It also shrinks page pictures to JPEG for a small radio link, and offers a plain reading
// view of web pages for when a live browser window is more than the wearer wants.

import { existsSync } from "node:fs"
import { homedir } from "node:os"
import { isAbsolute, join, resolve } from "node:path"
import { connect, isIP } from "node:net"
import { HANDS_OPS, handsCall, hasHands, holdsHands, laneDrained } from "./hands"
import { lookup } from "node:dns/promises"
import { checkServerIdentity } from "node:tls"

const HOME = homedir()

export type Upstream = { port: number; auth: string }

function json(body: unknown, status = 200, extra: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...extra } })
}

async function run(cmd: string[], timeoutMs: number, input?: Uint8Array): Promise<{ code: number; out: Uint8Array }> {
  const proc = Bun.spawn(cmd, { stdout: "pipe", stderr: "ignore", stdin: input ? "pipe" : "ignore" })
  if (input && proc.stdin) {
    ;(proc.stdin as any).write(input)
    ;(proc.stdin as any).end()
  }
  const timer = setTimeout(() => proc.kill(9), timeoutMs)
  const out = new Uint8Array(await new Response(proc.stdout).arrayBuffer())
  const code = await proc.exited
  clearTimeout(timer)
  return { code, out }
}

/** Resolves a link target the watch was shown to a real path on this machine. */
export function resolvePath(target: string, base?: string): string {
  let p = target.trim()
  // A file URL: query, fragment and ":line" come off while still encoded, then it is decoded (an encoded '#',
  // '?' or ':' belongs to the name). Plain link text: a trailing "#anchor" and ":line" are not part of the name.
  if (p.startsWith("file://")) {
    const raw = p.slice(7).split("?")[0].split("#")[0].replace(/:\d+(:\d+)?$/, "")
    try {
      p = decodeURIComponent(raw)
    } catch {
      p = raw
    }
  } else p = p.replace(/#[^/#]*$/, "").replace(/:\d+(:\d+)?$/, "")
  if (p === "~" || p.startsWith("~/")) p = join(HOME, p.slice(1))
  if (!isAbsolute(p)) p = resolve(base && isAbsolute(base) ? base : HOME, p)
  return resolve(p)
}

// ------------------------------------------------------------------ feed relay

const FEED_OPS = new Set([
  "hello", "cards", "card", "still", "frame", "open_web", "open_app", "resize", "close", "stage", "navigate", "back", "forward", "reload", "stop",
  "zoom", "clipboard", "pointer", "key", "text", "about", "take_over", "hand_over", "words", "elements", "at",
])

export function feedSocket() {
  return process.env.OPENCODE_AGENT_FEED_SOCKET || join(process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid?.() ?? 1000}`, "opencode-agent-screens", "feed.sock")
}

/** One request to the agent-screens feed: a JSON line out, a JSON line back, then `bytes` raw bytes if announced. */
export function feedCall(request: Record<string, unknown>, timeoutMs: number): Promise<{ reply: any; bytes: Uint8Array }> {
  return new Promise((done, fail) => {
    const sock = connect(feedSocket())
    const chunks: Buffer[] = []
    let total = 0
    let reply: any
    let headerEnd = -1
    let settled = false
    const finish = (err?: Error) => {
      if (settled) return
      settled = true
      clearTimeout(timer)
      sock.destroy()
      if (err) return fail(err)
      const all = Buffer.concat(chunks, total)
      const want = Number(reply?.bytes ?? 0) || 0
      done({ reply, bytes: new Uint8Array(all.subarray(headerEnd + 1, headerEnd + 1 + want)) })
    }
    const timer = setTimeout(() => finish(new Error("feed_timeout")), timeoutMs)
    sock.on("connect", () => sock.write(JSON.stringify(request) + "\n"))
    sock.on("data", (chunk: Buffer) => {
      chunks.push(chunk)
      total += chunk.length
      if (headerEnd < 0) {
        const all = Buffer.concat(chunks, total)
        const nl = all.indexOf(10)
        if (nl < 0) return
        headerEnd = nl
        try {
          reply = JSON.parse(all.subarray(0, nl).toString("utf8"))
        } catch {
          return finish(new Error("feed_bad_reply"))
        }
      }
      const want = Number(reply?.bytes ?? 0) || 0
      if (total >= headerEnd + 1 + want) finish()
    })
    sock.on("end", () => (reply ? finish() : finish(new Error("feed_closed"))))
    sock.on("error", (err) => finish(err instanceof Error ? err : new Error(String(err))))
  })
}

function sniff(bytes: Uint8Array) {
  if (bytes[0] === 0xff && bytes[1] === 0xd8) return "image/jpeg"
  if (bytes[0] === 0x89 && bytes[1] === 0x50) return "image/png"
  if (bytes[0] === 0x52 && bytes[1] === 0x49) return "image/webp"
  return "application/octet-stream"
}

// ------------------------------------------------------------------ web reader

const SKIP = "head,script,style,noscript,svg,canvas,iframe,form,nav,footer,aside,button,select,template,dialog,[aria-hidden=true],[hidden]"

function decodeEntities(s: string) {
  return s
    .replace(/&nbsp;/g, " ").replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">").replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
    .replace(/&#(\d+);/g, (_, n) => String.fromCodePoint(Number(n))).replace(/&#x([0-9a-f]+);/gi, (_, n) => String.fromCodePoint(parseInt(n, 16)))
}

/** Reduces a page to Markdown the watch can render: headings, paragraphs, lists, links, code, tables, images. */
export async function readerMarkdown(html: string, base: string): Promise<{ title: string; markdown: string }> {
  let out = ""
  let title = ""
  let skip = 0
  let pre = 0
  let cell = 0
  let href: string | undefined
  let rowCells = 0
  let headerDone = false
  const abs = (u: string) => {
    try {
      return new URL(u, base).toString()
    } catch {
      return u
    }
  }
  const block = (prefix: string, suffix = "\n\n") => ({
    element(el: any) {
      if (skip) return
      out += "\n\n" + prefix
      el.onEndTag(() => {
        out += suffix
      })
    },
  })
  const rewriter = new HTMLRewriter()
    .on(SKIP, { element(el: any) { skip++; el.onEndTag(() => { skip-- }) } })
    .on("title", { text(t: any) { title += t.text } })
    .on("h1", block("# ")).on("h2", block("## ")).on("h3", block("### ")).on("h4,h5,h6", block("#### "))
    .on("p,div,section,article,figure,figcaption,dd,dt", block(""))
    .on("li", block("- ", "\n"))
    .on("blockquote", block("> "))
    .on("br", { element() { if (!skip) out += "\n" } })
    .on("hr", { element() { if (!skip) out += "\n\n---\n\n" } })
    .on("pre", { element(el: any) { if (skip) return; pre++; out += "\n\n```\n"; el.onEndTag(() => { pre--; out += "\n```\n\n" }) } })
    .on("code", { element(el: any) { if (skip || pre) return; out += "`"; el.onEndTag(() => { out += "`" }) } })
    .on("strong,b", { element(el: any) { if (skip || pre) return; out += "**"; el.onEndTag(() => { out += "**" }) } })
    .on("em,i", { element(el: any) { if (skip || pre) return; out += "*"; el.onEndTag(() => { out += "*" }) } })
    .on("a", {
      element(el: any) {
        if (skip || pre) return
        const h = el.getAttribute("href")
        if (!h || h.startsWith("#") || h.startsWith("javascript:")) return
        href = abs(h)
        out += "["
        el.onEndTag(() => { out += `](${href})`; href = undefined })
      },
    })
    .on("img", {
      element(el: any) {
        if (skip) return
        const src = el.getAttribute("src") || el.getAttribute("data-src")
        const alt = (el.getAttribute("alt") || "").trim()
        if (src && !src.startsWith("data:") && alt.length > 2) out += ` ![${alt}](${abs(src)}) `
      },
    })
    .on("tr", {
      element(el: any) {
        if (skip) return
        rowCells = 0
        out += "\n|"
        el.onEndTag(() => {
          if (!headerDone && rowCells > 0) { out += "\n|" + " --- |".repeat(rowCells); headerDone = true }
        })
      },
    })
    .on("table", { element(el: any) { if (skip) return; headerDone = false; out += "\n\n"; el.onEndTag(() => { out += "\n\n" }) } })
    .on("td,th", { element(el: any) { if (skip) return; cell++; rowCells++; out += " "; el.onEndTag(() => { cell--; out += " |" }) } })
    .on("*", {
      text(t: any) {
        if (skip) return
        let s = decodeEntities(t.text)
        if (!pre) s = s.replace(/\s+/g, " ")
        if (cell) s = s.replace(/\|/g, "/").replace(/\n/g, " ")
        out += s
      },
    })
  await rewriter.transform(new Response(html)).arrayBuffer()
  const markdown = out
    .replace(/[ \t]+\n/g, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .replace(/^(?:- |> |#+ )\s*$/gm, "")
    .replace(/\[\s*\]\([^)]*\)/g, "")
    .replace(/\n{3,}/g, "\n\n")
    .trim()
  return { title: decodeEntities(title).replace(/\s+/g, " ").trim(), markdown }
}

/**
 * Reads a response body up to `max` bytes. Refuses a declared length over the limit before reading, and
 * cancels the transfer as soon as more arrives, so a huge or endless response never fills memory.
 */
async function readLimited(res: Response, max: number): Promise<Uint8Array | undefined> {
  const declared = Number(res.headers.get("content-length") ?? "")
  if (Number.isFinite(declared) && declared > max) {
    await res.body?.cancel().catch(() => {})
    return undefined
  }
  if (!res.body) return new Uint8Array(0)
  const reader = res.body.getReader()
  const parts: Uint8Array[] = []
  let total = 0
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    total += value.byteLength
    if (total > max) {
      await reader.cancel().catch(() => {})
      return undefined
    }
    parts.push(value)
  }
  const out = new Uint8Array(total)
  let at = 0
  for (const p of parts) {
    out.set(p, at)
    at += p.byteLength
  }
  return out
}

/**
 * Addresses a page fetched for the watch may not reach: this machine, the home network, the tailnet and
 * other non-public ranges. A link in a chat must not make the PC call its own or the LAN's services.
 */
function privateAddress(ip: string): boolean {
  const v = ip.toLowerCase().startsWith("::ffff:") && isIP(ip.slice(7)) === 4 ? ip.slice(7) : ip
  if (isIP(v) === 4) {
    const [a, b] = v.split(".").map(Number)
    return a === 0 || a === 10 || a === 127 || a >= 224 || (a === 100 && b >= 64 && b <= 127) || (a === 169 && b === 254) ||
      (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 192 && b === 0) || (a === 198 && (b === 18 || b === 19))
  }
  const x = v.toLowerCase()
  return x === "::" || x === "::1" || x.startsWith("fc") || x.startsWith("fd") || x.startsWith("fe8") || x.startsWith("fe9") ||
    x.startsWith("fea") || x.startsWith("feb") || x.startsWith("ff") || x.startsWith("64:ff9b:") || x.startsWith("2001:db8:")
}

/** The public address to contact for a URL's host, or undefined when it is (or may be) a private one. */
async function publicAddress(u: URL): Promise<{ address: string; literal: boolean } | undefined> {
  const host = u.hostname.replace(/^\[|\]$/g, "")
  if (isIP(host)) return privateAddress(host) ? undefined : { address: host, literal: true }
  if (host === "localhost" || host.endsWith(".localhost") || host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".ts.net")) return undefined
  try {
    const all = await lookup(host, { all: true, verbatim: true })
    if (all.length === 0 || all.some((a) => privateAddress(a.address))) return undefined
    return { address: all[0].address, literal: false }
  } catch {
    return undefined
  }
}

/**
 * Fetches a public page for the watch. Every hop's name is resolved once, checked, and that very address
 * is the one contacted (the name still goes in Host and in TLS, and the certificate must match it), so a
 * name cannot point somewhere public for the check and somewhere private for the connection. Redirects are
 * followed by hand and checked the same way.
 */
async function fetchPublic(start: URL, init: RequestInit): Promise<{ res: Response; url: string } | { refused: string }> {
  let url = start
  for (let hop = 0; hop < 6; hop++) {
    if (url.protocol !== "http:" && url.protocol !== "https:") return { refused: "bad_url" }
    const at = await publicAddress(url)
    if (!at) return { refused: "private_address" }
    const headers = new Headers(init.headers)
    let target: string = url.toString()
    const extra: Record<string, unknown> = {}
    if (!at.literal) {
      const pinned = new URL(url)
      pinned.hostname = at.address.includes(":") ? `[${at.address}]` : at.address
      target = pinned.toString()
      headers.set("host", url.host)
      const name = url.hostname
      if (url.protocol === "https:") extra.tls = { serverName: name, checkServerIdentity: (_h: string, cert: any) => checkServerIdentity(name, cert) }
    }
    const res = await fetch(target, { ...init, ...extra, headers, redirect: "manual" } as RequestInit)
    const next = res.status >= 300 && res.status < 400 ? res.headers.get("location") : null
    if (!next) return { res, url: url.toString() }
    await res.body?.cancel().catch(() => {})
    url = new URL(next, url)
  }
  return { refused: "too_many_redirects" }
}

function publicUrl(raw: string): URL | undefined {
  try {
    const u = new URL(raw)
    return u.protocol === "http:" || u.protocol === "https:" ? u : undefined
  } catch {
    return undefined
  }
}

// --------------------------------------------------------------------- routes

/** Handles /watch/wb/*, /watch/feed, /watch/web/* and /watch/open. Returns undefined for other paths. */
export async function handleDocs(req: Request, url: URL, upstream: () => Upstream, device = ""): Promise<Response | undefined> {
  const path = url.pathname
  const q = url.searchParams

  // A page (or image) drawn by OpenCode's workbench, re-encoded as JPEG: a tenth of the PNG's
  // size on photos and scans, and quicker for the watch to decode.
  if (path === "/watch/wb/page" && req.method === "GET") {
    const u = upstream()
    const dir = q.get("dir")
    const input: Record<string, unknown> = { path: q.get("path") ?? "", digest: q.get("digest") ?? "", page: Number(q.get("page") ?? 1) || 1, width: Math.min(2400, Math.max(64, Number(q.get("width") ?? 880) || 880)) }
    const res = await fetch(`http://127.0.0.1:${u.port}/api/rpc/opencode.workbench/page${dir ? `?location[directory]=${encodeURIComponent(dir)}` : ""}`, {
      method: "POST", headers: { authorization: u.auth, "content-type": "application/json" }, body: JSON.stringify({ input }), signal: AbortSignal.timeout(90_000),
    })
    const body: any = await res.json().catch(() => ({}))
    const pic = body?.output
    if (!res.ok || !pic?.data) return json({ error: body?.message ?? body?.type ?? "render_failed", detail: body?.data?.reason }, res.ok ? 422 : res.status)
    const raw = Uint8Array.from(Buffer.from(pic.data, "base64"))
    const extra = { "x-ocw-size": `${pic.width}x${pic.height}`, "cache-control": "private, max-age=600" }
    // trim=1: cut the page's blank margins away so its text column fills the width of the dial.
    // On a 1.5-inch screen the margins of a printed page cost a quarter of the legible size.
    if (q.get("trim") === "1") {
        const out = Number(q.get("out") ?? 0) || Number(input.width)
        const trimmed = await run(
            ["convert", pic.mime === "image/jpeg" ? "jpeg:-" : "png:-", "-background", "white", "-flatten", "-fuzz", "6%", "-trim", "+repage", "-bordercolor", "white", "-border", "2%x1%", "-resize", `${out}x`, "-quality", "84", "jpeg:-"],
            20_000, raw,
        )
        // A blank page trims to nothing: fall through to the untrimmed picture.
        if (trimmed.code === 0 && trimmed.out.byteLength > 2500) return new Response(trimmed.out, { headers: { "content-type": "image/jpeg", ...extra, "x-ocw-trimmed": "1" } })
    }
    if (pic.mime === "image/jpeg") return new Response(raw, { headers: { "content-type": "image/jpeg", ...extra } })
    const jpg = await run(["convert", "png:-", "-background", "white", "-flatten", "-quality", "84", "jpeg:-"], 20_000, raw)
    if (jpg.code !== 0 || jpg.out.byteLength === 0) return new Response(raw, { headers: { "content-type": pic.mime ?? "image/png", ...extra } })
    return new Response(jpg.out, { headers: { "content-type": "image/jpeg", ...extra } })
  }

  // Application and web windows (the workbench's cards): list, look, open, click, type.
  if (path === "/watch/feed" && req.method === "POST") {
    const body: any = await req.json().catch(() => undefined)
    const op = String(body?.op ?? "")
    if (!FEED_OPS.has(op)) return json({ ok: false, code: "BAD_OP", error: "unsupported operation" }, 400)
    try {
      // Never ahead of input this watch's live socket took earlier for the same window (it is still being done).
      if (device && body.card !== undefined && !(await laneDrained(device, body.card, 60_000)))
        return json({ ok: false, code: "BUSY", error: "The window is still busy with what came before" }, 409)
      // A mouse button held from one request to the next (down, its moves, up): on this watch's own lasting
      // connection for the window, which keeps it held between them (hands.ts).
      // Keys, text and other pointer actions of the same watch and window follow on it while it is open (in order with
      // the mouse; the feed refuses another connection's input while a button is held).
      if (device && (holdsHands(body) || (HANDS_OPS.has(op) && hasHands(device, body.card)))) return json(await handsCall(device, body, 20_000, feedSocket()))
      const wait = Math.min(25, Math.max(0, Number(body.wait ?? 0) || 0))
      const { reply, bytes } = await feedCall({ ...body, ...(body.wait !== undefined ? { wait } : {}) }, (wait + 20) * 1000)
      if (bytes.byteLength > 0) {
        return new Response(bytes, { headers: { "content-type": sniff(bytes), "cache-control": "no-store", "x-ocw-feed": encodeURIComponent(JSON.stringify(reply)) } })
      }
      return json(reply)
    } catch (err) {
      const text = String((err as Error)?.message ?? err)
      return json({ ok: false, code: text.includes("ENOENT") || text.includes("ECONNREFUSED") ? "NO_FEED" : "FEED_ERROR", error: text }, 503)
    }
  }

  // A picture from a web page, fetched and shrunk on the PC.
  if (path === "/watch/web/image" && req.method === "GET") {
    const target = publicUrl(q.get("url") ?? "")
    if (!target) return json({ error: "bad_url" }, 400)
    const size = Math.min(1600, Math.max(64, Number(q.get("size") ?? 660) || 660))
    try {
      const got = await fetchPublic(target, { signal: AbortSignal.timeout(20_000), headers: { "user-agent": "Mozilla/5.0 (X11; Linux x86_64) Chrome/130 Safari/537.36", accept: "image/*,*/*;q=0.5" } })
      if ("refused" in got) return json({ error: got.refused }, 403)
      const res = got.res
      if (!res.ok) return json({ error: "http_" + res.status }, 502)
      const bytes = await readLimited(res, 40 * 1024 * 1024)
      if (!bytes || bytes.byteLength === 0) return json({ error: "unsupported" }, 422)
      const out = await run(["convert", "-[0]", "-auto-orient", "-background", "white", "-flatten", "-resize", `${size}x${size * 3}>`, "-quality", "82", "jpeg:-"], 20_000, bytes)
      if (out.code !== 0 || out.out.byteLength === 0) return json({ error: "render_failed" }, 422)
      return new Response(out.out, { headers: { "content-type": "image/jpeg", "cache-control": "private, max-age=3600" } })
    } catch (err) {
      return json({ error: "fetch_failed", detail: String(err).slice(0, 200) }, 502)
    }
  }

  if (path === "/watch/web/read" && req.method === "GET") {
    const target = publicUrl(q.get("url") ?? "")
    if (!target) return json({ error: "bad_url" }, 400)
    try {
      const got = await fetchPublic(target, {
        signal: AbortSignal.timeout(20_000),
        headers: { "user-agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36", accept: "text/html,application/xhtml+xml,text/plain;q=0.8,*/*;q=0.5", "accept-language": "zh-CN,zh;q=0.9,en;q=0.8" },
      })
      if ("refused" in got) return json({ error: got.refused, detail: "这个地址指向电脑本机或内网，阅读模式不会去取它" }, 403)
      const res = got.res
      const finalUrl = got.url
      const type = res.headers.get("content-type") ?? ""
      if (!res.ok) return json({ error: "http_" + res.status, url: finalUrl }, 502)
      if (type.startsWith("image/")) {
        await res.body?.cancel().catch(() => {})
        return json({ url: finalUrl, kind: "image" })
      }
      if (type.includes("pdf")) {
        await res.body?.cancel().catch(() => {})
        return json({ url: finalUrl, kind: "pdf" })
      }
      // Pages over 3 MB are not read on the gateway; the watch offers to open them on the PC instead.
      const raw = await readLimited(res, 3_000_000)
      const body = raw ? new TextDecoder().decode(raw) : "（页面太大，只能在电脑上打开）"
      if (!raw) return json({ url: finalUrl, kind: "text", title: finalUrl, markdown: body })
      if (!type.includes("html")) return json({ url: finalUrl, kind: "text", title: finalUrl, markdown: type.includes("json") ? "```json\n" + body.slice(0, 100_000) + "\n```" : body.slice(0, 200_000) })
      const { title, markdown } = await readerMarkdown(body, finalUrl)
      return json({ url: finalUrl, kind: "html", title, markdown: markdown.slice(0, 300_000) })
    } catch (err) {
      return json({ error: "fetch_failed", detail: String(err).slice(0, 200) }, 502)
    }
  }

  // Open something on the PC's own screen (the wearer asked for it explicitly).
  if (path === "/watch/open" && req.method === "POST") {
    const body: any = await req.json().catch(() => ({}))
    const raw = String(body?.target ?? "")
    const target = publicUrl(raw)?.toString() ?? (existsSync(resolvePath(raw, body?.base)) ? resolvePath(raw, body?.base) : undefined)
    if (!target) return json({ error: "not_found" }, 404)
    Bun.spawn(["xdg-open", target], { stdout: "ignore", stderr: "ignore", stdin: "ignore" })
    return json({ opened: target })
  }

  return undefined
}
