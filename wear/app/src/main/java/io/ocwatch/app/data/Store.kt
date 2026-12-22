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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What is kept of the newest conversations between runs: what a row of the first page shows. */
private const val RECENT_KEPT = 12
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
class Part(val kind: String, val id: String = "") {
    var text by mutableStateOf("")
    var done by mutableStateOf(false)

    // tool
    var name by mutableStateOf("")
    var status by mutableStateOf("") // streaming | running | completed | error
    var input by mutableStateOf<JsonElement?>(null)
    var inputText by mutableStateOf("")
    var content by mutableStateOf<List<JsonElement>>(emptyList())
    var metadata by mutableStateOf<JsonObject?>(null)
    var error by mutableStateOf("")
    /** The whole error of a failed call, as OpenCode wrote it down (code, detail, debug id). */
    var failure by mutableStateOf<JsonObject?>(null)
    var started by mutableStateOf(0L)
    var ended by mutableStateOf(0L)
}

class Msg(val id: String, json: JsonObject) {
    var json by mutableStateOf(json)
    val parts = mutableStateListOf<Part>()
    val type: String get() = json["type"].text
    val created: Long get() = json.path("time", "created").long
    var live by mutableStateOf(false)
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
    var revision by mutableIntStateOf(0)
    val inbox = mutableStateListOf<JsonObject>()
    internal var refetch: Job? = null
    fun find(id: String): Msg? = items.lastOrNull { it.id == id }
}

enum class Conn { Offline, Connecting, Online }

// ------------------------------------------------------------------- store

