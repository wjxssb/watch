package io.ocwatch.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.focusable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonObject

// ------------------------------------------------------------ session menu

@Composable
fun SessionMenu(sessionId: String) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val api = store.api
    val info = store.session(sessionId)
    val t = store.transcript(sessionId)
    val busy = store.busy.containsKey(sessionId)
    var confirmDelete by remember { mutableStateOf(false) }
    val rename = rememberTextInput { title -> store.act("Rename") { api.patch("/api/session/$sessionId", jsonOf("title" to title)) } }
    val btw = rememberTextInput { q ->
        store.act("Ask aside") {
            store.toast("Asking…")
            val r = api.post("/api/session/$sessionId/generate", jsonOf("prompt" to q))
            nav.go("text", TextArgs("Ask aside", "**$q**\n\n" + r.path("data", "text").text))
        }
    }
    fun lastUser(): Msg? = t.items.lastOrNull { it.type == "user" }

    ListScreen { ctx ->
        item { Heading(info?.title?.ifEmpty { "Sessions" } ?: "Sessions", sub = shortPath(info?.directory ?: ""), modifier = morph(ctx.spec)) }
        item { Item("Model", sub = info?.let { it.modelId + if (it.variant.isEmpty()) "" else " · ${it.variant}" }, icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("models", sessionId) } }
        item { Item("Agent", sub = info?.agent, icon = Ic.Agent, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("agents", sessionId) } }
        item {
            // How full the context is (it used to be the conversation's rim): the share, and used / window.
            val share = if (t.contextWindow > 0) (t.contextUsed * 100 / t.contextWindow).toInt() else -1
            Item("Context", sub = if (share < 0) null else "$share% · ${compactNumber(t.contextUsed)} / ${compactNumber(t.contextWindow)}", icon = Ic.Gauge,
                tint = if (share > 90) T.c.red else if (share > 75) T.c.yellow else T.c.accent, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("context", sessionId) }
        }
        item { Item("Ask aside", icon = Ic.Chat, modifier = morph(ctx.spec)) { btw("Ask aside", null) } }

        item { Section("This turn", morph(ctx.spec)) }
        if (busy) item { Item("Send to the background", icon = Ic.Stack, modifier = morph(ctx.spec)) { store.act("Send to the background") { api.post("/api/session/$sessionId/background"); store.toast("In the background"); nav.back() } } }
        item { Item("Queued messages", sub = if (t.inbox.isEmpty()) "None" else "${t.inbox.size}", icon = Ic.Stack, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("queue", sessionId) } }
        item { Item("Running", icon = Ic.Bolt, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("running", sessionId) } }
        item { Item("Goal", icon = Ic.Target, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("goal", sessionId) } }

        item { Section("History", morph(ctx.spec)) }
        item {
            Item("Undo the last step", sub = "The files go back too", icon = Ic.Undo, modifier = morph(ctx.spec)) {
                val m = lastUser()
                if (m == null) store.toast("Nothing to undo") else store.act("Undo") {
                    if (busy) store.interrupt(sessionId)
                    api.post("/api/session/$sessionId/revert/stage", jsonOf("messageID" to m.id, "files" to true))
                    store.toast("Undone; it takes with your next message"); nav.back()
                }
            }
        }
        item { Item("Redo", icon = Ic.Redo, modifier = morph(ctx.spec)) { store.act("Redo") { api.delete("/api/session/$sessionId/revert"); store.toast("Back"); nav.back() } } }
        item { Item("Timeline", icon = Ic.Clock, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("timeline", sessionId) } }
        item {
            Item("Fork", icon = Ic.Fork, modifier = morph(ctx.spec)) {
                store.act("Fork") {
                    val id = api.post("/api/session/$sessionId/fork", jsonOf()).path("data", "id").text
                    store.refreshSessions()
                    nav.back(); nav.back(); nav.go("session", id)
                }
            }
        }
        item { Item("Compact the context", icon = Ic.Compact, modifier = morph(ctx.spec)) { store.act("Compact") { api.post("/api/session/$sessionId/compact", jsonOf()); store.toast("Compacting asked for"); nav.back() } } }

        item { Section("See", morph(ctx.spec)) }
        item { Item("File changes", icon = Ic.Diff, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("diff", DiffArgs(sessionId = sessionId)) } }
        // The agents and background commands are windows of the conversation: this opens its switcher, in place.
        item { Item("Windows", sub = "Agents · background", icon = Ic.Stack, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { WindowRequest.ask(store.rootOf(sessionId), null); nav.back() } }
        item { Item("Workbench", sub = "Files · apps · web · terminals", icon = Ic.Windows, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("workbench", sessionId) } }
        item { Toggle("Show the thinking", app.ui.showThinking, morph(ctx.spec), icon = Ic.Thought) { app.ui.showThinking = it; app.ui.save() } }

        item { Section("Manage", morph(ctx.spec)) }
        item { Item("Rename", icon = Ic.Pencil, modifier = morph(ctx.spec)) { rename("New title", info?.title) } }
        item { Item("Write the title again", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act("Title") { api.patch("/api/session/$sessionId", jsonOf("title" to "")); nav.back() } } }
        item {
            Item("Another working folder", sub = shortPath(info?.directory ?: ""), icon = Ic.Folder, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) {
                nav.go("directories", DirArgs("Move to", info?.directory ?: "") { dir ->
                    store.act("Move") { api.post("/api/session/$sessionId/move", jsonOf("directory" to dir.ifEmpty { "/home" })); store.toast("Moved"); nav.back() }
                })
            }
        }
        item {
            Item("Export", icon = Ic.File, modifier = morph(ctx.spec)) {
                store.act("Export") {
                    val data = api.get("/api/experimental/session/$sessionId/export")["data"]
                    val md = exportMarkdown(data.obj)
                    val dir = info?.directory?.ifEmpty { null } ?: "/tmp"
                    val path = "$dir/opencode-session-${sessionId.takeLast(8)}.md"
                    api.postBytes("/api/experimental/fs/write", md.toByteArray(), mapOf("path" to path))
                    store.toast("Written to ${shortPath(path)}")
                }
            }
        }
        item {
            Item(if (confirmDelete) "Tap again to delete" else "Delete the session", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                if (!confirmDelete) confirmDelete = true else store.act("Delete") {
                    val plan = runCatching { api.get("/api/session/$sessionId/deletion").path("data", "hash").text }.getOrDefault("")
                    if (plan.isNotEmpty()) api.post("/api/session/$sessionId/deletion", jsonOf("hash" to plan)) else api.delete("/api/session/$sessionId")
                    store.sessions.removeAll { it.id == sessionId }
                    nav.home()
                }
            }
        }
    }
}

