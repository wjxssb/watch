package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.BuildConfig
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject

// --------------------------------------------------------------------- hub

@Composable
fun HubScreen() {
    val nav = LocalNav.current
    val store = LocalApp.current.store
    val pending = store.permissions.size + store.forms.size
    ListScreen { ctx ->
        item { Heading("Everything", modifier = morph(ctx.spec)) }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Windows, label = "Workbench") { nav.go("workbench") }
                RoundAction(Ic.Computer, label = "PC") { nav.go("computer") }
                RoundAction(Ic.Bolt, label = "Running") { nav.go("running", "") }
            }
        }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Diff, label = "Changes") { nav.go("vcs") }
                RoundAction(Ic.Plug, label = "MCP") { nav.go("mcp") }
                RoundAction(Ic.Sliders, label = "Settings") { nav.go("settings") }
            }
        }
        item { Section("OpenCode", morph(ctx.spec)) }
        item { Item("Waiting for you", sub = if (pending == 0) "None" else "$pending waiting for you", icon = Ic.Shield, tint = if (pending > 0) T.c.yellow else T.c.muted, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("requests") } }
        item { Item("Helper models", icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("controls") } }
        item { Item("Models and providers", icon = Ic.Stack, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("providers") } }
        item { Item("Skills", icon = Ic.Book, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("skills") } }
        item { Item("Plugins", icon = Ic.Puzzle, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("plugins") } }
        item { Item("Saved permissions", icon = Ic.Check, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("saved") } }
        item { Item("Usage", icon = Ic.Chart, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("stats") } }
        item { Item("Worktrees", icon = Ic.Branch, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("worktrees") } }
        item { Item("Reload the configuration", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act("Reload") { store.api.post("/api/location/reload"); store.toast("Reloaded") } } }
    }
}

// ---------------------------------------------------------------- computer

@Composable
fun ComputerScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var status by remember { mutableStateOf<JsonObject?>(null) }
    val node by app.link.node.collectAsState()
    LaunchedEffect(Unit) {
        while (true) {
            runCatching { status = store.api.get("/watch/status").obj }
            delay(4000)
        }
    }
    val s = status
    // Why the watch is not connected (the home screen shows only the dot's colour): said here, while retrying too.
    val why = if (store.conn == io.ocwatch.app.data.Conn.Online) "" else store.connError.ifEmpty { if (store.conn == io.ocwatch.app.data.Conn.Connecting) "Connecting…" else "Not connected" }
    if (s == null) { Centered(Ic.Computer, app.ui.targetName.ifEmpty { "PC" }, sub = why.ifEmpty { null }, busy = store.conn != io.ocwatch.app.data.Conn.Offline); return }
    val sys = s["system"].obj
    val cpus = sys["cpus"].long.coerceAtLeast(1)
    val load = sys["load"].arr.firstOrNull().double
    val memTotal = sys["memTotal"].double
    val memUsed = memTotal - sys["memFree"].double
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        ListScreen { ctx ->
            item {
                val gpus = sys["gpus"].arr
                val vramUsed = gpus.sumOf { it["memUsedMiB"].double }
                val vramTotal = gpus.sumOf { it["memTotalMiB"].double }.coerceAtLeast(1.0)
                val gpuUtil = if (gpus.isEmpty()) 0.0 else gpus.sumOf { it["util"].double } / gpus.size
                val rings = buildList {
                    add(Ring("CPU", (load / cpus).toFloat(), T.c.blue, "${(load * 100 / cpus).toInt()}%"))
                    add(Ring("Memory", (memUsed / memTotal).toFloat(), T.c.purple, "${(memUsed * 100 / memTotal).toInt()}%"))
                    if (gpus.isNotEmpty()) {
                        add(Ring("GPU", (gpuUtil / 100).toFloat(), T.c.green, "${gpuUtil.toInt()}%"))
                        add(Ring("VRAM", (vramUsed / vramTotal).toFloat(), T.c.yellow, "${(vramUsed * 100 / vramTotal).toInt()}%"))
                    }
                }
                RingGauge(
                    rings, center = s["host"].text.substringBefore('-').take(10),
                    sub = "Up " + (sys["uptime"].double / 3600).let { if (it > 48) "${(it / 24).toInt()} d" else "${it.toInt()} h" },
                    modifier = morph(ctx.spec),
                )
            }
            if (why.isNotEmpty()) item { Item(why, icon = Ic.Warn, tint = T.c.yellow, maxTitleLines = 3, modifier = morph(ctx.spec)) }
            // Which computer this is: its full name here (the home screen shows only a dot for it).
            item {
                Item(
                    s["host"].text.ifEmpty { app.ui.targetName.ifEmpty { "PC" } },
                    sub = listOf(app.ui.targetName.takeIf { it.isNotEmpty() && it != s["host"].text }, if (app.ui.mode == "direct") "Direct" else "Tailscale").filterNotNull().joinToString(" · "),
                    icon = Ic.Computer, tint = T.c.green, modifier = morph(ctx.spec),
                )
            }
            item { Section("Detail", morph(ctx.spec)) }
            item { Item("CPU", sub = "Load ${String.format("%.2f", load)} · $cpus threads", trailing = "${(load * 100 / cpus).toInt()}%", icon = Ic.Gauge, tint = T.c.blue, modifier = morph(ctx.spec)) }
            item { Item("Memory", sub = String.format("%.1f / %.0f GB", memUsed / 1e9, memTotal / 1e9), trailing = "${(memUsed * 100 / memTotal).toInt()}%", icon = Ic.Stack, tint = T.c.purple, modifier = morph(ctx.spec)) }
            for (g in sys["gpus"].arr) item {
                Item(
                    g["name"].text.removePrefix("NVIDIA ").removePrefix("GeForce "),
                    sub = String.format("VRAM %.1f / %.1f GB · %d°C", g["memUsedMiB"].double / 1024, g["memTotalMiB"].double / 1024, g["tempC"].long),
                    trailing = "${g["util"].long}%", icon = Ic.Bolt, tint = T.c.green, modifier = morph(ctx.spec),
                )
            }
            item { Section("Services", morph(ctx.spec)) }
            item { Item("OpenCode", sub = s.path("opencode", "version").text.ifEmpty { "Not running" }, icon = Ic.Prompt, tint = if (s["opencode"].obj != null) T.c.green else T.c.red, modifier = morph(ctx.spec)) }
            item { Item("Watch gateway", sub = s["gateway"].text, icon = Ic.Link, tint = T.c.green, modifier = morph(ctx.spec)) }
            item {
                Item(
                    "Connect", sub = if (app.ui.mode == "direct") "Direct ${app.ui.targetHost}" else "Tailscale · " + (if (node.relay.isNotEmpty()) "Relay ${node.relay}" else "Direct") + " · ${node.ip}",
                    icon = Ic.Mesh, tint = T.c.green, modifier = morph(ctx.spec),
                )
            }
            item { Section("Doing", morph(ctx.spec)) }
            item { Item("Workbench", sub = "Files · apps · web · terminals", icon = Ic.Windows, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("workbench") } }
        }
    }
}

