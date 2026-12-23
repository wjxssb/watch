package io.ocwatch.app.data

import kotlinx.coroutines.flow.buffer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ocwatch.app.net.Api
import io.ocwatch.app.net.ApiException
import io.ocwatch.app.net.Link
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import io.ocwatch.app.ui.actionName
import io.ocwatch.app.ui.withoutIds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What is kept of the newest conversations between runs: what a row of the first page shows. */
private const val RECENT_KEPT = 12
/** How long streamed words wait for the ones after them. */
private const val STREAM_MS = 90L
/** How much sooner or later than that they may be shown, to come with a frame that is drawn anyway. */
private const val FRAME_SLACK_MS = 25L
/** How many pages of new messages are read to join them to those held. */
private const val TAIL_PAGES = 5
/** How far the watch's clock and the PC's may be apart. */
private const val CLOCKS_APART_MS = 5_000L
/** Stands where words were said that this watch has not (it was away, and the paragraph is still being written). */
private const val GAP = "…"
private val RECENT_KEYS = setOf("id", "title", "agent", "model", "location", "parentID", "time", "outcome", "metadata")

// ------------------------------------------------------------------ models

class SessionInfo(json: JsonObject) {
    var json by mutableStateOf(json)
    val id: String get() = json["id"].text
    val title: String get() = json["title"].text
    val agent: String get() = json["agent"].text
    val modelId: String get() = json.path("model", "id").text
    val providerId: String get() = json.path("model", "providerID").text
    val variant: String get() = json.path("model", "variant").text
    val directory: String get() = json.path("location", "directory").text
    val parentId: String get() = json["parentID"].text
    val updated: Long get() = maxOf(json.path("time", "updated").long, json.path("time", "idle").long, json.path("time", "created").long)
    val outcome: String get() = json["outcome"].text
    val cost: Double get() = json["cost"].double

    /** What started it: "tui", "run" (a script's `opencode run`), "watch", … */
    val client: String get() = json.path("metadata", "opencode.interactive", "client").text
    val created: Long get() = json.path("time", "created").long

    /**
     * The session this one works for, when it is a helper and not a conversation of its own: its parent (a subagent,
     * a reviewer it sent out), or the session an inline reviewer worker names in its title ("[Worker ses_…]", made
     * without a parent). "" for a conversation.
     */
    val ownerId: String get() = parentId.ifEmpty {
        // A fork is a conversation of its own, whatever title it carries over ("… [Worker ses_…] (fork #1)").
        if (json["fork"] is JsonObject) "" else WORKER.find(title)?.groupValues?.get(1)?.takeIf { it != id }.orEmpty()
    }

    /**
     * A session a tool or a script runs for itself, not a conversation: one in tool-owned state on the PC
     * (~/.local/share, ~/.local/state, never a user project) or in a temporary folder, one a script started with
     * `opencode run` (live checks, probes, scans), or the engineering-memory probe that comes and goes every half hour.
     * Only top-level ones: a helper belongs to its conversation, whatever its folder.
     */
    val machine: Boolean get() = ownerId.isEmpty() &&
        (title == "Memory probe" || client == "run" || MACHINE_DIR.containsMatchIn(directory) || TEMP_DIR.containsMatchIn(directory))

    internal companion object {
        val MACHINE_DIR = Regex("(^|/)\\.local/(share|state)(/|$)")
        val TEMP_DIR = Regex("^/(tmp|var/tmp)(/|$)")
        val WORKER = Regex("\\[Worker (ses_[A-Za-z0-9]+)]")
    }
}

/** What a conversation is called wherever it is named: one just begun has no title yet, one not read yet is not known (null). */
val SessionInfo?.name: String get() = if (this == null) "Conversation" else title.trim().ifEmpty { "New session" }

/** What a conversation works with: a model at a thinking level, and an agent ("" for what is not known). */
data class Engine(val provider: String, val model: String, val variant: String, val agent: String) {
    /** "glm-5.3 · max": the model, and its thinking level when one is set. */
    val modelWords: String get() = listOf(model, variant).filter { it.isNotEmpty() }.joinToString(" · ")
    val words: String get() = listOf(modelWords, agent).filter { it.isNotEmpty() }.joinToString(" · ")
}

/**
 * As the conversation says; one whose model or agent was never picked says nothing, and then it is what made its
 * latest answer (the menu and the end of the conversation stood empty for those, 2026-12-21).
 */
internal fun engineOf(session: JsonObject?, answer: JsonObject?): Engine {
    val m = session["model"].obj ?: answer["model"].obj
    return Engine(
        m["providerID"].text, m["id"].text, m["variant"].text.takeIf { it != "default" }.orEmpty(),
        session["agent"].text.ifEmpty { answer["agent"].text },
    )
}

/** One piece of an assistant message. */
/** Another number whenever anything of any message changes ([Telling.tell]). */
private val said = mutableIntStateOf(0)
private val saidLast = java.util.concurrent.atomic.AtomicInteger()

/** A message, or a part of one: [toldAt] is what [said] was made when anything of it last changed. */
abstract class Telling {
    internal var toldAt = 0
        private set
    internal var of: Telling? = null

    internal fun tell() {
        val now = saidLast.incrementAndGet()
        toldAt = now
        of?.toldAt = now
        said.intValue = now
    }
}

/** A value of a message: a state like any other, and the message tells of its change. */
private class Told<T>(first: T) {
    private val value = mutableStateOf(first)
    operator fun getValue(of: Telling, p: kotlin.reflect.KProperty<*>): T = value.value
    operator fun setValue(of: Telling, p: kotlin.reflect.KProperty<*>, new: T) { value.value = new; of.tell() }
}

/** The parts of a message: a list like any other that is a state, and the message tells of what comes and goes in it, too. */
class Parts internal constructor(private val of: Telling) : AbstractMutableList<Part>() {
    private val all = mutableStateListOf<Part>()
    override val size: Int get() = all.size
    override fun get(index: Int): Part = all[index]
    override fun add(index: Int, element: Part) { element.of = of; all.add(index, element); of.tell() }
    override fun set(index: Int, element: Part): Part { element.of = of; return all.set(index, element).also { of.tell() } }
    override fun removeAt(index: Int): Part = all.removeAt(index).also { of.tell() }
    override fun addAll(elements: Collection<Part>): Boolean { elements.forEach { it.of = of }; return all.addAll(elements).also { of.tell() } }
    override fun clear() { all.clear(); of.tell() }
}

class Part(val kind: String, val id: String = "") : Telling() {
    var text by Told("")
    var done by Told(false)

    // tool
    var name by Told("")
    var status by Told("") // streaming | running | completed | error
    var input by Told<JsonElement?>(null)
    var inputText by Told("")
    var content by Told<List<JsonElement>>(emptyList())
    var metadata by Told<JsonObject?>(null)
    var error by Told("")
    /** The whole error of a failed call, as OpenCode wrote it down (code, detail, debug id). */
    var failure by Told<JsonObject?>(null)
    var started by Told(0L)
    var ended by Told(0L)

    /** All its words are there: any still heard were said before they were read. */
    internal var whole = false
    /** The last event whose words are in [text], when they were read and not heard. */
    internal var upTo = ""
    /** Words were said that nobody heard: what comes next does not follow on what is here. */
    internal var gap = false
}

class Msg(val id: String, json: JsonObject) : Telling() {
    var json by Told(json)
    val parts = Parts(this)
    val type: String get() = json["type"].text
    val created: Long get() = json.path("time", "created").long
    /** More of it was heard than was read: its [parts] are ahead of [json]. */
    var live by Told(false)
    /** The record its [parts] were made from: not [json] when that was read again while more was being heard. */
    internal var from: JsonObject? = null
    /** What the conversation's page last made of it, to be used again while [toldAt] is what it was. */
    internal var made: Any? = null
}

class Transcript(val sessionId: String) {
    val items = mutableStateListOf<Msg>()
    var loaded by mutableStateOf(false)
    var loading by mutableStateOf(false)
    var error by mutableStateOf("")
    var olderCursor by mutableStateOf<String?>(null)
    var queue by mutableStateOf("") // model queue status text
    var contextUsed by mutableStateOf(0L)
    var contextWindow by mutableStateOf(0L)
    val inbox = mutableStateListOf<JsonObject>()
    internal var refetch: Job? = null
    /** As it was before the last connection, or when the app was last left (see [Store.transcriptsJson]): read again when it is looked at. */
    internal var stale by mutableStateOf(false)
    internal var reading = false
    /** Asked for, and not read yet. */
    internal var wanted = false
    /** How many pages on the dial show it. */
    internal var onDial = 0
    /** While it is being read: what was heard of it meanwhile. It comes after what is read, which is older. */
    internal var heard: ArrayList<(Transcript) -> Unit>? = null
    /** The newest message known to follow on from everything before it here: past it, only what was read together joins. */
    internal var joined = ""
    fun find(id: String): Msg? = items.lastOrNull { it.id == id }

    /**
     * What [work] makes of the whole conversation, for a derived state: made again when a message, a part or the inbox
     * comes or goes, or any value of a message changes. It is not told of the hundreds of values it reads one by one:
     * to see whether one of them was new, each was looked at several times for every few words that came in, and that
     * took longer than putting the words on the dial. What else [work] reads that can change is to be read before it.
     */
    internal fun <T> workedOut(work: () -> T): T {
        said.intValue
        items.size
        inbox.size
        return androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation(work)
    }
}

/** A stretch of a conversation, oldest message first, and where the messages before it are read on from (null: there are none). */
internal class Page(val items: List<JsonObject>, val older: String?)

/**
 * The newest of a conversation. More may have been said since [joined] (the newest message held; "" for none) than one
 * page holds, for the watch was away: then it is read on until the two meet, or for [most] pages.
 */