private fun exportMarkdown(data: JsonObject?): String {
    val sb = StringBuilder()
    sb.append("# ").append(data.path("info", "title").text.ifEmpty { "OpenCode session" }).append("\n\n")
    for (m in data["messages"].arr) {
        when (m["type"].text) {
            "user" -> sb.append("## You\n\n").append(m["text"].text).append("\n\n")
            "assistant" -> {
                sb.append("## Assistant\n\n")
                for (c in m["content"].arr) when (c["type"].text) {
                    "text" -> sb.append(c["text"].text).append("\n\n")
                    "tool" -> sb.append("- Tool `").append(c["name"].text).append("` ").append(c.path("state", "status").text).append("\n")
                }
                sb.append('\n')
            }
            "shell" -> sb.append("```\n$ ").append(m["command"].text).append('\n').append(m.path("output", "output").text).append("\n```\n\n")
        }
    }
    return sb.toString()
}

// ------------------------------------------------------------------ details

class TextArgs(val title: String, val text: String, val mono: Boolean = false)

@Composable
fun TextScreen(args: TextArgs) {
    // One list row per paragraph, heading, table or piece of code: light to scroll, and each follows the dial.
    val blocks = remember(args.text) { if (args.mono) emptyList() else markdownBlocks(args.text) }
    val chunks = remember(args.text) { if (args.mono) args.text.lines().chunked(12).map { it.joinToString("\n") } else emptyList() }
    ListScreen { ctx ->
        item { Heading(args.title, modifier = morph(ctx.spec)) }
        if (args.mono) items(chunks.size) { i -> CodeBlock(chunks[i], modifier = reading(ctx), piece = if (chunks.size == 1) 0 else if (i == 0) 1 else if (i == chunks.lastIndex) 3 else 2) }
        else markdownItems("t", blocks, ctx)
    }
}

