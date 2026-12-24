package io.ocwatch.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** What a permission is for, in words. */
internal fun actionName(action: String): String = when (action) {
    "shell", "bash" -> "Run commands"
    "edit", "write", "patch" -> "Change files"
    "read" -> "Read files"
    "external_directory" -> "Reach outside the project"
    "webfetch" -> "Open web pages"
    "websearch" -> "Search the web"
    "task", "subagent" -> "Start subagents"
    "skill" -> "Use skills"
    "doom_loop" -> "Carry on doing the same"
    else -> action
}

/**
 * The agent is waiting for a yes/no. Shown over the transcript the moment it
 * arrives, sized to one screen: what it wants to do, then Deny / More / Allow
 * within thumb reach. Details and the less common answers are one tap away.
 */
@Composable
fun PermissionSheet(req: JsonObject) {
    val store = LocalApp.current.store
    val ctx = LocalContext.current
    var more by remember(req) { mutableStateOf(false) }
    BackHandler(enabled = more) { more = false }
    val reject = rememberTextInput { text -> store.act("Refuse") { store.replyPermission(req, "reject", text) } }
    val resources = req["resources"].arr.map { it.text }.filter { it.isNotEmpty() }
    val meta = req["metadata"].obj
    val command = meta["command"].text.ifEmpty { meta["description"].text }
    val summary = (resources + listOf(command).filter { it.isNotEmpty() && it !in resources }).joinToString("\n")
    val title = req["title"].text.ifEmpty { actionName(req["action"].text) }

    if (more) {
        Box(Modifier.fillMaxSize().background(T.c.bg)) {
            ListScreen(overlay = { Bezel(attention = true) }) { lc ->
                item { Heading(title, sub = requesterLine(store, req["sessionID"].text), modifier = morph(lc.spec)) }
                val message = req["message"].text
                if (message.isNotEmpty()) item { Text(message, style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(lc.spec).padding(horizontal = 8.dp)) }
                if (summary.isNotEmpty()) item { CodeBlock(summary) }
                val diff = meta["diff"].text
                if (diff.isNotEmpty()) item { DiffBlock(diff, maxLines = 80) }
                item { Item("Allow once", icon = Ic.Check, tint = T.c.green, modifier = morph(lc.spec)) { store.act("Allow") { store.replyPermission(req, "once") } } }
                item { Item("Always allow", sub = req["save"].arr.joinToString(", ") { it.text }.ifEmpty { "It will not ask again for this kind" }, icon = Ic.Check, tint = T.c.green, modifier = morph(lc.spec)) { store.act("Allow") { store.replyPermission(req, "always") } } }
                item { Item("Refuse", icon = Ic.Close, tint = T.c.red, modifier = morph(lc.spec)) { store.act("Refuse") { store.replyPermission(req, "reject") } } }
                item { Item("Refuse and say why", icon = Ic.Keyboard, tint = T.c.red, modifier = morph(lc.spec)) { reject("Tell it what to do", null) } }
                if (!swipeClosesMenus) item { Item("Back", icon = Ic.Back, tint = T.c.muted, modifier = morph(lc.spec)) { more = false } }
            }
        }
        return
    }

    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Bezel(attention = true)
        Column(Modifier.fillMaxSize().padding(top = 24.dp, bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Shield, null, Modifier.size(14.dp), tint = T.c.yellow)
                Spacer(Modifier.width(4.dp))
                Text("Needs your permission", style = T.t.tiny, color = T.c.yellow)
            }
            Text(title, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 34.dp))
            Spacer(Modifier.height(4.dp))
            Box(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().weight(1f).clip(RoundedCornerShape(12.dp)).background(T.c.surface)
                    .clickable { more = true }.padding(horizontal = 9.dp, vertical = 6.dp),
            ) {
                Text(
                    summary.ifEmpty { req["message"].text.ifEmpty { "Tap for the detail" } }, style = T.t.monoSmall, color = T.c.text,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
            Spacer(Modifier.height(7.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(Ic.Close, size = 42.dp, description = "Refuse", container = Color(0xFF4A1F24), tint = T.c.red) { store.act("Refuse") { store.replyPermission(req, "reject") } }
                RoundAction(Ic.More, size = 34.dp, description = "More") { more = true }
                RoundAction(Ic.Check, size = 50.dp, description = "Allow once", container = T.c.accent, tint = T.c.onAccent) { Haptics.click(ctx); store.act("Allow") { store.replyPermission(req, "once") } }
            }
        }
    }
}

