package io.ocwatch.app.data

import com.sun.net.httpserver.HttpServer
import io.ocwatch.app.data.Store.Alert
import io.ocwatch.app.net.Api
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.toJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue

/** What the wearer is told of a conversation that is not on the dial: which it is, how it ended, and until when that is news. */
class NewsTest {
    private val main = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }.asCoroutineDispatcher()
    private val pc = Pc()
    private lateinit var store: Store
    private val alerts = ArrayList<Alert>()
    private val settled = ArrayList<String>()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) @Before fun before() {
        Dispatchers.setMain(main)
        val link = linkTo(pc.port)
        store = Store(Api(link), link)
        store.scope.launch { store.alerts.collect { if (it is Alert.Settled) settled.add(it.sessionId) else alerts.add(it) } }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) @After fun after() {
        runBlocking { onMain { store.disconnect() } }
        pc.end()
        Dispatchers.resetMain()
    }

    private class Pc {
        /** Conversations by id, newest last; [listed] are those in the list, the others are older than what is read of it. */
        val talks = ConcurrentHashMap<String, Map<String, Any?>>()
        val listed = ConcurrentHashMap.newKeySet<String>()
        val firstAsked = ConcurrentHashMap<String, String>()
        val asks = ConcurrentHashMap<String, String>()
        @Volatile var broken = false
        private val streams = CopyOnWriteArrayList<LinkedBlockingQueue<String>>()
        private val threads = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = threads
            createContext("/") { x ->
                val path = x.requestURI.path
                if (path == "/api/event") {
                    val mine = LinkedBlockingQueue<String>().apply { put("""{"id":"evt_0","type":"server.connected","data":{}}"""); streams.add(this) }
                    x.responseHeaders.add("content-type", "text/event-stream"); x.sendResponseHeaders(200, 0)
                    x.responseBody.use { out -> while (true) { val s = mine.take().ifEmpty { break }; out.write("data: $s\n\n".toByteArray()); out.flush() } }
                    return@createContext
                }
                val id = Regex("/api/session/(ses_\\w+)").find(path)?.groupValues?.get(1)
                val body = when {
                    path == "/api/debug/location" -> listOf(mapOf("directory" to "/a"))
                    path == "/api/session" -> mapOf("data" to talks.filterKeys { it in listed }.values.toList())
                    path == "/api/session/active" -> mapOf("data" to emptyMap<String, Any>())
                    path == "/api/permission/request" -> mapOf("data" to asks.map { (id, by) -> mapOf("id" to id, "sessionID" to by, "action" to "shell") })
                    path.endsWith("/message") && "type=user" in x.requestURI.query && "order=asc" in x.requestURI.query -> firstAsked[id]?.let { mapOf("data" to listOf(mapOf("id" to "msg_1", "type" to "user", "text" to it))) }
                    id != null -> talks[id]?.let { mapOf("data" to it) }
                    else -> mapOf("data" to emptyList<Any>())
                }
                val bytes = toJson(body ?: mapOf("_tag" to "SessionNotFoundError")).toString().toByteArray()
                x.sendResponseHeaders(if (broken) 502 else if (body == null) 404 else 200, bytes.size.toLong())
                x.responseBody.use { it.write(bytes) }
            }
            start()
        }
        val port get() = server.address.port
        fun tell(type: String, vararg data: Pair<String, Any?>) = jsonOf("id" to "evt_${System.nanoTime()}", "type" to type, "data" to mapOf(*data)).toString().let { said -> streams.forEach { it.put(said) } }
        fun end() { streams.forEach { it.put("") }; server.stop(0); threads.shutdownNow() }

        fun talk(id: String, title: String, asked: String? = null, inList: Boolean = true, outcome: String? = null, ended: Long = 2) {
            talks[id] = mapOf("id" to id, "title" to title, "outcome" to outcome, "location" to mapOf("directory" to "/a"), "time" to mapOf("created" to 1, "updated" to 2, "idle" to ended))
            if (inList) listed.add(id)
            asked?.let { firstAsked[id] = it }
        }
    }

    private suspend fun <T> onMain(what: suspend () -> T): T = withContext(Dispatchers.Main) { what() }
    private suspend fun until(what: String, there: () -> Boolean) = runCatching { withTimeout(5_000) { while (!onMain { there() }) delay(5) } }.getOrElse { throw AssertionError("never: $what") }
    /** What is said of each, all of them heard at the same moment. */
    private suspend fun news(of: List<Alert>) = coroutineScope { of.map { async(Dispatchers.Main) { store.news(it) } }.awaitAll() }
    private suspend fun connect() { onMain { store.connect() }; until("read") { store.conn == Conn.Online && !store.refreshIncomplete } }

    @Test fun `a conversation goes by its title, and before it has one by what it was asked first`() = runBlocking {
        pc.talk("ses_named", " Fix the build ", asked = "never needed")
        pc.talk("ses_new", "", asked = "\n  修复手表的\n通知  ")
        pc.talk("ses_picture", "", asked = "")
        pc.talk("ses_long", "", asked = "word ".repeat(100))
        connect()
        assertEquals("Fix the build", onMain { store.nameOf("ses_named") })
        assertEquals("修复手表的 通知", onMain { store.nameOf("ses_new") })
        assertEquals("New session", onMain { store.nameOf("ses_picture") })
        assertEquals(120, onMain { store.nameOf("ses_long") }.length)
        assertEquals("Conversation", onMain { store.nameOf("ses_nobody_knows") })
        pc.broken = true
        assertEquals("New session", onMain { store.nameOf("ses_new") })
    }

    @Test fun `it says what is asked and which conversation asks, or how it ended`() = runBlocking {
        pc.talk("ses_a", "Fix the build"); pc.talk("ses_new", "", asked = "What is new?")
        connect()
        pc.tell("permission.asked", "id" to "per_1", "sessionID" to "ses_a", "action" to "shell")
        pc.tell("form.created", "form" to mapOf("id" to "frm_1", "sessionID" to "ses_new", "title" to "Pick a colour", "fields" to listOf(mapOf("key" to "c", "type" to "string"))))
        until("both ask") { alerts.size == 2 }
        val asked = alerts.toList()
        assertEquals(
            listOf("Needs your permission" to "Run commands\nFix the build", "A question for you" to "Pick a colour", null),
            news(asked + Alert.Finished("ses_new", "succeeded")),
        )
        // With nothing open any more, how it ended is what there is to say.
        pc.tell("form.replied", "id" to "frm_1", "sessionID" to "ses_new")
        until("answered") { store.forms.isEmpty() }
        assertEquals(
            listOf(null, "Done" to "What is new?", "Failed" to "What is new?", "Stopped" to "What is new?"),
            news(listOf(Alert.Form("ses_new")) + listOf("succeeded", "failed", "interrupted").map { Alert.Finished("ses_new", it) }),
        )
    }

    @Test fun `what is over within a second is not told`() = runBlocking {
        for (id in listOf("ses_a", "ses_b", "ses_c", "ses_d")) pc.talk(id, id)
        connect()
        for (id in listOf("ses_b", "ses_c", "ses_d")) pc.tell("session.execution.started", "sessionID" to id)
        pc.tell("permission.asked", "id" to "per_1", "sessionID" to "ses_a", "action" to "shell")
        for (id in listOf("ses_b", "ses_c", "ses_d")) pc.tell("session.execution.interrupted", "sessionID" to id, "reason" to "user")
        until("one asks, three stopped") { alerts.size == 4 }
        val told = async { news(alerts.toList()) }
        delay(200)
        pc.tell("permission.replied", "sessionID" to "ses_a", "requestID" to "per_1", "reply" to "once")
        pc.tell("session.execution.started", "sessionID" to "ses_b")
        pc.talks.remove("ses_c"); pc.listed.remove("ses_c"); pc.tell("session.deleted", "sessionID" to "ses_c")
        assertEquals(listOf(null, null, null, "Stopped" to "ses_d"), told.await())
    }

    @Test fun `stopped is not failed, heard as it happened or not`() = runBlocking {
        val ends = listOf("succeeded", "failed", "interrupted")
        ends.forEach { pc.talk("ses_$it", "One that $it") }
        connect()
        ends.forEach { pc.tell("session.execution.started", "sessionID" to "ses_$it"); pc.tell("session.execution.$it", "sessionID" to "ses_$it", "reason" to "user") }
        until("three ends") { alerts.size == 3 }
        assertEquals(ends.map { Alert.Finished("ses_$it", it) }, alerts)

        // The process that goes on watching knows them at work, and finds them ended.
        alerts.clear()
        val now = System.currentTimeMillis()
        (ends + "").forEach { pc.talk("ses_$it", "One that $it", outcome = it.ifEmpty { null }, ended = now) }
        val link = linkTo(pc.port)
        val next = Store(Api(link), link)
        next.scope.launch { next.alerts.collect { if (it !is Alert.Settled) alerts.add(it) } }
        onMain {
            next.takeGoingOn(jsonOf("pc" to "127.0.0.1", "at" to now - 1_000, "acted" to 0, "busy" to (ends + "").associate { "ses_$it" to "busy" }, "asked" to emptyList<String>()))
            store.disconnect()
            next.connect()
        }
        until("four ends") { alerts.size == 4 }
        assertEquals((ends.map { Alert.Finished("ses_$it", it) } + Alert.Finished("ses_", "succeeded")).toSet(), alerts.toSet())
        onMain { next.disconnect() }
    }

    @Test fun `a request is news until it is answered, wherever that is`() = runBlocking {
        pc.talk("ses_a", "A"); pc.talk("ses_b", "B")
        pc.asks["per_1"] = "ses_a"; pc.asks["per_2"] = "ses_b"; pc.asks["per_3"] = "ses_b"
        connect()
        until("all of them may be settled") { "" in settled }
        assertFalse(onMain { store.isSettled("ses_a", asks = true) })

        pc.asks.remove("per_1"); pc.tell("permission.replied", "sessionID" to "ses_a", "requestID" to "per_1", "reply" to "once")
        until("A is settled") { "ses_a" in settled }
        assertTrue(onMain { store.isSettled("ses_a", asks = true) })
        assertFalse("another one's", onMain { store.isSettled("ses_b", asks = true) })

        // One of its two, answered on the watch.
        onMain { store.replyPermission(store.permissions.first { it.toString().contains("per_2") }, "once") }
        until("B is looked at") { "ses_b" in settled }
        assertFalse("one still waits", onMain { store.isSettled("ses_b", asks = true) })
        pc.tell("permission.replied", "sessionID" to "ses_b", "requestID" to "per_3", "reply" to "reject")
        until("B is settled") { store.permissions.isEmpty() }
        assertTrue(onMain { store.isSettled("ses_b", asks = true) })
    }

    @Test fun `that a conversation ended is news until it goes on or is deleted`() = runBlocking {
        pc.talk("ses_here", "Here"); pc.talk("ses_old", "Older than what is read", inList = false); pc.talk("ses_gone", "Gone")
        connect()
        for (id in listOf("ses_here", "ses_old", "ses_gone")) assertFalse(id, onMain { store.isSettled(id, asks = false) })
        pc.talks.remove("ses_gone"); pc.listed.remove("ses_gone"); pc.tell("session.deleted", "sessionID" to "ses_gone")
        until("it is settled") { "ses_gone" in settled }
        assertTrue(onMain { store.isSettled("ses_gone", asks = false) })
        assertFalse(onMain { store.isSettled("ses_old", asks = false) })
        pc.tell("session.execution.started", "sessionID" to "ses_here")
        until("it goes on") { "ses_here" in settled }
        assertTrue(onMain { store.isSettled("ses_here", asks = false) })
        // Only the PC's own word that it is gone counts.
        pc.broken = true
        assertFalse(onMain { store.isSettled("ses_gone", asks = false) })
    }
}
