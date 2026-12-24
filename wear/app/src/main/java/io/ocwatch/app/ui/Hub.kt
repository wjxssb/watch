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

/**
 * Everything that is not a conversation, on one screenful: six marks, and under them the two pages set once and rarely
 * looked at again. The workbench and what waits for an answer are on the home screen already; plugins, skills and
 * providers were lists to read with nothing to do in them; one touch on "Reload the configuration" restarted every
 * plugin in the middle of a turn (all taken out 2026-12-21, the user: audit it, take out what is not needed).
 */
@Composable
fun HubScreen() {
    val nav = LocalNav.current
    ListScreen { ctx ->
        item { Heading("Everything", modifier = morph(ctx.spec)) }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Computer, label = "PC") { nav.go("computer") }
                RoundAction(Ic.Bolt, label = "Running") { nav.go("running", "") }
                RoundAction(Ic.Chart, label = "Usage") { nav.go("stats") }
            }
        }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Branch, label = "Projects") { nav.go("worktrees") }
                RoundAction(Ic.Plug, label = "MCP") { nav.go("mcp") }
                RoundAction(Ic.Sliders, label = "Settings") { nav.go("settings") }
            }
        }
        item { Item("Helper models", sub = "Research, review", icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("controls") } }
        item { Item("Permissions", sub = "Always allowed", icon = Ic.Shield, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("saved") } }
    }
}

// ---------------------------------------------------------------- computer

/** "2.0.48+some.branch.5.228" as "2.0.48 · 5.228": the release, and the number its build ends in. */
internal fun shortVersion(v: String): String {
    val build = re("""\d+(\.\d+)*$""").find(v.substringAfter('+', ""))?.value.orEmpty()
    return listOf(v.substringBefore('+'), build).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
fun ComputerScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var status by remember { mutableStateOf<JsonObject?>(null) }
    val node by app.link.node.collectAsState()
    AskWhileSeen(4_000) { runCatching { status = store.api.get("/watch/status").obj }; true }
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
                    add(Ring("RAM", (memUsed / memTotal).toFloat(), T.c.purple, "${(memUsed * 100 / memTotal).toInt()}%"))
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
            // What the rings do not say: how much of how much, and each card on its own.
            item {
                val gpus = sys["gpus"].arr
                Facts(buildList {
                    add(Fact("Load", "${trimNumber(Math.round(load * 10) / 10.0)} of $cpus", T.c.blue))
                    add(Fact("Memory", String.format(java.util.Locale.US, "%.0f / %.0f GB", memUsed / 1e9, memTotal / 1e9), T.c.purple))
                    gpus.forEachIndexed { i, g ->
                        add(Fact("${if (gpus.size > 1) "GPU ${i + 1}" else "GPU"} · ${g["tempC"].long}°C",
                            String.format(java.util.Locale.US, "%.0f / %.0f GB", g["memUsedMiB"].double / 1024, g["memTotalMiB"].double / 1024), T.c.yellow))
                    }
                }, morph(ctx.spec))
            }
            // Which computer this is (the home screen shows only a dot for it), how it is reached, and what runs there.
            item {
                Facts(listOfNotNull(
                    Fact("PC", s["host"].text.ifEmpty { app.ui.targetName.ifEmpty { "PC" } }),
                    Fact("Through", if (app.ui.mode == "direct") "Same network" else if (node.relay.isNotEmpty()) "Tailscale, relay ${node.relay}" else "Tailscale, direct"),
                    Fact("OpenCode", shortVersion(s.path("opencode", "version").text).ifEmpty { "Not running" }, if (s["opencode"].obj != null) T.c.green else T.c.red),
                ), morph(ctx.spec))
            }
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
                val name = sv["name"].text
                val words = when (st) { "connected" -> "Connected"; "disabled" -> "Off"; "failed" -> "Failed: " + sv.path("status", "error").text.take(60); "needs_auth", "needs-auth" -> "Needs a sign-in"; "pending" -> "Connecting"; else -> st }
                val tint = when (st) { "connected" -> T.c.green; "failed" -> T.c.red; "disabled" -> T.c.faint; else -> T.c.yellow }
                fun turn(op: String) = store.act("MCP") {
                    store.api.post("/api/experimental/mcp/$name/$op")
                    store.toast(if (op == "connect") "Connecting to $name" else "Disconnected $name")
                    delay(600); reload()
                }
                // Cutting a server off takes its tools away from whatever is working now: asked twice.
                if (st == "connected") ConfirmItem(name, "Tap again to disconnect", sub = words, icon = Ic.Plug, tint = tint, modifier = morph(ctx.spec)) { turn("disconnect") }
                else Item(name, sub = words, icon = Ic.Plug, tint = tint, modifier = morph(ctx.spec)) { turn("connect") }
            }
        }
    }
}

