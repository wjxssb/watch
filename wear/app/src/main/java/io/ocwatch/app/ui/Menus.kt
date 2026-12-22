package io.ocwatch.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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

/**
 * A conversation's menu: what it works with (each row says what that is now), six marks for what opens from here, then
 * the few things that change the conversation itself. It had grown to 24 rows, half of them the same thing twice or
 * nothing one does on a wrist (2026-12-21, the user: audit it, take out what is not needed). What went is elsewhere:
 * the workbench is the conversation's own mark, compacting is with the context, the thinking is a setting; moving to
 * another folder, exporting and having the title written again are for the PC.
 */
@Composable
fun SessionMenu(sessionId: String) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val api = store.api
    val info = store.session(sessionId)
    val t = store.transcript(sessionId)
    val busy = store.busy.containsKey(sessionId)
    val engine = store.engine(sessionId)
    val rename = rememberTextInput { title -> store.act("Rename") { api.patch("/api/session/$sessionId", jsonOf("title" to title)) } }
    val btw = rememberTextInput { q ->
        store.act("Ask aside") {
            store.toast("Asking…")
            val r = api.post("/api/session/$sessionId/generate", jsonOf("prompt" to q))
            nav.go("text", TextArgs("Ask aside", "**$q**\n\n" + r.path("data", "text").text))
        }
    }

    ListScreen { ctx ->
        item { Heading(info?.title?.ifEmpty { "Session" } ?: "Session", sub = shortPath(info?.directory ?: ""), modifier = morph(ctx.spec)) }
        item { Item("Model", sub = engine.modelWords.ifEmpty { null }, icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("models", sessionId) } }
        item { Item("Agent", sub = engine.agent.ifEmpty { null }, icon = Ic.Agent, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("agents", sessionId) } }
        item {
            // How full the context is (it used to be the conversation's rim): the share, and used / window.
            val share = if (t.contextWindow > 0) (t.contextUsed * 100 / t.contextWindow).toInt() else -1
            Item("Context", sub = if (share < 0) null else "$share% · ${windowSize(t.contextUsed)} / ${windowSize(t.contextWindow)}", icon = Ic.Gauge,
                tint = contextTint(share), trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("context", sessionId) }
        }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Diff, label = "Changes") { nav.go("diff", DiffArgs(sessionId = sessionId)) }
                RoundAction(Ic.Clock, label = "Timeline") { nav.go("timeline", sessionId) }
                // The agents and background commands are windows of the conversation: this opens its switcher, in place.
                RoundAction(Ic.Agent, label = "Agents") { WindowRequest.ask(store.rootOf(sessionId), null); nav.back() }
            }
        }
        item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Chat, label = "Ask aside") { btw("Ask aside", null) }
                RoundAction(Ic.Target, label = "Goal") { nav.go("goal", sessionId) }
                RoundAction(Ic.Pencil, label = "Rename") { rename("New title", info?.title) }
            }
        }
        if (busy) item { Item("Send to the background", icon = Ic.Stack, modifier = morph(ctx.spec)) { store.act("Send to the background") { api.post("/api/session/$sessionId/background"); store.toast("In the background"); nav.back() } } }
        if (t.inbox.isNotEmpty()) item { Item("Queued messages", sub = "${t.inbox.size}", icon = Ic.Stack, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("queue", sessionId) } }
        // A step taken back can be put back only while it is: then that is what is offered.
        if (info?.json?.get("revert").obj != null) item {
            Item("Put it back", sub = "The step taken back", icon = Ic.Redo, modifier = morph(ctx.spec)) { store.act("Put it back") { api.delete("/api/session/$sessionId/revert"); store.toast("Back"); nav.back() } }
        }
        // It stops the turn and puts files back: never from one stray touch.
        item {
            ConfirmItem("Undo the last step", "Tap again to undo it", sub = "The files go back too", icon = Ic.Undo, modifier = morph(ctx.spec)) {
                val m = t.items.lastOrNull { it.type == "user" }
                if (m == null) store.toast("Nothing to undo") else store.act("Undo") {
                    if (busy) store.interrupt(sessionId)
                    api.post("/api/session/$sessionId/revert/stage", jsonOf("messageID" to m.id, "files" to true))
                    store.toast("Undone; it takes with your next message"); nav.back()
                }
            }
        }
        item {
            Item("Fork", sub = "A copy to take another way", icon = Ic.Fork, modifier = morph(ctx.spec)) {
                store.act("Fork") {
                    val id = api.post("/api/session/$sessionId/fork", jsonOf()).path("data", "id").text
                    store.refreshSessions()
                    nav.back(); nav.back(); nav.go("session", id)
                }
            }
        }
        item {
            ConfirmItem("Delete the session", "Tap again to delete", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                store.act("Delete") {
                    val plan = runCatching { api.get("/api/session/$sessionId/deletion").path("data", "hash").text }.getOrDefault("")
                    if (plan.isNotEmpty()) api.post("/api/session/$sessionId/deletion", jsonOf("hash" to plan)) else api.delete("/api/session/$sessionId")
                    store.sessions.removeAll { it.id == sessionId }
                    nav.home()
                }
            }
        }
    }
}

