// Usage per agent for the watch's Usage page. OpenCode's own stats give totals and models, not agents; every
// session records its agent, model, tokens and cost, so they are added up here (on the PC: the watch would have to
// page through thousands of sessions). Sessions are counted by when they were made; a session's tokens are its whole
// life's (sessions rarely outlive a day, so a day's figures are close, never a recount of messages).

type Up = () => { port: number; auth: string }

export type Tokens = { input: number; output: number; reasoning: number; cache: { read: number; write: number } }
type ModelRow = { providerID: string; id: string; variant: string; sessions: number; cost: number; tokens: Tokens }
type AgentRow = { agent: string; sessions: number; cost: number; tokens: Tokens; models: ModelRow[] }

const json = (body: unknown, status = 200) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } })
const zero = (): Tokens => ({ input: 0, output: 0, reasoning: 0, cache: { read: 0, write: 0 } })
const n = (v: unknown) => (typeof v === "number" && Number.isFinite(v) && v > 0 ? v : 0)

function add(into: Tokens, t: any) {
  into.input += n(t?.input)
  into.output += n(t?.output)
  into.reasoning += n(t?.reasoning)
  into.cache.read += n(t?.cache?.read)
  into.cache.write += n(t?.cache?.write)
}

const total = (t: Tokens) => t.input + t.output + t.reasoning + t.cache.read + t.cache.write

/** The agent a session is counted under: its own, else "script" for a script's `opencode run`, else "other". */
export function agentOf(s: any): string {
  const a = typeof s?.agent === "string" ? s.agent.trim() : ""
  if (a) return a
  return s?.metadata?.["opencode.interactive"]?.client === "run" ? "script" : "other"
}

/** Sessions (as OpenCode lists them) added up per agent, and per model within each, for those made in [from, to). */
export function tally(sessions: any[], from?: number, to?: number): AgentRow[] {
  const agents = new Map<string, AgentRow>()
  for (const s of sessions) {
    const made = n(s?.time?.created)
    if (from !== undefined && made < from) continue
    if (to !== undefined && made >= to) continue
    const key = agentOf(s)
    const row = agents.get(key) ?? { agent: key, sessions: 0, cost: 0, tokens: zero(), models: [] }
    agents.set(key, row)
    row.sessions++
    row.cost += n(s?.cost)
    add(row.tokens, s?.tokens)
    const pid = String(s?.model?.providerID ?? ""), mid = String(s?.model?.id ?? ""), variant = String(s?.model?.variant ?? "")
    let m = row.models.find((x) => x.providerID === pid && x.id === mid && x.variant === variant)
    if (!m) { m = { providerID: pid, id: mid, variant, sessions: 0, cost: 0, tokens: zero() }; row.models.push(m) }
    m.sessions++
    m.cost += n(s?.cost)
    add(m.tokens, s?.tokens)
  }
  const list = [...agents.values()].filter((a) => a.sessions > 0)
  for (const a of list) a.models.sort((x, y) => total(y.tokens) - total(x.tokens))
  return list.sort((x, y) => total(y.tokens) - total(x.tokens))
}

const PAGE = 500
const MAX_PAGES = 60

/** Every session OpenCode lists, newest first, down to those last changed before [from] (made before it, then). */
async function sessions(up: Up, from?: number): Promise<any[]> {
  const out: any[] = []
  let cursor: string | undefined
  for (let page = 0; page < MAX_PAGES; page++) {
    const u = up()
    const q = new URLSearchParams({ limit: String(PAGE) })
    if (cursor) q.set("cursor", cursor)
    else q.set("order", "desc")
    const res = await fetch(`http://127.0.0.1:${u.port}/api/session?${q}`, { headers: { authorization: u.auth }, signal: AbortSignal.timeout(8000) })
    if (!res.ok) throw new Error(`sessions: HTTP ${res.status}`)
    const body: any = await res.json()
    const data: any[] = Array.isArray(body?.data) ? body.data : []
    out.push(...data)
    const changed = data.map((s) => Math.max(n(s?.time?.updated), n(s?.time?.created)))
    if (from !== undefined && data.length && Math.max(...changed) < from) break
    cursor = typeof body?.cursor?.next === "string" ? body.cursor.next : undefined
    if (!cursor || data.length < PAGE) break
  }
  return out
}

/** One reading at a time per range, kept for half a minute: the page asks again when it is opened, not per frame. */
const kept = new Map<string, { at: number; body: unknown }>()
const inflight = new Map<string, Promise<unknown>>()

export async function usageAgents(up: Up, from?: number, to?: number): Promise<unknown> {
  const key = `${from ?? ""}-${to ?? ""}`
  const k = kept.get(key)
  if (k && Date.now() - k.at < 30_000) return k.body
  const running = inflight.get(key)
  if (running) return running
  const p = sessions(up, from).then((list) => {
    const body = { range: { from: from ?? null, to: to ?? null }, agents: tally(list, from, to) }
    kept.set(key, { at: Date.now(), body })
    if (kept.size > 40) kept.delete(kept.keys().next().value!)
    return body
  }).finally(() => inflight.delete(key))
  inflight.set(key, p)
  return p
}

const num = (v: string | null) => (v !== null && /^\d{1,16}$/.test(v) ? Number(v) : undefined)

export async function usageRoute(path: string, url: URL, up: Up): Promise<Response | undefined> {
  if (path !== "/watch/usage/agents") return undefined
  try {
    return json(await usageAgents(up, num(url.searchParams.get("from")), num(url.searchParams.get("to"))))
  } catch (e) {
    return json({ error: "unavailable", message: String((e as Error)?.message ?? e) }, 502)
  }
}
