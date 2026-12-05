package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.SessionInfo
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sessions are conversations, which are helpers inside one, and which are scripts' own (2026-12-04). */
class SessionKindTest {
    private fun s(vararg pairs: Pair<String, Any?>) = SessionInfo(jsonOf("id" to "ses_me", *pairs))

    @Test fun aSubagentBelongsToItsParent() {
        val k = s("parentID" to "ses_root", "agent" to "research", "metadata" to mapOf("opencode.interactive" to mapOf("client" to "tui", "sessionID" to "ses_root")))
        assertEquals("ses_root", k.ownerId)
        assertFalse(k.machine)
    }

    @Test fun anInlineReviewerWorkerBelongsToTheSessionItNames() {
        val w = s("title" to "Inline Reviewer [Worker ses_e2eeec2dcffeGaWrczStStDoPw]", "agent" to "reviewer")
        assertEquals("ses_e2eeec2dcffeGaWrczStStDoPw", w.ownerId)
        assertFalse(w.machine)
    }

    @Test fun aForkOfAWorkerIsAConversationOfItsOwn() {
        val f = s("title" to "Inline Reviewer [Worker ses_e2eeec2dcffeGaWrczStStDoPw] (fork #1)", "fork" to mapOf("sessionID" to "ses_w"))
        assertEquals("", f.ownerId)
        assertFalse(f.machine)
    }

    @Test fun aScriptsOwnSessionIsNotAConversation() {
        // `opencode run` from a script: live checks, probes, port scans.
        assertTrue(s("title" to "扫描 192.168.0.0/26 常见端口", "metadata" to mapOf("opencode.interactive" to mapOf("client" to "run")), "location" to mapOf("directory" to "/home/frank/opencode")).machine)
        assertTrue(s("title" to "读取 probe.png", "location" to mapOf("directory" to "/tmp/claude-1000/x/scratchpad/live-probe")).machine)
        assertTrue(s("title" to "Memory probe").machine)
        assertTrue(s("location" to mapOf("directory" to "/home/frank/.local/share/opencode-visual")).machine)
    }

    @Test fun theWearersConversationsStay() {
        val c = s("title" to "60系显卡传闻的多来源核实", "agent" to "build", "metadata" to mapOf("opencode.interactive" to mapOf("client" to "tui", "sessionID" to "ses_me")), "location" to mapOf("directory" to "/home/frank"))
        assertEquals("", c.ownerId)
        assertFalse(c.machine)
        // Started on the watch, or forked, or in a folder named like a temp one but inside home.
        assertFalse(s("metadata" to mapOf("client" to "watch")).machine)
        assertFalse(s("title" to "CNN 架构讲解 (fork #1)", "location" to mapOf("directory" to "/home/frank/tmp")).machine)
        // A title that only mentions a worker of itself names no owner.
        assertEquals("", s("title" to "[Worker ses_me]").ownerId)
    }

    @Test fun aHelperOfAScriptIsStillAHelper() {
        // Its folder would make it a script's session; it belongs to its parent all the same.
        assertFalse(s("parentID" to "ses_p", "location" to mapOf("directory" to "/tmp/x")).machine)
    }
}

/** Agents and background commands are windows of the conversation, not tool lines. */
class HelperRowsTest {
    private fun assistant(id: String, vararg parts: Part): Msg =
        Msg(id, jsonOf("id" to id, "type" to "assistant")).also { it.parts.addAll(parts) }

    private fun tool(name: String, id: String, status: String = "completed", input: Map<String, Any?> = emptyMap(), meta: Map<String, Any?>? = null) = Part("tool", id).apply {
        this.name = name
        this.status = status
        done = status == "completed" || status == "error"
        this.input = jsonOf(*input.entries.map { it.key to it.value }.toTypedArray())
        metadata = meta?.let { jsonOf(*it.entries.map { e -> e.key to e.value }.toTypedArray()) }
    }

    private fun agent(id: String, session: String?, status: String = "running") =
        tool("subagent", id, status, mapOf("agent" to "research", "description" to "Check"), session?.let { mapOf("sessionID" to it, "status" to status) })

    private fun rows(vararg messages: Msg, verbose: Boolean = false): List<TRow> {
        val t = Transcript("ses_1")
        t.items.addAll(messages)
        return buildRows(t, showThinking = true, verbose = verbose)
    }

    @Test fun agentsSentOutTogetherAreOneRowBetweenTheTools() {
        val r = rows(assistant("msg_1", tool("read", "p0"), agent("p1", "ses_a"), agent("p2", "ses_b"), agent("p3", null), tool("webfetch", "p4"), tool("webfetch", "p5")))
        assertEquals(listOf("Tools", "Helpers", "Tools"), r.map { it::class.simpleName })
        assertEquals(listOf("p1", "p2", "p3"), (r[1] as TRow.Helpers).parts.map { it.id })
        // Keys stay what they were for the first run, and each later run is keyed by where it starts.
        assertEquals("xmsg_10", r[0].key)
        assertEquals("hmsg_11", r[1].key)
        assertEquals("xmsg_14", r[2].key)
    }

    @Test fun manyToolsFoldButTheAgentsNeverFoldWithThem() {
        val r = rows(assistant("msg_1", tool("read", "a"), tool("grep", "b"), tool("glob", "c"), tool("read", "d"), agent("e", "ses_x", "completed")))
        assertEquals(listOf("Tools", "Helpers"), r.map { it::class.simpleName })
        assertEquals(4, (r[0] as TRow.Tools).parts.size)
    }

    @Test fun aRefusedSubagentCallIsAToolLineWithItsError() {
        val refused = tool("subagent", "p1", "error").apply { error = "Agent build cannot run as a subagent" }
        assertFalse(isHelperPart(refused))
        assertEquals(listOf("Tools"), rows(assistant("msg_1", refused)).map { it::class.simpleName })
    }