fun splitForList(text: String, target: Int = 900): List<String> {
    if (text.length <= target) return listOf(text)
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var fence = false
    for (line in text.split('\n')) {
        if (line.trimStart().startsWith("```")) fence = !fence
        cur.append(line).append('\n')
        if (!fence && cur.length >= target && line.isBlank()) { out.add(cur.toString().trimEnd()); cur.setLength(0) }
        else if (cur.length >= target * 4) { out.add(cur.toString().trimEnd() + if (fence) "\n```" else ""); cur.setLength(0); if (fence) cur.append("```\n") }
    }
    if (cur.isNotBlank()) out.add(cur.toString().trimEnd())
    return out
}

@Composable
fun ToolScreen(p: Part) {
    val look = toolLook(p)
    val input = p.input.obj
    ListScreen { ctx ->
        item {
            val secs = if (p.ended > p.started && p.started > 0) (p.ended - p.started) / 1000.0 else 0.0
            Heading(
                look.label, modifier = morph(ctx.spec),
                sub = listOf(p.name, when (p.status) { "completed" -> "Done"; "error" -> callEnd(p)?.words ?: "Failed"; "running" -> "Running"; else -> "Getting ready" }, if (secs > 0) String.format("%.1f s", secs) else "").filter { it.isNotEmpty() }.joinToString(" · "),
            )
        }
        if (p.status == "error" && p.error.isNotEmpty()) item { ErrorCard(errorRecord(p.failure, p.error), full = true) }
        // Input: the fields that matter get their own blocks; the rest is listed compactly.
        val command = input["command"].text
        if (command.isNotEmpty()) item { CodeBlock("$ $command") }
        val code = input["code"].text
        if (code.isNotEmpty()) for (c in splitForList(code, 700)) item { CodeBlock(c, "js") }
        val oldS = input["oldString"].text.ifEmpty { input["old_string"].text }
        val newS = input["newString"].text.ifEmpty { input["new_string"].text }
        val diff = p.metadata["diff"].text.ifEmpty { p.metadata.path("filediff", "patch").text }
        if (diff.isNotEmpty()) item { DiffBlock(diff) }
        else if (oldS.isNotEmpty() || newS.isNotEmpty()) item { DiffBlock(oldS.lines().joinToString("\n") { "-$it" } + "\n" + newS.lines().joinToString("\n") { "+$it" }) }
        val patch = input["patchText"].text.ifEmpty { input["patch"].text }
        if (patch.isNotEmpty()) item { DiffBlock(patch) }
        val content = input["content"].text
        if (content.isNotEmpty()) for (c in splitForList(content, 700).take(12)) item { CodeBlock(c) }
        val rest = input?.filterKeys { it !in setOf("command", "code", "oldString", "newString", "old_string", "new_string", "patchText", "patch", "content") }
        if (!rest.isNullOrEmpty()) item { CodeBlock(prettyJson(JsonObject(rest)), "Arguments") }
        if (input == null && p.inputText.isNotEmpty()) item { CodeBlock(p.inputText.take(4000), "Arguments") }
        // Output
        val outputs = p.content
        if (outputs.isNotEmpty()) item { Section("Output", morph(ctx.spec)) }
        for (o in outputs) {
            if (o["type"].text == "file") {
                val a = toolFile(o)
                item { AttachmentView(a, morph(ctx.spec).padding(horizontal = 4.dp), large = true) }
            } else {
                val text = o["text"].text
                val chunks = splitForList(if (text.length > 24000) text.take(12000) + "\n… ${text.length - 24000} characters left out …\n" + text.takeLast(12000) else text, 700)
                for (c in chunks) item { CodeBlock(c) }
            }
        }
        if (!p.done) item { Dots(modifier = Modifier.padding(8.dp)) }
    }
}