@Composable
fun SavedPermissionsScreen() {
    val store = LocalApp.current.store
    Loaded("saved", "Saved permissions", load = { store.api.data("/api/permission/saved").arr.mapNotNull { it.obj } }) { list, reload ->
        ListScreen { ctx ->
            item { Heading("Always allowed", sub = if (list.isEmpty()) "Nothing: each one is asked for" else "Tap one to be asked again", modifier = morph(ctx.spec)) }
            items(list.size, key = { list[it]["id"].text }) { i ->
                // What it is about first: a long list of "Run commands" told nothing apart.
                val what = actionName(list[i]["action"].text)
                val on = list[i]["resource"].text.takeIf { it != "*" }.orEmpty()
                ConfirmItem(on.ifEmpty { what }, "Tap again to take it back", sub = if (on.isEmpty()) "Everything" else what, icon = Ic.Shield, tint = T.c.green, trailingIcon = Ic.Close, modifier = morph(ctx.spec)) {
                    store.act("Take it back") { store.api.delete("/api/permission/saved/${list[i]["id"].text}"); reload() }
                }
            }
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
        AskWhileSeen(4_000, sessionId, first = false) { reload(); true }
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
            if (mine.isNotEmpty()) item { Section("Commands", morph(ctx.spec)) }
            items(mine.size, key = { "h" + mine[it]["id"].text }) { i ->
                val sh = mine[i]
                Item(commandTitle(sh["command"].text), sub = when (sh["status"].text) { "running" -> "Running"; "exited" -> "Ended · exit ${sh["exit"].long}"; else -> sh["status"].text }, icon = Ic.Terminal, tint = if (sh["status"].text == "running") T.c.accent else T.c.muted, maxTitleLines = 2, modifier = morph(ctx.spec)) {
                    nav.go("shell", sh)
                }
            }
            if (agents.isNotEmpty()) item { Section("Subagents", morph(ctx.spec)) }
            items(agents.size) { i ->
                val a = agents[i]
                // The kernel names an agent's session "session" (it was read as "sessionID": the tap did nothing).
                Item(a["title"].text.ifEmpty { a["agent"].text.ifEmpty { "Subagent" } }, sub = listOf(a["kind"].text, a["phase"].text.ifEmpty { a["status"].text }).filter { it.isNotEmpty() }.joinToString(" · "), icon = Ic.Agent, tint = T.c.purple, modifier = morph(ctx.spec)) {
                    val id = a["session"].text.ifEmpty { a["sessionID"].text }
                    if (id.isNotEmpty()) nav.go("session", id)
                }
            }
        }
    }
}

@Composable
fun ShellScreen(sh: JsonObject) {
    val store = LocalApp.current.store
    val id = sh["id"].text
    var output by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(sh["status"].text) }
    AskWhileSeen(1_500, id) {
        runCatching {
            output = store.api.data("/api/shell/$id/output", mapOf("limit" to "20000"))["output"].text
            status = store.api.data("/api/shell/$id")["status"].text
        }
        status == "running"
    }
    ListScreen(
        edgeLabel = if (status == "running") "Stop" else null, edgeIcon = if (status == "running") Ic.Stop else null, edgeStops = true,
        onEdge = if (status == "running") ({ store.act("Stop") { store.api.post("/api/shell/$id/stop"); status = "killed" } }) else null,
    ) { ctx ->
        item { Heading("Command", sub = when (status) { "running" -> "Running"; "exited" -> "Ended"; "killed" -> "Stopped"; else -> status }, modifier = morph(ctx.spec)) }
        item { CodeBlock("$ " + sh["command"].text) }
        val chunks = splitForList(output.takeLast(16000), 700)
        items(chunks.size) { i -> CodeBlock(chunks[i]) }
        if (status == "running") item { Dots(modifier = Modifier.padding(8.dp)) }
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
        val models = store.api.data("/api/model").arr.mapNotNull { it.obj }.filter { it["enabled"].bool }
        base to models
    }) { (values, models), reload ->
        fun pickModel(apply: suspend (String?) -> Unit) {
            nav.go("modelRef", ModelRefArgs(models, targets.mapNotNull { (t, _) -> values[t]["model"].text.ifEmpty { null } }) { ref -> nav.back(); store.act("Set the model") { apply(ref); reload() } })
        }
        ListScreen { ctx ->
            item { Heading("Helper models", modifier = morph(ctx.spec)) }
            for ((t, label) in targets) {
                val v = values[t]
                item(key = t) {
                    Item(label, sub = refWords(v["model"].text).ifEmpty { "Same as the session" }, icon = when (t) { "research" -> Ic.Globe; "reviewer" -> Ic.Eye; else -> Ic.Agent }, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) {
                        pickModel { ref ->
                            if (ref == null) store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "clear-model"))
                            else store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "update", "model" to ref))
                        }
                    }
                }
                if (t == "reviewer") item(key = "$t-on") {
                    Toggle("Auto review", v["enabled"].bool, morph(ctx.spec), icon = Ic.Bolt) { on ->
                        store.act("Review") { store.api.post("/api/experimental/tui/controls", jsonOf("target" to t, "operation" to "update", "enabled" to on)); reload() }
                    }
                }
            }
        }
    }
}

