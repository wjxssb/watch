import { describe, expect, test } from "bun:test"
import { agentOf, tally } from "./usage"

const s = (agent: string | undefined, created: number, tokens: any, cost = 0, model = { providerID: "p", id: "m", variant: "" }, client?: string) => ({
  agent, time: { created, updated: created + 10 }, tokens, cost, model,
  metadata: client ? { "opencode.interactive": { client } } : undefined,
})
const t = (input: number, output = 0, reasoning = 0, read = 0, write = 0) => ({ input, output, reasoning, cache: { read, write } })

describe("usage per agent", () => {
  test("adds up tokens and cost per agent, biggest first, with models inside", () => {
    const rows = tally([
      s("build", 100, t(10, 2, 1, 100, 5), 0.5),
      s("build", 200, t(5, 1, 0, 50, 0), 0.25, { providerID: "q", id: "n", variant: "max" }),
      s("research", 150, t(1, 1, 1, 1, 1)),
    ])
    expect(rows.map((r) => r.agent)).toEqual(["build", "research"])
    expect(rows[0].sessions).toBe(2)
    expect(rows[0].cost).toBeCloseTo(0.75)
    expect(rows[0].tokens).toEqual(t(15, 3, 1, 150, 5))
    expect(rows[0].models.map((m) => `${m.providerID}/${m.id}`)).toEqual(["p/m", "q/n"])
  })

  test("counts only sessions made in the range", () => {
    const rows = tally([s("build", 99, t(1)), s("build", 100, t(2)), s("build", 199, t(4)), s("build", 200, t(8))], 100, 200)
    expect(rows[0].tokens.input).toBe(6)
    expect(rows[0].sessions).toBe(2)
  })

  test("a session without an agent is a script's when a script started it, else other", () => {
    expect(agentOf({ agent: "" , metadata: { "opencode.interactive": { client: "run" } } })).toBe("script")
    expect(agentOf({})).toBe("other")
    expect(agentOf({ agent: " research " })).toBe("research")
  })

  test("bad numbers count as nothing", () => {
    const rows = tally([s("x", 1, { input: -5, output: "7", reasoning: null, cache: { read: Number.NaN } }, -1)])
    expect(rows[0].tokens).toEqual(t(0))
    expect(rows[0].cost).toBe(0)
  })
})