// --------------------------------------------------------------------- mcp

@Composable
fun McpScreen() {
    val store = LocalApp.current.store
    Loaded("mcp", "MCP", load = { store.api.data("/api/mcp").arr.mapNotNull { it.obj } }) { servers, reload ->
        ListScreen { ctx ->
            val up = servers.count { it.path("status", "status").text == "connected" }
            item { Heading("MCP servers", sub = "$up / ${servers.size}", modifier = morph(ctx.spec)) }
            items(servers.size, key = { servers[it]["name"].text }) { i ->
                val sv = servers[i]
                val st = sv.path("status", "status").text
                Item(
                    sv["name"].text,
                    sub = when (st) { "connected" -> "Connected"; "disabled" -> "Off"; "failed" -> "Failed: " + sv.path("status", "error").text.take(60); "needs_auth", "needs-auth" -> "Needs a sign-in"; "pending" -> "Connecting"; else -> st },
                    icon = Ic.Plug, tint = when (st) { "connected" -> T.c.green; "failed" -> T.c.red; "disabled" -> T.c.faint; else -> T.c.yellow }, modifier = morph(ctx.spec),
                ) {
                    store.act("MCP") {
                        val op = if (st == "connected") "disconnect" else "connect"
                        store.api.post("/api/experimental/mcp/${sv["name"].text}/$op")
                        store.toast(if (op == "connect") "Connecting to ${sv["name"].text}" else "Disconnected ${sv["name"].text}")
                        delay(600); reload()
                    }
                }
            }
        }
    }
}

@Composable
fun PluginsScreen() {
    val store = LocalApp.current.store
    Loaded("plugins", "Plugins", load = { store.api.data("/api/plugin").arr.mapNotNull { it.obj } }) { list, reload ->
        ListScreen { ctx ->
            item { Heading("Plugins", sub = "${list.size}", modifier = morph(ctx.spec)) }
            item { Item("Check for updates", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act("Check for updates") { store.api.post("/api/plugin/check"); store.toast("Checked"); reload() } } }
            items(list.size) { i ->
                val p = list[i]
                val st = p.path("state", "status").text
                Item(
                    p["id"].text.ifEmpty { p.path("source", "path").text.substringAfterLast('/') },
                    sub = listOf(p.path("source", "type").text, st, p.path("state", "error").text.take(60)).filter { it.isNotEmpty() }.joinToString(" · "),
                    icon = Ic.Puzzle, tint = if (st == "active") T.c.green else if (st == "failed" || st == "error") T.c.red else T.c.muted, modifier = morph(ctx.spec),
                )
            }
        }
    }
}

