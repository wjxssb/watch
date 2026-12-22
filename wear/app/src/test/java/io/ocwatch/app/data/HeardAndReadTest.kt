package io.ocwatch.app.data

import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.ConnectivityManager
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.ocwatch.app.net.Api
import io.ocwatch.app.net.LenientJson
import io.ocwatch.app.net.Link
import io.ocwatch.app.net.Prefs
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import io.ocwatch.app.net.toJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The whole way from the PC to a conversation on the watch, against a small PC of the test's own that writes away while
 * the watch connects, reads, loses its connection, or is ended and started again. Whatever came in between, the
 * conversation is what the PC has; and where the PC cannot say what was missed, that is marked.
 */
class HeardAndReadTest {
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }.asCoroutineDispatcher()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) @Before fun before() = Dispatchers.setMain(main)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) @After fun after() = Dispatchers.resetMain()

    @Test fun `with a gateway that knows what is being written nothing is missing`() = many(words = true)
    @Test fun `with one that does not, what is missing is marked`() = many(words = false)

    private fun many(words: Boolean) = runBlocking(Dispatchers.IO) {
        val wrong = (1..32).map { seed -> async { Run(seed, words).go() } }.awaitAll().filterNotNull()
        assertEquals(emptyList<String>(), wrong)
    }

    // ------------------------------------------------------------------ the PC

    /** One piece of an answer: what was said of it, and what OpenCode's record has of it. */
    private class Piece(val kind: String, val id: String, val nr: Int, /** The gateway began to listen after its first word. */ val half: Boolean) {
        val said = StringBuilder()
        private val heard get() = if (half) said.substring(said.indexOf(" ") + 1) else said.toString()
        var last = ""
        var state = if (kind == "tool") "streaming" else "open"
        val over get() = state == "completed" || state == "done"
        fun json(words: Boolean): Any = if (kind == "tool") mapOf(
            "type" to "tool", "id" to id, "name" to "bash", "time" to mapOf("created" to 1),
            "state" to mapOf("status" to state, "input" to if (state == "streaming") "" else mapOf("command" to said.toString()), "content" to if (over) listOf(mapOf("type" to "text", "text" to "out $id")) else null),
        ) else mapOf(
            "type" to kind, "text" to if (over) said.toString() else if (words) heard else "",
            "ocw" to if (!over && words && !(half && heard.isEmpty())) mapOf("upTo" to last, "whole" to !half) else null,
        )
    }

    private class Message(val id: String, val pieces: ArrayList<Piece> = ArrayList(), var over: Boolean = false)

    private class Pc(val r: Random, val words: Boolean) {
        val messages = ArrayList<Message>()
        /** Questions waiting for the wearer, each asked by a conversation of its own. */
        val asks = LinkedHashMap<String, String>()
        var running = false
        private var ids = 0
        init { before(r.nextInt(75)) }

        /** So many messages more, finished long since. */
        private fun before(many: Int) = repeat(many) {
            messages.add(Message("msg_%05d".format(messages.size), over = true).apply { pieces.add(Piece("text", "", 0, false).apply { said.append("old $id"); state = "done" }) })
        }
        private val streams = CopyOnWriteArrayList<LinkedBlockingQueue<String>>()
        private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { executor = threads; createContext("/") { answer(it) }; start() }
        val port get() = server.address.port
        fun end() { drop(); server.stop(0); threads.shutdownNow() }
        fun drop() = streams.forEach { streams.remove(it); it.put("") }

        /** The watch hears nothing any more; and much may have been said before it listens again. */
        fun drop(much: Boolean) = synchronized(this) {
            drop()
            if (much) {
                messages.lastOrNull()?.apply { over = true; pieces.filter { !it.over }.forEach { it.state = if (it.kind == "tool") "completed" else "done" } }
                before(160)
            }
        }

        private fun nap(most: Int) = Thread.sleep(synchronized(this) { r.nextInt(most) }.toLong())

        private fun answer(x: HttpExchange) = runCatching {
            val path = x.requestURI.path
            if (path == "/api/event") {
                val mine = LinkedBlockingQueue<String>()
                synchronized(this) { mine.put("""{"id":"evt_0","type":"server.connected","data":{}}"""); streams.add(mine) }
                x.responseHeaders.add("content-type", "text/event-stream")
                x.sendResponseHeaders(200, 0)
                x.responseBody.use { out ->
                    while (true) {
                        val said = mine.take().ifEmpty { break }
                        if (synchronized(this) { r.nextInt(4) } == 0) nap(4)
                        out.write("data: $said\n\n".toByteArray()); out.flush()
                    }
                }
                return@runCatching
            }
            nap(4)
            val body = toJson(synchronized(this) {
                when {
                    path == "/api/debug/location" -> listOf(mapOf("directory" to "/a"), mapOf("directory" to "/b"))
                    path == "/api/session" -> mapOf("data" to listOf(session()))
                    path == "/api/session/$SES" -> mapOf("data" to session())
                    path == "/api/session/active" -> mapOf("data" to if (running) mapOf(SES to mapOf("type" to "busy")) else emptyMap())
                    path == "/api/session/$SES/message" -> {
                        val from = Regex("cursor=([^&]*)").find(x.requestURI.query.orEmpty())?.groupValues?.get(1)
                        val page = messages.filter { from == null || it.id < from }.reversed().take(30)
                        mapOf("cursor" to mapOf("next" to page.lastOrNull()?.id?.takeIf { it > messages.first().id }), "data" to page.map { m ->
                            mapOf("id" to m.id, "type" to "assistant", "time" to mapOf("created" to 1, "completed" to if (m.over) 2 else null), "content" to m.pieces.map { it.json(words) })
                        })
                    }
                    path == "/api/permission/request" -> mapOf("data" to asks.map { (id, by) -> mapOf("id" to id, "sessionID" to by, "action" to "bash") })
                    else -> mapOf("data" to emptyList<Any>())
                }
            }).toString().toByteArray()
            nap(if (synchronized(this) { r.nextInt(6) } == 0) 80 else 6)      // read, and overtaken by what happens meanwhile
            x.sendResponseHeaders(200, body.size.toLong())
            x.responseBody.use { it.write(body) }
        }.let { }

        private fun session() = mapOf("id" to SES, "title" to "A talk", "directory" to "/a", "time" to mapOf("created" to 1, "updated" to 2))

        private fun tell(type: String, piece: Piece?, vararg more: Pair<String, Any?>) {
            val id = "evt_%012x".format(++ids)
            piece?.last = id
            val said = jsonOf("id" to id, "type" to "session.$type", "data" to mapOf("sessionID" to SES, "assistantMessageID" to messages.lastOrNull()?.id, *more)).toString()
            streams.forEach { it.put(said) }
        }

        private fun ask() {
            val id = "per_${++ids}"; val by = "ses_asks$ids"
            asks[id] = by
            tell("permission.asked", "id" to id, "sessionID" to by, "action" to "bash")
        }

        private fun answered() = asks.keys.random(r).let { tell("permission.replied", "requestID" to it, "sessionID" to asks.remove(it)) }

        private fun tell(type: String, vararg data: Pair<String, Any?>) {
            val said = jsonOf("id" to "evt_%012x".format(++ids), "type" to type, "data" to mapOf(*data)).toString()
            streams.forEach { it.put(said) }
        }

        /** The next thing OpenCode does. */
        fun step() = synchronized(this) {
            if (r.nextInt(25) == 0) { if (asks.size < 4 && r.nextInt(3) > 0) ask() else if (asks.isNotEmpty()) answered() }
            val m = messages.lastOrNull()?.takeIf { !it.over }
            val open = m?.pieces?.firstOrNull { it.kind != "tool" && !it.over }
            val tools = m?.pieces?.filter { it.kind == "tool" && !it.over }.orEmpty()
            when {
                m == null && !running -> { running = true; tell("execution.started", null) }
                m == null && r.nextInt(6) == 0 && messages.isNotEmpty() -> { running = false; tell("execution.succeeded", null) }
                m == null -> { messages.add(Message("msg_%05d".format(messages.size))); tell("step.started", null, "agent" to "build", "started" to 1) }
                open != null -> if (r.nextInt(7) > 0) {
                    val more = "w${ids} "
                    open.said.append(more); tell("${open.kind}.delta", open, "ordinal" to open.nr, "delta" to more)
                } else { open.state = "done"; tell("${open.kind}.ended", open, "ordinal" to open.nr, "text" to open.said.toString()) }
                tools.isNotEmpty() && r.nextInt(3) > 0 -> tools.random(r).let { p ->
                    when {
                        p.state == "running" -> { p.state = "completed"; tell("tool.success", p, "id" to p.id, "content" to listOf(mapOf("type" to "text", "text" to "out ${p.id}"))) }
                        r.nextInt(4) > 0 -> { val more = "c$ids "; p.said.append(more); tell("tool.input.delta", p, "id" to p.id, "delta" to more) }
                        else -> { tell("tool.input.ended", p, "id" to p.id, "text" to p.said.toString()); p.state = "running"; tell("tool.called", p, "id" to p.id, "input" to mapOf("command" to p.said.toString())) }
                    }
                }
                tools.isEmpty() && m.pieces.isNotEmpty() && r.nextInt(4) == 0 -> { m.over = true; tell("step.ended", null) }
                else -> {
                    val kind = listOf("text", "reasoning", "tool").random(r)
                    val p = Piece(kind, if (kind == "tool") "call_$ids" else "", m.pieces.count { it.kind == kind }, half = r.nextInt(6) == 0)
                    m.pieces.add(p)
                    if (kind == "tool") tell("tool.input.started", p, "id" to p.id, "name" to "bash") else tell("$kind.started", p, "ordinal" to p.nr)
                }
            }
        }

        fun work(steps: Int) = repeat(steps) { step(); if (synchronized(this) { r.nextInt(3) } == 0) nap(3) }
    }

    // ------------------------------------------------------------------ the watch

    private class Settings(first: Map<String, Any>) {
        private val held = ConcurrentHashMap(first)
        private inline fun <reified T> fake(crossinline does: (Any, String, Array<out Any?>) -> Any?): T =
            Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { self, m, a -> does(self, m.name, a ?: emptyArray()) } as T
        private val edit: SharedPreferences.Editor = fake { self, name, a ->
            if (name.startsWith("put")) a[1]?.let { held[a[0] as String] = it }
            when (name) { "commit" -> true; "apply" -> null; else -> self }
        }
        val prefs: SharedPreferences = fake { _, name, a -> if (name == "edit") edit else held[a[0]] ?: a[1] }
    }

    private class Watch(port: Int, before: String?) {
        private val settings = Settings(mapOf("mode" to "direct", "targetHost" to "127.0.0.1", "targetPort" to port, "deviceId" to "d", "secret" to "s"))
        private val context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int) = settings.prefs
            override fun getSystemService(name: String): Any = Class.forName("sun.misc.Unsafe").let { u ->
                val f = u.getDeclaredField("theUnsafe").apply { isAccessible = true }
                u.getMethod("allocateInstance", Class::class.java).invoke(f.get(null), ConnectivityManager::class.java)
            }
        }
        val link = Link(context, Prefs(context))
        val store = Store(Api(link), link)
        val talk = store.transcript(SES)
        /** Whom the wearer was told of, and the questions there were when that was first looked at. */
        val told = ArrayList<String>()
        var there: MutableSet<String>? = null
        init {
            store.scope.launch { store.alerts.collect { if (it is Store.Alert.Permission) told.add(it.sessionId) } }
            if (before != null) store.takeTranscripts(store.readTranscripts(LenientJson.parseToJsonElement(before).obj!!))
        }
        fun open() { talk.onDial++; store.scope.launch { store.loadTranscript(talk) } }
        fun close() { talk.onDial-- }
        fun older() { if (talk.olderCursor != null) store.scope.launch { store.loadOlder(talk) } }
    }

    /** What is wrong with the conversation on the watch, if anything. */
    private fun compare(pc: Pc, w: Watch): String? = synchronized(pc) {
        val t = w.talk
        val held = t.items.map { it.id }
        val all = pc.messages.map { it.id }
        // The newest, without a hole; and where that is not all, a way to those before.
        if (held != all.takeLast(held.size) || (held.size < all.size) != (t.olderCursor != null)) return@synchronized "messages $held for the last of ${all.size}: ${all.takeLast(5)}, more before: ${t.olderCursor}"
        if (w.store.permissions.map { it["id"].text }.toSet() != pc.asks.keys) return@synchronized "questions ${w.store.permissions} for ${pc.asks}"
        val twice = w.told.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        if (twice.isNotEmpty()) return@synchronized "told twice of $twice"
        val since = w.there?.let { known -> pc.asks.filterKeys { it !in known }.values.filter { it !in w.told } }.orEmpty()
        if (since.isNotEmpty()) return@synchronized "never told of $since"
        w.there = (w.there ?: HashSet()).apply { addAll(pc.asks.keys) }
        if (w.store.busy.containsKey(SES) != pc.running) return@synchronized "at work: ${w.store.busy.containsKey(SES)} for ${pc.running}"
        for ((m, there) in t.items.zip(pc.messages.takeLast(held.size))) {
            if (m.parts.map { it.kind to it.id } != there.pieces.map { it.kind to it.id }) return@synchronized "${m.id}: parts ${m.parts.map { it.kind }} for ${there.pieces.map { it.kind }}"
            for ((p, q) in m.parts.zip(there.pieces)) {
                val where = "${m.id} ${q.kind} ${q.nr}${q.id} (${q.state})"
                if (q.kind == "tool") {
                    if (p.status != q.state) return@synchronized "$where is ${p.status}"
                    if (q.state != "streaming" && p.input.obj?.get("command").text != q.said.toString()) return@synchronized "$where asks '${p.input}' for '${q.said}'"
                    if (q.over && p.content.firstOrNull().obj?.get("text").text != "out ${q.id}") return@synchronized "$where gave ${p.content}"
                    continue
                }
                val said = q.said.toString()
                if (p.text == said) continue
                val known = pc.words && !q.half
                // Not heard yet, or a while ago: what is said next will tell.
                if (!q.over && !known && p.gap && said.startsWith(p.text)) continue
                if (q.over || known || "…" !in p.text) return@synchronized "$where says '${p.text}' for '$said'"
                // What is there is what was said, in its order and up to the last word, with a mark wherever some are missing.
                var at = 0
                val bits = p.text.split("…").map { it.trim() }
                for (b in bits) { val i = said.indexOf(b, at); if (i < 0) return@synchronized "$where says '${p.text}' for '$said'"; at = i + b.length }
                if (!p.gap && !said.trim().endsWith(bits.last())) return@synchronized "$where stops at '${p.text}' for '$said'"
            }
        }
        null
    }

    private inner class Run(val seed: Int, words: Boolean) {
        val r = Random(seed)
        val pc = Pc(Random(seed * 31), words)
        val did = ArrayList<String>()
        lateinit var w: Watch

        suspend fun <T> onMain(what: suspend () -> T): T = withContext(Dispatchers.Main) { what() }

        suspend fun go(): String? = try {
            pc.work(r.nextInt(40))
            onMain { w = Watch(pc.port, null); w.store.connect(); w.open() }
            did.add("start")
            (1..7).firstNotNullOfOrNull { round() } ?: check()
        } finally {
            onMain { w.store.disconnect() }
            pc.end()
        }

        private suspend fun round(): String? {
            val writing = kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { pc.work(20 + synchronized(pc) { pc.r.nextInt(120) }) }
            repeat(1 + r.nextInt(3)) {
                delay(r.nextLong(40))
                when (r.nextInt(5)) {
                    0 -> { did.add("away and back"); onMain { w.close() }; delay(r.nextLong(20)); onMain { w.open() } }
                    1 -> {
                        val much = r.nextInt(4) == 0; val older = r.nextBoolean()
                        did.add("cut off${if (much) ", much said" else ""}${if (older) ", older ones asked for" else ""}")
                        pc.drop(much); delay(r.nextLong(30))
                        onMain { w.store.connectNow(anew = true) }
                        if (older) { delay(r.nextLong(12)); onMain { w.older() } }
                        // Much to read takes a while, and the wearer goes on turning back all that time.
                        if (much) withTimeoutOrNull(2_000) {
                            while (!w.talk.reading) delay(1)
                            while (w.talk.reading) { onMain { w.older() }; delay(r.nextLong(20)) }
                        }
                    }
                    3 -> { did.add("older ones"); onMain { w.older() } }
                    2 -> {
                        did.add("ended")
                        val kept = onMain { w.store.disconnect(); w.store.transcriptsJson() }
                        pc.drop(much = r.nextInt(6) == 0)
                        delay(r.nextLong(40))
                        onMain { w = Watch(pc.port, kept); if (r.nextBoolean()) { w.store.connect(); w.open() } else { w.open(); w.store.connect() } }
                    }
                    else -> did.add("wait")
                }
            }
            writing.join()
            return check()
        }

        private suspend fun check(): String? {
            did.add("check")
            delay(480)      // what is read again after a step comes a moment later
            var wrong: String? = null
            repeat(25) {
                wrong = onMain { if (w.store.conn == Conn.Online) compare(pc, w) else "not connected" } ?: return null
                delay(100)
            }
            return "seed $seed, $did: $wrong"
        }
    }

    private companion object { const val SES = "ses_test1" }
}