internal suspend fun readBack(joined: String, most: Int = TAIL_PAGES, read: suspend (cursor: String?) -> Page): Page {
    var page = read(null)
    var pages = 1
    while (joined.isNotEmpty() && page.items.isNotEmpty() && page.items.first()["id"].text > joined && page.older != null && pages++ < most) {
        val before = read(page.older)
        page = Page(before.items + page.items, before.older)
    }
    return page
}

/** Whether the PC says [s] ended after [since] (the two clocks may be apart a little), and is not at work. */
internal fun endedSince(s: SessionInfo, since: Long): Boolean = since > 0 && s.json.path("time", "idle").long > since - CLOCKS_APART_MS

enum class Conn { Offline, Connecting, Online }

// ------------------------------------------------------------------- store

class Store(val api: Api, val link: Link) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var conn by mutableStateOf(Conn.Offline)
    var connError by mutableStateOf("")

    val sessions = mutableStateListOf<SessionInfo>()
    var sessionsLoaded by mutableStateOf(false)
    var sessionsCursor by mutableStateOf<String?>(null)
    val busy = mutableStateMapOf<String, String>() // sessionID -> busy | retry
    val permissions = mutableStateListOf<JsonObject>()
    val forms = mutableStateListOf<JsonObject>()
    val shells = mutableStateMapOf<String, JsonObject>()
    // The conversations opened most recently; older ones are dropped (and reloaded if opened again), so a
    // watch that has looked at many sessions does not keep all of them in memory or keep updating them.
    private val transcripts = LinkedHashMap<String, Transcript>()
    private val MAX_HELPERS = 240
    private val MAX_SHELLS = 120
    private val MAX_TRANSCRIPTS = 10

    /** Things the UI should surface right away (new permission, finished run). */
    val alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 64)
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)

    sealed class Alert {
        abstract val sessionId: String
        data class Permission(override val sessionId: String) : Alert()
        data class Form(override val sessionId: String) : Alert()
        /** [outcome] as OpenCode calls it: succeeded, failed, or interrupted (someone stopped it, or a restart did). */
        data class Finished(override val sessionId: String, val outcome: String) : Alert()
        /**
         * The end of such news: a request answered, a conversation at work again or deleted, wherever that was done; ""
         * when the PC was just read and it may be any ([isSettled]). In one line with the rest, or it could be there
         * before what it ends.
         */
        data class Settled(override val sessionId: String) : Alert()
    }

    private var eventJob: Job? = null
    private var lastEventAt = 0L

    /** The conversation the wearer last had open: marks and "ask" actions elsewhere go there. */
    /**
     * The conversation the wearer is with: the one last opened, or none (a new conversation) once a new
     * conversation's composer was opened. Quotes and marks made anywhere go to its draft.
     */
    @Volatile var lastSessionId: String? = null

    /** Changes when a conversation's transcript is taken in or dropped: what reads [heldTranscript] sees it. */
    private var heldVersion by androidx.compose.runtime.mutableIntStateOf(0)

    fun transcript(id: String): Transcript {
        val known = transcripts.remove(id)
        val t = known ?: Transcript(id)
        transcripts[id] = t // most recent last
        var changed = known == null
        while (transcripts.size > MAX_TRANSCRIPTS) { transcripts.remove(transcripts.keys.first()); changed = true }
        if (changed) heldVersion++
        return t
    }
    /**
     * Machine sessions ([SessionInfo.machine]) never join [sessions] (the conversation list); the few seen lately
     * are kept here so one opened by id (a notification, a link) still has its title and folder.
     */
    private val offList = object : LinkedHashMap<String, SessionInfo>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, SessionInfo>?) = size > 16
    }

    /**
     * Helpers ([SessionInfo.ownerId]): subagents, reviewers and their workers. They never join [sessions]: each is a
     * window inside the conversation it works for (the user, 2026-12-04: three research agents were three more rows
     * on the home page, mixed in with the conversations).
     */
    val helpers = mutableStateMapOf<String, SessionInfo>()

    /** Helpers a debug demo made up: the PC has no such sessions, and a reload must not drop them (debug builds only). */
    val madeUpHelpers = HashSet<String>()

    fun session(id: String): SessionInfo? = sessions.firstOrNull { it.id == id } ?: helpers[id] ?: offList[id]

    /** What to call conversation [id] to someone who does not see it: while it has no title, what it was asked first. */
    suspend fun nameOf(id: String): String {
        if (session(id)?.title.isNullOrBlank()) {
            val asked = withTimeoutOrNull(4_000) {
                runCatching { api.data("/api/session/$id/message", mapOf("limit" to "1", "order" to "asc", "type" to "user")).arr.firstOrNull().path("text").text }.getOrNull()
            }?.trim()?.replace(Regex("\\s+"), " ").orEmpty()
            // Its title may have come in the meantime.
            if (asked.isNotEmpty() && session(id)?.title.isNullOrBlank()) return asked.take(120)
        }
        return session(id).name
    }

    /**
     * What the wearer is told of [alert] with the app out of sight: a title, and what it is about. Null when nothing is
     * left to tell: what is over within a second is no news (a request that something on the PC answers by itself, a
     * conversation stopped to go on with the next message).
     */
    suspend fun news(alert: Alert): Pair<String, String>? {
        delay(1_000)
        val sid = alert.sessionId
        // The conversation a request comes from, on a line of its own; nothing while it has no title.
        fun by() = session(rootOf(sid))?.title?.trim()?.ifEmpty { null }?.let { "\n$it" }.orEmpty()
        return when (alert) {
            is Alert.Settled -> null
            is Alert.Permission -> permissions.lastOrNull { it["sessionID"].text == sid }?.let {
                "Needs your permission" to it["title"].text.ifEmpty { actionName(it["action"].text) }.ifEmpty { "Tap to see" } + by()
            }
            is Alert.Form -> forms.lastOrNull { it["sessionID"].text == sid }?.let { "A question for you" to it["title"].text.ifEmpty { "Tap to answer" } + by() }
            is Alert.Finished -> {
                val name = nameOf(sid)
                // At work again, deleted, or a question of its is open: that is what there is to say of it.
                if (busy.containsKey(sid) || session(sid) == null || pendingFor(sid) > 0) null
                else when (alert.outcome) { "failed" -> "Failed"; "interrupted" -> "Stopped"; else -> "Done" } to name
            }
        }
    }

    /** The model and agent a conversation works with (see [engineOf]). */
    fun engine(id: String): Engine = engineOf(session(id)?.json, transcripts[id]?.items?.lastOrNull { it.type == "assistant" }?.json)

    /** The conversations among [list]; helpers go to [helpers] and machine sessions to [offList]. */
    private fun conversations(list: List<SessionInfo>): List<SessionInfo> {
        list.filter { it.machine }.forEach { offList[it.id] = it }
        list.filter { it.ownerId.isNotEmpty() }.forEach { keepHelper(it) }
        return list.filter { !it.machine && it.ownerId.isEmpty() }
    }

    private fun keepHelper(info: SessionInfo) {
        helpers[info.id]?.let { it.json = info.json } ?: helpers.put(info.id, info)
        // Bounded: the oldest helpers that are no longer working go first (a conversation reloads its own).
        if (helpers.size > MAX_HELPERS) helpers.values.filter { !busy.containsKey(it.id) }.sortedBy { it.updated }
            .take(helpers.size - MAX_HELPERS).forEach { helpers.remove(it.id) }
    }

    /** Puts a session read afresh where it belongs: updated in place, added to the list, or kept off it. */
    private fun place(j: JsonObject) {
        val id = j["id"].text
        val info = SessionInfo(j)
        if (info.machine) {
            sessions.removeAll { it.id == id }
            helpers.remove(id)
            offList[id]?.let { it.json = j } ?: offList.put(id, info)
            return
        }
        offList.remove(id)
        if (info.ownerId.isNotEmpty()) {
            sessions.removeAll { it.id == id }
            keepHelper(info)
            return
        }
        helpers.remove(id)
        val existing = sessions.firstOrNull { it.id == id }
        if (existing != null) existing.json = j else sessions.add(0, info)
    }

    /**
     * The conversation [id] belongs to: itself for a conversation, else its owner's conversation (a reviewer of a
     * subagent belongs to that subagent's conversation). As far as is known: an owner not read yet ends the walk.
     */
    fun rootOf(id: String): String {
        var cur = id
        repeat(8) {
            val owner = session(cur)?.ownerId.orEmpty()
            if (owner.isEmpty()) return cur
            cur = owner
        }
        return cur
    }

    /** The helpers of conversation [rootId], nested ones too, oldest first (the order they were sent out). */
    fun helpersOf(rootId: String): List<SessionInfo> =
        helpers.values.filter { it.id != rootId && rootOf(it.id) == rootId }.sortedBy { it.created.takeIf { c -> c > 0 } ?: it.updated }

    /** Background commands (scripts, watchers, servers) started from conversation [rootId] or one of its helpers. */
    fun jobsOf(rootId: String): List<JsonObject> =
        shells.values.filter { val s = it.path("metadata", "sessionID").text; s.isNotEmpty() && rootOf(s) == rootId }
            .sortedBy { it.path("time", "started").long }

    /** Something in conversation [rootId] is working: the conversation itself, a helper, or a background command. */
    fun activeIn(rootId: String): Boolean =
        busy.containsKey(rootId) || busy.keys.any { it != rootId && rootOf(it) == rootId } || jobsOf(rootId).any { jobRunning(it) }

    /** Helpers and background commands of [rootId] working right now. */
    fun workersIn(rootId: String): Int =
        busy.keys.count { it != rootId && rootOf(it) == rootId } + jobsOf(rootId).count { jobRunning(it) }

    /** A background command of a conversation, started within the last half hour, still running. */
    fun youngJobRunning(now: Long = System.currentTimeMillis()): Boolean = shells.values.any {
        jobRunning(it) && it.path("metadata", "sessionID").text.isNotEmpty() && now - it.path("time", "started").long < 30 * 60_000L
    }

    /** The folder (OpenCode location) a command lives in: its session's; [fallback] while that is not known. */
    fun jobDir(info: JsonObject?, fallback: String?): String? =
        info?.get("_loc").text.ifEmpty { null }
            ?: info?.path("metadata", "sessionID")?.text?.let { session(it)?.directory?.ifEmpty { null } } ?: fallback

    /** Conversations at work (not helpers, not scripts' own sessions): what "n running" counts. */
    fun activeConversations(): Int = sessions.count { activeIn(it.id) }

    private val learning = HashSet<String>()

    /** Reads a session not known yet (a helper seen working before its conversation was opened), once at a time. */
    fun learn(id: String) {
        if (id.isEmpty() || session(id) != null || !learning.add(id)) return
        scope.launch {
            try { refreshSession(id) } finally { learning.remove(id) }
            // A helper's conversation may be older than the pages read: learn it too (up its owners), or the work
            // would be in no conversation on the home page.
            learnOwners(id)
            // Its commands held as running were waiting for its folder to be read where they live.
            if (session(id) != null && shells.values.any { jobRunning(it) && it.path("metadata", "sessionID").text == id }) recheckJobs()
        }
    }

    /** Reads the owners above [id] that are not known yet, up to its conversation. */
    fun learnOwners(id: String) {
        // rootOf stops at the first owner not read yet and names it: that is the one to read (learn goes on up).
        val top = rootOf(id)
        if (top != id && session(top) == null) learn(top)
    }

    /** Reads the helpers of conversation [rootId]: its children (and theirs), and inline reviewer workers that name it. */
    suspend fun loadHelpers(rootId: String) {
        var budget = 16
        suspend fun children(of: String, depth: Int) {
            val list = runCatching { api.get("/api/session", mapOf("parentID" to of, "limit" to "50"))["data"].arr.mapNotNull { it.obj } }.getOrNull() ?: return
            for (j in list) place(j)
            // A complete list: children kept here that the PC no longer has were deleted while the watch was away.
            if (list.size < 50) {
                val now = list.map { it["id"].text }.toSet()
                helpers.values.filter { it.parentId == of && it.id !in now && it.id !in madeUpHelpers }.forEach { helpers.remove(it.id) }
            }
            // Their own helpers too (a subagent can send out a reviewer), done or not: a bounded number of reads.
            if (depth < 2) for (j in list) if (budget-- > 0) children(j["id"].text, depth + 1)
        }
        children(rootId, 0)
        // Inline reviewer workers have no parent; they name the session they review in their title. Searched for the
        // conversation and its helpers (within the same budget), newest helpers first.
        val named = listOf(rootId) + helpersOf(rootId).sortedByDescending { it.updated }.map { it.id }
        for (id in named) {
            if (id != rootId && budget-- <= 0) break
            runCatching { api.get("/api/session", mapOf("search" to id, "limit" to "20"))["data"].arr.mapNotNull { it.obj } }.getOrNull()
                ?.filter { SessionInfo(it).ownerId == id }?.forEach { place(it) }
        }
    }

    /**
     * The background commands of conversation [rootId] as the PC has them now: its folder's running ones are listed;
     * one this watch saw running and the PC no longer lists has ended, and is read once more for how.
     */
    suspend fun loadJobs(rootId: String, dir: String?) {
        val list = runCatching { api.data("/api/shell", api.loc(dir)).arr.mapNotNull { it.obj } }.getOrNull() ?: return
        val now = list.associateBy { it["id"].text }
        for (info in now.values) putShell(info, dir)
        for (info in jobsOf(rootId)) {
            val id = info["id"].text
            if (id in now || !jobRunning(info)) continue
            // Read where it lives: a helper's command may be in another folder than its conversation's. Not in a
            // guessed folder: with its session not read yet, that is read first (a wrong folder's 404 says "gone").
            val sid = info.path("metadata", "sessionID").text
            if (info["_loc"].text.isEmpty() && sid.isNotEmpty() && session(sid) == null) { learn(sid); continue }
            val where = jobDir(info, dir)
            val read = runCatching { api.data("/api/shell/$id", api.loc(where)).obj }
            read.getOrNull()?.let { putShell(it, where) } ?: if ((read.exceptionOrNull() as? io.ocwatch.app.net.ApiException)?.status == 404) shells[id] = JsonObject(info + ("status" to kotlinx.serialization.json.JsonPrimitive("gone"))) else Unit
        }
    }

    /**
     * Every command an agent runs has a record and its event; only a few stay of interest. Ended ones beyond the
     * newest [MAX_SHELLS] are dropped (a running one never is), so the map, read by every conversation row, stays small.
     */
    private fun trimShells() {
        if (shells.size <= MAX_SHELLS) return
        shells.values.filter { !jobRunning(it) }.sortedBy { it.path("time", "started").long }
            .take(shells.size - MAX_SHELLS).forEach { shells.remove(it["id"].text) }
    }

    private var recheckCursor = 0

    private fun recheckJobs() {
        // Every one held as running, whether or not its session is still at work: it may have ended unseen either way.
        // Bounded, and in turns: each reconnect takes the next 24, so no command is left out for good.
        val all = shells.values.filter { jobRunning(it) }.sortedBy { it["id"].text }
        if (all.isEmpty()) return
        val from = recheckCursor % all.size
        recheckCursor = from + 24
        for (info in (all.drop(from) + all.take(from)).take(24)) {
            val id = info["id"].text
            // Its location is its session's folder: while that session is not known (its conversation fell out of
            // the pages read), read the session first; a 404 from the wrong folder would say "gone" falsely.
            val sid = info.path("metadata", "sessionID").text
            if (info["_loc"].text.isEmpty() && sid.isNotEmpty() && session(sid) == null) { learn(sid); continue }
            if (!jobReads.add(id)) continue
            val dir = jobDir(info, null)
            scope.launch {
                try {
                    val read = runCatching { api.data("/api/shell/$id", api.loc(dir)).obj }
                    read.getOrNull()?.let { putShell(it, dir) }
                        ?: if ((read.exceptionOrNull() as? io.ocwatch.app.net.ApiException)?.status == 404) shells[id] = jsonOf("id" to id, "status" to "gone", "metadata" to info["metadata"]) else Unit
                } finally { jobReads.remove(id) }
            }
        }
    }

    private val jobReads = HashSet<String>()

    /** Reads a background command this watch has no record of (it started before the watch connected), once at a time. */
    fun learnJob(shellId: String, dir: String?) {
        if (shellId.isEmpty() || shells.containsKey(shellId) || !jobReads.add(shellId)) return
        scope.launch {
            try {
                val read = runCatching { api.data("/api/shell/$shellId", api.loc(dir)).obj }
                read.getOrNull()?.let { putShell(it, dir) }
                // Gone from the PC (its record and output were removed): ended, nothing more to read.
                    ?: if ((read.exceptionOrNull() as? io.ocwatch.app.net.ApiException)?.status == 404) shells[shellId] = jsonOf("id" to shellId, "status" to "gone") else Unit
            } finally { jobReads.remove(shellId) }
        }
    }

    /** Reads a command's record again (after acting on it), whatever is held for it. */
    fun learnAgain(shellId: String, dir: String?) {
        if (!jobReads.add(shellId)) return
        scope.launch {
            try { runCatching { api.data("/api/shell/$shellId", api.loc(dir)).obj }.getOrNull()?.let { replaceShell(it, dir) } }
            finally { jobReads.remove(shellId) }
        }
    }

    /** A conversation's transcript if this watch holds it (no load, no reordering of what is kept). */
    fun heldTranscript(id: String): Transcript? { heldVersion; return transcripts[id] }

    /**
     * Takes in a command record read from the PC. A command never runs again once it ended: a read that started
     * before its end was heard (and so still says running) does not undo it.
     */
    /** Takes in what the PC answered about a command after acting on it, as it is (ended or not), keeping its place. */
    fun replaceShell(info: JsonObject, where: String?) {
        val id = info["id"].text
        if (id.isEmpty()) return
        val loc = shells[id]?.get("_loc").text.ifEmpty { null } ?: where
        shells[id] = if (loc != null) JsonObject(info + ("_loc" to kotlinx.serialization.json.JsonPrimitive(loc))) else info
    }

    fun putShell(info: JsonObject, where: String? = null) {
        val id = info["id"].text
        if (id.isEmpty()) return
        val held = shells[id]
        if (held != null && !jobRunning(held) && jobRunning(info)) return
        // Where it was started stays its place, even if its conversation later moves to another folder: kept as
        // "_loc" (the folder it was listed in, else its session's folder when first seen).
        val loc = held?.get("_loc").text.ifEmpty { null } ?: where
            ?: info.path("metadata", "sessionID").text.let { session(it)?.directory?.ifEmpty { null } }
        shells[id] = if (loc != null) JsonObject(info + ("_loc" to kotlinx.serialization.json.JsonPrimitive(loc))) else info
    }

    fun toast(message: String) {
        toasts.tryEmit(message)
    }

    /** When the wearer last did something that may start work on the PC (sending, answering, opening). */
    @Volatile var lastActionAt = 0L

    /** Runs an action and reports failures to the user instead of crashing. The app does not end itself before it is through. */
    fun act(label: String = "", block: suspend () -> Unit): Job = scope.launch {
        lastActionAt = System.currentTimeMillis()
        try {
            io.ocwatch.app.Held.during(block)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            toast(describe(e, label))
        }
    }

    /** The request never got through or got no answer (the link, not the PC saying no): shown as signal, not words. */
    fun isLinkTrouble(e: Throwable): Boolean = when (e) {
        is ApiException -> e.status == 0 || (e.status == 502 && e.code == "tailnet_unreachable")
        is java.io.IOException -> true      // a timeout included
        else -> false
    }

    fun describe(e: Throwable, label: String = ""): String {
        val base = when (e) {
            is ApiException -> when (e.status) {
                0 -> "Not connected to the PC"
                401 -> "This watch has not been approved on the PC yet"
                403 -> if (e.code == "private_address") e.message ?: "That address points at the PC itself or a local network" else "The PC refused the connection"
                502 -> if (e.code == "tailnet_unreachable") "No way through to the PC (no Tailscale path)" else "OpenCode on the PC is not answering"
                else -> withoutIds(e.message.orEmpty()).ifEmpty { "Request failed (${e.status})" }
            }
            is java.net.SocketTimeoutException -> "The PC took too long"
            is java.io.IOException -> "Network dropped"
            else -> e.message ?: e.toString()
        }
        return if (label.isEmpty()) base else "$label: $base"
    }

    // ----------------------------------------------------------- connection

    /**
     * Now, not at the end of a pause between tries: the wearer has just opened the app, or the PC has just answered.
     * A try that has only just begun is left to it ([anew]: not even that one, it was made before the PC let this watch
     * in): cut off and begun again at every start, it cost each of them one more connection.
     */
    fun connectNow(anew: Boolean = false) {
        if (conn != Conn.Online && (anew || android.os.SystemClock.elapsedRealtime() - triedAt > 2_000)) { eventJob?.cancel(); eventJob = null }
        connect()
    }

    /** When the try in progress began; 0: none is, the next one is being waited for. */
    @Volatile private var triedAt = 0L

    /** Connections are numbered as they are tried; [opened] is the last whose events are heard, or were. */
    @Volatile private var connection = 0L
    private val opened = MutableStateFlow(0L)

    /** The connection whose events are being heard now; 0: none is. */
    private val hearing: Long get() = connection.let { if (opened.value == it) it else 0L }

    fun connect() {
        if (eventJob?.isActive == true) return
        // Coming up is connecting, not offline: red is said only once it has had its time.
        conn = Conn.Connecting
        eventJob = scope.launch {
            var backoff = 500L
            var upAt = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                val nr = connection + 1
                connection = nr
                try {
                    coroutineScope {
                        // It leaves the moment there is a way to the PC, not when this thread gets round to it, which is
                        // drawing the first page just now. And it is the first thing asked: whether OpenCode runs is in
                        // its answer, too (the gateway's own word on that can take seconds while OpenCode is busy).
                        val left = CompletableDeferred<Unit>()
                        // Bounded: if the snapshot takes so long that this fills, the stream closes and the next round
                        // starts again with a fresh snapshot (nothing is lost, the watch's memory is not at risk).
                        val events = api.events(
                            asked = { triedAt = android.os.SystemClock.elapsedRealtime(); left.complete(Unit) },
                            open = { opened.update { maxOf(it, nr) } },
                        ).produceIn(this)
                        while (withTimeoutOrNull(250) { left.await() } == null) {
                            conn = if (android.os.SystemClock.elapsedRealtime() - upAt > io.ocwatch.app.net.COMING_UP_MS) Conn.Offline else Conn.Connecting
                        }
                        upAt = android.os.SystemClock.elapsedRealtime()
                        conn = if (conn == Conn.Online) Conn.Online else Conn.Connecting
                        refreshIncomplete = true
                        // A new connection: whatever the previous one was still reading must not commit.
                        generation++
                        stateRetry?.cancel()
                        // Subscribe first, then take the snapshot: anything that happens while the snapshot is read
                        // waits in the stream's buffer and is applied after it, so nothing falls in between.
                        var synced = false
                        for (ev in events) {
                            if (!synced) {
                                refreshAll()
                                synced = true
                                conn = Conn.Online
                                connError = ""
                                backoff = 500L
                            }
                            lastEventAt = System.currentTimeMillis()
                            try {
                                onEvent(ev)
                            } catch (e: Exception) {
                                android.util.Log.w("ocw", "event handling failed: ${ev["type"].text}", e)
                            }
                        }
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    connError = describe(e)
                    if (e is ApiException && e.status == 401) {
                        conn = Conn.Offline
                        unpaired = true
                        return@launch
                    }
                }
                conn = Conn.Connecting
                connection++      // this one is over
                triedAt = 0L
                delay(backoff)
                backoff = (backoff * 2).coerceAtMost(8000L)
            }
        }
    }

    var unpaired by mutableStateOf(false)

    fun disconnect() {
        stateRetry?.cancel()
        refreshIncomplete = true
        eventJob?.cancel()
        eventJob = null
        connection++
        conn = Conn.Offline
    }

    fun reset() {
        disconnect()
        sessions.clear()
        offList.clear()
        helpers.clear()
        shells.clear()
        sessionsLoaded = false
        busy.clear()
        permissions.clear()
        forms.clear()
        transcripts.clear()
        asked = null
        told.clear()
        heardAt = 0L
    }

    /**
     * The state is not (yet) known from a complete read: true from the start and at every connection attempt,
     * false only after a complete refresh. While true the watch never counts itself as quiet.
     */
    @Volatile var refreshIncomplete = true
        set(v) {
            if (v && !field) incompleteSince = System.currentTimeMillis()
            field = v
        }
    @Volatile private var incompleteSince = System.currentTimeMillis()

    /**
     * Not known to be quiet: no complete read yet. Bounded, so a PC that cannot be reached (no network, gateway
     * down) does not keep the watch busy for ever: after ten minutes of not knowing, it counts as quiet.
     */
    fun stateUnknown(): Boolean = refreshIncomplete && System.currentTimeMillis() - incompleteSince < 10 * 60_000

    /** Counts live events that change what is running or waiting; a snapshot read across one is stale. */
    @Volatile private var stateEvents = 0L

    /** When such an event last arrived: activity seen this recently is fresh, whatever the inventory says. */
    @Volatile var lastStateEventAt = 0L

    /** When anything happened in any session (text, tools, steps…): a session producing output is at work. */
    @Volatile var lastLiveActivityAt = 0L

    /** One number per stream connection; a snapshot or retry of an earlier one never commits. */
    @Volatile private var generation = 0L

    suspend fun refreshAll() {
        // What was said while nobody listened is in none of the conversations held. One that is on the dial, or could not
        // be read before the PC was reached, is read now, beside the list; any other when it is looked at again. One that
        // is being read sees to it itself ([fetchTail]).
        for (t in transcripts.values.toList()) {
            if (t.loaded) missed(t)
            if (t.onDial > 0 || t.wanted) scope.launch { loadTranscript(t) }
        }
        refreshSessions()
        refreshState()
    }

    /** A new connection: what was said since the last one is missing from [t]. */
    private fun missed(t: Transcript) {
        if (t.heard != null) return
        showWords()
        t.stale = true
        for (m in t.items) if (m.live) for (p in m.parts) if (!p.whole) p.gap = true
    }

    /**
     * What is running and what is waiting for an answer. A list that cannot be read is not taken as "nothing":
     * what was known for that part stays, the refresh counts as incomplete (so the watch does not go quiet on
     * it), and it is tried again shortly until a complete read replaces it.
     */
    /**
     * Whether a request can be shown and answered here: identified, with a session; a form with fields that have
     * string keys (unique), and options that carry values. Field types are not limited: an unknown type is
     * answered as text, as the form screen does.
     */
    fun usableRequest(o: JsonObject, form: Boolean): Boolean {
        if (o["id"].text.isEmpty() || o["sessionID"].text.isEmpty()) return false
        if (!form) return o["action"].text.isNotEmpty() || o["title"].text.isNotEmpty() || o["resources"] is kotlinx.serialization.json.JsonArray
        val fields = o["fields"] as? kotlinx.serialization.json.JsonArray ?: return false
        if (fields.isEmpty()) return false
        val keys = HashSet<String>()
        for (e in fields) {
            val fo = e as? JsonObject ?: return false
            if ((fo["key"] as? kotlinx.serialization.json.JsonPrimitive)?.isString != true || fo["key"].text.isEmpty() || !keys.add(fo["key"].text)) return false
            val opts = fo["options"]
            if (opts != null && opts !is kotlinx.serialization.json.JsonNull) {
                val arr = opts as? kotlinx.serialization.json.JsonArray ?: return false
                if (!arr.all { x -> (x as? JsonObject)?.let { it["value"] is kotlinx.serialization.json.JsonPrimitive } == true }) return false
            }
        }
        return true
    }

    /** Where the next bounded sweep starts, so later locations and sessions get their turn on later retries. */
    private var locationCursor = 0
    private var sessionCursor = 0

    private fun <T> window(all: List<T>, start: Int, size: Int): List<T> =
        if (all.size <= size) all else List(size) { all[(start + it) % all.size] }

    suspend fun refreshState() {
        val seenEvents = stateEvents
        val gen = generation
        var failed = false
        val active = runCatching { api.get("/api/session/active")["data"] as? JsonObject ?: throw IllegalStateException("bad active list") }
            .onFailure { failed = true }.getOrNull()
        // Lists must really be lists: a reply of another shape is a failed read, not "nothing waiting".
        suspend fun list(path: String, dir: String?): List<JsonObject> {
            val data = api.data(path, api.loc(dir)) as? kotlinx.serialization.json.JsonArray ?: throw IllegalStateException("bad list: $path")
            return data.map { (it as? JsonObject)?.takeIf { o -> usableRequest(o, path.endsWith("/form")) } ?: throw IllegalStateException("bad item: $path") }
        }
        // Something changed live while the snapshot was read: the stream already has it right, the snapshot
        // may not. Leave the collections to the events and read again shortly.
        fun overtaken() = stateEvents != seenEvents || generation != gen
        if (active != null && !overtaken()) {
            val before = busy.keys.toList()
            busy.clear()
            active.forEach { (id, v) -> busy[id] = v["type"].text.ifEmpty { v["status"].text.ifEmpty { "busy" } } }
            // A working session not known yet may be a helper: learn whose it is, so it shows inside its conversation.
            busy.keys.filter { session(it) == null }.take(12).forEach { learn(it) }
            busy.keys.filter { session(it) != null }.forEach { learnOwners(it) }
            // A command seen running before the link dropped may have ended unseen: read again how each stands, or a
            // conversation would look at work on the home page for good.
            recheckJobs()
            before.filter { it !in active }.forEach { endedUnheard(it) }
            heardAt = System.currentTimeMillis()
        }
        // Pending requests are listed per project location. A request needs a running session, so it can only be
        // in a location the server has loaded: that list is the complete inventory. Without it (or past the
        // bound), fall back to the sessions' directories and count the read as incomplete.
        val workspaceDirs = HashSet<String>()
        val loaded = runCatching {
            (api.get("/api/debug/location") as? kotlinx.serialization.json.JsonArray ?: throw IllegalStateException("bad locations"))
                .map { e ->
                    val o = e as? JsonObject ?: throw IllegalStateException("bad location")
                    val dir = o["directory"].text.ifEmpty { throw IllegalStateException("location without directory") }
                    // A location in another workspace is not reachable by directory alone: do not claim completeness.
                    if (o["workspaceID"].text.isNotEmpty()) { failed = true; workspaceDirs.add(dir) }
                    dir
                }
        }.getOrNull()
        // At most 24 locations a round, the same bound when falling back to the sessions' directories; a larger
        // set is swept in turns across retries (the read stays incomplete until a round covered everything).
        val candidates = (loaded ?: sessions.map { it.directory }.filter { it.isNotEmpty() }).distinct()
        if (loaded == null || candidates.size > 24) failed = true
        val batch = window(candidates, locationCursor, 24)
        if (candidates.size > 24) locationCursor = (locationCursor + 24) % candidates.size
        val dirs: List<String?> = listOf<String?>(null) + batch
        val perms = ArrayList<JsonObject>()
        val fms = ArrayList<JsonObject>()
        val failedDirs = HashSet<String?>()
        val readDirs = HashSet<String>()
        // Three questions at a time: one after another, three to a project, they took the watch most of a second at every
        // start. Not more, for five are all that go to the PC at once, and what the wearer asks for meanwhile is not to wait.
        val turns = Semaphore(3)
        suspend fun <T> ask(what: suspend () -> T): T? = turns.withPermit { runCatching { what() }.getOrNull() }
        coroutineScope {
            dirs.map { dir ->
                // Commands already running there (an idle conversation can have one in the background): the home page
                // shows that conversation at work without it being opened first.
                launch {
                    ask { api.data("/api/shell", api.loc(dir)).arr.mapNotNull { it.obj } }?.forEach {
                        putShell(it, dir)
                        // Its conversation may be older than the pages read: learn it (and its owners) so the work shows.
                        val sid = it.path("metadata", "sessionID").text
                        if (sid.isNotEmpty()) { if (session(sid) == null) learn(sid) else learnOwners(sid) }
                    }
                }
                Triple(dir, async { ask { list("/api/permission/request", dir) } }, async { ask { list("/api/form", dir) } })
            }.forEach { (dir, permsThere, formsThere) ->
                val p = permsThere.await()
                val f = formsThere.await()
                if (p != null && f != null) { perms.addAll(p); fms.addAll(f); dir?.let { readDirs.add(it) } } else failedDirs.add(dir)
            }
        }
        if (failedDirs.isNotEmpty()) failed = true
        // A request already known is only dropped after an authoritative read of where it lives: its location read
        // completely (and not a remote workspace's), or else its own session's list. Otherwise it stays.
        fun covered(o: JsonObject): Boolean {
            val dir = session(o["sessionID"].text)?.directory?.ifEmpty { null } ?: return false
            return dir in readDirs && dir !in workspaceDirs
        }
        val uncovered = (permissions.filter { !covered(it) } + forms.filter { !covered(it) }).map { it["sessionID"].text }.filter { it.isNotEmpty() }.distinct()
        val perSession = HashMap<String, Pair<List<JsonObject>, List<JsonObject>>?>()
        if (uncovered.size > 12) failed = true
        val sessionBatch = window(uncovered, sessionCursor, 12)
        if (uncovered.size > 12) sessionCursor = (sessionCursor + 12) % uncovered.size
        for (sid in sessionBatch) {
            perSession[sid] = runCatching { list("/api/session/$sid/permission", null) to list("/api/session/$sid/form", null) }.getOrNull()
        }
        for (old in permissions.filter { !covered(it) }) {
            val read = perSession[old["sessionID"].text]
            if (read == null) { failed = true; perms.add(old) } else perms.addAll(read.first)
        }
        for (old in forms.filter { !covered(it) }) {
            val read = perSession[old["sessionID"].text]
            if (read == null) { failed = true; fms.add(old) } else fms.addAll(read.second)
        }
        if (overtaken()) {
            failed = true
        } else {
            permissions.clear(); permissions.addAll(perms.distinctBy { it["id"].text })
            forms.clear(); forms.addAll(fms.distinctBy { it["id"].text })
            askedUnheard()
        }
        refreshIncomplete = failed
        if (failed) scheduleStateRetry() else alerts.tryEmit(Alert.Settled(""))
    }

    /** When what is running was last known for certain, from the PC's own list or a live event. */
    private var heardAt = 0L

    /** The requests known of so far; null while there was no look at the PC yet to compare a new one with. */
    private var asked: HashSet<String>? = null

    /** Those the wearer was told of. One asked while the list is read is in the list and said by an event: told once. */
    private val told = HashSet<String>()
    private fun tell(request: String, alert: Alert) { if (told.add(request)) alerts.tryEmit(alert) }

    /**
     * At work when last heard of, and not any more: it ended while the watch was not listening (its Wi-Fi was gone, or
     * the app was between its two processes, App.leave). That is news like an end that was heard. Only one the PC says
     * ended since then: a message sent this moment is marked as working before the PC lists it.
     */
    private fun endedUnheard(id: String) {
        val since = heardAt
        if (since == 0L) return
        scope.launch {
            refreshSession(id)
            val s = sessions.firstOrNull { it.id == id } ?: return@launch
            if (!busy.containsKey(id) && endedSince(s, since)) alerts.tryEmit(Alert.Finished(id, s.outcome.ifEmpty { "succeeded" }))
        }
    }

    /** Requests in the list just read that nobody was told of: asked while the watch was not listening. */
    private fun askedUnheard() {
        val known = asked
        val now = (permissions + forms).map { it["id"].text }
        if (known != null) {
            permissions.filter { it["id"].text !in known }.forEach { tell(it["id"].text, Alert.Permission(it["sessionID"].text)) }
            forms.filter { it["id"].text !in known }.forEach { tell(it["id"].text, Alert.Form(it["sessionID"].text)) }
        }
        asked = HashSet(now)
    }

    /** What is going on now, for the process that goes on watching it after this one (App.leave). */
    fun goingOn(): JsonObject = jsonOf(
        "pc" to link.prefs.targetHost, "at" to maxOf(heardAt, lastStateEventAt), "busy" to busy.toMap(), "acted" to lastActionAt,
        "asked" to (permissions + forms).map { it["id"].text },
    )

    /** The other end of [goingOn]: what was at work is taken to be until the PC has been asked. */
    fun takeGoingOn(o: JsonObject, now: Long = System.currentTimeMillis()) {
        val at = o["at"].long
        if (o["pc"].text != link.prefs.targetHost || at <= 0 || now - at > 6 * 3_600_000L) return
        o["busy"].obj?.forEach { (id, v) -> busy.putIfAbsent(id, v.text) }
        heardAt = at
        lastActionAt = maxOf(lastActionAt, o["acted"].long)
        asked = o["asked"].arr.mapTo(HashSet()) { it.text }
    }

    private var stateRetry: Job? = null

    private fun scheduleStateRetry() {
        if (stateRetry?.isActive == true) return
        val connection = eventJob
        val gen = generation
        stateRetry = scope.launch {
            var wait = 5_000L
            // Fenced to this connection: a reconnect takes its own snapshot and this loop ends.
            while (refreshIncomplete && generation == gen && eventJob === connection && connection?.isActive == true) {
                delay(wait)
                runCatching { refreshState() }
                wait = (wait * 2).coerceAtMost(60_000L)
            }
        }
    }

    suspend fun refreshSessions(search: String? = null) {
        // Conversations only (no parent): subagents never take a place in the 40 (OpenCode's `parentID=null`).
        val r = api.get("/api/session", mapOf("limit" to "40", "order" to "desc", "parentID" to "null", "search" to search?.ifBlank { null }))
        val list = r["data"].arr.mapNotNull { it.obj }.map { SessionInfo(it) }
        sessions.clear()
        sessions.addAll(conversations(list))
        sessionsCursor = r.path("cursor", "next").text.ifEmpty { null }.takeIf { list.size >= 40 }
        sessionsLoaded = true
        if (search.isNullOrBlank()) link.prefs.recent = kotlinx.serialization.json.JsonArray(sessions.take(RECENT_KEPT).map { s -> JsonObject(s.json.filterKeys { it in RECENT_KEYS }) }).toString()
    }

    /** The newest conversations as they were last seen, shown until the PC has been asked. */
    fun showRecent() {
        if (sessionsLoaded || sessions.isNotEmpty()) return
        val list = runCatching { io.ocwatch.app.net.LenientJson.parseToJsonElement(link.prefs.recent).arr }.getOrDefault(emptyList())
        sessions.addAll(list.mapNotNull { it.obj }.map { SessionInfo(it) }.filter { it.id.isNotEmpty() })
    }

    suspend fun moreSessions() {
        val cur = sessionsCursor ?: return
        val r = api.get("/api/session", mapOf("limit" to "40", "cursor" to cur, "parentID" to "null"))
        val list = r["data"].arr.mapNotNull { it.obj }.map { SessionInfo(it) }
        val known = sessions.map { it.id }.toSet()
        sessions.addAll(conversations(list).filter { it.id !in known })
        sessionsCursor = r.path("cursor", "next").text.ifEmpty { null }.takeIf { list.isNotEmpty() }
    }

    private suspend fun refreshSession(id: String) {
        val j = runCatching { api.data("/api/session/$id").obj }.getOrNull() ?: return
        place(j)
    }

    // ------------------------------------------------------------ transcripts

    suspend fun loadTranscript(t: Transcript, force: Boolean = false) {
        if (t.loading || t.reading || (t.loaded && !t.stale && !force)) return
        // One that is on the dial already is read again without a word; only one with nothing to show is "loading".
        if (t.stale && !force) t.reading = true else t.loading = true
        t.wanted = true
        t.refetch?.cancel()      // an older answer is not to come after this one
        val heard = ArrayList<(Transcript) -> Unit>()
        t.heard = heard
        // Opened by id while not in the list (a machine session, or one past the pages read): learn its title and folder.
        if (session(t.sessionId) == null) scope.launch { refreshSession(t.sessionId) }
        try {
            fetchTail(t, anew = true)
            t.loaded = true
            t.stale = false
            t.wanted = false
            t.error = ""
            catchUp(t, heard)
        } catch (e: kotlinx.coroutines.CancellationException) {
            t.wanted = false      // the page that asked is gone
            throw e
        } catch (e: Exception) {
            if (!t.stale) t.error = describe(e)
            return
        } finally {
            // Not read: what was heard is all there is.
            if (t.heard === heard) catchUp(t, heard)
            t.loading = false
            t.reading = false
        }
        // What belongs to it. The conversation itself is there, and can be read again meanwhile.
        refreshContext(t)
        runCatching {
            for (p in api.data("/api/session/${t.sessionId}/permission").arr.mapNotNull { it.obj }) {
                if (permissions.none { it["id"].text == p["id"].text }) permissions.add(p)
            }
        }
        runCatching {
            for (f in api.data("/api/session/${t.sessionId}/form").arr.mapNotNull { it.obj }) {
                if (usableRequest(f, true) && forms.none { it["id"].text == f["id"].text }) forms.add(f)
            }
        }
        runCatching {
            val items = api.data("/api/session/${t.sessionId}/inbox").arr.mapNotNull { it.obj }
            t.inbox.clear(); t.inbox.addAll(items)
        }
    }

    /** What was heard of [t] while it was being read. */
    private fun catchUp(t: Transcript, heard: List<(Transcript) -> Unit>) {
        t.heard = null
        if (t.loaded) heard.forEach { it(t); showWords() }
    }

    suspend fun refreshContext(t: Transcript) {
        runCatching {
            val u = api.data("/api/experimental/session/${t.sessionId}/context-usage")
            t.contextUsed = u["used"].long
            t.contextWindow = u["window"].long
        }
    }

    /**
     * The connection whose events are heard, waited for while it is being made (on another thread: this one is drawing the
     * first page just now). 0 when it does not come: then what is read is read again with the next one ([refreshAll]).
     */
    private suspend fun heardSoon(): Long = hearing.takeIf { it != 0L } ?: withContext(Dispatchers.IO) {
        link.baseUrlSoon() ?: throw ApiException(0, "not_connected", "Not connected")
        withTimeoutOrNull(3_000) { opened.first { it == connection } } ?: 0L
    }

    /** The newest messages, put together with what is held. */
    private suspend fun fetchTail(t: Transcript, anew: Boolean = false) {
        var page: Page
        do {
            // Read under one connection from beginning to end: nothing falls between what is read and what is heard then.
            val under = if (anew) heardSoon() else 0L
            if (anew) t.heard?.clear()
            page = readBack(if (t.loaded) t.joined else "") { cursor ->
                val r = api.get("/api/session/${t.sessionId}/message", mapOf("limit" to "30") + if (cursor == null) mapOf("order" to "desc") else mapOf("cursor" to cursor))
                val items = r["data"].arr.mapNotNull { it.obj }.reversed()
                Page(items, r.path("cursor", "next").text.ifEmpty { null }.takeIf { items.size >= 30 })
            }
        } while (anew && hearing.let { it != 0L && it != under })
        val first = page.items.firstOrNull()?.get("id").text
        if (!t.loaded) t.olderCursor = page.older
        else if (t.joined.isNotEmpty() && first > t.joined) {
            // They do not meet: what is held goes, for a conversation with a silent hole in it reads as if it were whole.
            t.items.removeAll { it.id < first }
            t.olderCursor = page.older
        }
        if (anew) showWords()
        merge(t, page.items, anew)
        page.items.lastOrNull()?.let { t.joined = it["id"].text }
    }

    /**
     * The conversations read last, as they stand, so that the next start of the app has them on the dial at once
     * ([takeTranscripts]). As text: at most two, and [most] characters together; one that is larger is read again.
     */
    fun transcriptsJson(most: Int = 1_500_000): String {
        val out = StringBuilder("""{"pc":${kotlinx.serialization.json.JsonPrimitive(link.prefs.targetHost)},"list":[""")
        var kept = 0
        for (t in transcripts.values.reversed()) {
            if (kept == 2) break
            if (!t.loaded || t.items.isEmpty()) continue
            val items = t.items.map { written(it).toString() }
            if (out.length + items.sumOf { it.length } > most) continue
            if (kept++ > 0) out.append(',')
            val head = jsonOf("id" to t.sessionId, "older" to t.olderCursor, "joined" to t.joined, "used" to t.contextUsed, "window" to t.contextWindow).toString()
            out.append(head, 0, head.length - 1).append(",\"items\":[")
            items.joinTo(out, ",")
            out.append("]}")
        }
        return out.append("]}").toString()
    }

    /** A message as the PC would give it: one still being written here has its words only in its parts. */
    private fun written(m: Msg): JsonObject = if (!m.live && m.from === m.json) m.json else JsonObject(m.json + ("content" to io.ocwatch.app.net.toJson(m.parts.map { p ->
        when (p.kind) {
            "tool" -> jsonOf(
                "type" to "tool", "id" to p.id, "name" to p.name, "time" to jsonOf("created" to p.started, "completed" to p.ended.takeIf { it > 0 }),
                "state" to jsonOf("status" to p.status, "input" to (if (p.status == "streaming") p.inputText else p.input), "content" to p.content.ifEmpty { null }, "metadata" to p.metadata, "error" to (p.failure ?: p.error.ifEmpty { null })),
            )
            "file" -> p.input
            else -> jsonOf("type" to p.kind, "text" to p.text, "time" to jsonOf("created" to p.started, "completed" to p.ended.takeIf { it > 0 }))
        }
    })))

    /** The other end of [transcriptsJson], made ready on any thread (each conversation's head, and its messages). */
    internal fun readTranscripts(o: JsonObject): List<Pair<JsonObject, List<Msg>>> =
        if (o["pc"].text != link.prefs.targetHost) emptyList()
        else o["list"].arr.mapNotNull { it.obj }.map { k -> k to k["items"].arr.mapNotNull { it.obj }.map { build(it) } }

    /** Puts them on the dial; a conversation read from the PC meanwhile is left alone. */
    internal fun takeTranscripts(ready: List<Pair<JsonObject, List<Msg>>>) {
        // Oldest first, so the one read last is again the last to be let go.
        for ((k, items) in ready.reversed()) {
            val t = transcript(k["id"].text)
            if (t.loaded || t.items.isNotEmpty() || items.isEmpty()) continue
            // Being asked for from the PC already: that goes on, and is put together with these when it comes.
            if (t.loading) { t.loading = false; t.reading = true }
            t.items.addAll(items)
            t.olderCursor = k["older"].text.ifEmpty { null }
            t.joined = k["joined"].text
            t.contextUsed = k["used"].long
            t.contextWindow = k["window"].long
            t.stale = true
            t.loaded = true
            t.error = ""
        }
    }

    /** Where [what] (a message, or a part of one) is in the conversations held. */
    internal fun placeOf(what: Any): io.ocwatch.app.ui.InTalk? {
        for (t in transcripts.values) for (m in t.items) {
            if (m === what) return io.ocwatch.app.ui.InTalk(t.sessionId, m.id)
            val i = m.parts.indexOfFirst { it === what }
            if (i >= 0) return io.ocwatch.app.ui.InTalk(t.sessionId, m.id, i, m.parts[i].id)
        }
        return null
    }

    suspend fun loadOlder(t: Transcript) {
        val cur = t.olderCursor ?: return
        if (t.loading) return
        t.loading = true
        try {
            val r = api.get("/api/session/${t.sessionId}/message", mapOf("limit" to "30", "cursor" to cur))
            // Read anew meanwhile, and what is held begins somewhere else now: these no longer come right before it.
            if (t.olderCursor != cur) return
            val older = r["data"].arr.mapNotNull { it.obj }.reversed()
            val known = t.items.map { it.id }.toSet()
            t.items.addAll(0, older.filter { it["id"].text !in known }.map { build(it) })
            t.olderCursor = r.path("cursor", "next").text.ifEmpty { null }.takeIf { older.isNotEmpty() }
        } catch (e: Exception) {
            toast(describe(e))
        } finally {
            t.loading = false
            // A new connection came meanwhile, and could not have it read again while this was under way.
            if (t.stale && t.onDial > 0) scope.launch { loadTranscript(t) }
        }
    }

    private fun build(j: JsonObject): Msg = Msg(j["id"].text, j).also { fillParts(it, j) }

    private fun fillParts(m: Msg, j: JsonObject) {
        m.from = j
        val was = m.parts.toList()
        val open = j["type"].text == "assistant" && j.path("time", "completed").long == 0L
        val nth = HashMap<String, Int>()
        /**
         * OpenCode's record has the words of a paragraph, or of a thought, only once it is finished. Those of one that is
         * still being written are what the gateway heard of it ("ocw"), or else what was heard here before.
         */
        fun Part.words(c: JsonObject) {
            val nr = nth.merge(kind, 1, Int::plus)!! - 1
            text = c["text"].text
            val added = c["ocw"].obj
            whole = added == null && (text.isNotEmpty() || !open)
            if (whole) return
            if (added == null) { gap = true; was.filter { it.kind == kind }.getOrNull(nr)?.let { text = it.text } }
            else { upTo = added["upTo"].text; if (!added["whole"].bool) text = "$GAP $text" }
        }
        val parts = j["content"].arr.mapNotNull { it.obj }.map { c ->
            when (c["type"].text) {
                "tool" -> Part("tool", c["id"].text).apply {
                    name = c["name"].text
                    val st = c["state"].obj
                    status = st["status"].text
                    val inp = st?.get("input")
                    if (status == "streaming") { inputText = inp.text; gap = true } else input = inp
                    content = st["content"].arr
                    metadata = st["metadata"].obj
                    error = st.path("error", "message").text.ifEmpty { st["error"].text }
                    failure = st["error"].obj
                    started = c.path("time", "created").long
                    ended = c.path("time", "completed").long
                    done = status == "completed" || status == "error"
                }
                // A file the answer itself carries (a picture, a recording, a document), beside the ones a tool
                // returns: kept whole, so the transcript can show it where it belongs.
                "file" -> Part("file").apply { input = c; text = c["name"].text; done = true }
                "reasoning" -> Part("reasoning").apply {
                    words(c)
                    started = c.path("time", "created").long
                    ended = c.path("time", "completed").long
                    done = true
                }
                else -> Part("text").apply { words(c); done = true }
            }
        }
        m.parts.clear()
        m.parts.addAll(parts)
    }

    /**
     * Merges a freshly fetched tail into the transcript without disturbing live streaming. [anew]: it was not heard
     * without a break, so what is read counts, for a message still being written as well.
     */
    private fun merge(t: Transcript, incoming: List<JsonObject>, anew: Boolean) {
        if (incoming.isEmpty()) return
        val byId = t.items.associateBy { it.id }
        for (j in incoming) {
            val id = j["id"].text
            val existing = byId[id]
            if (existing == null) {
                val m = build(j)
                // keep chronological order (ids are time-sortable)
                val idx = t.items.indexOfFirst { it.id > id }
                if (idx < 0) t.items.add(m) else t.items.add(idx, m)
            } else {
                // The very same as what is shown: its rows stay as they are, instead of every one being made anew.
                if (!existing.live && existing.from == j) continue
                val completed = j.path("time", "completed").long > 0 || j["type"].text != "assistant"
                existing.json = j
                if (completed || anew || !existing.live) {
                    existing.live = false
                    fillParts(existing, j)
                }
            }
        }
        // Drop local placeholders the server no longer has (reverted / replaced).
        val first = incoming.first()["id"].text
        val ids = incoming.map { it["id"].text }.toSet()
        t.items.removeAll { it.id >= first && it.id !in ids && (anew || !it.live) }
    }

    private fun scheduleRefetch(t: Transcript, delayMs: Long = 250) {
        if (!t.loaded) return
        t.refetch?.cancel()
        t.refetch = scope.launch {
            delay(delayMs)
            runCatching { fetchTail(t) }
        }
    }

    private fun liveMsg(t: Transcript, id: String, seed: JsonObject? = null): Msg {
        t.find(id)?.let { if (!it.live) it.live = true; return it }
        val j = seed ?: jsonOf("id" to id, "type" to "assistant", "time" to mapOf("created" to System.currentTimeMillis()))
        val m = Msg(id, j)
        m.live = true
        t.items.add(m)
        return m
    }

    private fun nth(m: Msg, kind: String, ordinal: Int): Part {
        var n = 0
        for (p in m.parts) if (p.kind == kind) {
            if (n == ordinal) return p
            n++
        }
        // Ones before it that nobody heard of: known is only that they are there.
        while (n++ < ordinal) m.parts.add(Part(kind).apply { done = true; gap = true })
        return Part(kind).apply { started = System.currentTimeMillis(); gap = true }.also { m.parts.add(it) }
    }

    private fun tool(m: Msg, id: String): Part = m.parts.lastOrNull { it.kind == "tool" && it.id == id }
        ?: Part("tool", id).also { it.started = System.currentTimeMillis(); it.status = "streaming"; it.gap = true; m.parts.add(it) }

    // ----------------------------------------------------------------- events

    /**
     * Words as they stream in, put on the dial together a few times a second: each time they are, the paragraph they are
     * in is worked out and laid out anew, and forty times a second of that is more than anybody reads.
     */
    private class Words(val part: Part, val input: Boolean) { val text = StringBuilder() }
    private val streamed = ArrayList<Words>()
    private var showing: Job? = null
    /** When the first of [streamed] came. */
    private var waitingSince = 0L

    private fun stream(p: Part, input: Boolean, said: String) {
        val words = if (p.gap && !input) "${if (p.text.isEmpty()) "" else " "}$GAP $said" else said
        p.gap = false
        if (streamed.isEmpty()) waitingSince = System.nanoTime()
        (streamed.firstOrNull { it.part === p && it.input == input } ?: Words(p, input).also { streamed.add(it) }).text.append(words)
        if (showing?.isActive != true) showing = scope.launch { delay(if (paced) STREAM_MS + FRAME_SLACK_MS else STREAM_MS); showWords() }
    }

    private fun showWords() {
        showing?.cancel()
        for (w in streamed) if (w.input) w.part.inputText = joined(w.part.inputText, w.text) else w.part.text = joined(w.part.text, w.text)
        streamed.clear()
    }

    /** Both in one go: written so far is long, and is copied once. */
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun joined(all: String, more: CharSequence): String = (all as java.lang.String).concat(more.toString())

    /** Something on the dial is drawn anew a few times a second, and says so here just before ([onStep]). */
    @Volatile internal var paced = false

    /** The dial is about to be drawn anyway: words that have waited for about their time come with it, and not in a frame of their own. */
    internal fun onStep() {
        if (streamed.isNotEmpty() && System.nanoTime() - waitingSince >= (STREAM_MS - FRAME_SLACK_MS) * 1_000_000) showWords()
    }

    /**
     * What an event does to its conversation. While that is being read it waits: what is read is older. One that is not
     * held here is not told: it is read when it is looked at.
     */
    private fun inTalk(session: String, change: (Transcript) -> Unit) {
        val t = transcripts[session] ?: return
        val heard = t.heard
        if (heard != null) heard.add(change) else if (t.loaded) change(t)
    }

    private fun onEvent(ev: JsonObject) {
        val type = ev["type"].text
        val d = ev["data"].obj ?: return
        // Whatever is not more words comes after the ones before it.
        if (streamed.isNotEmpty() && !type.endsWith(".delta")) showWords()
        val sid = d["sessionID"].text
        // Everything below that changes `busy`, `permissions` or `forms` (keep in step with the handlers).
        if (type.startsWith("permission.") || type.startsWith("form.") || type.startsWith("session.execution.") ||
            type.startsWith("session.step.") || type == "session.status" || type == "session.idle"
        ) { stateEvents++; lastStateEventAt = System.currentTimeMillis(); heardAt = lastStateEventAt }
        if (type.startsWith("session.") || type.startsWith("permission.") || type.startsWith("form.")) lastLiveActivityAt = System.currentTimeMillis()
        when {
            type.startsWith("session.text.") || type.startsWith("session.reasoning.") -> inTalk(sid) { t ->
                val m = liveMsg(t, d["assistantMessageID"].text)
                val kind = if (type.startsWith("session.text.")) "text" else "reasoning"
                val p = nth(m, kind, d["ordinal"].long.toInt())
                when (type.substringAfterLast('.')) {
                    "started" -> if (p.text.isEmpty()) p.gap = false
                    "delta" -> {
                        // Said before what is held of it was read.
                        if (p.whole || (p.upTo.isNotEmpty() && ev["id"].text <= p.upTo)) return@inTalk
                        if (p.done) p.done = false
                        // A live thought knows when it began, so its row can say how long it has been thinking.
                        if (p.started == 0L) p.started = System.currentTimeMillis()
                        stream(p, false, d["delta"].text)
                    }
                    "ended" -> {
                        p.text = d["text"].text.ifEmpty { p.text }
                        p.whole = true
                        p.done = true
                        p.ended = System.currentTimeMillis()
                    }
                }
            }
            type.startsWith("session.tool.") -> inTalk(sid) { t ->
                val m = liveMsg(t, d["assistantMessageID"].text)
                val p = tool(m, d["id"].text)
                when (type.removePrefix("session.tool.")) {
                    "input.started" -> { p.name = d["name"].text; p.status = "streaming"; p.gap = p.inputText.isNotEmpty() }
                    // Its beginning was not heard: half an order cannot be read, the whole of it comes in a moment.
                    "input.delta" -> if (!p.gap) stream(p, true, d["delta"].text)
                    "input.ended" -> p.inputText = d["text"].text.ifEmpty { p.inputText }
                    "called" -> { p.input = d["input"]; p.status = "running" }
                    "progress" -> p.metadata = d["metadata"].obj ?: p.metadata
                    "success" -> {
                        p.content = d["content"].arr
                        p.metadata = d["metadata"].obj ?: p.metadata
                        p.status = "completed"; p.done = true; p.ended = System.currentTimeMillis()
                    }
                    "failed" -> {
                        p.error = d.path("error", "message").text.ifEmpty { d["error"].text.ifEmpty { "Failed" } }
                        p.failure = d["error"].obj
                        p.metadata = d["metadata"].obj ?: p.metadata
                        p.content = d["content"].arr
                        p.status = "error"; p.done = true; p.ended = System.currentTimeMillis()
                    }
                }
            }
            type == "session.step.started" -> {
                busy[sid] = "busy"
                transcripts[sid]?.queue = ""
                inTalk(sid) { t ->
                    liveMsg(
                        t, d["assistantMessageID"].text,
                        jsonOf(
                            "id" to d["assistantMessageID"].text, "type" to "assistant", "agent" to d["agent"].text,
                            "model" to d["model"], "time" to mapOf("created" to d["started"].long),
                        ),
                    )
                }
            }
            type == "session.step.ended" || type == "session.step.failed" -> inTalk(sid) { t ->
                t.find(d["assistantMessageID"].text)?.live = false
                scheduleRefetch(t)
            }
            type == "session.model.queue" -> {
                val t = transcripts[sid] ?: return
                t.queue = when (d["status"].text) {
                    "queued", "waiting" -> "Queued"
                    "prefilling" -> "Loading context"
                    else -> ""
                }
            }
            type == "session.execution.started" -> { busy[sid] = "busy"; learn(sid); alerts.tryEmit(Alert.Settled(sid)) }
            type == "session.status" -> {
                val s = d.path("status", "type").text.ifEmpty { d["status"].text }
                if (s == "idle") busy.remove(sid) else busy[sid] = s
            }
            type == "session.execution.succeeded" || type == "session.execution.failed" ||
                type == "session.execution.interrupted" || type == "session.idle" -> {
                val wasBusy = busy.remove(sid) != null
                transcripts[sid]?.queue = ""
                inTalk(sid) { t ->
                    t.items.forEach { it.live = false }
                    scheduleRefetch(t, 150)
                    scope.launch { refreshContext(t) }
                }
                scope.launch { refreshSession(sid) }
                // Only a conversation finishing is news for the wearer (no buzz, no notification for a machine
                // session, or for a helper: its conversation goes on and says when it is done).
                if (wasBusy && type != "session.idle") {
                    val end = Alert.Finished(sid, type.removePrefix("session.execution."))
                    if (sessions.any { it.id == sid }) alerts.tryEmit(end)
                    // Not known yet (new, or older than the pages read): decide once it is read what it is.
                    else if (session(sid) == null) scope.launch { refreshSession(sid); if (sessions.any { it.id == sid }) alerts.tryEmit(end) }
                }
            }
            type == "session.usage.updated" -> Unit
            type.startsWith("session.inbox.") -> {
                transcripts[sid]?.let { t ->
                    when (type.removePrefix("session.inbox.")) {
                        "enqueued" -> d["item"].obj?.let { item ->
                            if (t.inbox.none { it["id"].text == d["inboxID"].text }) {
                                t.inbox.add(JsonObject(item + ("id" to kotlinx.serialization.json.JsonPrimitive(d["inboxID"].text))))
                            }
                        }
                        else -> t.inbox.removeAll { it["id"].text == d["inboxID"].text }
                    }
                }
                inTalk(sid) { scheduleRefetch(it) }
            }
            type == "session.created" -> scope.launch { refreshSession(sid) }
            type == "session.renamed" -> session(sid)?.let { s ->
                place(JsonObject(s.json + ("title" to kotlinx.serialization.json.JsonPrimitive(d["title"].text))))
            }
            type == "session.deleted" -> {
                sessions.removeAll { it.id == sid }
                helpers.remove(sid)
                offList.remove(sid)
                transcripts.remove(sid)
                alerts.tryEmit(Alert.Settled(sid))
            }
            type == "session.updated" || type == "session.moved" || type.startsWith("session.model.") ||
                type.startsWith("session.agent.") -> scope.launch { refreshSession(sid) }
            type.startsWith("session.revert.") || type.startsWith("session.compaction.") ||
                type.startsWith("session.context.") -> {
                inTalk(sid) { scheduleRefetch(it) }
                // Whether a step is taken back is the session's to say (the menu offers to put it back).
                if (type.startsWith("session.revert.")) scope.launch { refreshSession(sid) }
            }
            type == "permission.asked" -> {
                if (permissions.none { it["id"].text == d["id"].text }) permissions.add(d)
                asked?.add(d["id"].text)
                tell(d["id"].text, Alert.Permission(sid))
            }
            type == "permission.replied" -> answered(d["requestID"].text.ifEmpty { d["id"].text }, sid)
            type == "form.created" -> {
                val f = d["form"].obj ?: d
                if (usableRequest(f, true) && forms.none { it["id"].text == f["id"].text }) forms.add(f)
                asked?.add(f["id"].text)
                tell(f["id"].text, Alert.Form(f["sessionID"].text))
            }
            type == "form.replied" || type == "form.cancelled" -> answered(d["formID"].text.ifEmpty { d["id"].text.ifEmpty { d.path("form", "id").text } }, sid)
            type.startsWith("shell.") -> {
                val info = d["info"].obj
                val id = info["id"].text.ifEmpty { d["id"].text }
                if (id.isNotEmpty()) {
                    // Removed from the PC (retention, or deleted): kept as ended ("gone"), never read as running again.
                    if (type == "shell.deleted" || type == "shell.removed") shells[id]?.let { old ->
                        shells[id] = JsonObject(old + ("status" to kotlinx.serialization.json.JsonPrimitive(if (jobRunning(old)) "killed" else old["status"].text.let { s -> if (s == "exited" || s == "timeout") s else "gone" })))
                    }
                    else if (info != null) { putShell(info, d["location"].obj?.get("directory").text.ifEmpty { null }); trimShells() }
                    else shells[id]?.let { old ->
                        // An event without the whole record (exited, stopped): what it says is folded in.
                        val st = d["status"].text.ifEmpty { if (type == "shell.exited") "exited" else "" }
                        if (st.isNotEmpty()) shells[id] = JsonObject(old + ("status" to kotlinx.serialization.json.JsonPrimitive(st)) +
                            listOf("exit", "signal").mapNotNull { k -> (d[k] as? kotlinx.serialization.json.JsonPrimitive)?.let { k to it } }.toMap())
                    }
                }
            }
            type == "tui.toast.show" -> d["message"].text.let { m -> toast(io.ocwatch.app.ui.plain(m).ifEmpty { m }) }
            else -> if (sid.isNotEmpty() && type.startsWith("session.")) inTalk(sid) { if (busy[sid] == null) scheduleRefetch(it, 400) }
        }
    }

    // ---------------------------------------------------------------- actions

    suspend fun createSession(directory: String?): String {
        val body = if (directory.isNullOrEmpty()) jsonOf("metadata" to mapOf("client" to "watch"))
        else jsonOf("location" to mapOf("directory" to directory), "metadata" to mapOf("client" to "watch"))
        val j = api.post("/api/session", body)["data"].obj ?: throw ApiException(500, "", "Could not start a session")
        if (session(j["id"].text) == null) place(j)
        return j["id"].text
    }

    suspend fun prompt(
        sessionId: String,
        text: String,
        delivery: String? = null,
        files: List<JsonObject> = emptyList(),
        agents: List<String> = emptyList(),
        /** Extra marks on the message: which card a tapped answer came from, and so on. */
        metadata: Map<String, Any?> = emptyMap(),
    ) {
        api.post(
            "/api/session/$sessionId/prompt",
            jsonOf(
                "text" to text,
                "delivery" to delivery,
                "files" to files.ifEmpty { null },
                "agents" to agents.map { mapOf("name" to it) }.ifEmpty { null },
                "metadata" to (mapOf<String, Any?>("opencode.interactive" to mapOf("client" to "watch", "sessionID" to sessionId)) + metadata),
            ),
        )
        busy[sessionId] = busy[sessionId] ?: "busy"
        transcripts[sessionId]?.let { scheduleRefetch(it, 200) }
    }

    suspend fun interrupt(sessionId: String) {
        api.post("/api/session/$sessionId/interrupt", null, mapOf("resume" to "true"))
    }

    suspend fun replyPermission(req: JsonObject, decision: String, message: String? = null) {
        api.post("/api/session/${req["sessionID"].text}/permission/${req["id"].text}/reply", jsonOf("decision" to decision, "message" to message))
        answered(req["id"].text, req["sessionID"].text)
    }

    suspend fun replyForm(form: JsonObject, answer: Map<String, Any?>) {
        api.post("/api/session/${form["sessionID"].text}/form/${form["id"].text}/reply", jsonOf("answer" to answer))
        answered(form["id"].text, form["sessionID"].text)
    }

    suspend fun cancelForm(form: JsonObject) {
        api.delete("/api/session/${form["sessionID"].text}/form/${form["id"].text}")
        answered(form["id"].text, form["sessionID"].text)
    }

    /** Request [id] of [sessionId] does not wait any more: answered, here or on the PC, or taken back. */
    private fun answered(id: String, sessionId: String) {
        permissions.removeAll { it["id"].text == id }
        forms.removeAll { it["id"].text == id }
        alerts.tryEmit(Alert.Settled(sessionId))
    }

    /**
     * Whether what the wearer was told of session [id] is no news any more: what it [asks] was answered; that it ended
     * is not true any more, or it was deleted. Asked for when that is known ([Alert.Settled]), not before the PC was read.
     */
    suspend fun isSettled(id: String, asks: Boolean): Boolean =
        if (asks) pendingFor(id) == 0
        else busy.containsKey(id) || session(id) == null && (runCatching { api.data("/api/session/$id") }.exceptionOrNull() as? ApiException)?.status == 404

    fun pendingFor(sessionId: String): Int =
        permissions.count { it["sessionID"].text == sessionId } + forms.count { it["sessionID"].text == sessionId }

    /** Requests waiting in conversation [rootId] or any of its helpers (a subagent asking leaves its conversation waiting). */
    fun pendingIn(rootId: String): Int =
        permissions.count { rootOf(it["sessionID"].text) == rootId } + forms.count { rootOf(it["sessionID"].text) == rootId }

    fun isHidden(msg: Msg): Boolean = msg.json["hidden"].bool
}

/** A background command still going (OpenCode: running, then exited / timeout / killed). */
fun jobRunning(info: JsonObject): Boolean = info["status"].text.let { it == "running" || it.isEmpty() }