/** Amber when the context fills up, red when it is about to be compacted. */
@Composable
internal fun contextTint(share: Int): androidx.compose.ui.graphics.Color = if (share > 90) T.c.red else if (share > 75) T.c.yellow else T.c.accent

/** How much a model takes in, as its makers say it: 1M, 262k, 200k. */
internal fun windowSize(n: Long): String = when {
    n <= 0 -> ""
    n >= 1_000_000 -> trimNumber(Math.round(n / 100_000.0) / 10.0) + "M"
    n >= 1_000 -> "${Math.round(n / 1000.0)}k"
    else -> "$n"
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
        "context-compressed", "compaction" -> "Compaction summary"; "shell" -> "Terminal command"; "synthetic" -> j["description"].text.ifEmpty { "Added by the system" }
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
            ConfirmItem("Undo back to here", "Tap again to undo", sub = "This one and everything after it go back", icon = Ic.Undo, tint = T.c.yellow, modifier = morph(ctx.spec)) {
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
            item { Heading("Timeline", sub = if (msgs.size == 100) "The latest 100" else many(msgs.size, "message"), modifier = morph(ctx.spec)) }
            items(msgs.size, key = { msgs[it]["id"].text }) { i ->
                val m = msgs[i]
                Item(m["text"].text.take(120), sub = relativeTime(m.path("time", "created").long), maxTitleLines = 3, modifier = morph(ctx.spec)) {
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
    val nav = LocalNav.current
    Loaded("ctx$sessionId", "Context", load = { store.api.data("/api/experimental/session/$sessionId/context-usage").obj ?: JsonObject(emptyMap()) }) { u, _ ->
        val used = u["used"].long
        val window = u["window"].long
        val share = if (window > 0) (used * 100 / window).toInt() else -1
        val tokens = store.session(sessionId)?.json?.get("tokens").obj
        ListScreen { ctx ->
            item {
                // Round the figure, not round the dial: there it ran through the clock and the scroll mark.
                FigureRing(
                    if (window > 0) used.toFloat() / window else 0f, if (share >= 0) "$share%" else "—",
                    "${windowSize(used)} / ${windowSize(window)}", contextTint(share), morph(ctx.spec),
                )
            }
            val maintain = u["maintainAt"].long
            item {
                Facts(listOfNotNull(
                    u.path("model", "id").text.takeIf { it.isNotEmpty() }?.let { Fact("Model", it) },
                    if (maintain > 0) Fact("Compacts at", windowSize(maintain)) else null,
                ), morph(ctx.spec))
            }
            item {
                Item("Compact it now", sub = "Sums up what was said so far", icon = Ic.Compact, modifier = morph(ctx.spec)) {
                    store.act("Compact") { store.api.post("/api/session/$sessionId/compact", jsonOf()); store.toast("Compacting asked for"); nav.back() }
                }
            }
            if (tokenTotal(tokens) > 0) {
                item { Section("Used so far", morph(ctx.spec)) }
                item { TokenKinds(tokens, emptyList(), morph(ctx.spec)) }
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
