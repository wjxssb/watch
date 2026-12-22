package io.ocwatch.app.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Draft state shared between the composer and the pickers it opens. */
class Draft {
    /** The conversation this draft belongs to (null: a new one); pickers work in its folder. */
    var sessionId: String? = null
    var text by mutableStateOf("")
    var command by mutableStateOf<String?>(null) // server slash command
    var shell by mutableStateOf(false) // "!" mode
    var delivery by mutableStateOf("steer") // while the session is running
    val files = mutableStateListOf<String>() // absolute paths
    val agents = mutableStateListOf<String>()
    val skills = mutableStateListOf<Pair<String, String>>() // id, name
    val quotes = mutableStateListOf<Quote>() // text picked out to ask about
    /** Adds [q] unless the same words are already quoted (whitespace aside): quoting twice records it once. */
    fun addQuote(q: Quote): Boolean {
        val k = quoteKey(q.text)
        if (k.isEmpty() || quotes.any { quoteKey(it.text) == k }) return false
        quotes.add(q); return true
    }
    /**
     * Where a file came from, when it is a copy the watch had saved on the PC from a message: copy -> the original
     * path the message named. A copy and its original are one file here (quoting a document and its link adds it once).
     */
    val origins = HashMap<String, String>()
    /**
     * The original a copy in this draft stands for: the one recorded when it was quoted (the attachment it came
     * from), else the registry's, only when that is unambiguous. A copy shared by several originals is never
     * equated with all of them, so distinct originals stay distinct (also when drafts are merged).
     */
    /**
     * The original [p] stands for. For a file being added, its proposed origin decides (not a record left by an
     * earlier attachment of the same copy); records exist only for attached files.
     */
    private fun originsOf(p: String, proposed: Pair<String, String>? = null): Set<String> =
        setOfNotNull(proposed?.takeIf { it.first == p }?.second ?: origins[p]?.takeIf { attached(p) } ?: SavedCopies.originOf(p))

    private fun attached(p: String) = files.any { normPath(it) == p }

    /** Origin records follow their attachments: none is kept for a file no longer attached. */
    fun pruneOrigins() { val now = files.map { normPath(it) }.toSet(); origins.keys.retainAll(now) }

    /** Whether [x] and [y] are one file here: the same path, or a copy and the original it stands for. */
    fun sameFile(x: String, y: String, proposed: Pair<String, String>? = null): Boolean {
        val a = normPath(x); val b = normPath(y)
        if (a == b) return true
        // Copy <-> original only: two different copies (two versions of one file) stay two files, and two
        // different originals stay two files, even when one copy stands for both.
        return b in originsOf(a, proposed) || a in originsOf(b, proposed)
    }
    fun hasFile(path: String): Boolean = files.any { sameFile(it, path) }

    /**
     * Removes the attachment [path] means: that exact file, else the one copy of it. When several distinct copies
     * stand for it (versions of one original), nothing is removed (returns false): which one is the wearer's call.
     */
    fun removeFile(path: String): Boolean {
        val p = normPath(path)
        if (files.removeAll { normPath(it) == p }) { pruneOrigins(); return true }
        val matches = files.filter { sameFile(it, p) }
        if (matches.size != 1) return false
        files.remove(matches.single()); pruneOrigins(); return true
    }

    /**
     * Adds a file unless it (or a copy of it) is already attached. [origin] is the original a copy was saved from;
     * when not given, a copy the watch saved itself is recognised (see [SavedCopies]). Paths are kept normalised.
     * The origin is recorded only when the file is actually added (a rejected repeat changes nothing).
     */
    fun addFile(path: String, origin: String? = null): Boolean {
        val p = normPath(path)
        val o = (origin ?: SavedCopies.originOf(p))?.let { normPath(it) }?.takeIf { it != p }
        pruneOrigins()
        val proposed = o?.let { p to it }
        if (files.any { sameFile(it, p, proposed) }) return false
        if (o != null) origins[p] = o
        files.add(p); return true
    }