internal fun JsonElement?.plain(): Any? = when (this) {
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull ?: content
    is JsonArray -> map { it.text }
    else -> null
}

/** A structured question from the agent: answered field by field. */
@Composable
fun FormSheet(form: JsonObject) {
    val store = LocalApp.current.store
    val fields = remember(form) { form["fields"].arr.mapNotNull { it.obj } }
    val answers = remember(form) { Begun.of(form) }
    // Saveable: the words come back from the keyboard's own window, and the app may have been ended meanwhile.
    var editing by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val input = rememberTextInput { text ->
        val f = fields.firstOrNull { it["key"].text == editing } ?: return@rememberTextInput
        when (f["type"].text) {
            "number" -> text.toDoubleOrNull()?.let { answers[editing] = it }
            "integer" -> text.toDoubleOrNull()?.let { answers[editing] = it.toLong() }
            "multiselect" -> answers[editing] = ((answers[editing] as? List<*>)?.map { it.toString() } ?: emptyList()) + text
            else -> answers[editing] = text
        }
    }
    // The server's rules (core/src/form.ts): a condition on an unanswered field is false for eq and neq alike;
    // values compare strictly (a multiselect by membership); a field is active when all its conditions hold
    // against the answers that are actually sent, which only include active fields, so hiding cascades.
    fun same(a: Any?, b: Any?): Boolean = when {
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is Boolean || b is Boolean -> a == b
        a is String && b is String -> a == b
        else -> false
    }
    fun matches(w: JsonObject, value: Any?): Boolean {
        if (value == null) return false
        val want = w["value"].plain()
        val hit = if (value is List<*>) value.any { same(it, want) } else same(value, want)
        return if (w["op"].text == "neq") !hit else hit
    }
    /** What will be sent: active fields only, in order; a hidden field contributes its default. */
    val reply: Map<String, Any?> = run {
        val out = LinkedHashMap<String, Any?>()
        for (f in fields) {
            val key = f["key"].text
            if (f["type"].text == "external") { if (answers[key] == true) out[key] = true; continue }
            val active = f["when"].arr.mapNotNull { it.obj }.all { w -> matches(w, out[w["key"].text]) }
            if (!active) continue
            val v = answers[key] ?: if (f["hidden"].bool) f["default"].plain() else null
            if (v != null) out[key] = v
        }
        out
    }
    fun active(f: JsonObject): Boolean = f["type"].text == "external" ||
        f["when"].arr.mapNotNull { it.obj }.all { w -> matches(w, reply[w["key"].text]) }
    val shown = fields.filter { !it["hidden"].bool && active(it) }
    val missing = fields.filter { active(it) }.any { f ->
        val key = f["key"].text
        if (f["type"].text == "external") return@any reply[key] != true // must be acknowledged
        if (!f["required"].bool) return@any false
        val v = reply[key]
        v == null || (v is String && v.isEmpty()) || (v is List<*> && v.isEmpty())
    }
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        ListScreen(
            edgeLabel = "Submit", edgeIcon = Ic.Send, edgeEnabled = !missing, edgeOverRim = true,
            onEdge = { store.act("Submit") { store.replyForm(form, reply) } },
            overlay = { Bezel(attention = true) },
        ) { ctx ->
            item {
                Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Ic.Form, null, Modifier.size(20.dp), tint = T.c.yellow)
                    Text(form["title"].text.ifEmpty { "Needs your answer" }, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 12.dp))
                }
            }
            for (f in shown) {
                val key = f["key"].text
                val type = f["type"].text
                val options = f["options"].arr.mapNotNull { it.obj }
                item(key = "h$key") {
                    Column(morph(ctx.spec).fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)) {
                        Text(f["title"].text.ifEmpty { key } + if (f["required"].bool) " *" else "", style = T.t.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = T.c.accent)
                        val d = f["description"].text
                        if (d.isNotEmpty()) Markdown(d, color = T.c.muted)
                    }
                }
                when {
                    type == "external" -> {
                        item(key = "x$key") {
                            Text(f["url"].text, style = T.t.monoSmall, color = T.c.blue, modifier = morph(ctx.spec).clip(RoundedCornerShape(8.dp)).background(T.c.surface).padding(8.dp))
                        }
                        // Done elsewhere (a sign-in page…): the wearer confirms it here, which is what the form needs.
                        item(key = "xa$key") {
                            val ok = answers[key] == true
                            Item(if (ok) "Done" else "Tap here once it is done", icon = Ic.Check, tint = if (ok) T.c.green else T.c.muted, selected = ok, modifier = morph(ctx.spec)) {
                                answers[key] = if (ok) null else true
                            }
                        }
                    }
                    type == "boolean" -> item(key = "b$key") {
                        Toggle(if (answers[key] == true) "Yes" else "No", answers[key] == true, morph(ctx.spec)) { answers[key] = it }
                    }
                    type == "multiselect" -> {
                        val picked = (answers[key] as? List<*>)?.map { it.toString() } ?: emptyList()
                        items(options.size, key = { "m$key$it" }) { i ->
                            val o = options[i]
                            val v = o["value"].text
                            Item(o["label"].text.ifEmpty { v }, sub = o["description"].text, selected = v in picked, trailingIcon = if (v in picked) Ic.Check else null, modifier = morph(ctx.spec)) {
                                answers[key] = if (v in picked) picked - v else picked + v
                            }
                        }
                        val custom = picked.filter { p -> options.none { it["value"].text == p } }
                        items(custom.size, key = { "mc$key$it" }) { i ->
                            Item(custom[i], selected = true, trailingIcon = Ic.Close, modifier = morph(ctx.spec)) { answers[key] = picked - custom[i] }
                        }
                        if (f["custom"].bool || options.isEmpty()) item(key = "ma$key") {
                            Item("Something else…", icon = Ic.Keyboard, tint = T.c.muted, modifier = morph(ctx.spec)) { editing = key; input(f["title"].text.ifEmpty { "Answer" }, null) }
                        }
                    }
                    options.isNotEmpty() -> {
                        items(options.size, key = { "o$key$it" }) { i ->
                            val o = options[i]
                            val v = o["value"].text
                            Item(o["label"].text.ifEmpty { v }, sub = o["description"].text, selected = answers[key] == v, trailingIcon = if (answers[key] == v) Ic.Check else null, modifier = morph(ctx.spec)) { answers[key] = v }
                        }
                        if (f["custom"].bool) item(key = "c$key") {
                            val cur = answers[key]?.toString().orEmpty()
                            val isCustom = cur.isNotEmpty() && options.none { it["value"].text == cur }
                            Item(if (isCustom) cur else "Other…", icon = Ic.Keyboard, tint = T.c.muted, selected = isCustom, modifier = morph(ctx.spec)) {
                                // what it holds now, so a word can be put in or taken out instead of typed again
                                editing = key; input(f["title"].text.ifEmpty { "Answer" }, cur.ifEmpty { null })
                            }
                        }
                    }
                    else -> item(key = "i$key") {
                        val cur = answers[key]?.toString().orEmpty()
                        Item(
                            cur.ifEmpty { f["placeholder"].text.ifEmpty { "Tap to write" } }, icon = Ic.Keyboard,
                            titleColor = if (cur.isEmpty()) T.c.muted else T.c.text, maxTitleLines = 6, modifier = morph(ctx.spec),
                        ) { editing = key; input(f["title"].text.ifEmpty { "Answer" }, cur) }
                    }
                }
            }
            item { Item("Drop the question", icon = Ic.Close, tint = T.c.red, modifier = morph(ctx.spec)) { store.act("Cancel") { store.cancelForm(form) } } }
        }
    }
}
