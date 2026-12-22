package io.ocwatch.app.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Page
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.SessionInfo
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.data.endedSince
import io.ocwatch.app.data.readBack
import io.ocwatch.app.net.LenientJson
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** As it is after a stay in a file: text, read again. */
private fun JsonElement.stored(): JsonElement = LenientJson.parseToJsonElement(toString())

/**
 * The app ends itself soon after it is left; whatever the wearer had begun is written down before, and is there again
 * when the app is opened (Kept, NavCodec).
 */
class KeptTest {
    @Before fun fresh() { Drafts.clear(); Begun.clear() }
    @After fun clean() { Drafts.clear(); Begun.clear(); NavCodec.placeOf = { null } }

    @Test fun anUnsentMessageComesBackWhole() {
        val a = Drafts.forSession("ses_a")
        a.prompted = true
        a.draft.apply {
            text = "Look at “this”\nand that"; command = "review"; shell = false; delivery = "queue"
            files.addAll(listOf("/p/a.kt", "/p/报告.pdf")); origins["/cache/x.png"] = "/p/x.png"
            agents.add("explore"); skills.add("deck" to "Decks"); quotes.add(Quote("a line", "report.md", "page-1"))
            directory = "/p"; directoryChosen = true; directoryInit = true; model = Triple("prov", "mod/el", "high"); agent = "build"
        }
        Drafts.forSession(null).draft.text = "a new one"
        val text = Drafts.toJson().stored()
        Drafts.clear()
        assertNull(Drafts.known("ses_a"))
        Drafts.take(text)

        val b = Drafts.known("ses_a")!!
        assertTrue(b.prompted)
        assertEquals("ses_a", b.sessionId)
        assertEquals("ses_a", b.draft.sessionId)
        b.draft.apply {
            assertEquals("Look at “this”\nand that", this.text)
            assertEquals("review", command)
            assertEquals("queue", delivery)
            assertEquals(listOf("/p/a.kt", "/p/报告.pdf"), files.toList())
            assertEquals(mapOf("/cache/x.png" to "/p/x.png"), origins.toMap())
            assertEquals(listOf("explore"), agents.toList())
            assertEquals(listOf("deck" to "Decks"), skills.toList())
            assertEquals(listOf(Quote("a line", "report.md", "page-1")), quotes.toList())
            assertEquals("/p", directory)
            assertTrue(directoryChosen && directoryInit && !shell)
            assertEquals(Triple("prov", "mod/el", "high"), model)
            assertEquals("build", agent)
        }
        assertEquals("a new one", Drafts.known(null)!!.draft.text)
        assertNull(Drafts.known(null)!!.sessionId)
    }

    @Test fun aSentMessageDoesNotComeBack() {
        Drafts.forSession("ses_a").apply { draft.text = "gone out"; sent = true }
        Drafts.forSession("ses_b").draft.text = "not yet"
        val text = Drafts.toJson().stored()
        Drafts.clear(); Drafts.take(text)
        assertNull(Drafts.known("ses_a"))
        assertEquals("not yet", Drafts.known("ses_b")!!.draft.text)
    }

    @Test fun whatWasWrittenSinceStays() {
        Drafts.forSession("ses_a").draft.text = "older"
        val text = Drafts.toJson().stored()
        Drafts.clear()
        Drafts.forSession("ses_a").draft.text = "newer"
        Drafts.take(text)
        assertEquals("newer", Drafts.known("ses_a")!!.draft.text)
    }

    @Test fun answersBegunOnAQuestion() {
        val form = LenientJson.parseToJsonElement(
            """{"id":"frm_1","fields":[{"key":"colour","default":"red"},{"key":"sizes"},{"key":"sure","default":true},{"key":"n"}]}""",
        ).obj!!
        Begun.of(form).apply { put("colour", "blue"); put("sizes", listOf("S", "L")); put("n", 3L) }
        val text = Begun.toJson().stored()
        Begun.clear()
        // Not asked anything yet: the question's own defaults.
        assertEquals("red", Begun.of(form)["colour"])
        Begun.clear(); Begun.take(text)
        val a = Begun.of(form)
        assertEquals("blue", a["colour"])
        assertEquals(listOf("S", "L"), a["sizes"])
        assertEquals(true, a["sure"])
        assertEquals("3", a["n"].toString())
    }

    @Test fun onlyTheLastFewQuestionsAreHeld() {
        for (i in 1..12) Begun.of(jsonOf("id" to "frm_$i", "fields" to emptyList<Any>())).put("k", "$i")
        assertEquals((5..12).map { "frm_$it" }, Begun.toJson().keys.toList())
    }