    /** Adds [path] as it is, even beside an equivalent one (used when reconciling two drafts as a whole). */
    fun addFileAsIs(path: String, origin: String?) {
        val p = normPath(path)
        if (files.any { normPath(it) == p }) return
        origin?.let { normPath(it) }?.takeIf { it != p }?.let { origins.putIfAbsent(p, it) }
        files.add(p)
    }
    /** Screens editing this draft right now (pickers): a merge waits until they are closed. */
    var editors by mutableStateOf(0)
    var directory by mutableStateOf("")
    /** The folder was set on purpose (picked, or the place "开新会话" came from): it is never replaced. */
    var directoryChosen = false
    /** The folder was filled in from where the wearer was; once the draft holds something, it stays. */
    var directoryInit = false
    var model by mutableStateOf<Triple<String, String, String>?>(null) // provider, id, variant
    var agent by mutableStateOf<String?>(null)
}

class ComposeArgs(val sessionId: String?, val initial: String = "", val shell: Boolean = false, startedAt: Long? = null) {
    val draft = Draft().also { it.text = initial; it.shell = shell; it.sessionId = sessionId }
    /**
     * When it was started, in order: a failed send is reconciled into the newest draft, whatever finished first.
     * A draft moved to the conversation its first send created keeps the order it was started in.
     */
    val created = startedAt ?: order.incrementAndGet()

    /** What this message's mode cannot carry: a shell command takes only its text, a slash command no skills. */
    fun blocked(): String? = when {
        AskState.savingInto(this) -> "The quoted file is still being saved"
        draft.shell && (draft.quotes.isNotEmpty() || draft.files.isNotEmpty() || draft.agents.isNotEmpty() || draft.skills.isNotEmpty()) -> "Command mode carries no quote and no files"
        draft.command != null && draft.skills.isNotEmpty() -> "A command carries no skill"
        else -> null
    }

    companion object { private val order = java.util.concurrent.atomic.AtomicLong() }
    var prompted = false
    /** Set once it went out: a later "问问" then starts a new message instead of adding to this one. */
    var sent by mutableStateOf(false)
    /** Going out right now: frozen, no longer offered to new quotes. */
    var sending by mutableStateOf(false)
    /** Its composer is on screen (navigation after sending happens only then). */
    var onScreen by mutableStateOf(false)
    /** Merged into another draft (after a failed send): its composer switches to that one. */
    var mergedInto by mutableStateOf<ComposeArgs?>(null)

    /**
     * A new conversation's folder follows where the wearer is until the draft holds something (or it was picked on
     * purpose), then stays: called when the composer opens and whenever something is gathered into it.
     */
    fun followFolder(here: String) {
        if (sessionId != null || draft.directoryChosen) return
        if (isEmpty() || !draft.directoryInit) { draft.directory = here; draft.directoryInit = true }
    }

    /** The draft this one's content lives in now (itself, or where a failed-send merge moved it). */
    fun current(): ComposeArgs { var t = this; while (true) t = t.mergedInto ?: return t }

    /** Nothing in it, and nothing on its way into it (a quoted file still being saved counts as content). */
    fun isEmpty() = !AskState.savingInto(this) && draft.text.isBlank() && draft.files.isEmpty() && draft.quotes.isEmpty() && draft.agents.isEmpty() && draft.skills.isEmpty() && draft.command == null
}

/**
 * One unsent message per conversation (key: its id, or "" for a new one), shared by every way of writing to
 * it (Reply, 插话, ✎ marks, "问问" quotes), so nothing typed or gathered is lost when going elsewhere and back.
 */
object Drafts {
    private val map = LinkedHashMap<String, ComposeArgs>()

    @Synchronized
    fun forSession(sid: String?): ComposeArgs {
        val key = sid ?: ""
        map.remove(key)?.takeIf { !it.sent && !it.sending }?.let { map[key] = it; return it }
        val a = ComposeArgs(sid)
        map[key] = a
        trim(keep = a)
        return a
    }

    /** Bounded to 12: empty drafts go first, then the oldest; the one just used or recovered stays. */
    /** Re-applies the bound once a held draft's save has landed; [keep] (the draft it landed in) stays. */
    @Synchronized
    fun rebound(keep: ComposeArgs) = trim(keep)

    private fun trim(keep: ComposeArgs?) {
        while (map.size > 12) {
            // A draft a quoted file is still being saved into is never dropped (the file would land in a draft
            // nobody can reach); it is evictable again once the save has landed.
            // Nor is either side of a merge still waiting for an editor to close (its content has nowhere else to go).
            // (Followed through later merges: the live destination is what holds the content now.)
            fun evictable(a: ComposeArgs) = a !== keep && !AskState.savingInto(a) && pending.none { (from, into) -> from.current() === a || into.current() === a || from === a || into === a }
            val victim = map.entries.firstOrNull { it.value.isEmpty() && evictable(it.value) } ?: map.entries.firstOrNull { evictable(it.value) } ?: break
            map.remove(victim.key)
        }
    }