/** An error as it was written down, for the page behind the short words: what it says, the rest of what is known, its codes. */
private fun errorRecord(e: JsonObject?, message: String): String = listOf(
    message.trim(),
    e["detail"].text.trim(),
    listOf(e["type"].text, e["code"].text, e["debugID"].text).filter { it.isNotEmpty() }.distinct().joinToString(" · "),
).filter { it.isNotEmpty() }.joinToString("\n\n")

@Composable
fun NoteScreen(msg: Msg) {
    val j = msg.json
    val body = when (msg.type) {
        "context-compressed" -> j["summary"].text
        "compaction" -> j["summary"].text.ifEmpty { j.path("error", "message").text }
        "shell" -> "$ " + j["command"].text + "\n" + j.path("output", "output").text
        "idle", "assistant" -> errorRecord(j["error"].obj, j.path("error", "message").text).ifEmpty { endingOf(msg)?.words ?: j["outcome"].text }
        else -> j["text"].text.ifEmpty { prettyJson(j) }
    }
    val title = when (msg.type) {
        "context-compressed", "compaction" -> "Compaction summary"; "shell" -> "Terminal commands"; "synthetic" -> j["description"].text.ifEmpty { "System insert" }
        "system" -> "System message"; "skill" -> "Skill " + j["name"].text; "idle", "assistant" -> endingOf(msg)?.words ?: "The turn ended"; else -> msg.type
    }
    TextScreen(TextArgs(title, body.ifEmpty { "(nothing)" }, mono = msg.type == "shell"))
}

class MessageArgs(val sessionId: String, val msg: Msg)

@Composable
fun MessageScreen(args: MessageArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val text = args.msg.json["text"].text
    ListScreen { ctx ->
        item { Heading("This message", sub = relativeTime(args.msg.created), modifier = morph(ctx.spec)) }
        markdownItems("m", markdownBlocks(text), ctx)
        val files = attachmentsOf(args.msg.json)
        items(files.size) { i -> AttachmentView(files[i], morph(ctx.spec).padding(horizontal = 6.dp), large = true) }
        item { Item("Send it again", icon = Ic.Pencil, modifier = morph(ctx.spec)) {
            // Into the conversation's own draft: added after anything already written there, nothing overwritten.
            val draft = Drafts.forSession(args.sessionId)
            draft.draft.text = listOf(draft.draft.text.trim(), text.trim()).filter { it.isNotEmpty() }.joinToString("\n")
            draft.prompted = true
            nav.back(); nav.go("compose", draft)
        } }
        item {
            Item("Undo back to here", sub = "This one and everything after it go back", icon = Ic.Undo, tint = T.c.yellow, modifier = morph(ctx.spec)) {
                store.act("Undo") {
                    if (store.busy.containsKey(args.sessionId)) store.interrupt(args.sessionId)
                    store.api.post("/api/session/${args.sessionId}/revert/stage", jsonOf("messageID" to args.msg.id, "files" to true))
                    store.toast("Undone; it takes with your next message"); nav.back()
                }
            }
        }
        item {
            Item("Fork from here", icon = Ic.Fork, modifier = morph(ctx.spec)) {
                store.act("Fork") {
                    val id = store.api.post("/api/session/${args.sessionId}/fork", jsonOf("before" to args.msg.id)).path("data", "id").text
                    store.refreshSessions()
                    nav.back(); nav.back(); nav.go("session", id)
                }
            }
        }
    }
}