@Composable
fun SkillsScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("skills", "Skills", load = { store.api.data("/api/skill").arr.mapNotNull { it.obj } }) { list, _ ->
        ListScreen { ctx ->
            item { Heading("Skills", sub = "${list.size}", modifier = morph(ctx.spec)) }
            items(list.size, key = { list[it]["id"].text }) { i ->
                Item(list[i]["name"].text, sub = list[i]["description"].text.take(90), icon = Ic.Book, tint = T.c.cyan, modifier = morph(ctx.spec)) {
                    nav.go("text", TextArgs(list[i]["name"].text, list[i]["content"].text.ifEmpty { list[i]["description"].text }))
                }
            }
        }
    }
}

@Composable
fun ProvidersScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("providers", "Providers", load = {
        val providers = store.api.data("/api/provider").arr.mapNotNull { it.obj }
        val models = store.api.data("/api/model").arr.mapNotNull { it.obj }
        val creds = runCatching { store.api.get("/api/credential").let { (it["data"] ?: it).arr.mapNotNull { c -> c.obj } } }.getOrDefault(emptyList())
        Triple(providers, models, creds)
    }) { (providers, models, creds), _ ->
        ListScreen { ctx ->
            item { Heading("Models and providers", modifier = morph(ctx.spec)) }
            items(providers.size, key = { providers[it]["id"].text }) { i ->
                val p = providers[i]
                val n = models.count { it["providerID"].text == p["id"].text && it["enabled"].bool }
                Item(p["name"].text, sub = "${many(n, "model")} · ${when (p["activation"].text) { "enabled" -> "On"; "disabled" -> "Off"; else -> "Auto" }}", icon = Ic.Stack, tint = if (n > 0) T.c.green else T.c.muted, modifier = morph(ctx.spec))
            }
            if (creds.isNotEmpty()) item { Section("Credentials", morph(ctx.spec)) }
            items(creds.size) { i ->
                val c = creds[i]
                Item(c["integrationID"].text.ifEmpty { c["name"].text.ifEmpty { c["id"].text } }, sub = listOf(c["type"].text, if (c["active"].bool) "In use" else "").filter { it.isNotEmpty() }.joinToString(" · "), icon = Ic.Shield, tint = if (c["active"].bool) T.c.green else T.c.muted, modifier = morph(ctx.spec)) {
                    store.act("Use this credential") { store.api.post("/api/credential/${c["id"].text}/activate"); store.toast("Now in use") }
                }
            }
            item { Item("Add a provider", icon = Ic.Plus, modifier = morph(ctx.spec)) { nav.go("integrations") } }
        }
    }
}

@Composable
fun IntegrationsScreen() {
    val store = LocalApp.current.store
    var filter by remember { mutableStateOf("") }
    var target by remember { mutableStateOf("") }
    val search = rememberTextInput { filter = it }
    val key = rememberTextInput { secret ->
        store.act("Connect") {
            store.api.post("/api/integration/$target/connect/key", jsonOf("key" to secret))
            store.toast("Connected $target")
        }
    }
    Loaded("integrations", "Providers", load = { store.api.data("/api/integration").arr.mapNotNull { it.obj } }) { all, _ ->
        val list = all.filter { filter.isEmpty() || it["name"].text.contains(filter, true) || it["id"].text.contains(filter, true) }
            .sortedByDescending { it["connections"].arr.size }.take(60)
        ListScreen { ctx ->
            item { Heading("Add a provider", sub = "${all.size} to choose from", modifier = morph(ctx.spec)) }
            item { Item(if (filter.isEmpty()) "Search" else "Search: $filter", icon = Ic.Search, tint = T.c.muted, modifier = morph(ctx.spec)) { search("Provider name", null) } }
            items(list.size, key = { list[it]["id"].text }) { i ->
                val it0 = list[i]
                val connected = it0["connections"].arr.isNotEmpty()
                val methods = it0["methods"].arr.map { m -> m["type"].text }
                Item(it0["name"].text, sub = if (connected) "Connected" else methods.joinToString(" / "), icon = Ic.Plug, tint = if (connected) T.c.green else T.c.muted, modifier = morph(ctx.spec)) {
                    if ("key" in methods) { target = it0["id"].text; key("${it0["name"].text} API Key", null) }
                    else store.toast("This provider needs a browser sign-in on the PC")
                }
            }
        }
    }
}

@Composable
fun SavedPermissionsScreen() {
    val store = LocalApp.current.store
    Loaded("saved", "Saved permissions", load = { store.api.data("/api/permission/saved").arr.mapNotNull { it.obj } }) { list, reload ->
        ListScreen { ctx ->
            item { Heading("Saved permissions", sub = if (list.isEmpty()) "None" else "Tap to take it back", modifier = morph(ctx.spec)) }
            items(list.size, key = { list[it]["id"].text }) { i ->
                Item(list[i]["action"].text, sub = list[i]["resource"].text, icon = Ic.Check, tint = T.c.green, trailingIcon = Ic.Close, modifier = morph(ctx.spec)) {
                    store.act("Undo") { store.api.delete("/api/permission/saved/${list[i]["id"].text}"); reload() }
                }
            }
        }
    }
}