    /** Merges waiting for an editor (a picker) of the older draft to close. */
    private val pending = ArrayList<Pair<ComposeArgs, ComposeArgs>>()

    /** Whether [a] is the unsent message its conversation has now (not one sent, going out or folded into another). */
    @Synchronized
    fun holds(a: ComposeArgs): Boolean = map[a.sessionId ?: ""] === a && !a.sent && !a.sending

    /** The conversation whose unsent message [d] is ("" for a new one), or null when it is no longer one. */
    @Synchronized
    fun ownerOf(d: Draft): String? = map.entries.firstOrNull { it.value.draft === d }?.key

    /** The unsent message a conversation has, if it has one ([forSession] starts one). */
    @Synchronized
    fun known(sid: String?): ComposeArgs? = map[sid ?: ""]?.takeIf { !it.sent && !it.sending }

    /** Every unsent message, oldest first ([take] reads it back). An empty one counts: its page may be open. */
    @Synchronized
    fun toJson(): JsonArray = JsonArray(map.values.filter { !it.sent }.map { draftJson(it) })

    /** What an earlier run of the app left ([toJson]); a conversation that has a message here already keeps it. */
    @Synchronized
    fun take(j: JsonElement?) {
        for (o in j.arr.mapNotNull { it.obj }) draftOf(o).let { map.putIfAbsent(it.sessionId ?: "", it) }
    }

    @Synchronized
    fun clear() { map.clear(); pending.clear() }

    /** Taken out while it is being sent: what is gathered next starts a new message. */
    @Synchronized
    fun detach(a: ComposeArgs) { map.entries.removeAll { it.value === a } }

    /**
     * A send that failed: its content comes back as the conversation's draft. If a newer draft was started
     * meanwhile, the failed content is moved into that one (ahead of it, every quote kept): the newer draft may have
     * an editor open (a picker), while the failed one's controls were locked during the send. The failed composer
     * switches to the newer draft, which shows the whole result, mode included, before anything is sent again.
     */
    @Synchronized
    fun restore(failed: ComposeArgs) {
        val key = failed.sessionId ?: ""
        val current = map[key]
        if (current == null || current === failed) { map[key] = failed; trim(keep = failed); return }
        // Into whichever was started later (sends can fail out of order); the earlier one is folded in ahead of it.
        val newer = if (current.created > failed.created) current else failed
        val a = if (newer === current) failed else current
        map[key] = newer
        trim(keep = newer)
        // An editor still open on the older draft would write into a draft about to be folded away: wait for it.
        if (a.draft.editors > 0) { pending.add(a to newer); return }
        merge(a, newer)
    }

    /** A draft with older content still waiting to be folded into it (an editor of that one is open). */
    @Synchronized
    fun pendingInto(a: ComposeArgs): Boolean = pending.any { (_, into) ->
        var t = into
        while (true) { if (t === a) return@any true; t = t.mergedInto ?: break }
        false
    }

    /** An editor closed: merges that were waiting for it happen now ([all]: every one, the app is about to end). */
    @Synchronized
    fun settle(all: Boolean = false) {
        val ready = pending.filter { all || it.first.draft.editors <= 0 }
        pending.removeAll(ready)
        ready.forEach { (a, newer) -> merge(a, newer) }
    }

    /**
     * Where content folded into [into] belongs now: [into] itself if it is still the conversation's open draft,
     * else the draft it was folded into since (following the chain), else whatever draft the conversation has now.
     * Null when none can take it (the destination went out meanwhile and nothing replaced it).
     */
    private fun live(into: ComposeArgs, key: String): ComposeArgs? {
        var t = into
        while (true) t = t.mergedInto ?: break
        if (!t.sent && !t.sending && map[key] === t) return t
        return map[key]?.takeIf { !it.sent && !it.sending }
    }