    @Test fun aSubagentCallThatFailedAfterStartingKeepsItsError() {
        val failed = agent("p1", "ses_a", "error").apply { error = "The subagent ended without an answer" }
        assertFalse(isHelperPart(failed))
        assertEquals(listOf("Tools"), rows(assistant("msg_1", failed)).map { it::class.simpleName })
    }

    @Test fun aCommandMovedToTheBackgroundIsAWindow() {
        val bg = tool("bash", "p1", input = mapOf("command" to "tail -f log"), meta = mapOf("shellID" to "sh_1", "status" to "running"))
        val fg = tool("bash", "p2", input = mapOf("command" to "ls"), meta = mapOf("shellID" to "sh_2", "status" to "completed"))
        val running = tool("bash", "p3", status = "running", input = mapOf("command" to "make"), meta = mapOf("shellID" to "sh_3", "status" to "running"))
        assertEquals("sh_1", backgroundShellId(bg))
        assertNull(backgroundShellId(fg))
        assertNull(backgroundShellId(running))           // still the step's own call
        assertEquals(listOf("Helpers", "Tools"), rows(assistant("msg_1", bg, fg, running)).map { it::class.simpleName })
    }

    @Test fun aHelperReportingBackIsOneLineThatOpensItsWindow() {
        fun synthetic(id: String, meta: Map<String, Any?>) = Msg(id, jsonOf("id" to id, "type" to "synthetic", "description" to "Check", "metadata" to meta))
        val agent = synthetic("msg_s1", mapOf("source" to "subagent", "childID" to "ses_a", "state" to "completed"))
        val job = synthetic("msg_s2", mapOf("source" to "shell", "shellID" to "sh_1", "state" to "completed"))
        val quiet = synthetic("msg_s3", mapOf("source" to "shell-watch", "shellID" to "sh_1", "state" to "quiet"))
        val other = synthetic("msg_s4", mapOf("source" to "files"))
        val r = rows(agent, job, quiet, other)
        assertEquals(listOf("ses_a", Win.JOB + "sh_1", Win.JOB + "sh_1"), r.map { (it as TRow.Returned).window })
        // Other inserts still only in the detailed view.
        assertEquals(4, rows(agent, job, quiet, other, verbose = true).size)
    }

    @Test fun howABackgroundCommandStands() {
        assertEquals(WinState.Working, jobState(null))
        assertEquals(WinState.Working, jobState(jsonOf("status" to "running")))
        assertEquals(WinState.Done, jobState(jsonOf("status" to "exited", "exit" to 0)))
        assertEquals(WinState.Failed, jobState(jsonOf("status" to "exited", "exit" to 2)))
        assertEquals(WinState.Failed, jobState(jsonOf("status" to "timeout")))
        assertEquals(WinState.Stopped, jobState(jsonOf("status" to "killed")))
        assertEquals(WinState.Done, jobState(jsonOf("status" to "gone")))
        // Ended by a signal, no exit code: failed, not done.
        assertEquals(WinState.Failed, jobState(jsonOf("status" to "exited", "signal" to "SIGSEGV")))
        assertEquals(WinState.Done, jobState(jsonOf("status" to "exited")))
    }

    @Test fun spans() {
        assertEquals("42s", spanShort(42_000))
        assertEquals("12m", spanShort(12 * 60_000L + 5_000))
        assertEquals("1h 4m", spanShort(64 * 60_000L))
    }
}

/** Folder names on the worktree page read as names, not path fragments. */
class FolderTitleTest {
    @Test fun datedWorkPackagesLoseDateAndId() {
        assertEquals("session", folderTitle("/home/frank/opencode/work/2026-12-04-session-e8a2af"))
        assertEquals("panel batch1 core", folderTitle("2026-12-04-panel-batch1-core"))
        assertEquals("opencode-watch", folderTitle("/home/frank/opencode-watch/"))
    }

    @Test fun whereIsReadable() {
        assertEquals("~/.config", whereTitle("/home/frank/.config"))
        assertEquals("~", whereTitle("/home/frank"))
        assertEquals("…/opencode/work/session", whereTitle("/home/frank/x/opencode/work/2026-12-04-session-e8a2af"))
        assertEquals("/srv/data", whereTitle("/srv/data"))
    }
}

/** The wearer's prices against OpenCode's tokens. */
class PriceTest {
    @Test fun costPerMillionWithThinkingAsOutput() {
        val tokens = io.ocwatch.app.net.jsonOf("input" to 2_000_000, "output" to 300_000, "reasoning" to 200_000, "cache" to mapOf("read" to 10_000_000, "write" to 1_000_000))
        val p = Price(input = 3.0, output = 15.0, cacheRead = 0.3, cacheWrite = 3.75)
        // 2×3 + 0.5×15 + 10×0.3 + 1×3.75 = 6 + 7.5 + 3 + 3.75
        assertEquals(20.25, p.cost(tokens), 1e-9)
        assertEquals(0.0, Price().cost(tokens), 0.0)
        assertFalse(Price().set)
        assertEquals("In $3.00 · Out $15.00", Price(input = 3.0, output = 15.0).short())
    }

    @Test fun numbersAndMoney() {
        assertEquals("0.3", trimNumber(0.3))
        assertEquals("3", trimNumber(3.0))
        assertEquals("1.25", trimNumber(1.25))
        assertEquals("$0", money(0.0))
        assertEquals("<$0.01", money(0.004))
        assertEquals("$4.59", money(4.588))
        assertEquals("$267", money(266.88))
        assertEquals("$12.3k", money(12_345.0))
    }
}