    @Test fun placesInExplainersAndSavedCopies() {
        ExplainerPlace.of("/p/how.json").apply { step = 3; values["host"] = "deb" }
        ExplainerPlace.of("/p/untouched.json")
        val text = ExplainerPlace.toJson().stored().obj!!
        assertFalse("/p/untouched.json" in text)
        assertEquals("3", text["/p/how.json"]["step"].text)
        ExplainerPlace.take(JsonObject(mapOf("/p/other.json" to text["/p/how.json"]!!)))
        assertEquals(3, ExplainerPlace.of("/p/other.json").step)
        assertEquals("deb", ExplainerPlace.of("/p/other.json").values["host"])

        SavedCopies.put("/cache/one.pdf", "/p/one.pdf"); SavedCopies.put("/cache/two.pdf", null)
        val copies = SavedCopies.toJson().stored().obj!!
        SavedCopies.take(JsonObject(mapOf("/cache/three.pdf" to copies["/cache/one.pdf"]!!, "/cache/four.pdf" to copies["/cache/two.pdf"]!!)))
        assertEquals("/p/one.pdf", SavedCopies.originOf("/cache/three.pdf"))
        assertTrue(SavedCopies.isCopy("/cache/four.pdf"))
        assertNull(SavedCopies.originOf("/cache/four.pdf"))
    }