    private fun merge(a: ComposeArgs, into: ComposeArgs) {
        val key = a.sessionId ?: ""
        val newer = live(into, key) ?: run {
            // The destination was sent (or is going out) before this merge could happen: the older draft comes back
            // as the conversation's draft by itself rather than vanishing with it.
            map[key] = a; trim(keep = a)
            if (AskState.target === into) AskState.target = a
            return
        }
        if (newer === a) return
        // The destination waits for anything still to be folded into it before it can go out (see [pendingInto]).
        val o = a.draft; val n = newer.draft
        n.text = listOf(o.text.trim(), n.text.trim()).filter { it.isNotEmpty() }.joinToString("\n")
        n.quotes.addAll(0, o.quotes.filter { q -> n.quotes.none { quoteKey(it.text) == quoteKey(q.text) } })
        // Attachments are reconciled as a whole: a file is dropped only when it is the same path, or when it and one
        // attachment of the newer draft are each other's only match (one copy and its original). Distinct versions or
        // originals that happen to match one attachment are all kept.
        o.pruneOrigins(); n.pruneOrigins()
        for (f in o.files.toList()) {
            if (n.files.any { normPath(it) == normPath(f) }) continue
            val there = n.files.filter { n.sameFile(it, f) || o.sameFile(it, f) }
            val onlyMatch = there.size == 1 && o.files.count { o.sameFile(it, there[0]) || n.sameFile(it, there[0]) } == 1
            if (!onlyMatch) n.addFileAsIs(f, o.origins[normPath(f)])
        }
        o.agents.forEach { g -> if (g !in n.agents) n.agents.add(g) }
        o.skills.forEach { k -> if (k !in n.skills) n.skills.add(k) }
        if (n.agent == null) n.agent = o.agent
        if (n.model == null) n.model = o.model
        a.mergedInto = newer
        if (AskState.target === a) AskState.target = newer
    }
}

internal fun draftJson(a: ComposeArgs): JsonObject = a.draft.let { d ->
    jsonOf(
        "session" to a.sessionId, "prompted" to a.prompted, "text" to d.text, "command" to d.command, "shell" to d.shell, "delivery" to d.delivery,
        "files" to d.files.toList(), "origins" to d.origins.toMap(), "agents" to d.agents.toList(), "skills" to d.skills.map { listOf(it.first, it.second) },
        "quotes" to d.quotes.map { listOf(it.text, it.source, it.origin) },
        "directory" to d.directory, "chosen" to d.directoryChosen, "filled" to d.directoryInit,
        "model" to d.model?.let { listOf(it.first, it.second, it.third) }, "agent" to d.agent,
    )
}

internal fun draftOf(o: JsonObject): ComposeArgs = ComposeArgs(o["session"].text.ifEmpty { null }).apply {
    prompted = o["prompted"].bool
    val d = draft
    fun words(e: JsonElement?) = e.arr.map { it.text }
    d.text = o["text"].text
    d.command = o["command"].text.ifEmpty { null }
    d.shell = o["shell"].bool
    d.delivery = o["delivery"].text.ifEmpty { "steer" }
    d.files.addAll(words(o["files"]))
    o["origins"].obj?.forEach { (k, v) -> d.origins[k] = v.text }
    d.agents.addAll(words(o["agents"]))
    d.skills.addAll(o["skills"].arr.map { words(it) }.filter { it.size == 2 }.map { it[0] to it[1] })
    d.quotes.addAll(o["quotes"].arr.map { words(it) }.filter { it.size == 3 }.map { Quote(it[0], it[1], it[2]) })
    d.directory = o["directory"].text
    d.directoryChosen = o["chosen"].bool
    d.directoryInit = o["filled"].bool
    d.model = words(o["model"]).takeIf { it.size == 3 }?.let { Triple(it[0], it[1], it[2]) }
    d.agent = o["agent"].text.ifEmpty { null }
}

/** An absolute PC path with "//", "." and ".." resolved, so one file has one spelling. Others are left as they are. */
fun normPath(p: String): String {
    if (!p.startsWith("/")) return p
    val out = ArrayList<String>()
    for (s in p.split('/')) when (s) {
        "", "." -> {}
        ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
        else -> out.add(s)
    }
    return "/" + out.joinToString("/")
}

/**
 * Files the watch had the PC save out of a message (their bytes lived only in the conversation): copy -> the
 * original path the message named, when it named one. Lets every way of attaching treat a copy and its original
 * as one file, and keeps a copy's folder (a cache) from becoming a conversation's workspace. Bounded.
 */
