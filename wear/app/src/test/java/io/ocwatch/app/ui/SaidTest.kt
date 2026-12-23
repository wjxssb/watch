package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a command is called: what it does, never its paths, assignments or the script it carries. */
class CommandTitleTest {
    @Test fun theProgramAndWhatItIsAskedToDo() {
        assertEquals("git status", commandTitle("git status --short"))
        assertEquals("git diff", commandTitle("git -C /home/alice/src/app diff HEAD~1"))
        assertEquals("npm run build", commandTitle("npm run build"))
        assertEquals("gradlew assembleDebug", commandTitle("./gradlew :app:assembleDebug -q"))
        assertEquals("systemctl restart opencode", commandTitle("systemctl --user restart opencode.service"))
        assertEquals("ssh deb", commandTitle("ssh -o ConnectTimeout=10 alice@deb 'cat /etc/os-release'"))
        assertEquals("python serve.py", commandTitle("python3 /tmp/work/serve.py --port 8123"))
        assertEquals("python unittest", commandTitle("/home/alice/.venv/bin/python -B -m unittest engine.tests"))
        assertEquals("Fetch example.org", commandTitle("curl -sL https://example.org/a/b?c=d"))
        assertEquals("Fetch a local page", commandTitle("curl -s http://127.0.0.1:18710/health"))
        assertEquals("Search files", commandTitle("grep -rn 'x' ~/.config | head"))
        assertEquals("Read opencode.jsonc", commandTitle("sed -n '1,40p' /home/alice/.config/opencode/opencode.jsonc"))
    }

    @Test fun theCommandInThePhotoIsAdb() {
        // 2026-12-21: this one stood in the conversation as "ADB=/home/ali…".
        val c = "ADB=/home/alice/.local/opt/platform-tools/adb\n\$ADB devices\n\$ADB -s 192.168.0.7:5555 install -r /home/alice/app.apk"
        assertEquals("adb devices", commandTitle(c))
        assertEquals("adb shell", commandTitle("A=\"/opt/adb -s emulator-5554\"; \$A shell ls /sdcard"))
        assertEquals("adb devices", commandTitle("\${ADB} devices"))
    }

    @Test fun whatGetsReadyIsPassedOver() {
        assertEquals("bun test", commandTitle("cd /home/alice/app && export CI=1 && mkdir -p out; timeout 900 bun test --timeout 30000 2>&1 | tail -20"))
        assertEquals("git add", commandTitle("# keep it\nset -e\necho \"== add ==\"\nsudo -n true\ngit add -A"))
        // Nothing but that: it is the command after all.
        assertEquals("Open a folder", commandTitle("cd /home/alice/app"))
        assertEquals("Wait", commandTitle("sleep 1740; echo tick"))
    }

    @Test fun scriptsAndQuotesDoNotLeak() {
        assertEquals("python script", commandTitle("python3 - <<'EOF'\nimport os\ngit = 1\nEOF"))
        assertEquals("Write a file", commandTitle("cat >> /tmp/x.psv << 'PSV'\n994|1-5|leonard\nPSV\ngit commit -m x"))
        assertEquals("ssh win", commandTitle("ssh win 'powershell -c \"rm x; git push\"'"))
        assertEquals("Command", commandTitle(""))
        assertEquals("Command", commandTitle("\$(cat /tmp/x) y"))
        for (c in listOf("X=/home/a/b/c", "for f in /home/a/*; do rm \"\$f\"; done", "\"/home/a b/run me\" --x=/y")) {
            val t = commandTitle(c)
            assertFalse("$c -> $t", t.contains('/') || t.contains('='))
        }
    }
}

/** Text of an error as the conversation may show it. */
class PlainTest {
    @Test fun idsPathsAndAssignmentsGo() {
        val p = plain("Automatic recovery paused: shell call_a1b2c3d4e5f60718293a4b5c (`ADB=/home/alice/.local/opt/platform-tools/adb`; no process record). Check its effects")
        assertFalse(p, Regex("call_|ADB|/home|=").containsMatchIn(p))
        assertTrue(p, p.contains("Automatic recovery paused"))
        assertEquals("File not found: shot.png", plain("File not found: /home/alice/work/2026/shot.png"))
        assertEquals("main.ts changed", plain("packages/core/src/main.ts changed"))
        assertEquals("No answer from example.org", plain("No answer from https://example.org/a/b"))
        assertEquals("deadline exceeded", plain("FILES_CONTROLLER_FAILED: native-finish: deadline exceeded"))
    }