/** "provider/model#variant" as "model · variant". */
internal fun refWords(ref: String): String = listOf(ref.substringBefore('#').substringAfter('/'), ref.substringAfter('#', "")).filter { it.isNotEmpty() }.joinToString(" · ")

class ModelRefArgs(val models: List<JsonObject>, val inUse: List<String>, val onPick: (String?) -> Unit)

/** Picks a model as a "provider/model#variant" reference: the ones in use here first, then every one there is. */
@Composable
fun ModelRefScreen(args: ModelRefArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val lately = latelyUsed(store, args.models, args.inUse.map { it.substringBefore('#') })
    ListScreen { ctx ->
        item { Heading("Pick a model", modifier = morph(ctx.spec)) }
        item { Item("Same as the session", icon = Ic.Undo, tint = T.c.muted, modifier = morph(ctx.spec)) { args.onPick(null) } }
        for ((provider, list) in listOf("" to lately) + args.models.filter { it !in lately }.groupBy { it["providerID"].text }.toList()) {
            if (provider.isNotEmpty()) item(key = "p$provider") { Section(provider, morph(ctx.spec)) }
            items(list.size, key = { "m$provider:${list[it]["providerID"].text}/${list[it]["id"].text}" }) { i ->
                val m = list[i]
                val variants = m["variants"].arr.map { it["id"].text }.filter { it.isNotEmpty() }
                val ref = "${m["providerID"].text}/${m["id"].text}"
                Item(m["name"].text.ifEmpty { m["id"].text }, sub = if (provider.isEmpty()) m["providerID"].text else null, trailingIcon = if (variants.isNotEmpty()) Ic.Forward else null, modifier = morph(ctx.spec)) {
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
            edgeLabel = if (args.pickDirectory) "Use folder" else null, edgeIcon = if (args.pickDirectory) Ic.Check else null,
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

// ---------------------------------------------------------------- settings

@Composable
fun SettingsScreen() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ui = app.ui
    ListScreen { ctx ->
        item { Heading("Settings", modifier = morph(ctx.spec)) }
        item { Item("Accent", sub = Accents[ui.accent.coerceIn(0, Accents.lastIndex)].first, icon = Ic.Pencil, modifier = morph(ctx.spec)) { ui.accent = (ui.accent + 1) % Accents.size; ui.save() } }
        item {
            val steps = listOf(0.88f to "Small", 1f to "Normal", 1.14f to "Large", 1.3f to "Larger")
            val cur = steps.indexOfFirst { kotlin.math.abs(it.first - ui.textScale) < 0.02f }.coerceAtLeast(0)
            Item("Text size", sub = steps[cur].second, icon = Ic.Text, modifier = morph(ctx.spec)) { ui.textScale = steps[(cur + 1) % steps.size].first; ui.save() }
        }
        item { Toggle("Haptics", ui.haptics, morph(ctx.spec), icon = Ic.Phone) { ui.haptics = it; ui.save() } }
        item { Toggle("Keep awake", ui.keepAwake, morph(ctx.spec), icon = Ic.Eye) { ui.keepAwake = it; ui.save() } }
        item { Toggle("Thinking", ui.showThinking, morph(ctx.spec), icon = Ic.Thought) { ui.showThinking = it; ui.save() } }
        item {
            Item("Connection", sub = ui.targetName.ifEmpty { null },
                icon = Ic.Link, tint = T.c.green, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("connection") }
        }
        item {
            Text("OpenCode Watch ${BuildConfig.VERSION_NAME}", style = T.t.tiny, color = T.c.faint, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = morph(ctx.spec).fillMaxWidth().padding(top = 4.dp))
        }
    }
}
