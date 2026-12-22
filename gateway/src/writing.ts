// What is being written right now.
//
// OpenCode's record has the words of a paragraph (or of a thought) only once it is finished: before that they are said
// once, in the event stream, to whoever listens. The watch's app ends when it is left and starts anew when it is looked
// at again, often in the middle of an answer, and all it could show was what came after that. The words pass through
// here on their way to the watch anyway: they are kept until the paragraph is finished, and put into the messages the
// watch reads.

type Piece = {
  session: string
  text: string
  /** Heard from its first word on. */
  whole: boolean
  /** The last event in it. */
  last: string
  /** Finished: kept a moment longer, for a record read just before that. */
  ended: number
}

const MOST = 64 // pieces; more than that are not being written at once
const LONGEST = 400_000 // characters of one
const AFTERWARDS = 10_000

const pieces = new Map<string, Piece>()
const key = (message: string, kind: string, ordinal: number) => `${message} ${kind} ${ordinal}`

function tidy(now: number) {
  for (const [k, p] of pieces) if (p.ended && now - p.ended > AFTERWARDS) pieces.delete(k)
  for (const k of pieces.keys()) {
    if (pieces.size <= MOST) break
    pieces.delete(k)
  }
}

/** One line of an event stream on its way to a watch. Two streams may say the same: what was heard already is not taken twice. */
export function hear(line: string, now = Date.now()) {
  // What it is stands at the front: a line can be megabytes long.
  if (!line.startsWith("data:") || !/"session\.(text|reasoning|step|execution)\./.test(line.slice(0, 600))) return
  let ev: any
  try {
    ev = JSON.parse(line.slice(5))
  } catch {
    return
  }
  const d = ev?.data
  const [, what, did] = String(ev?.type ?? "").split(".")
  if (!d || typeof ev.id !== "string" || typeof d.sessionID !== "string") return
  if (what === "step" || what === "execution") {
    // Nothing of what the session wrote before goes on.
    if (what === "step" && did === "started") return
    for (const p of pieces.values()) if (p.session === d.sessionID && !p.ended && ev.id > p.last) p.ended = now
    tidy(now)
    return
  }
  if (what !== "text" && what !== "reasoning") return
  const k = key(String(d.assistantMessageID ?? ""), what, Number(d.ordinal ?? 0))
  const p = pieces.get(k)
  if (p && ev.id <= p.last) return
  if (did === "started") {
    pieces.delete(k)
    pieces.set(k, { session: d.sessionID, text: "", whole: true, last: ev.id, ended: 0 })
    tidy(now)
  } else if (did === "delta" && typeof d.delta === "string") {
    if (p?.ended) return
    const at = p ?? { session: d.sessionID, text: "", whole: false, last: "", ended: 0 }
    at.text += d.delta
    at.last = ev.id
    if (at.text.length > LONGEST) {
      at.text = at.text.slice(-LONGEST / 2)
      at.whole = false
    }
    if (!p) {
      pieces.set(k, at)
      tidy(now)
    }
  } else if (did === "ended" && p) {
    if (typeof d.text === "string") {
      p.text = d.text
      p.whole = true
    }
    p.last = ev.id
    p.ended = now
  }
}

/**
 * Puts the words into messages just read from the record, where it has none yet. `ocw.upTo` is the last event in them:
 * what the watch hears after that comes on top. `ocw.whole`: false when their beginning was not heard. A paragraph
 * nothing was heard of has no `ocw`.
 */
export function addWords(messages: any[]) {
  if (pieces.size === 0) return
  for (const m of messages) {
    if (m?.type !== "assistant" || m.time?.completed || !Array.isArray(m.content)) continue
    const nth: Record<string, number> = {}
    for (const c of m.content) {
      if (c?.type !== "text" && c?.type !== "reasoning") continue
      const ordinal = nth[c.type] ?? 0
      nth[c.type] = ordinal + 1
      const p = c.text ? undefined : pieces.get(key(m.id, c.type, ordinal))
      if (!p) continue
      c.text = p.text // none yet when it has only begun
      c.ocw = { upTo: p.last, whole: p.whole }
    }
  }
}

// ---------------------------------------------------------------- the streams the words come from

type Reader = { read(): Promise<{ done: boolean }>; cancel(): Promise<unknown> }

const LINGER_MS = 10 * 60_000
let streams = 0
/** Ends the stream that is read on although its watch has let go of it. */
let left: (() => void) | undefined

/**
 * An event stream on its way to a watch. When the watch lets go of it ([leave]) it is read on for a while: the app ends
 * with a paragraph half written, and comes back for the rest. One such stream is enough, they all say the same, and none
 * once a watch listens again. [over]: the PC's end is closed. With no stream left the words being written are forgotten,
 * for what comes after a pause does not follow on them.
 */
export function listening(reader: Reader, stop: () => void, wait = LINGER_MS, overlap = 2000) {
  streams++
  const before = left
  if (before) setTimeout(before, overlap)
  let open = true
  const over = () => {
    if (!open) return
    open = false
    if (--streams === 0) pieces.clear()
  }
  let gone = false
  const leave = () => {
    if (gone || !open) return
    gone = true
    left?.()
    const end = () => {
      clearTimeout(timer)
      if (left === end) left = undefined
      if (!open) return
      over()
      reader.cancel().catch(() => {})
      stop()
    }
    const timer = setTimeout(end, wait)
    left = end
    void (async () => {
      try {
        while (!(await reader.read()).done);
      } catch {}
      end()
    })()
  }
  return { leave, over }
}