    @Test fun whatNobodyCanReadIsNothing() {
        assertEquals("", plain("Cause([Die(Error: ACP_PROTECTED_RANGE)])"))
        assertEquals("", plain("ses_a1b2c3d4effeAbCdEfGhIjKlMn"))
        // Ordinary words stay as they are, in any script.
        assertEquals("模型不可用", plain("模型不可用"))
        assertEquals("Read and/or write it", plain("Read and/or write it"))
    }

    @Test fun whatThePcRefusesNamesNoIds() {
        assertEquals("Session not found", withoutIds("Session not found: ses_a1b2c3d4effeAbCdEfGhIjKlMn"))
        assertEquals("Form is answered already", withoutIds("Form \"frm_a1b2c3d4effeAbCdEfGhIjKlMn\" is answered already"))
        assertEquals("", withoutIds("ses_a1b2c3d4effeAbCdEfGhIjKlMn"))
        assertEquals("No call", withoutIds("No call call_AbCdEfGhIjKlMnOpQrStUvWx"))
        // The rest is as the PC wrote it, paths too.
        assertEquals("ENOENT: no such file or directory, open '/home/alice/a  b.txt'", withoutIds("ENOENT: no such file or directory, open '/home/alice/a  b.txt'"))
        assertEquals("cannot open run_server.py", withoutIds("cannot open run_server.py"))
        assertEquals("cannot open run_server.py", plain("cannot open run_server.py"))
    }

    @Test fun callsSayWhyInAFewWords() {
        fun why(error: String, kind: String? = null) = briefCallError(Part("tool").apply {
            status = "error"; this.error = error; metadata = kind?.let { jsonOf("failure" to mapOf("kind" to it)) }
        })
        assertEquals("404 Not Found", why("The server returned HTTP 404 Not Found for https://a.org/b. The response body was not retrieved."))
        assertEquals("Wrong arguments", why("Invalid arguments for tool \"read\":\n- path: Missing key"))
        assertEquals("Timed out", why("Request timed out"))
        assertEquals("Held back", why("anything at all", "refused_guard"))
        assertEquals("a.js reads differently", why("Could not find oldString in /home/a/b/a.js. It must match exactly."))
    }
}

/** How calls and turns end, by OpenCode's codes and, before it had them, by its fixed sentences. */
class EndingTest {
    private fun call(id: String = "c", error: String = "", code: String? = null, failure: Pair<String, String?>? = null, status: String = "error") = Part("tool", id).apply {
        name = "shell"; this.status = status; done = true; input = jsonOf("command" to "ADB=/home/a/adb\n\$ADB devices")
        this.error = error
        if (error.isNotEmpty()) this.failure = jsonOf("type" to "aborted", "message" to error, "code" to code)
        metadata = failure?.let { jsonOf("failure" to mapOf("kind" to it.first, "code" to it.second)) }
    }
    private fun step(id: String, error: Map<String, Any?>?, vararg calls: Part) = Msg(id, jsonOf("id" to id, "type" to "assistant", "error" to error)).also { it.parts.addAll(calls) }
    private fun user(id: String) = Msg(id, jsonOf("id" to id, "type" to "user", "text" to "go on"))
    private fun idle(id: String, outcome: String, error: Map<String, Any?>? = null) = Msg(id, jsonOf("id" to id, "type" to "idle", "outcome" to outcome, "error" to error))
    private fun rows(vararg m: Msg) = buildRows(Transcript("ses_x").also { it.items.addAll(m) }, showThinking = false, verbose = false)
    private fun said(rows: List<TRow>) = rows.map { if (it is TRow.End) it.ending.words else it::class.simpleName }

    private val stepInterrupted = mapOf("type" to "aborted", "message" to "Step interrupted")
    private val oldPause = mapOf("type" to "aborted", "message" to "Automatic recovery paused: shell call_a1b2c3d4e5f60718293a4b5c (`ADB=/home/alice/.local/opt/platform-tools/adb`; no process record). Check its effects")

    @Test fun aRefusalIsNotALostConnectionAndNotAStop() {
        assertEquals(CallEnd.NotApproved, callEnd(call(error = "The user declined this tool call", code = "user_declined")))
        assertEquals(CallEnd.NoAnswer, callEnd(call(error = "The app asked to approve this call disconnected before anyone answered. It did not run.", code = "session_disconnected")))
        assertEquals(CallEnd.NoAnswer, callEnd(call(error = "Nobody answered the approval request in time. The call did not run.", code = "client_timeout")))
        assertEquals(CallEnd.Stopped, callEnd(call(error = "The turn was stopped before this call was approved. It did not run.", code = "turn_stopped")))
        assertEquals(CallEnd.Dismissed, callEnd(call(error = "The user dismissed this question", code = "question_dismissed")))
        assertEquals(CallEnd.Failed, callEnd(call(error = "exit 1")))
        assertNull(callEnd(call(status = "completed")))
    }