object SavedCopies {
    // One saved file can stand for several originals (equal bytes and names saved once): all are kept.
    private val map = object : LinkedHashMap<String, MutableSet<String>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MutableSet<String>>?) = size > 64
    }
    @Synchronized fun put(copy: String, origin: String?) {
        val set = map.getOrPut(normPath(copy)) { LinkedHashSet() }
        if (origin != null) set.add(normPath(origin))
    }
    @Synchronized fun isCopy(p: String) = map.containsKey(normPath(p))
    /** Every original this copy stands for. */
    @Synchronized fun originsOf(p: String): Set<String> = map[normPath(p)]?.toSet() ?: emptySet()
    /** The original, only when it is unambiguous. */
    @Synchronized fun originOf(p: String): String? = originsOf(p).singleOrNull()
    @Synchronized internal fun toJson(): JsonObject = JsonObject(map.mapValues { io.ocwatch.app.net.toJson(it.value.toList()) })
    @Synchronized internal fun take(j: JsonElement?) { j.obj?.forEach { (copy, from) -> map.getOrPut(copy) { LinkedHashSet() }.addAll(from.arr.map { it.text }) } }
}

/** A collision-resistant key for long text (cache keys, versions): SHA-256, hex. */
fun sha256Hex(s: String): String = java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/** The folder holding an absolute path ("/" for a file at the root); empty for a bare name. */
fun parentOf(p: String): String = when (val i = p.lastIndexOf('/')) { -1 -> ""; 0 -> "/"; else -> p.substring(0, i) }

/** Percent-decoding as in a URI path (not a form): "%XX" bytes as UTF-8, '+' left alone; a stray '%' is kept. */
fun pctDecode(s: String): String {
    if ('%' !in s) return s
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val hex = if (c == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
        if (hex != null) { out.write(hex); i += 3; continue }
        // Unescaped text is copied whole, by code point (a surrogate pair stays one character).
        val cp = s.codePointAt(i)
        out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
        i += Character.charCount(cp)
    }
    return out.toString("UTF-8")
}

/** A PC path as a file URL, each part encoded (spaces, '#', '?' and non-ASCII names stay intact). */
fun fileUri(path: String): String = "file://" + path.split('/').joinToString("/") { android.net.Uri.encode(it) }

/** What is said most often to a conversation at work, in the language it is held in: it goes out in the wearer's name. */
internal fun quickReplies(said: String): List<String> =
    if (said.any { it in '\u4e00'..'\u9fff' }) listOf("继续", "好的，按你的方案做", "先停一下，说明你现在在做什么", "总结当前进度")
    else listOf("Carry on", "Go ahead with your plan", "Stop a moment and say what you are doing", "Sum up where you are")

