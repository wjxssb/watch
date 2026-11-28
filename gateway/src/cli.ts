#!/usr/bin/env bun
// opencode-watch: local administration of the watch gateway.

import { readFileSync } from "node:fs"
import { homedir } from "node:os"
import { join } from "node:path"

const HOME = homedir()
const STATE_DIR = process.env.OCW_STATE_DIR ?? join(HOME, ".local/state/opencode-watch")
const CONFIG_PATH = process.env.OCW_CONFIG ?? join(HOME, ".config/opencode-watch/gateway.json")

function port(): number {
  if (process.env.OCW_PORT) return Number(process.env.OCW_PORT)
  try {
    return Number(JSON.parse(readFileSync(CONFIG_PATH, "utf8")).port ?? 29380)
  } catch {
    return 29380
  }
}

async function call(method: string, path: string, body?: unknown) {
  let key: string
  try {
    key = readFileSync(join(STATE_DIR, "admin.key"), "utf8").trim()
  } catch {
    console.error("网关还没有运行过（找不到 admin.key）。先启动: systemctl --user start opencode-watch-gateway")
    process.exit(2)
  }
  let res: Response
  try {
    res = await fetch(`http://127.0.0.1:${port()}${path}`, {
      method,
      headers: { "x-ocw-admin": key, ...(body ? { "content-type": "application/json" } : {}) },
      body: body ? JSON.stringify(body) : undefined,
    })
  } catch {
    console.error(`连不上网关 (127.0.0.1:${port()})。检查: systemctl --user status opencode-watch-gateway`)
    process.exit(2)
  }
  const data: any = await res.json().catch(() => ({}))
  if (!res.ok) {
    console.error(`失败: ${data.error ?? res.status}`)
    process.exit(1)
  }
  return data
}

function ago(ms?: number) {
  if (!ms) return "从未"
  const s = Math.round((Date.now() - ms) / 1000)
  if (s < 90) return `${s} 秒前`
  if (s < 5400) return `${Math.round(s / 60)} 分钟前`
  if (s < 129600) return `${Math.round(s / 3600)} 小时前`
  return `${Math.round(s / 86400)} 天前`
}

const [cmd = "status", arg] = process.argv.slice(2)

switch (cmd) {
  case "status": {
    const st = await call("GET", "/admin/state")
    console.log(`网关 ${st.version}  端口 ${st.port}`)
    console.log(`监听: ${st.listening.join(", ") || "无"}`)
    console.log(
      st.tailscale.running
        ? `Tailscale: 运行中  ${st.tailscale.ip4}  ${st.tailscale.dnsName ?? ""}`
        : "Tailscale: 未运行（手表无法从外面连进来；运行 sudo tailscale up）",
    )
    console.log(`\n已配对设备 (${st.devices.length}):`)
    for (const d of st.devices) console.log(`  ${d.id}  ${d.name}${d.model ? ` · ${d.model}` : ""}  最近连接 ${ago(d.lastSeen)}${d.lastAddress ? ` 来自 ${d.lastAddress}` : ""}`)
    if (st.pending.length) {
      console.log(`\n等待批准 (${st.pending.length}):`)
      for (const p of st.pending) console.log(`  配对码 ${p.code}  ${p.name}${p.model ? ` · ${p.model}` : ""}  来自 ${p.address}  →  opencode-watch approve ${p.code}`)
    }
    break
  }
  case "approve": {
    if (!arg) {
      console.error("用法: opencode-watch approve <手表上显示的 6 位配对码>")
      process.exit(2)
    }
    const r = await call("POST", "/admin/approve", { code: arg })
    console.log(`已批准: ${r.approved.name}${r.approved.model ? ` · ${r.approved.model}` : ""} (${r.approved.id})`)
    break
  }
  case "revoke": {
    if (!arg) {
      console.error("用法: opencode-watch revoke <设备 ID>   (设备 ID 见 opencode-watch status)")
      process.exit(2)
    }
    const r = await call("POST", "/admin/revoke", { deviceId: arg })
    console.log(`已撤销: ${r.revoked.name} (${r.revoked.id})`)
    break
  }
  default:
    console.log("用法: opencode-watch [status | approve <配对码> | revoke <设备ID>]")
    process.exit(cmd === "help" || cmd === "--help" ? 0 : 2)
}
