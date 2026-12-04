package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** What the footer says a turn is doing, and what the transcript leaves out unless asked. */
class ConversationMotionTest {
    private fun t(vararg m: Msg) = Transcript("ses_1").also { it.items.addAll(m) }
    private fun user() = Msg("msg_u", jsonOf("id" to "msg_u", "type" to "user", "text" to "go"))
    private fun assistant(vararg parts: Part) = Msg("msg_a", jsonOf("id" to "msg_a", "type" to "assistant")).also { it.parts.addAll(parts) }
    private fun tool(name: String, done: Boolean) = Part("tool", "prt_$name").apply { this.name = name; this.done = done; status = if (done) "completed" else "running" }

    @Test fun theStageFollowsTheNewestUnfinishedPart() {
        assertEquals("Starting", liveStage(t(user())).words)
        assertEquals("Thinking", liveStage(t(user(), assistant(Part("reasoning")))).words)
        assertEquals("Writing", liveStage(t(user(), assistant(Part("reasoning").apply { done = true }, Part("text")))).words)
        assertEquals("Editing", liveStage(t(user(), assistant(tool("read", true), tool("edit", false)))).words)
        assertEquals("Working", liveStage(t(user(), assistant(tool("read", true)))).words)
        assertEquals("Loading context", liveStage(t(user()).also { it.queue = "Loading context" }).words)
    }

    @Test fun aCallStillGoingIsSaidAsItHappens() {
        assertEquals("Reading", toolDoing(tool("read", false)))
        assertEquals("Running", toolDoing(tool("bash", false)))
        assertEquals("Read", toolLook(tool("read", true)).label)
    }

    @Test fun contextInsertsShowOnlyInTheDetailedView() {
        val note = Msg("msg_n", jsonOf("id" to "msg_n", "type" to "synthetic", "description" to "OpenCode: files changed on disk"))
        val tr = t(user(), note)
        assertEquals(listOf("User"), buildRows(tr, showThinking = false, verbose = false).map { it::class.simpleName })
        assertEquals(listOf("User", "Note"), buildRows(tr, showThinking = false, verbose = true).map { it::class.simpleName })
    }

    @Test fun newBelowMeansTheEndChangedNotThatOlderPagesLoaded() {
        val p = Part("text").apply { text = "Hel" }
        val tr = t(user(), assistant(p))
        val before = tailMark(tr)
        tr.items.add(0, Msg("msg_old", jsonOf("id" to "msg_old", "type" to "user", "text" to "earlier")))
        assertEquals(before, tailMark(tr))
        p.text += "lo"
        org.junit.Assert.assertNotEquals(before, tailMark(tr))
    }

    @Test fun anEarlierCallFinishingIsNewBelowToo() {
        val first = tool("read", false)
        val tr = t(user(), assistant(first, tool("grep", false)))
        val before = tailMark(tr)
        first.status = "completed"; first.done = true
        org.junit.Assert.assertNotEquals(before, tailMark(tr))
    }
}
