// A window's own sound, and nothing else (2026-11-29, the user: the sound of a video page, QQ音乐 and WeChat ran into each
// other on the watch; 「根治」). A live window used to record the whole private audio graph, where every program of the
// agent screen plays: each window heard all of them. Now a recorder of its own (pw-record, not connected by the policy)
// is linked to the playback streams of that one window's programs only, and kept linked as streams come and go.
//
// Whose a stream is, by the process that plays it:
//   a program on a screen of its own   its processes are in the card's systemd scope (opencode-<card>.scope)
//   a page of the agents' Chrome       its audio process is the agents' Chrome (one for all its pages: pages of the
//                                      agents' Chrome share it; other programs never)
//   a mirror of a desktop program      the desktop window's process, in the user's own audio graph: its scope there
//                                      (app-….scope, as GNOME starts programs), else that process and its children
// A window whose sound cannot be told apart gets none, never everyone's.

import type { Subprocess } from "bun"
import { readFileSync, readdirSync } from "node:fs"
import { join } from "node:path"

export type Graph = "private" | "user"
export type Source = { graph: Graph; owns: (pid: number) => boolean; what: string }

const RUN = process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid?.() ?? 1000}`
const HOME = process.env.HOME || "/"
const AGENT_CHROME = process.env.OCW_AGENT_CHROME_DIR || join(HOME, ".local/state/opencode-browser-agent/chrome")

export function graphEnv(graph: Graph): Record<string, string> {
  if (graph === "user") return { PATH: "/usr/bin:/bin", XDG_RUNTIME_DIR: RUN }
  const root = process.env.OCW_LIVE_AUDIO_RUNTIME || join(RUN, "opencode-browser-audio")
  return { PATH: "/usr/bin:/bin", XDG_RUNTIME_DIR: root, PIPEWIRE_RUNTIME_DIR: root, PIPEWIRE_REMOTE: "pipewire-0" }
}

function read(path: string): string | undefined {
  try {
    return readFileSync(path, "utf8")
  } catch {
    return undefined
  }
}

function cgroupOf(pid: number): string | undefined {
  return read(`/proc/${pid}/cgroup`)?.split("\n").find((l) => l.startsWith("0::"))?.slice(3)
}

function argsOf(pid: number): string[] {
  return (read(`/proc/${pid}/cmdline`) ?? "").split("\0").filter(Boolean)
}

function parentOf(pid: number): number {
  const stat = read(`/proc/${pid}/stat`) ?? ""
  return Number(stat.slice(stat.lastIndexOf(")") + 2).split(" ")[1]) || 0
}

function descends(pid: number, from: number): boolean {
  for (let p = pid, i = 0; p > 1 && i < 64; p = parentOf(p), i++) if (p === from) return true
  return false
}

/** The processes of one card's scope. */
function scopePids(card: string): number[] {
  const mark = `/opencode-${card}.scope`
  const out: number[] = []
  for (const name of readdirSync("/proc")) {
    if (!/^\d+$/.test(name)) continue
    if (cgroupOf(Number(name))?.endsWith(mark)) out.push(Number(name))
  }
  return out
}

async function exec(args: string[], env: Record<string, string>, ms = 3000): Promise<{ out: string; ok: boolean }> {
  const p = Bun.spawn(args, { stdin: "ignore", stdout: "pipe", stderr: "ignore", env })
  const timer = setTimeout(() => p.kill("SIGKILL"), ms)
  try {
    const out = await new Response(p.stdout).text()
    return { out, ok: (await p.exited) === 0 }
  } finally {
    clearTimeout(timer)
  }
}

async function run(args: string[], env: Record<string, string>, ms = 3000): Promise<string> {
  return (await exec(args, env, ms)).out
}

/** The --user-data-dir a Chrome process runs with (its command line may be one rewritten string). */
function profileOf(pid: number): string | undefined {
  return ` ${argsOf(pid).join(" ")} `.match(/ --user-data-dir=(\S+) /)?.[1]
}

/**
 * Where a card's sound comes from; undefined when it cannot be told (then it has none). [screen] is the agent screen's
 * X server, [xid] the card's window there.
 */
export async function sourceOf(card: string, kind: string, screen?: { display: string; auth: string }, xid?: number): Promise<Source | undefined> {
  const pids = scopePids(card)
  // A mirror: its host shows a desktop window; the sound is that program's, on the user's desktop.
  for (const pid of pids) {
    const args = argsOf(pid)
    if (!args.some((a) => a.endsWith("/mirror_host.py"))) continue
    const at = (flag: string) => args[args.indexOf(flag) + 1]
    const window = at("--window"), display = at("--source-display"), auth = at("--source-xauthority")
    if (!window || !/^:\d+(\.\d+)?$/.test(display ?? "")) return undefined
    const out = await run(["xprop", "-display", display!, "-id", window, "_NET_WM_PID"], { PATH: "/usr/bin:/bin", ...(auth ? { XAUTHORITY: auth } : {}) })
    const wpid = Number(out.match(/=\s*(\d+)/)?.[1] ?? 0)
    if (!wpid) return undefined
    const scope = cgroupOf(wpid)
    // GNOME starts each program in a scope of its own: all of its processes (a separate sound helper too). A program in
    // no such scope: that process and its children.
    const own = scope && /\/app-[^/]+\.scope$/.test(scope) ? scope : undefined
    return { graph: "user", what: `mirror:${wpid}`, owns: (pid) => (own ? cgroupOf(pid) === own : pid === wpid || descends(pid, wpid)) }
  }
  if (kind === "app") {
    if (!pids.length) return undefined
    const mark = `/opencode-${card}.scope`
    return { graph: "private", what: `scope:${card}`, owns: (pid) => cgroupOf(pid)?.endsWith(mark) === true }
  }
  if (kind === "web") {
    // Only a page of a Chrome whose profile is known: the one this card's window belongs to (asked of the window
    // itself). Its pages share that Chrome's audio process; another Chrome (another profile) is never heard.
    if (!screen || !xid) return undefined
    const out = await run(["xprop", "-display", screen.display, "-id", String(xid), "_NET_WM_PID"], { PATH: "/usr/bin:/bin", XAUTHORITY: screen.auth })
    const wpid = Number(out.match(/=\s*(\d+)/)?.[1] ?? 0)
    const profile = wpid ? profileOf(wpid) : undefined
    if (!profile || profile !== AGENT_CHROME) return undefined
    return {
      graph: "private",
      what: "agent-chrome",
      owns: (pid) => !cgroupOf(pid)?.includes("/opencode-panel-") && profileOf(pid) === profile,
    }
  }
  return undefined
}

/**
 * A recorder in [source]'s audio graph that the policy leaves alone (node.autoconnect=false), linked here to the
 * output ports of the source's playback streams, looked at every second. Raw 48 kHz mono 16-bit PCM to [onPcm].
 */
export class Tap {
  readonly name = `ocw-live-${Math.random().toString(36).slice(2, 10)}`
  private rec?: Subprocess<"ignore", "pipe", "ignore">
  private timer?: ReturnType<typeof setInterval>
  private busy = false
  private stopped = false
  private failures = 0

  constructor(
    private source: Source,
    private guard: string[],
    private onPcm: (chunk: Uint8Array) => void,
    private onEnd: (why: string) => void,
  ) {}

  start() {
    const env = graphEnv(this.source.graph)
    this.rec = Bun.spawn(
      [...this.guard, "/usr/bin/pw-record", "-P", "node.autoconnect=false", "-P", `node.name=${this.name}`, "-P", "media.name=opencode-watch",
        "--rate", "48000", "--channels", "1", "--format", "s16", "--latency", "40ms", "-"],
      { stdin: "ignore", stdout: "pipe", stderr: "ignore", env },
    )
    const rec = this.rec
    void (async () => {
      const reader = rec.stdout.getReader()
      try {
        while (true) {
          const { value, done } = await reader.read()
          if (done) break
          if (value?.length) this.onPcm(value)
        }
      } catch {}
      if (!this.stopped) this.onEnd("录音停止了")
    })()
    this.timer = setInterval(() => void this.link(), 1000)
    setTimeout(() => void this.link(), 150)
  }

  stop() {
    this.stopped = true
    if (this.timer) clearInterval(this.timer)
    try {
      this.rec?.kill("SIGKILL")
    } catch {}
  }

  /** Links exactly the source's playback streams to the recorder; unlinks what is no longer the source's. */
  private async link() {
    if (this.busy || this.stopped) return
    this.busy = true
    try {
      await this.linkOnce()
    } catch (err) {
      // pw-dump/pw-link could not be run: this sound ends (said to the watch); the gateway goes on.
      if (!this.stopped) {
        this.stop()
        this.onEnd(`声音连接失败：${String(err).slice(0, 120)}`)
      }
    } finally {
      this.busy = false
    }
  }

  private async linkOnce() {
    {
      const env = graphEnv(this.source.graph)
      let graph: any[]
      // Whose a stream is cannot be told without the graph: then nothing is heard (the session ends, said to the watch),
      // never what was linked before.
      const dump = await exec(["pw-dump"], env)
      if (!dump.ok) throw new Error("pw-dump 失败")
      try {
        graph = JSON.parse(dump.out)
      } catch {
        throw new Error("音频图读不出来")
      }
      const props = (o: any) => o?.info?.props ?? {}
      const me = graph.find((o) => String(o.type).endsWith(":Node") && props(o)["node.name"] === this.name)
      if (!me) return
      const inputs = graph.filter((o) => String(o.type).endsWith(":Port") && props(o)["node.id"] === me.id && props(o)["port.direction"] === "in").map((o) => o.id)
      if (!inputs.length) return
      const theirs = new Set(
        graph
          .filter((o) => String(o.type).endsWith(":Node") && props(o)["media.class"] === "Stream/Output/Audio" && this.source.owns(Number(props(o)["application.process.id"]) || 0))
          .map((o) => o.id),
      )
      const want = new Set(
        graph
          .filter((o) => String(o.type).endsWith(":Port") && theirs.has(props(o)["node.id"]) && props(o)["port.direction"] === "out" && !String(props(o)["port.name"] ?? "").startsWith("monitor"))
          .map((o) => o.id),
      )
      const have = new Map<number, number>() // output port → link
      for (const o of graph) {
        if (!String(o.type).endsWith(":Link")) continue
        const i = o.info?.["input-port-id"] ?? props(o)["link.input.port"]
        const out = o.info?.["output-port-id"] ?? props(o)["link.output.port"]
        if (inputs.includes(i)) have.set(Number(out), o.id)
      }
      // Undone first, and at once: a stream no longer this window's must never stay heard (a failure ends the session).
      for (const [out, link] of have) if (!want.has(out) && !(await exec(["pw-link", "-d", String(link)], env)).ok) {
        throw new Error("撤不掉不属于这个窗口的声音")
      }
      // A link that would not be made is tried again next second (a stream may just have gone); three seconds in a row
      // of that and this sound ends, said to the watch.
      let failed = false
      for (const out of want) if (!have.has(out)) failed = !(await exec(["pw-link", String(out), String(inputs[0])], env)).ok || failed
      this.failures = failed ? this.failures + 1 : 0
      if (this.failures >= 3) throw new Error("pw-link 一直失败")
    }
  }
}