@Composable
fun StatsScreen() {
    val store = LocalApp.current.store
    Loaded("stats", "Numbers", load = { store.api.data("/api/experimental/session/stats").obj ?: JsonObject(emptyMap()) }) { s, _ ->
        val activity = s["activity"].arr.mapNotNull { it.obj }
        // The last four weeks, one bar per calendar day (days without work are empty bars).
        val byDate = activity.associate { it["date"].text to it["steps"].long }
        val days = (27 downTo 0).map { back ->
            val cal = java.util.Calendar.getInstance().apply { add(java.util.Calendar.DAY_OF_YEAR, -back) }
            byDate[String.format("%04d-%02d-%02d", cal.get(java.util.Calendar.YEAR), cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.DAY_OF_MONTH))] ?: 0L
        }
        val models = s["models"].arr.mapNotNull { it.obj }.sortedByDescending { it["steps"].long }
        val palette = listOf(T.c.accent, T.c.blue, T.c.purple, T.c.green, T.c.yellow)
        val shares = models.take(4).mapIndexed { i, m -> Triple(m.path("model", "id").text + m.path("model", "variant").text.let { v -> if (v.isEmpty()) "" else " · $v" }, m["steps"].long, palette[i]) } +
            (if (models.size > 4) listOf(Triple("${models.size - 4} more", models.drop(4).sumOf { it["steps"].long }, T.c.faint)) else emptyList())
        val calls = s.path("tools", "totals", "calls").long.coerceAtLeast(1)
        val failed = s.path("tools", "totals", "failed").long
        ListScreen { ctx ->
            item {
                Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Streak", style = T.t.tiny, color = T.c.muted)
                    Text("${s["streak"].long} d", style = T.t.display, color = T.c.accent)
                    Text("Active ${s["activeDays"].long} d · today ${compactNumber(days.last())} steps", style = T.t.tiny, color = T.c.muted)
                }
            }
            item {
                Column(reading(ctx).fillMaxWidth()) {
                    Text("Last 28 days", style = T.t.tiny, color = T.c.faint)
                    ActivityBars(days, Modifier.padding(top = 3.dp))
                }
            }
            item {
                Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for ((icon, value, label) in listOf(Triple(Ic.Chat, s["sessions"].long, "Sessions"), Triple(Ic.Send, s["prompts"].long, "Messages"), Triple(Ic.Agent, s["subagents"].long, "Subagents"))) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            androidx.wear.compose.material3.Icon(icon, null, Modifier.size(15.dp), tint = T.c.accent)
                            Text(compactNumber(value), style = T.t.title, color = T.c.text)
                            Text(label, style = T.t.tiny, color = T.c.muted)
                        }
                    }
                }
            }
            if (shares.isNotEmpty()) {
                item { Section("Work per model", morph(ctx.spec)) }
                item { ShareBar(shares, reading(ctx)) }
            }
            item { Section("Tool calls", morph(ctx.spec)) }
            item { ShareBar(listOf(Triple("Done", calls - failed, T.c.green), Triple("Failed", failed, T.c.red)), reading(ctx)) }
            item { Section("Token", morph(ctx.spec)) }
            item {
                val t = s["tokens"].obj
                ShareBar(
                    listOf(
                        Triple("Cache read ${compactNumber(t.path("cache", "read").long)}", t.path("cache", "read").long, T.c.blue),
                        Triple("In ${compactNumber(t["input"].long)}", t["input"].long, T.c.purple),
                        Triple("Out ${compactNumber(t["output"].long)}", t["output"].long, T.c.accent),
                        Triple("Thinking ${compactNumber(t["reasoning"].long)}", t["reasoning"].long, T.c.yellow),
                    ),
                    reading(ctx),
                )
            }
            item { Item("Cost", trailing = String.format("$%.2f", s["cost"].double), icon = Ic.Chart, modifier = morph(ctx.spec)) }
        }
    }
}

// ---------------------------------------------------------------- requests

@Composable
fun RequestsScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    ListScreen { ctx ->
        val total = store.permissions.size + store.forms.size
        item { Heading("Waiting for you", sub = if (total == 0) "Nothing waiting on you" else "$total", modifier = morph(ctx.spec)) }
        for (p in store.permissions.toList()) item(key = "p" + p["id"].text) {
            Item(p["title"].text.ifEmpty { p["action"].text }, sub = listOfNotNull(requesterLine(store, p["sessionID"].text), p["resources"].arr.joinToString(" ") { it.text }.take(70).ifEmpty { null }).joinToString(" · "), icon = Ic.Shield, tint = T.c.yellow, modifier = morph(ctx.spec)) { nav.go("session", p["sessionID"].text) }
        }
        for (f in store.forms.toList()) item(key = "f" + f["id"].text) {
            Item(f["title"].text.ifEmpty { "Questions" }, sub = requesterLine(store, f["sessionID"].text), icon = Ic.Form, tint = T.c.yellow, modifier = morph(ctx.spec)) { nav.go("session", f["sessionID"].text) }
        }
    }
}