    private object NoPicture : ImageBitmap {
        override val colorSpace: ColorSpace = ColorSpaces.Srgb
        override val config = ImageBitmapConfig.Argb8888
        override val hasAlpha = false
        override val height = 10
        override val width = 10
        override fun prepareToDraw() = Unit
        override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) = Unit
    }

    @Test fun marksOnAPicture() {
        val a = MarkArgs(NoPicture, "report.pdf, page 3", "ses_a", "/p/report.pdf", PictureView(0.25f, 0.5f, 3f), "k1")
        a.marks.add(Mark(true, listOf(Offset(0.1f, 0.2f), Offset(0.6f, 0.9f))))
        a.marks.add(Mark(false, listOf(Offset(0f, 1f), Offset(0.5f, 0.5f), Offset(1f, 0f))))
        val b = MarkArgs.of("k1", NoPicture, a.toJson().stored().obj!!)
        assertEquals("k1", b.id)
        assertEquals(a.subject, b.subject)
        assertEquals("ses_a", b.sessionId)
        assertEquals("/p/report.pdf", b.source)
        assertEquals(a.view, b.view)
        assertEquals(a.marks.map { it.box to it.points }, b.marks.map { it.box to it.points })
        // One for a new conversation, without a file and without a place in it.
        val c = MarkArgs.of("k2", NoPicture, MarkArgs(NoPicture, "a window", null).toJson().stored().obj!!)
        assertNull(c.sessionId); assertNull(c.source); assertNull(c.view)
        assertTrue(c.marks.isEmpty())
    }

    // ------------------------------------------------------------------ pages

    @Test fun pagesAboutSomethingInAConversation() {
        val msg = Msg("msg_2", JsonObject(emptyMap()))
        val tool = Part("tool", "call_1")
        val t = Transcript("ses_a").apply { items.add(msg) }
        NavCodec.placeOf = { if (it === tool) InTalk("ses_a", "msg_2", 4, "call_1") else null }
        assertEquals(InTalk("ses_a", "msg_2", 4, "call_1"), NavCodec.decode(NavCodec.encode(tool)!!))
        // A part no conversation holds any more cannot be found again.
        assertNull(NavCodec.encode(Part("tool", "call_2")))
        assertEquals(InTalk("ses_a", "msg_2"), NavCodec.decode(NavCodec.encode(MessageArgs("ses_a", msg))!!))
        assertEquals(InTalk("ses_a", "msg_2", 1), NavCodec.decode(NavCodec.encode(ThoughtArgs(t, "msg_2", 1, Part("reasoning")))!!))
        // Written down again without having been looked at since.
        val again = NavCodec.encode(InTalk("ses_a", "msg_2", 4, "call_1"))!!
        assertEquals(InTalk("ses_a", "msg_2", 4, "call_1"), NavCodec.decode(again))
    }

    @Test fun thePageOfAnUnsentMessageIsThatMessage() {
        val a = Drafts.forSession("ses_a")
        val n = Drafts.forSession(null)
        assertSame(a, NavCodec.decode(NavCodec.encode(a)!!))
        assertSame(a.draft, NavCodec.decode(NavCodec.encode(a.draft)!!))
        assertSame(n, NavCodec.decode(NavCodec.encode(n)!!))
        assertSame(n.draft, NavCodec.decode(NavCodec.encode(n.draft)!!))
        val page = NavCodec.encode(a)!!
        a.sent = true
        assertNull(NavCodec.encode(a))
        assertNull(NavCodec.decode(page))
    }

    @Test fun otherPages() {
        (NavCodec.decode(NavCodec.encode(DiagramArgs("graph TD\n a-->b", "/p", true))!!) as DiagramArgs).let {
            assertEquals("graph TD\n a-->b", it.src); assertEquals("/p", it.base); assertTrue(it.art)
        }
        (NavCodec.decode(NavCodec.encode(AgentUsageArgs(jsonOf("id" to "x", "cost" to 1.5), "Build"))!!) as AgentUsageArgs).let {
            assertEquals("Build", it.label); assertEquals("x", it.agent["id"].text)
        }
        assertEquals("m1", (NavCodec.decode(NavCodec.encode(PriceArgs(jsonOf("id" to "m1")))!!) as PriceArgs).model["id"].text)
        (NavCodec.decode(NavCodec.encode(Tree("/p/w", true, "main", 3, 120L, 7L, 2, 1, true))!!) as Tree).let {
            assertEquals(listOf("/p/w", true, "main", 3, 120L, 7L, 2, 1, true), listOf(it.directory, it.root, it.branch, it.files, it.additions, it.deletions, it.sessions, it.running, it.git))
        }
        assertEquals(NavCodec.NOTHING, NavCodec.encode(null))
        assertNull(NavCodec.decode(NavCodec.NOTHING))
        // What needs the page under it (something to call back) is not written down.
        assertNull(NavCodec.encode(Any()))
    }

    @Test fun whatIsTooLongForTheSavedStateIsKnownWithoutWritingIt() {
        val long = "x".repeat(NavCodec.MAX_ONE + 1)
        assertTrue(NavCodec.long(TextArgs("t", long)))
        assertTrue(NavCodec.long(CodeArgs(long, "kt")))
        assertTrue(NavCodec.long(DiagramArgs(long)))
        assertFalse(NavCodec.long(TextArgs("t", "x")))
        assertFalse(NavCodec.long(null))
        assertEquals(long, (NavCodec.decode(NavCodec.encode(TextArgs("t", long, true))!!) as TextArgs).text)
    }

    // --------------------------------------------------------------- catching up

    private fun talk(count: Int, size: Int = 30): suspend (String?) -> Page = { cursor ->
        val end = cursor?.toInt() ?: count
        val from = maxOf(0, end - size)
        Page((from until end).map { jsonOf("id" to "m%04d".format(it)) }, from.takeIf { it > 0 }?.toString())
    }

    @Test fun aLongAbsenceIsReadBackUntilItMeetsWhatIsHeld() = runBlocking {
        fun ids(p: Page) = p.items.map { it["id"].text }
        // Nothing held: the newest page, and no more.
        readBack("", read = talk(100)).let { assertEquals("m0070", ids(it).first()); assertEquals("70", it.older) }
        // Little was said: one page reaches what is held.
        readBack("m0095", read = talk(100)).let { assertEquals("m0070", ids(it).first()); assertEquals(30, it.items.size) }
        // Much was said: read on until they meet, in order and without a gap.
        readBack("m0021", read = talk(100)).let {
            assertEquals((10 until 100).map { i -> "m%04d".format(i) }, ids(it)); assertEquals("10", it.older)
        }
        // Too much: it stops, and the caller sees that they do not meet.
        readBack("m0021", read = talk(1000)).let { assertEquals("m0850", ids(it).first()); assertTrue(ids(it).first() > "m0021") }
        // All there is, though what is held is not among it any more.
        readBack("m", read = talk(40)).let { assertEquals("m0000", ids(it).first()); assertNull(it.older) }
    }

    @Test fun anEndThatWasNotHeard() {
        fun s(idle: Long?) = SessionInfo(jsonOf("id" to "ses_a", "time" to jsonOf("created" to 1L, "idle" to idle)))
        val left = 1_000_000_000L
        assertTrue(endedSince(s(left + 60_000), left))
        assertFalse("ended long before", endedSince(s(left - 3_600_000), left))
        assertFalse("never ended", endedSince(s(null), left))
        assertFalse("nothing was known when the watch was left", endedSince(s(left + 60_000), 0L))
    }

    @Test fun breathing() {
        assertEquals(0.4f, breathAt(0f, 0.4f, 1f), 1e-4f)
        assertEquals(1f, breathAt(0.5f, 0.4f, 1f), 1e-4f)
        assertEquals(0.4f, breathAt(1f, 0.4f, 1f), 1e-4f)
        assertEquals(breathAt(0.2f, 0.4f, 1f), breathAt(0.8f, 0.4f, 1f), 1e-4f)
    }
}