@Composable
fun TimelineScreen(sessionId: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("timeline$sessionId", "Timeline", load = {
        store.api.get("/api/session/$sessionId/message", mapOf("limit" to "100", "order" to "desc", "type" to "user"))["data"].arr.mapNotNull { it.obj }
    }) { msgs, _ ->
        ListScreen { ctx ->
            item { Heading("Timeline", sub = many(msgs.size, "message"), modifier = morph(ctx.spec)) }
            items(msgs.size, key = { msgs[it]["id"].text }) { i ->
                val m = msgs[i]
                Item(m["text"].text.take(120), sub = relativeTime(m.path("time", "created").long), icon = Ic.Chat, tint = T.c.muted, maxTitleLines = 3, modifier = morph(ctx.spec)) {
                    nav.go("message", MessageArgs(sessionId, Msg(m["id"].text, m)))
                }
            }
        }
    }
}

@Composable
fun QueueScreen(sessionId: String) {
    val store = LocalApp.current.store
    val t = store.transcript(sessionId)
    LaunchedEffect(sessionId) {
        runCatching {
            val items = store.api.data("/api/session/$sessionId/inbox").arr.mapNotNull { it.obj }
            t.inbox.clear(); t.inbox.addAll(items)
        }
    }
    ListScreen { ctx ->
        item { Heading("Queued messages", sub = if (t.inbox.isEmpty()) "The queue is empty" else "Take it now, or cancel it", modifier = morph(ctx.spec)) }
        for (it0 in t.inbox.toList()) {
            val id = it0["id"].text
            val shell = isShellResult(it0)
            // A command's output reads as what it is, not as the long wrapper text OpenCode gives the model.
            val text = if (shell) "$ " + Regex("command=\"([^\"]*)\"").find(it0.path("payload", "text").text)?.groupValues?.get(1).orEmpty()
            else it0.path("payload", "text").text.ifEmpty { it0["type"].text }
            item(key = "q$id") {
                Item(text.take(140), sub = if (shell) "Command output · goes to the AI with your next message" else if (it0["delivery"].text == "queue") "Queue" else "Put in now",
                    icon = if (shell) Ic.Terminal else Ic.Chat, tint = if (shell) T.c.cyan else T.c.accent, maxTitleLines = 3, modifier = morph(ctx.spec))
            }
            item(key = "n$id") { Item(if (shell) "Give it to the AI now" else "Take it now", icon = Ic.Bolt, tint = T.c.green, modifier = morph(ctx.spec)) { store.act { store.api.post("/api/session/$sessionId/inbox/$id/now"); t.inbox.removeAll { x -> x["id"].text == id } } } }
            item(key = "c$id") { Item(if (shell) "Keep it from the AI" else "Cancel this one", icon = Ic.Close, tint = T.c.red, modifier = morph(ctx.spec)) { store.act { store.api.delete("/api/session/$sessionId/inbox/$id"); t.inbox.removeAll { x -> x["id"].text == id } } } }
        }
    }
}

@Composable
fun ContextScreen(sessionId: String) {
    val store = LocalApp.current.store
    Loaded("ctx$sessionId", "Context", load = { store.api.data("/api/experimental/session/$sessionId/context-usage").obj ?: JsonObject(emptyMap()) }) { u, _ ->
        val used = u["used"].long
        val window = u["window"].long
        val info = store.session(sessionId)
        val tokens = info?.json?.get("tokens").obj
        Box(Modifier.fillMaxSize().background(T.c.bg)) {
            ListScreen(overlay = { Bezel(progress = if (window > 0) used.toFloat() / window else 0f) }) { ctx ->
                item {
                    Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Context", style = T.t.tiny, color = T.c.muted)
                        Text(if (window > 0) "${(used * 100 / window)}%" else "—", style = T.t.display, color = T.c.accent)
                        Text("${compactNumber(used)} / ${compactNumber(window)}", style = T.t.small, color = T.c.text)
                    }
                }
                val maintain = u["maintainAt"].long
                if (maintain > 0) item { Item("Compact automatically at", trailing = compactNumber(maintain), icon = Ic.Compact, tint = T.c.muted, modifier = morph(ctx.spec)) }
                item { Item("Model", trailing = u.path("model", "id").text, icon = Ic.Model, tint = T.c.muted, modifier = morph(ctx.spec)) }
                item { Section("Used so far", morph(ctx.spec)) }
                item { Item("In", trailing = compactNumber(tokens["input"].long), modifier = morph(ctx.spec)) }
                item { Item("Output", trailing = compactNumber(tokens["output"].long), modifier = morph(ctx.spec)) }
                item { Item("Thinking", trailing = compactNumber(tokens["reasoning"].long), modifier = morph(ctx.spec)) }
                item { Item("Cache read", trailing = compactNumber(tokens.path("cache", "read").long), modifier = morph(ctx.spec)) }
                item { Item("Cost", trailing = String.format("$%.2f", info?.cost ?: 0.0), modifier = morph(ctx.spec)) }
            }
        }
    }
}