// ----------------------------------------------------------------- running

@Composable
fun RunningScreen(sessionId: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("running$sessionId", "Running", load = {
        val shells = store.api.data("/api/shell").arr.mapNotNull { it.obj }
        val live = if (sessionId.isNotEmpty()) runCatching {
            store.api.post("/api/rpc/codewhale-kernel/liveWork", jsonOf("input" to mapOf("sessionID" to sessionId, "shells" to emptyList<String>())))["output"].obj
        }.getOrNull() else null
        shells to live
    }) { (shells, live), reload ->
        // A conversation's commands include those of its agents.
        val mine = shells.filter { sessionId.isEmpty() || store.rootOf(it.path("metadata", "sessionID").text) == store.rootOf(sessionId) }
        val agents = live["agents"].arr.mapNotNull { it.obj }
        // Conversations at work (their agents and background commands are inside them, opened from the row), then
        // what scripts run for themselves (live checks, probes, scans): apart, never mixed into the conversations.
        val busySessions = if (sessionId.isEmpty()) store.sessions.filter { store.activeIn(it.id) } else emptyList()
        val scripts = if (sessionId.isEmpty()) store.busy.keys.mapNotNull { store.session(it) }.filter { it.machine } else emptyList()
        ListScreen { ctx ->
            item { Heading("Running", sub = if (mine.isEmpty() && agents.isEmpty() && busySessions.isEmpty() && scripts.isEmpty()) "None now" else null, modifier = morph(ctx.spec)) }
            if (busySessions.isNotEmpty()) item { Section("Sessions", morph(ctx.spec)) }
            items(busySessions.size, key = { "s" + busySessions[it].id }) { i -> SessionRow(busySessions[i], morph(ctx.spec)) }
            if (scripts.isNotEmpty()) item { Section("Scripts", morph(ctx.spec)) }
            items(scripts.size, key = { "m" + scripts[it].id }) { i ->
                val m = scripts[i]
                Item(m.title.ifEmpty { "Script" }, sub = shortPath(m.directory), icon = Ic.Bolt, tint = T.c.muted, modifier = morph(ctx.spec)) { nav.go("session", m.id) }
            }
            if (mine.isNotEmpty()) item { Section("Terminal commands", morph(ctx.spec)) }
            items(mine.size, key = { "h" + mine[it]["id"].text }) { i ->
                val sh = mine[i]
                Item(sh["command"].text.take(80), sub = when (sh["status"].text) { "running" -> "Running"; "exited" -> "Ended · exit ${sh["exit"].long}"; else -> sh["status"].text }, icon = Ic.Terminal, tint = if (sh["status"].text == "running") T.c.accent else T.c.muted, maxTitleLines = 2, modifier = morph(ctx.spec)) {
                    nav.go("shell", sh)
                }
            }
            if (agents.isNotEmpty()) item { Section("Subagents", morph(ctx.spec)) }
            items(agents.size) { i ->
                val a = agents[i]
                // The kernel names an agent's session "session" (it was read as "sessionID": the tap did nothing).
                Item(a["title"].text.ifEmpty { a["agent"].text.ifEmpty { "Subagents" } }, sub = listOf(a["kind"].text, a["phase"].text.ifEmpty { a["status"].text }).filter { it.isNotEmpty() }.joinToString(" · "), icon = Ic.Agent, tint = T.c.purple, modifier = morph(ctx.spec)) {
                    val id = a["session"].text.ifEmpty { a["sessionID"].text }
                    if (id.isNotEmpty()) nav.go("session", id)
                }
            }
            item { Item("Refresh", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec), onClick = reload) }
        }
    }
}

@Composable
fun ShellScreen(sh: JsonObject) {
    val store = LocalApp.current.store
    val id = sh["id"].text
    var output by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(sh["status"].text) }
    LaunchedEffect(id) {
        while (true) {
            runCatching {
                output = store.api.data("/api/shell/$id/output", mapOf("limit" to "20000"))["output"].text
                status = store.api.data("/api/shell/$id")["status"].text
            }
            if (status != "running") break
            delay(1500)
        }
    }
    ListScreen(
        edgeLabel = if (status == "running") "Stop" else null, edgeIcon = if (status == "running") Ic.Stop else null,
        onEdge = if (status == "running") ({ store.act("Stop") { store.api.post("/api/shell/$id/stop"); status = "killed" } }) else null,
    ) { ctx ->
        item { Heading("Terminal commands", sub = if (status == "running") "Running" else status, modifier = morph(ctx.spec)) }
        item { CodeBlock("$ " + sh["command"].text) }
        val chunks = splitForList(output.takeLast(16000), 700)
        items(chunks.size) { i -> CodeBlock(chunks[i]) }
        if (status == "running") item { Dots(modifier = Modifier.padding(8.dp)) }
    }
}

