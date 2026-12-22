import { afterEach, beforeEach, describe, expect, test } from "bun:test"
import { addWords, hear, listening } from "./writing"

let n = 0
const id = () => `evt_${(0x29e000000000 + ++n).toString(16)}Abc`
const say = (type: string, data: object, at = id()) => {
  const line = `data: ${JSON.stringify({ id: at, created: 1, type: `session.${type}`, data: { sessionID: "ses_1", ...data } })}`
  hear(line)
  return { at, line }
}
const text = (what: string, more: object = {}) => say(`text.${what}`, { assistantMessageID: "msg_1", ordinal: 0, ...more })
const running = (content: any[], more: object = {}) => ({ id: "msg_1", type: "assistant", time: { created: 1 }, content, ...more })
const none = { read: () => new Promise<{ done: boolean }>(() => {}), cancel: async () => {} }

describe("what is being written", () => {
  let open: { over(): void }
  beforeEach(() => { open = listening(none, () => {}) })
  afterEach(() => open.over()) // with no stream open the words are forgotten

  test("is put into the messages read, up to the last word heard", () => {
    text("started")
    text("delta", { delta: "The fix " })
    const last = text("delta", { delta: "is in" }).at
    const m = running([{ type: "text", text: "" }])
    addWords([m])
    expect(m.content[0]).toEqual({ type: "text", text: "The fix is in", ocw: { upTo: last, whole: true } })
  })

  test("each paragraph and thought its own words, and a finished one keeps those of the record", () => {
    text("delta", { delta: "first" })
    text("started", { ordinal: 1 })
    text("delta", { ordinal: 1, delta: "second" })
    say("reasoning.started", { assistantMessageID: "msg_1", ordinal: 0 })
    say("reasoning.delta", { assistantMessageID: "msg_1", ordinal: 0, delta: "hm" })
    const m = running([{ type: "text", text: "First, whole." }, { type: "tool", id: "c" }, { type: "reasoning", text: "" }, { type: "text", text: "" }])
    addWords([m])
    expect(m.content.map((c: any) => c.text)).toEqual(["First, whole.", undefined, "hm", "second"])
    expect(m.content[0].ocw).toBeUndefined()
  })

  test("says so when its beginning was not heard", () => {
    text("delta", { delta: "in the middle" })
    const m = running([{ type: "text", text: "" }])
    addWords([m])
    expect(m.content[0].ocw.whole).toBe(false)
  })

  test("the same words from a second stream are not taken twice", () => {
    const said = [text("started"), text("delta", { delta: "one " }), text("delta", { delta: "two" })]
    for (const s of said) hear(s.line)
    const m = running([{ type: "text", text: "" }])
    addWords([m])
    expect(m.content[0].text).toBe("one two")
  })

  test("a paragraph that has just been finished is whole, for a record read a moment before", () => {
    text("delta", { delta: "half" })
    text("ended", { text: "half and the rest" })
    const m = running([{ type: "text", text: "" }])
    addWords([m])
    expect(m.content[0]).toMatchObject({ text: "half and the rest", ocw: { whole: true } })
    // A straggler of a second stream does not go on with it.
    text("delta", { delta: " again" })
    const later = running([{ type: "text", text: "" }])
    addWords([later])
    expect(later.content[0].text).toBe("half and the rest")
  })

  test("a finished message and one of another kind are left alone", () => {
    text("delta", { delta: "x" })
    const done = running([{ type: "text", text: "" }], { time: { created: 1, completed: 2 } })
    const user = { id: "msg_1", type: "user", content: [{ type: "text", text: "" }] }
    addWords([done, user, null, { id: "msg_1", type: "assistant" }])
    expect(done.content[0].text).toBe("")
    expect(user.content[0].text).toBe("")
  })

  test("a paragraph that has only begun says so: nothing of it was missed", () => {
    text("started")
    const m = running([{ type: "text", text: "" }, { type: "text", text: "" }])
    addWords([m])
    expect(m.content[0]).toEqual({ type: "text", text: "", ocw: { upTo: expect.any(String), whole: true } })
    expect(m.content[1]).toEqual({ type: "text", text: "" })
  })

  test("lines that are no events of a session are passed over", () => {
    for (const l of ["", ": ping", "data: {", 'data: {"type":"session.text.delta"}', 'data: {"id":"e","type":"session.text.delta","data":null}']) hear(l)
    const m = running([{ type: "text", text: "" }])
    addWords([m])
    expect(m.content[0].text).toBe("")
  })
})

describe("a stream the watch has let go of", () => {
  const stream = () => {
    let give: ((v: { done: boolean }) => void) | undefined
    const s = { reads: 0, cancelled: 0, stopped: 0, read: () => { s.reads++; return new Promise<{ done: boolean }>((r) => (give = r)) }, cancel: async () => { s.cancelled++ }, next: (done = false) => give?.({ done }) }
    return s
  }
  const words = () => { const m = running([{ type: "text", text: "" }]); addWords([m]); return m.content[0].text }

  test("is read on, and ends after its time; then nothing is remembered", async () => {
    const s = stream(), it = listening(s, () => s.stopped++, 60)
    text("delta", { delta: "half" })
    it.leave()
    it.leave()
    expect(s.reads).toBe(1)
    s.next()
    await Bun.sleep(5)
    expect(s.reads).toBe(2)
    expect(words()).toBe("half")
    await Bun.sleep(80)
    expect([s.cancelled, s.stopped]).toEqual([1, 1])
    expect(words()).toBe("")
  })

  test("goes a moment after a watch listens again, and what it heard stays", async () => {
    const a = stream(), first = listening(a, () => a.stopped++, 10_000, 20)
    text("started")
    text("delta", { delta: "one" })
    first.leave()
    const b = stream(), second = listening(b, () => b.stopped++, 10_000, 20)
    text("delta", { delta: " two" })
    await Bun.sleep(40)
    expect([a.stopped, b.stopped]).toEqual([1, 0])
    expect(words()).toBe("one two")
    second.over()
    expect(words()).toBe("")
  })

  test("ends with the PC's end of it", async () => {
    const s = stream(), it = listening(s, () => s.stopped++, 10_000)
    text("delta", { delta: "half" })
    it.leave()
    s.next(true)
    await Bun.sleep(5)
    expect(s.stopped).toBe(1)
    expect(words()).toBe("")
  })
})