@Composable
fun ChildrenScreen(sessionId: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("children$sessionId", "Sub-sessions", load = {
        store.api.get("/api/session", mapOf("parentID" to sessionId, "limit" to "50"))["data"].arr.mapNotNull { it.obj }.map { io.ocwatch.app.data.SessionInfo(it) }
    }) { list, _ ->
        ListScreen { ctx ->
            item { Heading("Sub-sessions", sub = if (list.isEmpty()) "This session sent out no subagents" else "${list.size}", modifier = morph(ctx.spec)) }
            // Each opens as a window of this conversation (going back to it), never as a conversation of its own.
            items(list.size, key = { list[it].id }) { i ->
                val w = Win.Agent(list[i].id)
                // Back to the conversation, which opens the window over itself.
                HelperLine(store, w, grouped = false) { WindowRequest.ask(store.rootOf(sessionId), w.key); nav.pop(2) }
            }
        }
    }
}

// -------------------------------------------------------------------- diff

class DiffArgs(val sessionId: String? = null, val directory: String? = null, val mode: String = "working")

@Composable
fun DiffScreen(args: DiffArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("diff${args.sessionId}${args.directory}${args.mode}", "Changes", load = {
        if (args.sessionId != null) store.api.data("/api/session/${args.sessionId}/diff").arr.mapNotNull { it.obj }
        else store.api.data("/api/vcs/diff", store.api.loc(args.directory) + mapOf("mode" to args.mode)).arr.mapNotNull { it.obj }
    }) { files, _ ->
        ListScreen { ctx ->
            val add = files.sumOf { it["additions"].long }
            val del = files.sumOf { it["deletions"].long }
            item { Heading("File changes", sub = if (files.isEmpty()) "Nothing changed" else "${files.size} files · +$add −$del", modifier = morph(ctx.spec)) }
            items(files.size, key = { it }) { i ->
                val f = files[i]
                val name = f["file"].text.ifEmpty { f["path"].text }
                Item(
                    name.substringAfterLast('/'), sub = name, icon = Ic.Diff, trailing = "+${f["additions"].long} −${f["deletions"].long}",
                    tint = when (f["status"].text) { "added" -> T.c.green; "deleted" -> T.c.red; else -> T.c.yellow }, modifier = morph(ctx.spec),
                ) {
                    val patch = f["patch"].text.ifEmpty { f["diff"].text }
                    nav.go("patch", TextArgs(name.substringAfterLast('/'), patch.ifEmpty { "(nothing to show)" }))
                }
            }
        }
    }
}

@Composable
fun PatchScreen(args: TextArgs) {
    val chunks = remember(args.text) { args.text.lines().chunked(60).map { it.joinToString("\n") } }
    ListScreen { ctx ->
        item { Heading(args.title, modifier = morph(ctx.spec)) }
        items(chunks.size) { i -> DiffBlock(chunks[i]) }
    }
}

// ------------------------------------------------------------ image viewer

/** Full-screen image: drag to pan, double-tap or turn the bezel to zoom. */
@Suppress("unused")
private fun unused(o: JsonObject) = o["x"].bool to o["y"].double
