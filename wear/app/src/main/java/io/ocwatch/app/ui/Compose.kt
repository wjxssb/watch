package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.Icon
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.net.jsonOf
import kotlinx.serialization.json.JsonObject

/** Draft state shared between the composer and the pickers it opens. */
class Draft {
    var text by mutableStateOf("")
    var command by mutableStateOf<String?>(null) // server slash command
    var shell by mutableStateOf(false) // "!" mode
    var delivery by mutableStateOf("steer") // while the session is running
    val files = mutableStateListOf<String>() // absolute paths
    val agents = mutableStateListOf<String>()
    val skills = mutableStateListOf<Pair<String, String>>() // id, name
    var directory by mutableStateOf("")
    var model by mutableStateOf<Triple<String, String, String>?>(null) // provider, id, variant
    var agent by mutableStateOf<String?>(null)
}

class ComposeArgs(val sessionId: String?, val initial: String = "", val shell: Boolean = false) {
    val draft = Draft().also { it.text = initial; it.shell = shell }
    var prompted = false
}

private val QUICK = listOf("继续", "好的，按你的方案做", "先停一下，说明你现在在做什么", "总结当前进度")

@Composable
fun ComposeScreen(args: ComposeArgs) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val d = args.draft
    val sid = args.sessionId
    val busy = sid != null && store.busy.containsKey(sid)
    var sending by remember { mutableStateOf(false) }
    val input = rememberTextInput { text -> d.text = if (d.text.isBlank()) text else d.text.trimEnd() + " " + text }

    LaunchedEffect(Unit) {
        if (sid == null && d.directory.isEmpty()) d.directory = app.ui.directory
        if (!args.prompted && d.text.isEmpty()) {
            args.prompted = true
            input(if (d.shell) "命令" else "对 OpenCode 说", null)
        }
    }

    fun send(text: String) {
        if (sending) return
        val body = text.trim()
        if (body.isEmpty() && d.command == null && d.skills.isEmpty()) return
        sending = true
        store.act("发送") {
            try {
                val id = sid ?: run {
                    val created = store.createSession(d.directory.ifEmpty { null })
                    d.agent?.let { store.api.post("/api/session/$created/agent", jsonOf("agent" to it)) }
                    d.model?.let { (p, m, v) -> store.api.post("/api/session/$created/model", jsonOf("model" to mapOf("providerID" to p, "id" to m, "variant" to v.ifEmpty { null }))) }
                    created
                }
                val files: List<JsonObject> = d.files.map { jsonOf("uri" to "file://$it", "name" to it.substringAfterLast('/')) }
                val delivery = if (busy) d.delivery else null
                when {
                    d.shell -> store.api.post("/api/session/$id/shell", jsonOf("command" to body))
                    d.command != null -> store.api.post(
                        "/api/session/$id/command",
                        jsonOf("name" to d.command, "text" to body, "files" to files.ifEmpty { null }, "agents" to d.agents.map { mapOf("name" to it) }.ifEmpty { null }, "delivery" to delivery),
                    )
                    else -> {
                        for ((skillId, _) in d.skills) store.api.post("/api/experimental/session/$id/skill", jsonOf("id" to skillId))
                        if (body.isNotEmpty()) store.prompt(id, body, delivery, files, d.agents.toList())
                    }
                }
                Haptics.click(ctx)
                // Having just sent something, the wearer wants to see it and the reply: return to the end.
                SessionViews.put(ctx, id, SessionViews.get(ctx, id).copy(follow = true))
                nav.back()
                if (sid == null) nav.go("session", id)
            } finally {
                sending = false
            }
        }
    }

    val canSend = !sending && (d.text.isNotBlank() || d.command != null || d.skills.isNotEmpty())
    val prompt = if (d.shell) "命令" else "对 OpenCode 说"
    // One fixed screen: the draft, three actions and Send are all reachable without scrolling.
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Column(Modifier.fillMaxSize().padding(top = 27.dp, start = 20.dp, end = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            // The draft itself is the input control: tapping it opens voice/keyboard, so there is no separate button for that.
            Box(
                Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(20.dp)).background(T.c.surfaceHi)
                    .clickable { input(prompt, null) },
            ) {
                Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 30.dp, top = 7.dp, bottom = 7.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                    val tags = listOfNotNull(d.command?.let { "/$it" }) + d.files.map { "@" + it.substringAfterLast('/') } + d.agents.map { "@$it" } + d.skills.map { it.second }
                    if (tags.isNotEmpty()) Text(tags.joinToString("  "), style = T.t.tiny, color = T.c.cyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (d.text.isEmpty()) Text(if (d.shell) "点按输入命令" else "点按说话或输入", style = T.t.body, color = T.c.muted)
                    else Text((if (d.shell) "$ " else "") + d.text, style = if (d.shell) T.t.mono else T.t.body, color = T.c.text)
                }
                Icon(if (d.shell) Ic.Prompt else Ic.Mic, null, Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp).size(16.dp), tint = T.c.accent)
            }
            Spacer(Modifier.height(7.dp))
            // Labelled chips rather than discs with captions: the same meaning in half the height, so nothing
            // slides under the Send button at the bottom of the dial.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                val attached = d.files.size + d.agents.size + d.skills.size
                Chip(Ic.Pin, if (attached > 0) "附加 $attached" else "附加", active = attached > 0) { nav.go("attach", d) }
                Chip(Ic.Sliders, "选项", active = d.shell || d.command != null || (busy && d.delivery == "queue")) { nav.go("composeMore", ComposeMore(args) { send(it) }) }
            }
            val hint = when {
                d.shell -> "命令模式 · 直接在电脑上执行"
                busy -> if (d.delivery == "queue") "排队：这一轮结束后处理" else "立即插入当前这一轮"
                sid == null -> listOfNotNull(shortPath(d.directory).ifEmpty { "~" }, d.model?.second, d.agent).joinToString(" · ")
                else -> ""
            }
            if (hint.isNotEmpty()) Text(hint, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
        }
        // Disabled (nothing to send) reads as a clear grey button with light text, never dark text on a dark fill.
        val fg = if (canSend) T.c.onAccent else T.c.muted
        EdgeButton(
            onClick = { send(d.text) }, enabled = canSend, buttonSize = EdgeButtonSize.Small, modifier = Modifier.align(Alignment.BottomCenter),
            colors = ButtonDefaults.buttonColors(
                containerColor = T.c.accent, contentColor = T.c.onAccent,
                disabledContainerColor = T.c.surfaceHi, disabledContentColor = T.c.muted,
            ),
        ) {
            Icon(if (d.shell) Ic.Prompt else Ic.Send, null, Modifier.size(18.dp), tint = fg)
            Spacer(Modifier.width(4.dp))
            Text(if (sending) "发送中" else if (d.shell) "运行" else if (busy && d.delivery == "queue") "排队" else "发送", style = T.t.small.copy(fontWeight = FontWeight.Bold), color = fg)
        }
    }
}