// -------------------------------------------------------------------- goal

@Composable
fun GoalScreen(sessionId: String) {
    val store = LocalApp.current.store
    val set = rememberTextInput { text ->
        store.act("Set a goal") {
            store.prompt(sessionId, "/goal $text")
            store.toast("Sent to the session")
        }
    }
    Loaded("goal$sessionId", "Goal", load = { store.api.post("/api/rpc/opencode-goal/view", jsonOf("input" to mapOf("sessionID" to sessionId))).path("output", "goal").obj ?: JsonObject(emptyMap()) }) { g, reload ->
        fun act(op: String) = store.act("Goal") {
            store.api.post("/api/rpc/opencode-goal/act", jsonOf("input" to mapOf("sessionID" to sessionId, "op" to op)))
            reload()
        }
        ListScreen { ctx ->
            if (g.isEmpty()) {
                item { Heading("Goal", modifier = morph(ctx.spec)) }
                item { Item("Set a goal", icon = Ic.Target, modifier = morph(ctx.spec)) { set("Goal", null) } }
            } else {
                item { Heading("Goal", sub = g["status"].text.ifEmpty { g["state"].text }, modifier = morph(ctx.spec)) }
                item { Markdown(g["text"].text.ifEmpty { g["goal"].text.ifEmpty { g["title"].text.ifEmpty { prettyJson(g) } } }, Modifier.padding(horizontal = 4.dp)) }
                val turns = g.path("budget", "turns").long
                if (turns > 0) item { Item("Turn budget", trailing = "${g.path("used", "turns").long} / $turns", icon = Ic.Gauge, tint = T.c.muted, modifier = morph(ctx.spec)) }
                item { Item("Accept", icon = Ic.Check, tint = T.c.green, modifier = morph(ctx.spec)) { act("accept") } }
                item { Item("Carry on", icon = Ic.Play, modifier = morph(ctx.spec)) { act("resume") } }
                item { Item("Pause", icon = Ic.Pause, tint = T.c.yellow, modifier = morph(ctx.spec)) { act("pause") } }
                item { Item("Clear the goal", icon = Ic.Trash, tint = T.c.red, modifier = morph(ctx.spec)) { act("clear") } }
            }
        }
    }
}

// ---------------------------------------------------------------- controls

@Composable
fun ControlsScreen() {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val targets = listOf("subagent" to "Subagents", "research" to "Research", "reviewer" to "Review")
    Loaded("controls", "Helper models", load = {
        val base = targets.map { (t, _) -> t to runCatching { store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "read"))["value"].obj }.getOrNull() }.toMap()
        val memory = runCatching { store.api.get("/watch/memory").obj }.getOrNull()
        val models = store.api.data("/api/model").arr.mapNotNull { it.obj }.filter { it["enabled"].bool }
        Triple(base, memory, models)
    }) { (values, memory, models), reload ->
        fun pickModel(apply: suspend (String?) -> Unit) {
            nav.go("modelRef", ModelRefArgs(models) { ref -> nav.back(); store.act("Set the model") { apply(ref); reload() } })
        }
        ListScreen { ctx ->
            item { Heading("Helper models", modifier = morph(ctx.spec)) }
            for ((t, label) in targets) {
                val v = values[t]
                item(key = t) {
                    Item(label, sub = v["model"].text.ifEmpty { "Follow the session" }, icon = when (t) { "research" -> Ic.Globe; "reviewer" -> Ic.Eye; else -> Ic.Agent }, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) {
                        pickModel { ref ->
                            if (ref == null) store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "clear-model"))
                            else store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "update", "model" to ref))
                        }
                    }
                }
                if (t == "reviewer") item(key = "$t-on") {
                    Toggle("Review by itself", v["enabled"].bool, morph(ctx.spec), icon = Ic.Eye) { on ->
                        store.act("Review") { store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "update", "enabled" to on)); reload() }
                    }
                }
            }
            if (memory != null) {
                item { Section("Memory", morph(ctx.spec)) }
                item {
                    Item(
                        "Memory model", sub = memory["model"].text.ifEmpty { "Follow the subagent" } + " · " + memory["status"].text, icon = Ic.Book,
                        tint = if (memory["healthy"].bool) T.c.green else T.c.yellow, modifier = morph(ctx.spec),
                    ) { store.toast("The memory model is read-only here; change it in OpenCode on the PC") }
                }
            }
        }
    }
}

class ModelRefArgs(val models: List<JsonObject>, val onPick: (String?) -> Unit)