    @Test fun whatWasWrittenBeforeTheCodesIsReadToo() {
        assertEquals(CallEnd.NotApproved, callEnd(call(error = "The user declined this tool call")))
        assertEquals(CallEnd.NotApproved, callEnd(call(error = "x", failure = "refused_policy" to "declined")))
        assertEquals(CallEnd.Stopped, callEnd(call(error = "Tool execution interrupted")))
        assertEquals(CallEnd.Stopped, callEnd(call(error = "anything", failure = "interrupted" to null)))
        assertEquals(CallEnd.Failed, callEnd(call(error = "Blocked", failure = "refused_policy" to "hook")))
    }

    @Test fun theIncidentIsOneQuietLine() {
        // 2026-12-19 to 21, as it is stored: declined, the step cut off with it, and a restart two days later pausing over it.
        val r = rows(user("m1"), step("m2", stepInterrupted, call(error = "The user declined this tool call", failure = "refused_policy" to "declined")), idle("m3", "failed", oldPause))
        assertEquals(listOf("User", "Tools"), said(r))
    }

    @Test fun interruptionsInARowAreOne() {
        assertEquals(listOf("User", "Stopped"), said(rows(user("m1"), step("m2", stepInterrupted), idle("m3", "interrupted"), step("m4", stepInterrupted), idle("m5", "interrupted"))))
        // With something said in between they are two ends of two turns.
        assertEquals(listOf("User", "Stopped", "User", "Stopped"), said(rows(user("m1"), idle("m2", "interrupted"), user("m3"), idle("m4", "interrupted"))))
        // The call that was cut off says it already.
        assertEquals(listOf("Tools"), said(rows(step("m2", stepInterrupted, call(error = "Tool execution interrupted")), idle("m3", "interrupted"))))
    }

    @Test fun aRealPauseIsSaidUntilTheConversationGoesOn() {
        val paused = mapOf("type" to "aborted", "message" to "Paused: a shell command may still have effects.", "code" to "recovery_paused", "category" to "recovery", "recoverable" to false, "debugID" to "ses_x:call_y")
        assertEquals(listOf("User", "Tools", "Paused, needs a look"), said(rows(user("m1"), step("m2", null, call(error = "Tool execution interrupted")), idle("m3", "failed", paused))))
        assertEquals(listOf("User", "Tools", "User"), said(rows(user("m1"), step("m2", null, call(error = "Tool execution interrupted")), idle("m3", "failed", paused), user("m4"))))
        // An old server's pause over a call that really was cut off is a real one too.
        assertEquals(listOf("Tools", "Paused, needs a look"), said(rows(step("m2", null, call(error = "Tool execution interrupted")), idle("m3", "failed", oldPause))))
    }

    @Test fun oneFailureIsOneRowAndTheReasonWins() {
        val quota = mapOf("type" to "provider.quota", "message" to "Go usage limit exceeded")
        assertEquals(listOf("Usage limit reached"), said(rows(step("m1", quota), idle("m2", "failed", quota))))
        assertEquals(listOf("Usage limit reached"), said(rows(step("m1", quota), idle("m2", "failed"))))
        assertEquals(listOf("Model unavailable"), said(rows(idle("m1", "interrupted"), idle("m2", "failed", mapOf("type" to "provider.no-route", "message" to "Model unavailable: a/b")))))
        assertEquals(emptyList<String>(), said(rows(idle("m1", "succeeded"))))
    }

    @Test fun nothingInternalIsEverInARow() {
        val internal = Regex("call_|ses_|ADB=|/home/")
        val e = mapOf("type" to "odd", "message" to "Could not go on with call_a1b2c3d4e5f60718293a4b5c in /home/alice/x/y.ts (ADB=/home/alice/adb)")
        for (r in rows(step("m1", e, call(error = "Broke at /home/alice/x/y.ts, call_a1b2c3d4e5f60718293a4b5c")), idle("m2", "failed", e))) when (r) {
            is TRow.End -> assertFalse(r.ending.words, internal.containsMatchIn(r.ending.words))
            is TRow.Tools -> for (p in r.parts) {
                assertFalse(internal.containsMatchIn(briefCallError(p)))
                assertEquals("adb devices", toolLook(p).label)
            }
            else -> Unit
        }
    }
}