class ComposeMore(val args: ComposeArgs, val send: (String) -> Unit)

/** Everything about a message that is not the text itself. */
@Composable
fun ComposeMoreScreen(more: ComposeMore) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val d = more.args.draft
    val sid = more.args.sessionId
    val busy = sid != null && store.busy.containsKey(sid)
    ListScreen { ctx2 ->
        item { Heading("选项", modifier = morph(ctx2.spec)) }
        if (busy) {
            item { Section("会话正在运行", morph(ctx2.spec)) }
            item { Item("立即插入", sub = "当前步骤结束后马上让它看到", icon = Ic.Bolt, selected = d.delivery == "steer", modifier = morph(ctx2.spec)) { d.delivery = "steer"; nav.back() } }
            item { Item("排队", sub = "等这一轮全部做完再处理", icon = Ic.Stack, selected = d.delivery == "queue", modifier = morph(ctx2.spec)) { d.delivery = "queue"; nav.back() } }
        }
        item { Item("命令与技能", sub = d.command?.let { "/$it" } ?: "斜杠命令、技能", icon = Ic.Bolt, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("commands", d) } }
        item { Toggle("命令模式", d.shell, morph(ctx2.spec), icon = Ic.Terminal, sub = "当作 shell 命令在会话目录直接执行，不让模型处理；输出写进会话") { d.shell = it; if (it) d.command = null } }
        if (sid == null) {
            item { Section("新会话", morph(ctx2.spec)) }
            item { Item("目录", sub = d.directory.ifEmpty { "默认（主目录）" }, icon = Ic.Folder, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("directories", d) } }
            item { Item("模型", sub = d.model?.let { it.second + if (it.third.isEmpty()) "" else " · ${it.third}" } ?: "默认", icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("models", d) } }
            item { Item("代理", sub = d.agent ?: "默认", icon = Ic.Agent, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("agents", d) } }
        }
        if (!d.shell && d.command == null) {
            item { Section("快捷回复", morph(ctx2.spec)) }
            items(QUICK.size) { i -> Item(QUICK[i], modifier = morph(ctx2.spec), maxTitleLines = 2) { nav.back(); more.send(QUICK[i]) } }
        }
        if (d.files.isNotEmpty() || d.agents.isNotEmpty() || d.skills.isNotEmpty()) {
            item { Section("已附加（点按移除）", morph(ctx2.spec)) }
            for (f in d.files.toList()) item { Item(shortPath(f), icon = Ic.File, tint = T.c.blue, trailingIcon = Ic.Close, maxTitleLines = 1, modifier = morph(ctx2.spec)) { d.files.remove(f) } }
            for (a in d.agents.toList()) item { Item("@$a", icon = Ic.Agent, tint = T.c.purple, trailingIcon = Ic.Close, modifier = morph(ctx2.spec)) { d.agents.remove(a) } }
            for (sk in d.skills.toList()) item { Item(sk.second, icon = Ic.Book, tint = T.c.cyan, trailingIcon = Ic.Close, modifier = morph(ctx2.spec)) { d.skills.remove(sk) } }
        }
        if (d.text.isNotEmpty()) item { Item("清空文字", icon = Ic.Close, tint = T.c.muted, modifier = morph(ctx2.spec)) { d.text = ""; nav.back() } }
    }
}

@Composable
private fun Chip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Row(
        Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(if (active) T.c.accentDim else T.c.surfaceHi)
            .clickable { Haptics.tick(ctx); onClick() }.padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(15.dp), tint = if (active) T.c.accent else T.c.text)
        Spacer(Modifier.width(5.dp))
        Text(label, style = T.t.small, color = if (active) T.c.accent else T.c.text, maxLines = 1)
    }
}