/** Picks a model as a "provider/model#variant" reference. */
@Composable
fun ModelRefScreen(args: ModelRefArgs) {
    val nav = LocalNav.current
    ListScreen { ctx ->
        item { Heading("Pick a model", modifier = morph(ctx.spec)) }
        item { Item("Follow the default", icon = Ic.Undo, tint = T.c.muted, modifier = morph(ctx.spec)) { args.onPick(null) } }
        for ((provider, list) in args.models.groupBy { it["providerID"].text }) {
            item(key = "p$provider") { Section(provider, morph(ctx.spec)) }
            items(list.size, key = { "m$provider${list[it]["id"].text}" }) { i ->
                val m = list[i]
                val variants = m["variants"].arr.map { it["id"].text }.filter { it.isNotEmpty() }
                val ref = "$provider/${m["id"].text}"
                Item(m["name"].text.ifEmpty { m["id"].text }, trailingIcon = if (variants.isNotEmpty()) Ic.Forward else null, modifier = morph(ctx.spec)) {
                    if (variants.isEmpty()) args.onPick(ref)
                    else nav.go("variants", VariantArgs(m["name"].text, variants, "") { v -> nav.back(); args.onPick(if (v.isEmpty()) ref else "$ref#$v") })
                }
            }
        }
    }
}

// ------------------------------------------------------------------- files

class BrowseArgs(val path: String, val pickDirectory: Boolean = false, val onPick: ((String) -> Unit)? = null)

@Composable
fun BrowseScreen(args: BrowseArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("browse${args.path}", "Files", load = {
        val r = store.api.get("/api/fs/list", mapOf("path" to args.path.ifEmpty { null }))
        val base = r.path("location", "directory").text
        base to r["data"].arr.mapNotNull { it.obj }
    }) { (base, entries), _ ->
        val here = args.path.ifEmpty { base }
        val sorted = entries.sortedWith(compareBy({ it["type"].text != "directory" }, { it["path"].text.lowercase() })).filter { !args.pickDirectory || it["type"].text == "directory" }
        ListScreen(
            edgeLabel = if (args.pickDirectory) "Use this folder" else null, edgeIcon = if (args.pickDirectory) Ic.Check else null,
            onEdge = if (args.pickDirectory) ({ args.onPick?.invoke(here) }) else null,
        ) { ctx ->
            item { Heading(here.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }, sub = shortPath(here), modifier = morph(ctx.spec)) }
            if (here != "/") item { Item("Up", icon = Ic.Up, tint = T.c.muted, modifier = morph(ctx.spec)) { nav.go("browse", BrowseArgs(here.trimEnd('/').substringBeforeLast('/').ifEmpty { "/" }, args.pickDirectory, args.onPick)) } }
            items(sorted.size, key = { sorted[it]["path"].text }) { i ->
                val e = sorted[i]
                val rel = e["path"].text
                val full = if (rel.startsWith("/")) rel.trimEnd('/') else (base.trimEnd('/') + "/" + rel).trimEnd('/')
                val dir = e["type"].text == "directory"
                Item(full.substringAfterLast('/'), icon = if (dir) Ic.Folder else if (isImageUri(full)) Ic.Image else Ic.File, tint = if (dir) T.c.blue else T.c.muted, trailingIcon = if (dir) Ic.Forward else null, maxTitleLines = 1, modifier = morph(ctx.spec)) {
                    if (dir) nav.go("browse", BrowseArgs(full, args.pickDirectory, args.onPick))
                    else nav.go("open", OpenArgs(full))
                }
            }
            if (sorted.isEmpty()) item { Text("Empty", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(10.dp)) }
        }
    }
}

@Composable
fun FileScreen(path: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("file$path", path.substringAfterLast('/'), load = { store.api.get("/api/fs/preview", mapOf("path" to path)).obj ?: JsonObject(emptyMap()) }) { f, _ ->
        val content = f["content"].text
        val md = path.endsWith(".md", true)
        ListScreen(edgeLabel = "Ask about it", edgeIcon = Ic.Chat, onEdge = { askAbout(nav, path) }) { ctx ->
            item { Heading(path.substringAfterLast('/'), sub = shortPath(path.substringBeforeLast('/')) + " · " + compactNumber(f["bytes"].long) + "B", modifier = morph(ctx.spec)) }
            if (f["binary"].bool) item { Text("Binary; nothing to show", style = T.t.small, color = T.c.muted, modifier = Modifier.padding(10.dp)) }
            else {
                val chunks = splitForList(content, 700)
                items(chunks.size) { i -> if (md) Markdown(chunks[i], Modifier.padding(horizontal = 3.dp)) else CodeBlock(chunks[i]) }
                if (f["truncated"].bool) item { Text("A big file; only the start is shown", style = T.t.tiny, color = T.c.faint, modifier = Modifier.padding(8.dp)) }
            }
        }
    }
}