@Composable
fun ComposeScreen(args: ComposeArgs) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val d = args.draft
    val sid = args.sessionId
    val busy = sid != null && store.busy.containsKey(sid)
    // The draft's own flag, not the screen's: a composer recreated mid-send is still locked.
    val sending = args.sending
    // The sheet is opened on the whole draft and gives the whole of it back: what comes back IS the message, not
    // something to add to it — adding it turned "hello" into "hello hello world" (Codex on #1).
    val input = rememberTextInput(empty = true, live = true) { text -> d.text = text }

    LaunchedEffect(Unit) {
        // A new conversation's folder follows where the wearer is, until the draft holds something (or the folder
        // was picked on purpose): a draft in progress never moves to another project behind the wearer's back.
        args.followFolder(app.ui.directory)
        // The keyboard opens only when the text box is tapped: opening a conversation or a new message shows the
        // message first (what is gathered, the options), with the whole dial in view.
    }

    fun send(text: String) {
        if (args.sending) return
        val typed = text.trim()
        // Quotes travel as quoted lines ahead of the wearer's words; on screen they stay small cards.
        val quoted = if (d.shell) "" else quotesToText(d.quotes)
        val body = if (quoted.isEmpty()) typed else if (typed.isEmpty()) quoted else "$quoted\n\n$typed"
        if (body.isEmpty() && d.command == null && d.skills.isEmpty() && d.files.isEmpty()) return
        if (args.blocked() != null) return // never send while something shown would be left out
        // An earlier failed message is still to be folded in (its picker is open): it goes out together, not after.
        if (Drafts.pendingInto(args)) { store.toast("The last one is still being written; finish it first"); return }
        args.sending = true
        Drafts.detach(args) // frozen: quotes gathered from now on start a new message
        // Everything sent is read now, once: the request does not depend on what happens on screen meanwhile.
        val shell = d.shell
        val command = d.command
        val skillIds = d.skills.map { it.first }
        val agentNames = d.agents.toList()
        val directory = d.directory
        val agentPick = d.agent
        val modelPick = d.model
        val files: List<JsonObject> = d.files.map { jsonOf("uri" to fileUri(it), "name" to displayName(it)) }
        val delivery = if (busy) d.delivery else null
        store.act("Send") {
            var ok = false
            var createdId: String? = null
            var agentDone = agentPick == null
            var modelDone = modelPick == null
            try {
                val id = sid ?: store.createSession(directory.ifEmpty { null }).also { createdId = it } // exists now, whatever fails next
                // The conversation's setup comes first. A draft whose first send created the conversation but failed
                // here still carries the unfinished steps, so trying again finishes them before the message.
                agentPick?.let { store.api.post("/api/session/$id/agent", jsonOf("agent" to it)); agentDone = true }
                modelPick?.let { (p, m, v) -> store.api.post("/api/session/$id/model", jsonOf("model" to mapOf("providerID" to p, "id" to m, "variant" to v.ifEmpty { null }))); modelDone = true }
                when {
                    shell -> store.api.post("/api/session/$id/shell", jsonOf("command" to body))
                    command != null -> store.api.post(
                        "/api/session/$id/command",
                        jsonOf("name" to command, "text" to body, "files" to files.ifEmpty { null }, "agents" to agentNames.map { mapOf("name" to it) }.ifEmpty { null }, "delivery" to delivery),
                    )
                    else -> {
                        for (skillId in skillIds) store.api.post("/api/experimental/session/$id/skill", jsonOf("id" to skillId))
                        // A picture (or file) alone is a message too: sent with empty text.
                        if (body.isNotEmpty() || files.isNotEmpty()) store.prompt(id, body, delivery, files, agentNames)
                    }
                }
                args.sent = true
                ok = true
                // What is on disk from the last time the app was left may still have it as unsent.
                app.kept.write(whole = false)
                Haptics.click(ctx)
                // Having just sent something, the wearer wants to see it and the reply: return to the end.
                SessionViews.put(ctx, id, SessionViews.get(ctx, id).copy(follow = true))
                // Only from this composer: if the wearer went elsewhere meanwhile, leave them there.
                if (args.onScreen) {
                    nav.back()
                    if (sid == null) nav.go("session", id)
                    // Sent and left at once: the pages were already put away as they stood then, so opened again the
                    // app goes to the conversation this started.
                    if (!app.visible) app.kept.open = id
                }
            } finally {
                args.sending = false
                if (!ok) {
                    val made = createdId
                    if (sid == null && made != null) {
                        // The new conversation was created before the failure: the draft belongs to it now, so
                        // trying again continues there instead of starting yet another conversation.
                        val moved = ComposeArgs(made, startedAt = args.created)
                        val o = args.draft; val n = moved.draft
                        n.text = o.text; n.quotes.addAll(o.quotes); n.files.addAll(o.files); n.origins.putAll(o.origins); n.agents.addAll(o.agents); n.skills.addAll(o.skills)
                        n.command = o.command; n.shell = o.shell; n.delivery = o.delivery
                        // Setup that did not happen yet travels with it (and is shown), so the retry completes it.
                        if (!agentDone) n.agent = agentPick
                        if (!modelDone) n.model = modelPick
                        args.mergedInto = moved
                        if (AskState.target === args) AskState.target = moved
                        Drafts.restore(moved)
                        // Failed after the app was left: opened again it is at the conversation that has the words now.
                        if (args.onScreen && !app.visible) app.kept.open = made
                        store.scope.launch { runCatching { store.refreshSessions() } }
                    } else Drafts.restore(args)
                }
            }
        }
    }

    val canSend = !sending && args.blocked() == null &&
        (d.text.isNotBlank() || d.command != null || d.skills.isNotEmpty() || (!d.shell && (d.files.isNotEmpty() || d.quotes.isNotEmpty())))
    // The conversation being written to is the current one from now on: quotes, pictures and marks gathered after
    // this (in the workbench, a document, a page) go to it; for a new conversation, to its draft.
    LaunchedEffect(args) { store.lastSessionId = args.sessionId }
    androidx.compose.runtime.DisposableEffect(args) {
        args.onScreen = true
        onDispose { args.onScreen = false }
    }
    args.mergedInto?.let { target -> LaunchedEffect(target) { nav.back(); nav.go("compose", target) } }
    // One fixed screen: the draft, three actions and Send are all reachable without scrolling.
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Column(
            Modifier.fillMaxSize().padding(top = 26.dp, bottom = 44.dp, start = 20.dp, end = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            // The draft itself is the input control: tapping it opens voice/keyboard, so there is no separate button for that.
            Box(
                Modifier.fillMaxWidth().height(68.dp).clip(RoundedCornerShape(20.dp)).background(T.c.surfaceHi)
                    // Empty, it says where to tap: a faint accent outline around the text box.
                    .then(if (d.text.isEmpty() && !sending) Modifier.border(1.dp, T.c.accent.copy(alpha = 0.35f), RoundedCornerShape(20.dp)) else Modifier)
                    // What is already written goes with it: the sheet opens on that text with the cursor at its
                    // end, so it can be added to, or the cursor moved to put something in or take something out.
                    // (2026-12-04, the user: tapping the box started again from nothing.)
                    // Nothing goes with it: writing here is the keyboard and your own words above it, and not one
                    // word more to read (2026-12-04, the writer: delete the whole window in between, no burden of
                    // words). Which box this is, the box itself already says, right here.
                    .clickable(enabled = !sending) { input("", d.text.ifEmpty { null }) },
            ) {
                Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 30.dp, top = 7.dp, bottom = 7.dp).verticalScroll(rememberScrollState(), reverseScrolling = true)) {
                    // Everything gathered sits in one row (quote, pictures, files), scrolling sideways if it must:
                    // compact, and the words below stay in view.
                    val pictures = d.files.filter { isImageUri(it) }
                    val others = d.files.filter { !isImageUri(it) }
                    if (d.quotes.isNotEmpty() || d.files.isNotEmpty()) Row(
                        Modifier.padding(bottom = 4.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Fixed while it is being sent (removing or opening them then would change what failed or went out).
                        QuotesChip(
                            // With pictures and files beside it the quote gives up room rather than pushing them
                            // off the edge, where only a sliver of a picture showed (looked at 2026-12-03).
                            d.quotes, Modifier.widthIn(max = if (d.files.isEmpty()) 110.dp else 68.dp),
                            onOpen = if (!sending) ({ nav.go("attach", d) }) else null,
                            onRemove = if (sending) null else ({ d.quotes.clear() }),
                        )
                        for (pic in pictures.take(4)) RemoteImage(pic, Modifier.size(width = 36.dp, height = 26.dp).clip(RoundedCornerShape(6.dp)), size = 140, scale = androidx.compose.ui.layout.ContentScale.Crop)
                        for (f in others.take(3)) Row(
                            Modifier.height(26.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF2A2A31)).padding(horizontal = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(if (f.endsWith(".pdf", true)) Ic.Book else Ic.File, null, Modifier.size(11.dp), tint = if (f.endsWith(".pdf", true)) T.c.red else T.c.blue)
                            Spacer(Modifier.width(4.dp))
                            Text(displayName(f), style = T.t.tiny, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 80.dp))
                        }
                    }
                    val tags = listOfNotNull(d.command?.let { "/$it" }) + d.agents.map { "@$it" } + d.skills.map { it.second }
                    if (tags.isNotEmpty()) Text(tags.joinToString("  "), style = T.t.tiny, color = T.c.cyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (d.text.isEmpty()) Text(if (d.shell) "Tap to write a command" else "Tap to write", style = T.t.body, color = T.c.muted)
                    else Text((if (d.shell) "$ " else "") + d.text, style = if (d.shell) T.t.mono else T.t.body, color = T.c.text)
                }
                Icon(if (d.shell) Ic.Prompt else Ic.Keyboard, null, Modifier.align(Alignment.TopEnd).padding(top = 9.dp, end = 9.dp).size(16.dp), tint = T.c.accent)
            }
            Spacer(Modifier.height(7.dp))
            // Labelled chips rather than discs with captions: the same meaning in half the height, so nothing
            // slides under the Send button at the bottom of the dial.
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                val attached = d.quotes.size + d.files.size + d.agents.size + d.skills.size
                // Inert while the message is going out: what is on screen is what was sent.
                Chip(Ic.Pin, if (attached > 0) "Add $attached" else "Add", active = attached > 0) { if (!sending) nav.go("attach", d) }
                Chip(Ic.Sliders, "Options", active = d.shell || d.command != null || (busy && d.delivery == "queue")) { if (!sending) nav.go("composeMore", ComposeMore(args) { send(it) }) }
            }
            val hint = when {
                args.blocked() != null -> args.blocked()!!
                d.shell -> "Shell mode"
                busy -> if (d.delivery == "queue") "Queued: taken after this turn" else "Put into this turn now"
                // The folder on its own as "~" reads as a stray mark under the keys; it is said in words instead.
                sid == null -> listOfNotNull(shortPath(d.directory).let { if (it.isEmpty() || it == "~") "Home" else it }, d.model?.second, d.agent).joinToString(" · ")
                d.model != null || d.agent != null -> "Set " + listOfNotNull(d.model?.second, d.agent).joinToString(" · ")
                else -> ""
            }
            if (hint.isNotEmpty()) Text(hint, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 1.dp))
        }
        // Always there on this screen; grey (and inert) until there is something to send.
        FloatingAction(
            if (sending) "Sending" else if (d.shell) "Run" else if (busy && d.delivery == "queue") "Queue" else "Send",
            if (d.shell) Ic.Prompt else Ic.Send, enabled = canSend,
        ) { send(d.text) }
    }
}

