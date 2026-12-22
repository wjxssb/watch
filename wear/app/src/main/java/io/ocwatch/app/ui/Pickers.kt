package io.ocwatch.app.ui

import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * What screens last showed, so that coming back to one (from a link, a file, a picker) draws it at once,
 * with the same rows, and the list can keep its scroll position; it is then refreshed quietly.
 */
object ScreenCache {
    private val map = object : LinkedHashMap<Any, Any?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Any?>?) = size > 48
    }
    @Suppress("UNCHECKED_CAST")
    fun <T> get(key: Any?): T? = synchronized(map) { key?.let { map[it] as T? } }
    fun put(key: Any?, value: Any?) { if (key != null) synchronized(map) { map[key] = value } }

    init { io.ocwatch.app.Spare.add { synchronized(map) { map.clear() } } }
}

/** Loads something for a screen and handles the waiting and failure states. */
@Composable
fun <T> Loaded(key: Any?, title: String, load: suspend () -> T, content: @Composable (T, () -> Unit) -> Unit) {
    val store = LocalApp.current.store
    var value by remember(key) { mutableStateOf<T?>(ScreenCache.get(key)) }
    var error by remember(key) { mutableStateOf("") }
    var tick by remember(key) { mutableIntStateOf(0) }
    val ask by rememberUpdatedState(load)
    LaunchedEffect(key) {
        // One at a time: asked again while an answer is on its way, it asks once more after that one. (Starting over
        // each time, a page that refreshes itself over a slow link would never have shown a newer answer.)
        snapshotFlow { tick }.collect {
            error = ""
            try {
                value = ask().also { ScreenCache.put(key, it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                error = store.describe(e)
            }
        }
    }
    val v = value
    when {
        v != null -> content(v) { tick++ }
        error.isNotEmpty() && v == null -> Centered(Ic.Warn, title, error, action = "Try again", onAction = { tick++ })
        else -> Centered(title = title, busy = true)
    }
}

private fun sessionDir(sessionId: String?): String? = sessionId?.let { LocalAppHolder.dir(it) }

/** The folder a conversation works in: from the recent list, else asked of the PC (the list holds only recent ones). */
suspend fun conversationDir(store: io.ocwatch.app.data.Store, sid: String?): String? {
    if (sid == null) return null
    store.session(sid)?.directory?.ifEmpty { null }?.let { return it }
    return runCatching { store.api.data("/api/session/$sid").path("location", "directory").text.ifEmpty { null } }.getOrNull()
}

/**
 * The folder a picker works in: an existing conversation's own (an error if it cannot be found, so nothing from
 * another project is offered), else a new conversation's chosen folder.
 */
suspend fun pickerDir(store: io.ocwatch.app.data.Store, sid: String?, draft: Draft?): String? =
    if (sid != null) conversationDir(store, sid) ?: throw IllegalStateException("Cannot find this session's folder")
    else draft?.directory?.ifEmpty { null }

/** Non-composable access for helpers. */
object LocalAppHolder {
    fun dir(sessionId: String): String? = io.ocwatch.app.App.instance.store.session(sessionId)?.directory?.ifEmpty { null }
}

// ------------------------------------------------------------------ models

@Composable
fun ModelsScreen(target: Any?) {
    EditingDraft(target as? Draft)
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val sid = target as? String
    val draft = target as? Draft
    val current = sid?.let { store.engine(it) }?.takeIf { it.model.isNotEmpty() } ?: draft?.model?.let { io.ocwatch.app.data.Engine(it.first, it.second, it.third, "") }
    var filter by rememberSaveable { mutableStateOf("") }
    val search = rememberTextInput(empty = true, live = true) { filter = it }
    // The conversation's own folder (asked of the PC when it is not among the recent ones), else the draft's.
    Loaded("models$sid:${draft?.sessionId}:${draft?.directory}", "Model", load = { store.api.data("/api/model", store.api.loc(pickerDir(store, sid ?: draft?.sessionId, draft))).arr.mapNotNull { it.obj }.filter { it["enabled"].bool } }) { all, _ ->
        fun pick(m: JsonObject, variant: String) {
            val provider = m["providerID"].text
            val id = m["id"].text
            if (draft != null) {
                draft.model = Triple(provider, id, variant)
                nav.back()
            } else if (sid != null) store.act("Change the model") {
                store.api.post("/api/session/$sid/model", jsonOf("model" to mapOf("providerID" to provider, "id" to id, "variant" to variant.ifEmpty { null })))
                store.toast("Now on ${m["name"].text}")
                nav.back()
            }
        }
        val models = all.filter { filter.isEmpty() || it["name"].text.contains(filter, true) || it["id"].text.contains(filter, true) || it["providerID"].text.contains(filter, true) }
        val lately = if (filter.isNotEmpty()) emptyList() else latelyUsed(store, all, listOfNotNull(current?.let { "${it.provider}/${it.model}" }))
        val grouped = listOf("" to lately).filter { it.second.isNotEmpty() } + models.filter { it !in lately }.groupBy { it["providerID"].text }.toList()
        ListScreen { ctx ->
            item { Heading("Model", sub = current?.modelWords, modifier = morph(ctx.spec)) }
            item { Item(if (filter.isEmpty()) "Filter" else "Filter: $filter", icon = Ic.Search, tint = T.c.muted, trailingIcon = if (filter.isEmpty()) null else Ic.Close, modifier = morph(ctx.spec)) { if (filter.isEmpty()) search("Model name", null) else filter = "" } }
            for ((provider, list) in grouped) {
                if (provider.isNotEmpty()) item(key = "p$provider") { Section(provider, morph(ctx.spec)) }
                items(list.size, key = { "m$provider:${list[it]["providerID"].text}/${list[it]["id"].text}" }) { i ->
                    val m = list[i]
                    val selected = current != null && current.model == m["id"].text && current.provider == m["providerID"].text
                    val variants = m["variants"].arr.map { it["id"].text }.filter { it.isNotEmpty() }
                    Item(
                        m["name"].text.ifEmpty { m["id"].text },
                        // The arrow says there are thinking levels to choose from; a count of them only made the line too long.
                        sub = if (provider.isEmpty()) m["providerID"].text else windowSize(m.path("limit", "context").long).let { if (it.isEmpty()) null else "$it context" },
                        selected = selected, trailingIcon = if (variants.isNotEmpty()) Ic.Forward else null, modifier = morph(ctx.spec),
                    ) {
                        if (variants.isEmpty()) pick(m, "") else nav.go("variants", VariantArgs(m["name"].text, variants, if (selected) current?.variant.orEmpty() else "") { v -> nav.back(); pick(m, v) })
                    }
                }
            }
            if (models.isEmpty()) item { Text("No model matches", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(12.dp)) }
        }
    }
}

/**
 * The models to offer first: those [first] ("provider/model"), then what the latest conversations ran on. The one wanted
 * is nearly always among these, and the whole list is long (the user's own model stood 58th in it, 2026-12-21).
 */
internal fun latelyUsed(store: io.ocwatch.app.data.Store, all: List<JsonObject>, first: List<String>): List<JsonObject> =
    (first + store.sessions.map { s -> store.engine(s.id).let { "${it.provider}/${it.model}" } }).distinct()
        .mapNotNull { ref -> all.firstOrNull { "${it["providerID"].text}/${it["id"].text}" == ref } }.take(4)

class VariantArgs(val model: String, val variants: List<String>, val current: String, val onPick: (String) -> Unit)

private fun variantLabel(v: String) = when (v) {
    "minimal" -> "Minimal"; "low" -> "Low"; "medium" -> "Medium"; "high" -> "High"; "xhigh" -> "Extra high"; "max" -> "Max"; "none" -> "Off"; else -> v
}

@Composable
fun VariantsScreen(args: VariantArgs) {
    ListScreen { ctx ->
        item { Heading("Thinking", sub = args.model, modifier = morph(ctx.spec)) }
        item { Item("Default", selected = args.current.isEmpty(), modifier = morph(ctx.spec)) { args.onPick("") } }
        items(args.variants.size) { i ->
            val v = args.variants[i]
            Item(variantLabel(v), icon = Ic.Thought, tint = T.c.purple, selected = v == args.current, modifier = morph(ctx.spec)) { args.onPick(v) }
        }
    }
}

// ------------------------------------------------------------------ agents

@Composable
fun AgentsScreen(target: Any?) {
    EditingDraft(target as? Draft)
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val sid = target as? String
    val draft = target as? Draft
    val current = (sid?.let { store.engine(it).agent } ?: draft?.agent)?.ifEmpty { null }
    Loaded("agents$sid:${draft?.sessionId}:${draft?.directory}", "Agent", load = { store.api.data("/api/agent", store.api.loc(pickerDir(store, sid ?: draft?.sessionId, draft))).arr.mapNotNull { it.obj }.filter { !it["hidden"].bool && it["mode"].text != "subagent" } }) { agents, _ ->
        ListScreen { ctx ->
            item { Heading("Agent", modifier = morph(ctx.spec)) }
            items(agents.size) { i ->
                val a = agents[i]
                Item(a["name"].text.ifEmpty { a["id"].text }, sub = a["description"].text, icon = Ic.Agent, selected = current == a["id"].text, modifier = morph(ctx.spec)) {
                    if (draft != null) { draft.agent = a["id"].text; nav.back() }
                    else if (sid != null) store.act("Change the agent") {
                        store.api.post("/api/session/$sid/agent", jsonOf("agent" to a["id"].text))
                        store.toast("Now on ${a["name"].text}")
                        nav.back()
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- commands

@Composable
fun CommandsScreen(draft: Draft) {
    EditingDraft(draft)
    val store = LocalApp.current.store
    val nav = LocalNav.current
    var filter by rememberSaveable { mutableStateOf("") }
    val search = rememberTextInput(empty = true, live = true) { filter = it }
    // The conversation's own workspace (asked of the PC if need be; an error rather than another project's commands).
    Loaded("commands:${draft.sessionId}:${draft.directory}", "Commands", load = {
        val loc = store.api.loc(pickerDir(store, draft.sessionId, draft))
        val cmds = store.api.data("/api/command", loc).arr.mapNotNull { it.obj }
        val skills = runCatching { store.api.data("/api/skill", loc).arr.mapNotNull { it.obj } }.getOrDefault(emptyList())
        cmds to skills
    }) { (cmds, skills), _ ->
        val c = cmds.filter { filter.isEmpty() || it["name"].text.contains(filter, true) || it["description"].text.contains(filter, true) }
        val s = skills.filter { filter.isEmpty() || it["name"].text.contains(filter, true) || it["description"].text.contains(filter, true) }
        ListScreen { ctx ->
            item { Heading("Commands and skills", modifier = morph(ctx.spec)) }
            item { Item(if (filter.isEmpty()) "Filter" else "Filter: $filter", icon = Ic.Search, tint = T.c.muted, trailingIcon = if (filter.isEmpty()) null else Ic.Close, modifier = morph(ctx.spec)) { if (filter.isEmpty()) search("Command name", null) else filter = "" } }
            if (draft.command != null) item { Item("Drop /${draft.command}", icon = Ic.Close, tint = T.c.red, modifier = morph(ctx.spec)) { draft.command = null; nav.back() } }
            if (c.isNotEmpty()) item { Section("Commands", morph(ctx.spec)) }
            items(c.size, key = { "c" + c[it]["name"].text }) { i ->
                Item("/" + c[i]["name"].text, sub = c[i]["description"].text, icon = Ic.Bolt, tint = T.c.cyan, modifier = morph(ctx.spec)) {
                    draft.command = c[i]["name"].text; draft.shell = false; nav.back()
                }
            }
            if (s.isNotEmpty()) item { Section("Skills", morph(ctx.spec)) }
            items(s.size, key = { "s" + s[it]["id"].text }) { i ->
                val picked = draft.skills.any { it.first == s[i]["id"].text }
                Item(s[i]["name"].text, sub = s[i]["description"].text.take(90), icon = Ic.Book, tint = T.c.cyan, selected = picked, modifier = morph(ctx.spec)) {
                    if (picked) draft.skills.removeAll { it.first == s[i]["id"].text } else draft.skills.add(s[i]["id"].text to s[i]["name"].text)
                    nav.back()
                }
            }
        }
    }
}

// ------------------------------------------------------------------ attach

@Composable
fun AttachScreen(draft: Draft) {
    EditingDraft(draft)
    val store = LocalApp.current.store
    val nav = LocalNav.current
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var agents by remember { mutableStateOf<List<JsonObject>>(emptyList()) }
    var base by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val search = rememberTextInput(empty = true, live = true) { query = it }
    // The conversation's own folder (an existing conversation), else the new conversation's chosen folder.
    var dir by remember(draft) { mutableStateOf(draft.sessionId?.let { sessionDir(it) } ?: draft.directory.ifEmpty { null }) }
    // An existing conversation not among the recent ones: its folder is asked of the PC first, and nothing that
    // depends on the folder (files, subagents) is offered until it is known; a failure says so, with a retry.
    var dirReady by remember(draft) { mutableStateOf(draft.sessionId == null || dir != null) }
    var dirError by remember(draft) { mutableStateOf("") }
    var dirTry by remember(draft) { mutableIntStateOf(0) }
    LaunchedEffect(draft.sessionId, dirTry) {
        val sid = draft.sessionId ?: return@LaunchedEffect
        if (dirReady) return@LaunchedEffect
        dirError = ""
        val found = conversationDir(store, sid)
        if (found != null) { dir = found; dirReady = true } else dirError = "Cannot find this session's folder"
    }
    LaunchedEffect(dir, dirReady) {
        if (!dirReady) return@LaunchedEffect
        agents = runCatching { store.api.data("/api/agent", store.api.loc(dir)).arr.mapNotNull { it.obj }.filter { !it["hidden"].bool && it["mode"].text != "primary" } }.getOrDefault(emptyList())
    }
    LaunchedEffect(query, dir, dirReady) {
        if (query.isBlank() || !dirReady) { results = emptyList(); return@LaunchedEffect }
        searching = true
        try {
            val r = store.api.get("/api/fs/find", store.api.loc(dir) + mapOf("query" to query, "limit" to "30"))
            base = r.path("location", "directory").text
            results = r["data"].arr.mapNotNull { it.obj }
        } catch (e: Exception) {
            store.toast(store.describe(e))
        } finally {
            searching = false
        }
    }
    val ctxA = LocalContext.current
    val attachedCount = draft.quotes.size + draft.files.size + draft.agents.size + draft.skills.size
    ListScreen { ctx ->
        item { Heading("Add", sub = if (attachedCount == 0) null else "$attachedCount added · × removes one", modifier = morph(ctx.spec)) }
        // What is attached comes first, each removable on the spot: replacing one is remove, then pick.
        // Quotes are attachments too, managed here with the rest (there is no separate quote list).
        for ((i, q) in draft.quotes.toList().withIndex()) item(key = "has-q$i-${q.text.hashCode()}") {
            Item(
                q.text.replace(re("\\s+"), " "), sub = q.source.ifEmpty { "Quote" }, icon = Ic.Reply, tint = T.c.accent,
                trailingIcon = Ic.Close, maxTitleLines = 1, modifier = morph(ctx.spec),
            ) { Haptics.tick(ctxA); draft.quotes.remove(q); store.toast("Quote removed") }
        }
        for (f in draft.files.toList()) item(key = "has-f$f") {
            val pdf = f.endsWith(".pdf", true)
            Item(
                displayName(f), sub = if (draft.origins.containsKey(f) || SavedCopies.isCopy(f)) "From the conversation" else shortPath(f.substringBeforeLast('/')),
                icon = when { isImageUri(f) -> Ic.Image; pdf -> Ic.Book; else -> Ic.File }, tint = if (pdf) T.c.red else T.c.blue,
                trailingIcon = Ic.Close, maxTitleLines = 1, modifier = morph(ctx.spec),
            ) {
                Haptics.tick(ctxA); draft.files.remove(f); draft.pruneOrigins(); store.toast("Removed ${displayName(f)}")
            }
        }
        for (a in draft.agents.toList()) item(key = "has-a$a") {
            Item("@$a", sub = "Subagent", icon = Ic.Agent, tint = T.c.purple, trailingIcon = Ic.Close, modifier = morph(ctx.spec)) {
                Haptics.tick(ctxA); draft.agents.remove(a); store.toast("Removed @$a")
            }
        }
        for (sk in draft.skills.toList()) item(key = "has-s${sk.first}") {
            Item(sk.second, sub = "Skill", icon = Ic.Book, tint = T.c.cyan, trailingIcon = Ic.Close, modifier = morph(ctx.spec)) {
                Haptics.tick(ctxA); draft.skills.remove(sk); store.toast("Removed ${sk.second}")
            }
        }
        if (attachedCount > 1) item(key = "clear") {
            Item("Remove them all", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                Haptics.tick(ctxA); draft.quotes.clear(); draft.files.clear(); draft.pruneOrigins(); draft.agents.clear(); draft.skills.clear(); store.toast("All removed")
            }
        }
        if (attachedCount > 0) item { Section("Add more", morph(ctx.spec)) }
        if (!dirReady) {
            item { if (dirError.isEmpty()) Dots(modifier = morph(ctx.spec).padding(8.dp)) else Item(dirError, sub = "Tap to try again", icon = Ic.Refresh, tint = T.c.yellow, modifier = morph(ctx.spec)) { dirTry++ } }
            return@ListScreen
        }
        item { Item(if (query.isEmpty()) "Search files" else "Search: $query", icon = Ic.Search, modifier = morph(ctx.spec)) { search("File name", query.ifEmpty { null }) } }
        if (searching) item { Dots(modifier = morph(ctx.spec).padding(8.dp)) }
        items(results.size, key = { "f" + results[it]["path"].text }) { i ->
            val p = results[i]["path"].text
            val full = if (p.startsWith("/")) p else "$base/$p"
            val path = full.trimEnd('/')
            // Already attached shows as selected; tapping it again takes it off (and stays here).
            Item(p.trimEnd('/').substringAfterLast('/'), sub = p, icon = if (results[i]["type"].text == "directory") Ic.Folder else Ic.File, tint = T.c.blue, selected = draft.hasFile(path), modifier = morph(ctx.spec)) {
                Haptics.tick(ctxA)
                if (draft.hasFile(path)) {
                    // Several versions of this file are attached: they are removed one by one above, not all at once.
                    if (!draft.removeFile(path)) store.toast("Several versions of it are attached; remove them above")
                } else {
                    draft.addFile(path)
                    nav.back()
                }
            }
        }
        if (query.isNotEmpty() && !searching && results.isEmpty()) item { Text("Nothing found", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(8.dp)) }
        if (agents.isNotEmpty()) item { Section("Subagents", morph(ctx.spec)) }
        items(agents.size, key = { "a" + agents[it]["id"].text }) { i ->
            Item("@" + agents[i]["id"].text, sub = agents[i]["description"].text.take(80), icon = Ic.Agent, tint = T.c.purple, selected = agents[i]["id"].text in draft.agents, modifier = morph(ctx.spec)) {
                val id = agents[i]["id"].text
                Haptics.tick(ctxA)
                if (id in draft.agents) draft.agents.remove(id)
                else {
                    draft.agents.add(id)
                    nav.back()
                }
            }
        }
    }
}

// ------------------------------------------------------------- directories

class DirArgs(val title: String, val start: String, val onPick: (String) -> Unit)

@Composable
fun DirectoriesScreen(target: Any?) {
    EditingDraft(target as? Draft)
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val draft = target as? Draft
    val args = target as? DirArgs
    fun choose(path: String) {
        app.ui.directory = path
        app.ui.save()
        if (draft != null) { draft.directory = path; draft.directoryChosen = true; nav.back() } else args?.onPick?.invoke(path)
    }
    val typed = rememberTextInput { choose(it.trim()) }
    Loaded("projects", "Folder", load = { recentProjects(store, 15) }) { shown, _ ->
        ListScreen { ctx ->
            item { Heading(args?.title ?: "Working folder", modifier = morph(ctx.spec)) }
            item { Item("Home", icon = Ic.Folder, modifier = morph(ctx.spec)) { choose("") } }
            item { Item("Browse…", icon = Ic.Search, tint = T.c.muted, modifier = morph(ctx.spec)) { nav.go("browse", BrowseArgs(args?.start ?: "", pickDirectory = true) { choose(it) }) } }
            item { Item("Type a path", icon = Ic.Keyboard, tint = T.c.muted, modifier = morph(ctx.spec)) { typed("Absolute path", null) } }
            item { Section("Recent projects", morph(ctx.spec)) }
            items(shown.size, key = { shown[it]["id"].text }) { i ->
                val c = shown[i]["canonical"].text
                Item(shown[i]["name"].text.ifEmpty { c.substringAfterLast('/') }, sub = shortPath(c).takeIf { it != "~" }, icon = Ic.Folder, tint = T.c.blue, modifier = morph(ctx.spec)) { choose(c) }
            }
        }
    }
}

// ------------------------------------------------------------------ search

@Composable
fun SearchScreen() {
    val store = LocalApp.current.store
    var query by rememberSaveable { mutableStateOf("") }
    var results by remember { mutableStateOf<List<io.ocwatch.app.data.SessionInfo>?>(null) }
    val input = rememberTextInput(empty = true, live = true) { query = it }
    // Straight to writing the first time; back on this page (from a conversation, or after the app was away) it stays as it was.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (!asked) { asked = true; input("Search sessions", null) } }
    LaunchedEffect(query) {
        // Emptied: the screen goes back to asking for a word, with no stale list under it.
        if (query.isBlank()) { results = null; return@LaunchedEffect }
        results = null
        try {
            val r = store.api.get("/api/session", mapOf("limit" to "30", "search" to query))
            results = r["data"].arr.mapNotNull { it.obj }.map { io.ocwatch.app.data.SessionInfo(it) }
        } catch (e: Exception) {
            store.toast(store.describe(e)); results = emptyList()
        }
    }
    ListScreen { ctx ->
        item { Heading("Search sessions", modifier = morph(ctx.spec)) }
        item { Item(if (query.isEmpty()) "Tap to write a word" else query, icon = Ic.Search, modifier = morph(ctx.spec)) { input("Search sessions", query.ifEmpty { null }) } }
        val r = results
        if (query.isNotEmpty() && r == null) item { Dots(modifier = morph(ctx.spec).padding(8.dp)) }
        if (r != null) {
            if (r.isEmpty()) item { Text("Nothing found", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(8.dp)) }
            items(r.size, key = { r[it].id }) { i -> SessionRow(r[i], morph(ctx.spec)) }
        }
    }
}

@Suppress("unused")
private fun JsonElement?.s(): String = this.text