@Composable
fun VcsScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var dir by remember { mutableStateOf(app.ui.directory) }
    Loaded("vcs$dir", "Changes", load = {
        val info = store.api.data("/api/vcs", store.api.loc(dir.ifEmpty { null })).obj
        val status = runCatching { store.api.data("/api/vcs/status", store.api.loc(dir.ifEmpty { null })).arr.mapNotNull { it.obj } }.getOrDefault(emptyList())
        info to status
    }) { (info, status), _ ->
        ListScreen { ctx ->
            val branch = info.path("branch", "name").text.ifEmpty { info.path("branch", "current").text }
            item { Heading("Git changes", sub = listOf(shortPath(dir).ifEmpty { "~" }, branch).filter { it.isNotEmpty() }.joinToString(" · "), modifier = morph(ctx.spec)) }
            item { Item("Another folder", icon = Ic.Folder, tint = T.c.muted, modifier = morph(ctx.spec)) { nav.go("directories", DirArgs("Which project", dir) { d -> dir = d; nav.back() }) } }
            if (status.isEmpty()) item { Text(if (branch.isEmpty()) "This folder is not a Git repository" else "Nothing changed", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(10.dp)) }
            else item { Item("See every change", sub = many(status.size, "file"), icon = Ic.Diff, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("diff", DiffArgs(directory = dir.ifEmpty { null })) } }
            items(status.size, key = { status[it]["file"].text }) { i ->
                val f = status[i]
                Item(f["file"].text.substringAfterLast('/'), sub = f["file"].text, trailing = "+${f["additions"].long} −${f["deletions"].long}", icon = Ic.File, tint = when (f["status"].text) { "added" -> T.c.green; "deleted" -> T.c.red; else -> T.c.yellow }, maxTitleLines = 1, modifier = morph(ctx.spec))
            }
        }
    }
}

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen() {
    val app = LocalApp.current
    val ui = app.ui
    val node by app.link.node.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    ListScreen { ctx ->
        item { Heading("Settings", modifier = morph(ctx.spec)) }
        item { Section("Look", morph(ctx.spec)) }
        item { Item("Accent", sub = Accents[ui.accent.coerceIn(0, Accents.lastIndex)].first, icon = Ic.Eye, modifier = morph(ctx.spec)) { ui.accent = (ui.accent + 1) % Accents.size; ui.save() } }
        item {
            val steps = listOf(0.88f to "Tight", 1f to "Normal", 1.14f to "Large", 1.3f to "Larger")
            val cur = steps.indexOfFirst { kotlin.math.abs(it.first - ui.textScale) < 0.02f }.coerceAtLeast(0)
            Item("Text size", sub = steps[cur].second, icon = Ic.Text, modifier = morph(ctx.spec)) { ui.textScale = steps[(cur + 1) % steps.size].first; ui.save() }
        }
        item { Section("Behaviour", morph(ctx.spec)) }
        item { Toggle("Haptics", ui.haptics, morph(ctx.spec), icon = Ic.Bolt) { ui.haptics = it; ui.save() } }
        item { Toggle("Keep awake", ui.keepAwake, morph(ctx.spec), icon = Ic.Eye) { ui.keepAwake = it; ui.save() } }
        item { Toggle("Show the thinking", ui.showThinking, morph(ctx.spec), icon = Ic.Thought) { ui.showThinking = it; ui.save() } }
        item { Section("Connect", morph(ctx.spec)) }
        item { Item("PC", sub = "${ui.targetName} · ${ui.targetHost}", icon = Ic.Computer, tint = T.c.green, modifier = morph(ctx.spec)) }
        if (ui.mode == "tailscale") item { Item("Tailscale", sub = listOf(node.user, node.ip, if (node.relay.isNotEmpty()) "Relay ${node.relay}" else "").filter { it.isNotEmpty() }.joinToString(" · "), icon = Ic.Mesh, tint = T.c.green, modifier = morph(ctx.spec)) }
        item { Item("Another PC", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { app.forgetTarget() } }
        item { Item(if (ui.mode == "tailscale") "Switch to direct" else "Switch to Tailscale", icon = Ic.Link, tint = T.c.muted, modifier = morph(ctx.spec)) { app.switchMode(if (ui.mode == "tailscale") "direct" else "tailscale") } }
        if (ui.mode == "tailscale") item {
            Item(if (confirm) "Tap again to sign out" else "Sign out of Tailscale", icon = Ic.Power, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                if (!confirm) confirm = true else { app.link.logout(); app.forgetTarget() }
            }
        }
        item { Section("About", morph(ctx.spec)) }
        item { Item("OpenCode Watch", sub = "Version ${BuildConfig.VERSION_NAME} · server ${app.store.serverVersion.take(22)}", icon = Ic.Prompt, modifier = morph(ctx.spec)) }
    }
}