class ComposeMore(val args: ComposeArgs, val send: (String) -> Unit)

/** Marks a screen as editing [d] while it is shown (see [Drafts.settle]). */
@Composable
fun EditingDraft(d: Draft?) {
    androidx.compose.runtime.DisposableEffect(d) {
        d?.let { it.editors++ }
        onDispose { d?.let { it.editors-- }; Drafts.settle() }
    }
}

/** Everything about a message that is not the text itself. */
@Composable
fun ComposeMoreScreen(more: ComposeMore) {
    EditingDraft(more.args.draft)
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val d = more.args.draft
    val sid = more.args.sessionId
    val busy = sid != null && store.busy.containsKey(sid)
    ListScreen { ctx2 ->
        item { Heading("Options", modifier = morph(ctx2.spec)) }
        if (busy) {
            item { Section("The session is running", morph(ctx2.spec)) }
            item { Item("Put in now", sub = "After this step", icon = Ic.Bolt, selected = d.delivery == "steer", modifier = morph(ctx2.spec)) { d.delivery = "steer"; nav.back() } }
            item { Item("Queue", sub = "After this turn", icon = Ic.Stack, selected = d.delivery == "queue", modifier = morph(ctx2.spec)) { d.delivery = "queue"; nav.back() } }
        }
        item { Item("Commands, skills", sub = d.command?.let { "/$it" }, icon = Ic.Bolt, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("commands", d) } }
        item { Toggle("Shell mode", d.shell, morph(ctx2.spec), icon = Ic.Terminal, sub = "Without the model") { d.shell = it; if (it) d.command = null } }
        if (sid == null) {
            item { Section("New session", morph(ctx2.spec)) }
            item { Item("Folder", sub = d.directory.ifEmpty { "Default (home)" }, icon = Ic.Folder, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("directories", d) } }
            item { Item("Model", sub = d.model?.let { it.second + if (it.third.isEmpty()) "" else " · ${it.third}" } ?: "Default", icon = Ic.Model, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("models", d) } }
            item { Item("Agent", sub = d.agent ?: "Default", icon = Ic.Agent, trailingIcon = Ic.Forward, modifier = morph(ctx2.spec)) { nav.go("agents", d) } }
        }
        // Answers, so only where there is something to answer.
        if (sid != null && !d.shell && d.command == null) {
            val said = store.transcript(sid).items.lastOrNull { it.type == "user" }?.json?.get("text").text.ifEmpty { store.session(sid)?.title.orEmpty() }
            val quick = quickReplies(said)
            item { Section("Quick replies", morph(ctx2.spec)) }
            // Added to what is already written (nothing typed is thrown away), then sent.
            items(quick.size) { i ->
                Item(quick[i], modifier = morph(ctx2.spec), maxTitleLines = 2) {
                    d.text = listOf(d.text.trim(), quick[i]).filter { it.isNotEmpty() }.joinToString("\n")
                    nav.back(); more.send(d.text)
                }
            }
        }
        if (d.text.isNotEmpty()) item { Item("Clear the text", icon = Ic.Close, tint = T.c.muted, modifier = morph(ctx2.spec)) { d.text = ""; nav.back() } }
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
