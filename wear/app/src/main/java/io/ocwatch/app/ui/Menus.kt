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
    val rename = rememberTextInput { title -> store.act("重命名") { api.patch("/api/session/$sessionId", jsonOf("title" to title)) } }
    val btw = rememberTextInput { q ->
        store.act("旁问") {
            store.toast("正在问…")
            val r = api.post("/api/session/$sessionId/generate", jsonOf("prompt" to q))
            nav.go("text", TextArgs("旁问", "**$q**\n\n" + r.path("data", "text").text))
        }
    }
    fun lastUser(): Msg? = t.items.lastOrNull { it.type == "user" }

    ListScreen { ctx ->
        item { Heading(info?.title?.ifEmpty { "会话" } ?: "会话", sub = shortPath(info?.directory ?: ""), modifier = morph(ctx.spec)) }
        item { Item("模型", sub = info?.let { it.modelId + if (it.variant.isEmpty()) "" else " · ${it.variant}" }, icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("models", sessionId) } }
        item { Item("代理", sub = info?.agent, icon = Ic.Agent, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("agents", sessionId) } }
        item { Item("旁问", sub = "问一句，不写进会话", icon = Ic.Chat, modifier = morph(ctx.spec)) { btw("旁问", null) } }

        item { Section("这一轮", morph(ctx.spec)) }
        if (busy) item { Item("转入后台", sub = "让正在阻塞的工具在后台继续", icon = Ic.Stack, modifier = morph(ctx.spec)) { store.act("转入后台") { api.post("/api/session/$sessionId/background"); store.toast("已转入后台"); nav.back() } } }
        item { Item("排队的指令", sub = if (t.inbox.isEmpty()) "没有" else "${t.inbox.size} 条", icon = Ic.Stack, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("queue", sessionId) } }
        item { Item("运行中的任务", sub = "终端命令与子代理", icon = Ic.Bolt, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("running", sessionId) } }
        item { Item("目标", sub = "给这个会话设定的长期目标", icon = Ic.Target, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("goal", sessionId) } }

        item { Section("历史", morph(ctx.spec)) }
        item {
            Item("撤销上一步", sub = "回到上一条指令之前，文件一并还原", icon = Ic.Undo, modifier = morph(ctx.spec)) {
                val m = lastUser()
                if (m == null) store.toast("没有可撤销的指令") else store.act("撤销") {
                    if (busy) store.interrupt(sessionId)
                    api.post("/api/session/$sessionId/revert/stage", jsonOf("messageID" to m.id, "files" to true))
                    store.toast("已撤销，发送下一条指令后生效"); nav.back()
                }
            }
        }
        item { Item("重做", sub = "取消刚才的撤销", icon = Ic.Redo, modifier = morph(ctx.spec)) { store.act("重做") { api.delete("/api/session/$sessionId/revert"); store.toast("已恢复"); nav.back() } } }
        item { Item("时间线", sub = "跳到某条指令，撤销或分叉", icon = Ic.Clock, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("timeline", sessionId) } }
        item {
            Item("分叉", sub = "从这里另开一个会话", icon = Ic.Fork, modifier = morph(ctx.spec)) {
                store.act("分叉") {
                    val id = api.post("/api/session/$sessionId/fork", jsonOf()).path("data", "id").text
                    store.refreshSessions()
                    nav.back(); nav.back(); nav.go("session", id)
                }
            }
        }
        item { Item("压缩上下文", sub = "把早先的内容总结掉，腾出空间", icon = Ic.Compact, modifier = morph(ctx.spec)) { store.act("压缩") { api.post("/api/session/$sessionId/compact", jsonOf()); store.toast("已请求压缩"); nav.back() } } }

        item { Section("查看", morph(ctx.spec)) }
        item { Item("文件改动", icon = Ic.Diff, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("diff", DiffArgs(sessionId = sessionId)) } }
        item { Item("上下文占用", icon = Ic.Gauge, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("context", sessionId) } }
        item { Item("子会话", sub = "子代理开的会话", icon = Ic.Branch, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("children", sessionId) } }
        item { Item("这个会话的终端", icon = Ic.Terminal, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) { nav.go("terminals", sessionId) } }
        item { Toggle("显示思考过程", app.ui.showThinking, morph(ctx.spec), icon = Ic.Thought) { app.ui.showThinking = it; app.ui.save() } }

        item { Section("管理", morph(ctx.spec)) }
        item { Item("重命名", icon = Ic.Pencil, modifier = morph(ctx.spec)) { rename("新标题", info?.title) } }
        item { Item("重新生成标题", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act("标题") { api.patch("/api/session/$sessionId", jsonOf("title" to "")); nav.back() } } }
        item {
            Item("换工作目录", sub = shortPath(info?.directory ?: ""), icon = Ic.Folder, trailingIcon = Ic.Forward, modifier = morph(ctx.spec)) {
                nav.go("directories", DirArgs("移动到", info?.directory ?: "") { dir ->
                    store.act("移动") { api.post("/api/session/$sessionId/move", jsonOf("directory" to dir.ifEmpty { "/home" })); store.toast("已移动"); nav.back() }
                })
            }
        }
        item {
            Item("导出记录", sub = "在会话目录写一份 Markdown", icon = Ic.File, modifier = morph(ctx.spec)) {
                store.act("导出") {
                    val data = api.get("/api/experimental/session/$sessionId/export")["data"]
                    val md = exportMarkdown(data.obj)
                    val dir = info?.directory?.ifEmpty { null } ?: "/tmp"
                    val path = "$dir/opencode-session-${sessionId.takeLast(8)}.md"
                    api.postBytes("/api/experimental/fs/write", md.toByteArray(), mapOf("path" to path))
                    store.toast("已写入 ${shortPath(path)}")
                }
            }
        }
        item {
            Item(if (confirmDelete) "再点一次确认删除" else "删除会话", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                if (!confirmDelete) confirmDelete = true else store.act("删除") {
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
            "user" -> sb.append("## 用户\n\n").append(m["text"].text).append("\n\n")
            "assistant" -> {
                sb.append("## 助手\n\n")
                for (c in m["content"].arr) when (c["type"].text) {
                    "text" -> sb.append(c["text"].text).append("\n\n")
                    "tool" -> sb.append("- 工具 `").append(c["name"].text).append("` ").append(c.path("state", "status").text).append("\n")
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
                sub = listOf(p.name, when (p.status) { "completed" -> "完成"; "error" -> "失败"; "running" -> "运行中"; else -> "准备中" }, if (secs > 0) String.format("%.1f 秒", secs) else "").filter { it.isNotEmpty() }.joinToString(" · "),
            )
        }
        if (p.status == "error" && p.error.isNotEmpty()) item { ErrorCard(p.error, full = true) }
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
        if (!rest.isNullOrEmpty()) item { CodeBlock(prettyJson(JsonObject(rest)), "参数") }
        if (input == null && p.inputText.isNotEmpty()) item { CodeBlock(p.inputText.take(4000), "参数") }
        // Output
        val outputs = p.content
        if (outputs.isNotEmpty()) item { Section("输出", morph(ctx.spec)) }
        for (o in outputs) {
            if (o["type"].text == "file") {
                val a = toolFile(o)
                item { AttachmentView(a, morph(ctx.spec).padding(horizontal = 4.dp), large = true) }
            } else {
                val text = o["text"].text
                val chunks = splitForList(if (text.length > 24000) text.take(12000) + "\n… 省略 ${text.length - 24000} 字 …\n" + text.takeLast(12000) else text, 700)
                for (c in chunks) item { CodeBlock(c) }
            }
        }
        if (!p.done) item { Dots(modifier = Modifier.padding(8.dp)) }
    }
}

@Composable
fun NoteScreen(msg: Msg) {
    val j = msg.json
    val body = when (msg.type) {
        "context-compressed" -> j["summary"].text
        "compaction" -> j["summary"].text.ifEmpty { j.path("error", "message").text }
        "shell" -> "$ " + j["command"].text + "\n" + j.path("output", "output").text
        "idle" -> j.path("error", "message").text.ifEmpty { j["outcome"].text }
        else -> j["text"].text.ifEmpty { prettyJson(j) }
    }
    val title = when (msg.type) {
        "context-compressed", "compaction" -> "压缩摘要"; "shell" -> "终端命令"; "synthetic" -> j["description"].text.ifEmpty { "系统注入" }
        "system" -> "系统消息"; "skill" -> "技能 " + j["name"].text; "idle" -> "任务结束"; else -> msg.type
    }
    TextScreen(TextArgs(title, body.ifEmpty { "（无内容）" }, mono = msg.type == "shell"))
}

class MessageArgs(val sessionId: String, val msg: Msg)

@Composable
fun MessageScreen(args: MessageArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val text = args.msg.json["text"].text
    ListScreen { ctx ->
        item { Heading("这条指令", sub = relativeTime(args.msg.created), modifier = morph(ctx.spec)) }
        markdownItems("m", markdownBlocks(text), ctx)
        val files = attachmentsOf(args.msg.json)
        items(files.size) { i -> AttachmentView(files[i], morph(ctx.spec).padding(horizontal = 6.dp), large = true) }
        item { Item("再发一次", sub = "可先修改", icon = Ic.Pencil, modifier = morph(ctx.spec)) { nav.back(); nav.go("compose", ComposeArgs(args.sessionId, initial = text)) } }
        item {
            Item("撤销到这里", sub = "这条指令及之后的改动全部还原", icon = Ic.Undo, tint = T.c.yellow, modifier = morph(ctx.spec)) {
                store.act("撤销") {
                    if (store.busy.containsKey(args.sessionId)) store.interrupt(args.sessionId)
                    store.api.post("/api/session/${args.sessionId}/revert/stage", jsonOf("messageID" to args.msg.id, "files" to true))
                    store.toast("已撤销，发送下一条指令后生效"); nav.back()
                }
            }
        }
        item {
            Item("从这里分叉", sub = "另开会话，保留这条之前的内容", icon = Ic.Fork, modifier = morph(ctx.spec)) {
                store.act("分叉") {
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
    Loaded("timeline$sessionId", "时间线", load = {
        store.api.get("/api/session/$sessionId/message", mapOf("limit" to "100", "order" to "desc", "type" to "user"))["data"].arr.mapNotNull { it.obj }
    }) { msgs, _ ->
        ListScreen { ctx ->
            item { Heading("时间线", sub = "${msgs.size} 条指令", modifier = morph(ctx.spec)) }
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
        item { Heading("排队的指令", sub = if (t.inbox.isEmpty()) "队列是空的" else "可以立即处理，或取消", modifier = morph(ctx.spec)) }
        for (it0 in t.inbox.toList()) {
            val id = it0["id"].text
            val shell = isShellResult(it0)
            // A command's output reads as what it is, not as the long wrapper text OpenCode gives the model.
            val text = if (shell) "$ " + Regex("command=\"([^\"]*)\"").find(it0.path("payload", "text").text)?.groupValues?.get(1).orEmpty()
            else it0.path("payload", "text").text.ifEmpty { it0["type"].text }
            item(key = "q$id") {
                Item(text.take(140), sub = if (shell) "命令结果 · 随下一条消息交给 AI" else if (it0["delivery"].text == "queue") "排队" else "立即插入",
                    icon = if (shell) Ic.Terminal else Ic.Chat, tint = if (shell) T.c.cyan else T.c.accent, maxTitleLines = 3, modifier = morph(ctx.spec))
            }
            item(key = "n$id") { Item(if (shell) "现在交给 AI" else "现在就处理", icon = Ic.Bolt, tint = T.c.green, modifier = morph(ctx.spec)) { store.act { store.api.post("/api/session/$sessionId/inbox/$id/now"); t.inbox.removeAll { x -> x["id"].text == id } } } }
            item(key = "c$id") { Item(if (shell) "不交给 AI" else "取消这条", icon = Ic.Close, tint = T.c.red, modifier = morph(ctx.spec)) { store.act { store.api.delete("/api/session/$sessionId/inbox/$id"); t.inbox.removeAll { x -> x["id"].text == id } } } }
        }
    }
}

@Composable
fun ContextScreen(sessionId: String) {
    val store = LocalApp.current.store
    Loaded("ctx$sessionId", "上下文", load = { store.api.data("/api/experimental/session/$sessionId/context-usage").obj ?: JsonObject(emptyMap()) }) { u, _ ->
        val used = u["used"].long
        val window = u["window"].long
        val info = store.session(sessionId)
        val tokens = info?.json?.get("tokens").obj
        Box(Modifier.fillMaxSize().background(T.c.bg)) {
            ListScreen(overlay = { Bezel(progress = if (window > 0) used.toFloat() / window else 0f) }) { ctx ->
                item {
                    Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("上下文", style = T.t.tiny, color = T.c.muted)
                        Text(if (window > 0) "${(used * 100 / window)}%" else "—", style = T.t.display, color = T.c.accent)
                        Text("${compactNumber(used)} / ${compactNumber(window)}", style = T.t.small, color = T.c.text)
                    }
                }
                val maintain = u["maintainAt"].long
                if (maintain > 0) item { Item("自动压缩阈值", trailing = compactNumber(maintain), icon = Ic.Compact, tint = T.c.muted, modifier = morph(ctx.spec)) }
                item { Item("模型", trailing = u.path("model", "id").text, icon = Ic.Model, tint = T.c.muted, modifier = morph(ctx.spec)) }
                item { Section("累计用量", morph(ctx.spec)) }
                item { Item("输入", trailing = compactNumber(tokens["input"].long), modifier = morph(ctx.spec)) }
                item { Item("输出", trailing = compactNumber(tokens["output"].long), modifier = morph(ctx.spec)) }
                item { Item("推理", trailing = compactNumber(tokens["reasoning"].long), modifier = morph(ctx.spec)) }
                item { Item("缓存读取", trailing = compactNumber(tokens.path("cache", "read").long), modifier = morph(ctx.spec)) }
                item { Item("费用", trailing = String.format("$%.2f", info?.cost ?: 0.0), modifier = morph(ctx.spec)) }
            }
        }
    }
}

@Composable
fun ChildrenScreen(sessionId: String) {
    val store = LocalApp.current.store
    Loaded("children$sessionId", "子会话", load = {
        store.api.get("/api/session", mapOf("parentID" to sessionId, "limit" to "50"))["data"].arr.mapNotNull { it.obj }.map { io.ocwatch.app.data.SessionInfo(it) }
    }) { list, _ ->
        ListScreen { ctx ->
            item { Heading("子会话", sub = if (list.isEmpty()) "这个会话没有派出子代理" else "${list.size} 个", modifier = morph(ctx.spec)) }
            items(list.size, key = { list[it].id }) { i -> SessionRow(list[i], morph(ctx.spec)) }
        }
    }
}

// -------------------------------------------------------------------- diff

class DiffArgs(val sessionId: String? = null, val directory: String? = null, val mode: String = "working")

@Composable
fun DiffScreen(args: DiffArgs) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("diff${args.sessionId}${args.directory}${args.mode}", "改动", load = {
        if (args.sessionId != null) store.api.data("/api/session/${args.sessionId}/diff").arr.mapNotNull { it.obj }
        else store.api.data("/api/vcs/diff", store.api.loc(args.directory) + mapOf("mode" to args.mode)).arr.mapNotNull { it.obj }
    }) { files, _ ->
        ListScreen { ctx ->
            val add = files.sumOf { it["additions"].long }
            val del = files.sumOf { it["deletions"].long }
            item { Heading("文件改动", sub = if (files.isEmpty()) "没有改动" else "${files.size} 个文件 · +$add −$del", modifier = morph(ctx.spec)) }
            items(files.size, key = { it }) { i ->
                val f = files[i]
                val name = f["file"].text.ifEmpty { f["path"].text }
                Item(
                    name.substringAfterLast('/'), sub = name, icon = Ic.Diff, trailing = "+${f["additions"].long} −${f["deletions"].long}",
                    tint = when (f["status"].text) { "added" -> T.c.green; "deleted" -> T.c.red; else -> T.c.yellow }, modifier = morph(ctx.spec),
                ) {
                    val patch = f["patch"].text.ifEmpty { f["diff"].text }
                    nav.go("patch", TextArgs(name.substringAfterLast('/'), patch.ifEmpty { "（没有可显示的差异）" }))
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
@Composable
fun ImageScreen(uri: String) {
    val app = LocalApp.current
    val bmp by produceState<ImageBitmap?>(null, uri) { value = loadImage(app, uri, 1600) }
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(
        Modifier.fillMaxSize().background(T.c.bg)
            .onRotaryScrollEvent { e -> scale = (scale * (1f + e.verticalScrollPixels / 600f)).coerceIn(1f, 8f); if (scale == 1f) offset = Offset.Zero; true }
            .focusRequester(focus).focusable()
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { if (scale > 1.2f) { scale = 1f; offset = Offset.Zero } else scale = 3f }) }
            .pointerInput(Unit) { detectTransformGestures { _, pan, zoom, _ -> scale = (scale * zoom).coerceIn(1f, 8f); if (scale > 1f) offset += pan else offset = Offset.Zero } },
        contentAlignment = Alignment.Center,
    ) {
        val b = bmp
        if (b == null) Dots()
        else Image(b, null, Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y }, contentScale = ContentScale.Fit)
        if (b != null && scale == 1f) Text("转动表圈或双击放大", style = T.t.tiny, color = T.c.faint, textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
    }
}

@Suppress("unused")
private fun unused(o: JsonObject) = o["x"].bool to o["y"].double