class Store(val api: Api, val link: Link) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var conn by mutableStateOf(Conn.Offline)
    var connError by mutableStateOf("")
    var hostName by mutableStateOf("")
    var serverVersion by mutableStateOf("")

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
    private val keepTranscripts = 10

    /** Things the UI should surface right away (new permission, finished run). */
    val alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    val toasts = MutableSharedFlow<String>(extraBufferCapacity = 16)

    sealed class Alert {
        data class Permission(val sessionId: String) : Alert()
        data class Form(val sessionId: String) : Alert()
        data class Finished(val sessionId: String, val ok: Boolean) : Alert()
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
        while (transcripts.size > keepTranscripts) { transcripts.remove(transcripts.keys.first()); changed = true }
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

    /** Runs an action and reports failures to the user instead of crashing. */
    /** When the wearer last did something that may start work on the PC (sending, answering, opening). */
    @Volatile var lastActionAt = 0L

    fun act(label: String = "", block: suspend () -> Unit): Job = scope.launch {
        lastActionAt = System.currentTimeMillis()
        try {
            block()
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
                else -> e.message ?: "Request failed (${e.status})"
            }
            is java.net.SocketTimeoutException -> "The PC took too long"
            is java.io.IOException -> "Network dropped"
            else -> e.message ?: e.toString()
        }
        return if (label.isEmpty()) base else "$label: $base"
    }

    // ----------------------------------------------------------- connection

    /** Now, not at the end of a pause between tries: the wearer has just opened the app, or the PC has just answered. */
    fun connectNow() {
        if (conn != Conn.Online) { eventJob?.cancel(); eventJob = null }
        connect()
    }

    fun connect() {
        if (eventJob?.isActive == true) return
        // Coming up is connecting, not offline: red is said only once it has had its time.
        conn = Conn.Connecting
        eventJob = scope.launch {
            var backoff = 500L
            var upAt = android.os.SystemClock.elapsedRealtime()
            while (isActive) {
                if (link.baseUrl() == null) {
                    conn = if (android.os.SystemClock.elapsedRealtime() - upAt > io.ocwatch.app.net.COMING_UP_MS) Conn.Offline else Conn.Connecting
                    delay(150)
                    continue
                }
                upAt = android.os.SystemClock.elapsedRealtime()
                conn = if (conn == Conn.Online) Conn.Online else Conn.Connecting
                refreshIncomplete = true
                // A new connection: whatever the previous one was still reading must not commit.
                generation++
                stateRetry?.cancel()
                try {
                    val status = api.get("/watch/status")
                    hostName = status["host"].text
                    serverVersion = status.path("opencode", "version").text
                    if (status["opencode"].obj == null) throw ApiException(502, "opencode_unreachable", "OpenCode is not running on the PC")
                    // Subscribe first, then take the snapshot: anything that happens while the snapshot is read
                    // waits in the stream's buffer and is applied after it, so nothing falls in between.
                    var synced = false
                    // Bounded: if the snapshot takes so long that this fills, the stream closes and the next round
                    // starts again with a fresh snapshot (nothing is lost, the watch's memory is not at risk).
                    api.events().collect { ev ->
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
        refreshSessions()
        refreshState()
        // Reload transcripts that are on screen so nothing is missed across a reconnect.
        transcripts.values.filter { it.loaded }.forEach { scheduleRefetch(it, 0) }
        // One that could not be read before the PC was reached is read now, without being asked again.
        transcripts.values.filter { !it.loaded && it.error.isNotEmpty() }.forEach { scope.launch { loadTranscript(it) } }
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
            busy.clear()
            active.forEach { (id, v) -> busy[id] = v["type"].text.ifEmpty { v["status"].text.ifEmpty { "busy" } } }
            // A working session not known yet may be a helper: learn whose it is, so it shows inside its conversation.
            busy.keys.filter { session(it) == null }.take(12).forEach { learn(it) }
            busy.keys.filter { session(it) != null }.forEach { learnOwners(it) }
            // A command seen running before the link dropped may have ended unseen: read again how each stands, or a
            // conversation would look at work on the home page for good.
            recheckJobs()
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
        for (dir in dirs) {
            // Commands already running there (an idle conversation can have one in the background): the home page
            // shows that conversation at work without it being opened first.
            runCatching { api.data("/api/shell", api.loc(dir)).arr.mapNotNull { it.obj } }.getOrNull()?.forEach {
                putShell(it, dir)
                // Its conversation may be older than the pages read: learn it (and its owners) so the work shows.
                val sid = it.path("metadata", "sessionID").text
                if (sid.isNotEmpty()) { if (session(sid) == null) learn(sid) else learnOwners(sid) }
            }
            val p = runCatching { list("/api/permission/request", dir) }.onFailure { failedDirs.add(dir) }.getOrNull()
            val f = runCatching { list("/api/form", dir) }.onFailure { failedDirs.add(dir) }.getOrNull()
            if (p != null && f != null) { perms.addAll(p); fms.addAll(f); dir?.let { readDirs.add(it) } }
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
        }
        refreshIncomplete = failed
        if (failed) scheduleStateRetry()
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
        if (t.loading || (t.loaded && !force)) return
        t.loading = true
        // Opened by id while not in the list (a machine session, or one past the pages read): learn its title and folder.
        if (session(t.sessionId) == null) scope.launch { refreshSession(t.sessionId) }
        try {
            fetchTail(t)
            t.loaded = true
            t.error = ""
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
        } catch (e: Exception) {
            t.error = describe(e)
        } finally {
            t.loading = false
        }
    }

    suspend fun refreshContext(t: Transcript) {
        runCatching {
            val u = api.data("/api/experimental/session/${t.sessionId}/context-usage")
            t.contextUsed = u["used"].long
            t.contextWindow = u["window"].long
        }
    }

    private suspend fun fetchTail(t: Transcript) {
        val r = api.get("/api/session/${t.sessionId}/message", mapOf("limit" to "30", "order" to "desc"))
        val incoming = r["data"].arr.mapNotNull { it.obj }.reversed()
        if (!t.loaded) t.olderCursor = r.path("cursor", "next").text.ifEmpty { null }.takeIf { incoming.size >= 30 }
        merge(t, incoming)
    }

    suspend fun loadOlder(t: Transcript) {
        val cur = t.olderCursor ?: return
        if (t.loading) return
        t.loading = true
        try {
            val r = api.get("/api/session/${t.sessionId}/message", mapOf("limit" to "30", "cursor" to cur))
            val older = r["data"].arr.mapNotNull { it.obj }.reversed()
            val known = t.items.map { it.id }.toSet()
            t.items.addAll(0, older.filter { it["id"].text !in known }.map { build(it) })
            t.olderCursor = r.path("cursor", "next").text.ifEmpty { null }.takeIf { older.isNotEmpty() }
        } catch (e: Exception) {
            toast(describe(e))
        } finally {
            t.loading = false
        }
    }

    private fun build(j: JsonObject): Msg = Msg(j["id"].text, j).also { fillParts(it, j) }

    private fun fillParts(m: Msg, j: JsonObject) {
        val parts = j["content"].arr.mapNotNull { it.obj }.map { c ->
            when (c["type"].text) {
                "tool" -> Part("tool", c["id"].text).apply {
                    name = c["name"].text
                    val st = c["state"].obj
                    status = st["status"].text
                    val inp = st?.get("input")
                    if (status == "streaming") inputText = inp.text else input = inp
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
                    text = c["text"].text
                    started = c.path("time", "created").long
                    ended = c.path("time", "completed").long
                    done = true
                }
                else -> Part("text").apply { text = c["text"].text; done = true }
            }
        }
        m.parts.clear()
        m.parts.addAll(parts)
    }

    /** Merges a freshly fetched tail into the transcript without disturbing live streaming. */
    private fun merge(t: Transcript, incoming: List<JsonObject>) {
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
                val completed = j.path("time", "completed").long > 0 || j["type"].text != "assistant"
                existing.json = j
                if (completed || !existing.live) {
                    existing.live = false
                    fillParts(existing, j)
                }
            }
        }
        // Drop local placeholders the server no longer has (reverted / replaced).
        val first = incoming.first()["id"].text
        val ids = incoming.map { it["id"].text }.toSet()
        t.items.removeAll { it.id >= first && it.id !in ids && !it.live }
        t.revision++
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
        t.find(id)?.let { it.live = true; return it }
        val j = seed ?: jsonOf("id" to id, "type" to "assistant", "time" to mapOf("created" to System.currentTimeMillis()))
        val m = Msg(id, j)
        m.live = true
        t.items.add(m)
        t.revision++
        return m
    }

    private fun nth(m: Msg, kind: String, ordinal: Int): Part {
        var n = 0
        for (p in m.parts) if (p.kind == kind) {
            if (n == ordinal) return p
            n++
        }
        val p = Part(kind)
        p.started = System.currentTimeMillis()
        m.parts.add(p)
        return p
    }

    private fun tool(m: Msg, id: String): Part = m.parts.lastOrNull { it.kind == "tool" && it.id == id }
        ?: Part("tool", id).also { it.started = System.currentTimeMillis(); it.status = "streaming"; m.parts.add(it) }

    // ----------------------------------------------------------------- events

    private fun onEvent(ev: JsonObject) {
        val type = ev["type"].text
        val d = ev["data"].obj ?: return
        val sid = d["sessionID"].text
        // Everything below that changes `busy`, `permissions` or `forms` (keep in step with the handlers).
        if (type.startsWith("permission.") || type.startsWith("form.") || type.startsWith("session.execution.") ||
            type.startsWith("session.step.") || type == "session.status" || type == "session.idle"
        ) { stateEvents++; lastStateEventAt = System.currentTimeMillis() }
        if (type.startsWith("session.") || type.startsWith("permission.") || type.startsWith("form.")) lastLiveActivityAt = System.currentTimeMillis()
        when {
            type.startsWith("session.text.") || type.startsWith("session.reasoning.") -> {
                val t = transcripts[sid]?.takeIf { it.loaded } ?: return
                val m = liveMsg(t, d["assistantMessageID"].text)
                val kind = if (type.startsWith("session.text.")) "text" else "reasoning"
                val p = nth(m, kind, d["ordinal"].long.toInt())
                when (type.substringAfterLast('.')) {
                    "delta" -> {
                        // A live thought knows when it began, so its row can say how long it has been thinking.
                        if (p.started == 0L) p.started = System.currentTimeMillis()
                        p.text += d["delta"].text
                    }
                    "ended" -> {
                        p.text = d["text"].text.ifEmpty { p.text }
                        p.done = true
                        p.ended = System.currentTimeMillis()
                    }
                }
                t.revision++
            }
            type.startsWith("session.tool.") -> {
                val t = transcripts[sid]?.takeIf { it.loaded } ?: return
                val m = liveMsg(t, d["assistantMessageID"].text)
                val p = tool(m, d["id"].text)
                when (type.removePrefix("session.tool.")) {
                    "input.started" -> { p.name = d["name"].text; p.status = "streaming" }
                    "input.delta" -> p.inputText += d["delta"].text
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
                t.revision++
            }
            type == "session.step.started" -> {
                busy[sid] = "busy"
                val t = transcripts[sid]?.takeIf { it.loaded } ?: return
                liveMsg(
                    t, d["assistantMessageID"].text,
                    jsonOf(
                        "id" to d["assistantMessageID"].text, "type" to "assistant", "agent" to d["agent"].text,
                        "model" to d["model"], "time" to mapOf("created" to d["started"].long),
                    ),
                )
                t.queue = ""
            }
            type == "session.step.ended" || type == "session.step.failed" -> {
                val t = transcripts[sid]?.takeIf { it.loaded } ?: return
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
            type == "session.execution.started" -> { busy[sid] = "busy"; learn(sid) }
            type == "session.status" -> {
                val s = d.path("status", "type").text.ifEmpty { d["status"].text }
                if (s == "idle") busy.remove(sid) else busy[sid] = s
            }
            type == "session.execution.succeeded" || type == "session.execution.failed" ||
                type == "session.execution.interrupted" || type == "session.idle" -> {
                val wasBusy = busy.remove(sid) != null
                transcripts[sid]?.let { t ->
                    t.queue = ""
                    t.items.forEach { it.live = false }
                    scheduleRefetch(t, 150)
                    scope.launch { refreshContext(t) }
                }
                scope.launch { refreshSession(sid) }
                // Only a conversation finishing is news for the wearer (no buzz, no notification for a machine
                // session, or for a helper: its conversation goes on and says when it is done).
                if (wasBusy && type != "session.idle") {
                    val ok = type.endsWith("succeeded")
                    if (sessions.any { it.id == sid }) alerts.tryEmit(Alert.Finished(sid, ok))
                    // Not known yet (new, or older than the pages read): decide once it is read what it is.
                    else if (session(sid) == null) scope.launch { refreshSession(sid); if (sessions.any { it.id == sid }) alerts.tryEmit(Alert.Finished(sid, ok)) }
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
                    scheduleRefetch(t)
                }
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
            }
            type == "session.updated" || type == "session.moved" || type.startsWith("session.model.") ||
                type.startsWith("session.agent.") -> scope.launch { refreshSession(sid) }
            type.startsWith("session.revert.") || type.startsWith("session.compaction.") ||
                type.startsWith("session.context.") -> {
                transcripts[sid]?.let { scheduleRefetch(it) }
                // Whether a step is taken back is the session's to say (the menu offers to put it back).
                if (type.startsWith("session.revert.")) scope.launch { refreshSession(sid) }
            }
            type == "permission.asked" -> {
                if (permissions.none { it["id"].text == d["id"].text }) permissions.add(d)
                alerts.tryEmit(Alert.Permission(sid))
            }
            type == "permission.replied" -> permissions.removeAll { it["id"].text == d["requestID"].text || it["id"].text == d["id"].text }
            type == "form.created" -> {
                val f = d["form"].obj ?: d
                if (usableRequest(f, true) && forms.none { it["id"].text == f["id"].text }) forms.add(f)
                alerts.tryEmit(Alert.Form(f["sessionID"].text))
            }
            type == "form.replied" || type == "form.cancelled" -> {
                val id = d["formID"].text.ifEmpty { d["id"].text.ifEmpty { d.path("form", "id").text } }
                forms.removeAll { it["id"].text == id }
            }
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
            else -> if (sid.isNotEmpty() && type.startsWith("session.")) transcripts[sid]?.let { if (it.loaded && busy[sid] == null) scheduleRefetch(it, 400) }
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
        permissions.removeAll { it["id"].text == req["id"].text }
    }

    suspend fun replyForm(form: JsonObject, answer: Map<String, Any?>) {
        api.post("/api/session/${form["sessionID"].text}/form/${form["id"].text}/reply", jsonOf("answer" to answer))
        forms.removeAll { it["id"].text == form["id"].text }
    }

    suspend fun cancelForm(form: JsonObject) {
        api.delete("/api/session/${form["sessionID"].text}/form/${form["id"].text}")
        forms.removeAll { it["id"].text == form["id"].text }
    }

    fun pendingFor(sessionId: String): Int =
        permissions.count { it["sessionID"].text == sessionId } + forms.count { it["sessionID"].text == sessionId }

    /** Requests waiting in conversation [rootId] or any of its helpers (a subagent asking leaves its conversation waiting). */
    fun pendingIn(rootId: String): Int =
        permissions.count { rootOf(it["sessionID"].text) == rootId } + forms.count { rootOf(it["sessionID"].text) == rootId }

    fun isHidden(msg: Msg): Boolean = msg.json["hidden"].bool
}

/** A background command still going (OpenCode: running, then exited / timeout / killed). */
fun jobRunning(info: JsonObject): Boolean = info["status"].text.let { it == "running" || it.isEmpty() }
