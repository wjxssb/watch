package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.BuildConfig
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Screens built from made-up content, for looking at them while the app is being worked on (debug builds only;
 * `am start --es ocw_route demo --es ocw_arg <what>:<folder of sample files>`). Nothing here is reachable from
 * the app itself, and nothing of the wearer's own conversations is in it.
 */
@Composable
fun DemoScreen(arg: String, key: String = "") {
    if (!BuildConfig.DEBUG) return
    val what = arg.substringBefore(':')
    val dir = arg.substringAfter(':', "")
    when (what) {
        "files" -> DemoFiles(dir, media = false)
        "media" -> DemoFiles(dir, media = true)
        "tool" -> DemoTool(dir)
        "card", "cardrow" -> DemoCard()
        "convo" -> DemoConvo(dir)
        "wb" -> DemoWorkbench(dir)
        "think" -> DemoThink()
        "signal" -> DemoSignal(dir)
        "agents" -> DemoAgents(dir, key)
        "md" -> DemoMarkdown(dir)
        "launch" -> DemoLaunch(dir)
        "ends" -> DemoEnds()
        "goal" -> DemoGoal(dir)
        "asks" -> DemoAsks(dir)
        "foot" -> DemoFoot()
    }
}

/** The button at the foot of the dial in every state it has; a tap brings the next one (and once around, none). */
@Composable
private fun DemoFoot() {
    var at by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(T.c.bg)) {
        when (at) {
            0 -> FloatingAction("Reply", Ic.Reply, overRim = true) { at++ }
            1 -> FloatingAction("Stop", Ic.Stop, container = T.c.stop, content = T.c.onStop) { at++ }
            2 -> FloatingAction("Stop?", Ic.Stop, container = T.c.red, content = T.c.onRed) { at++ }
            3 -> FloatingAction("Main", Ic.Back, container = T.c.surfaceHi, content = T.c.text) { at++ }
            4 -> FloatingAction("Use folder", Ic.Check) { at++ }
            5 -> FloatingAction("Ask about it", Ic.Chat) { at = 0 }
        }
    }
}

/**
 * The signal dots and the pointer ring over a made-up picture: the game's tool capsule (unlocked) at the bottom, the
 * window view's at the top, and all five levels in a row. `signal:<level>` picks the capsules' level (default 2).
 */
@Composable
private fun DemoSignal(arg: String) {
    val lvl = arg.toIntOrNull() ?: 2
    androidx.compose.foundation.layout.Box(
        Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(androidx.compose.ui.graphics.Color(0xFF3A6EA5), androidx.compose.ui.graphics.Color(0xFFE8D9B0), androidx.compose.ui.graphics.Color(0xFF2B4A2A)))),
    ) {
        Row(
            Modifier.align(androidx.compose.ui.Alignment.TopCenter).padding(top = 8.dp, start = 40.dp, end = 40.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(androidx.compose.ui.graphics.Color(0xE6151518)).padding(start = 9.dp, end = 9.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text("Firefox", style = T.t.tiny, color = T.c.text, maxLines = 1)
            androidx.compose.foundation.layout.Spacer(Modifier.padding(start = 5.dp))
            SignalDots(lvl)
        }
        Column(Modifier.align(androidx.compose.ui.Alignment.Center), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Row(Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(androidx.compose.ui.graphics.Color(0xF0151518)).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (l in 0..4) SignalDots(l) }
        }
        Row(
            Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 8.dp).clip(androidx.compose.foundation.shape.CircleShape)
                .background(androidx.compose.ui.graphics.Color(0xF0151518)).padding(horizontal = 3.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for (ic in listOf(Ic.Unlock, Ic.More, Ic.Keyboard, Ic.Back)) androidx.compose.foundation.layout.Box(Modifier.padding(6.dp)) {
                androidx.wear.compose.material3.Icon(ic, null, Modifier.size(14.dp), tint = androidx.compose.ui.graphics.Color(0xFFEDE7E0))
            }
        }
        PointerRing({ androidx.compose.ui.geometry.Offset(300f, 150f) })
        PointerRing({ androidx.compose.ui.geometry.Offset(120f, 300f) }, { true })
    }
}



/** The way in, one stage standing (`launch:joining|linking|problem|words`) or all of it played over and over (`launch:play`). */
@Composable
private fun DemoLaunch(which: String) {
    val retry = listOf(LaunchAction(Ic.Refresh, "Try again") { })
    val stage = LaunchStage.entries.firstOrNull { it.name.equals(which, ignoreCase = true) }
    if (stage != null || which == "words") {
        LaunchScreen(stage ?: LaunchStage.Joining, if (stage == null) "Approve this watch" else "my-pc", if (stage == null) "in the Tailscale admin console" else "is not answering", retry.takeIf { stage != null }.orEmpty(), onOptions = { }, mark = if (stage == null) Ic.Shield else null, words = stage == null)
        return
    }
    var target by remember { androidx.compose.runtime.mutableStateOf(LaunchStage.Joining) }
    LaunchedEffect(Unit) {
        while (true) for ((s, ms) in listOf(LaunchStage.Joining to 3000L, LaunchStage.Linking to 3000L, LaunchStage.Connected to 3000L, LaunchStage.Problem to 3500L)) { target = s; kotlinx.coroutines.delay(ms) }
    }
    LaunchOver(covers(target, known = false), target, "demo", content = { DemoThink() }) { LaunchScreen(it, "my-pc", "is not answering", retry, onOptions = { }) }
}

/** Every way a call and a turn can end, as OpenCode stores them now and as it did before it had codes. */
@Composable
private fun DemoEnds() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val id = "ses_demo_ends"
    remember {
        val store = app.store
        if (store.sessions.none { it.id == id }) store.sessions.add(0, io.ocwatch.app.data.SessionInfo(jsonOf("id" to id, "title" to "How things end", "agent" to "build", "model" to mapOf("id" to "qwen4-35b"), "location" to mapOf("directory" to "/home/alice"))))
        val t = store.transcript(id)
        t.items.clear()
        var n = 0
        fun add(type: String, vararg v: Pair<String, Any?>) = Msg("msg_e${n++}", jsonOf("id" to "msg_e$n", "type" to type, *v)).also { t.items.add(it) }
        fun call(command: String, error: String = "", code: String? = null) = Part("tool", "prt_e${n++}").apply {
            name = "shell"; input = jsonOf("command" to command); done = true; status = if (error.isEmpty()) "completed" else "error"; this.error = error
            if (error.isNotEmpty()) failure = jsonOf("type" to "aborted", "message" to error, "code" to code)
        }
        val cut = mapOf("type" to "aborted", "message" to "Step interrupted")
        add("user", "text" to "Install the app on the watch")
        add("assistant", "error" to cut).parts.addAll(listOf(Part("text").apply { text = "The build is ready. I'll look for the watch first."; done = true }, call("ADB=/home/alice/.local/opt/platform-tools/adb\n\$ADB devices", "The user declined this tool call")))
        add("idle", "outcome" to "failed", "error" to mapOf("type" to "aborted", "message" to "Automatic recovery paused: shell call_a1b2c3d4e5f60718293a4b5c (`ADB=/home/alice/.local/opt/platform-tools/adb`; no process record). Check its effects"))
        add("user", "text" to "Go on")
        add("assistant").parts.addAll(listOf(call("./gradlew :app:assembleDebug"), call("git status"), call("cat /home/alice/app/build.gradle"), call("adb install app.apk", "The app asked to approve this call disconnected before anyone answered. It did not run.", "session_disconnected"), call("curl https://example.org", "Exit code 6: could not resolve host")))
        add("assistant", "error" to cut)
        add("idle", "outcome" to "interrupted")
        add("user", "text" to "Once more")
        add("assistant").parts.add(call("adb install app.apk", "Tool execution interrupted", "tool_interrupted"))
        add("idle", "outcome" to "failed", "error" to mapOf("type" to "aborted", "code" to "recovery_paused", "category" to "recovery", "recoverable" to false, "debugID" to "ses_demo:call_a1b2", "message" to "Paused: a shell command was cut off and may have done part of its work.", "detail" to "shell call_a1b2c3d4e5f60718293a4b5c (`adb install app.apk`; no process record)"))
        t.loaded = true
    }
    LaunchedEffect(Unit) { nav.replace("session", id) }
}

/** A Markdown file read as an answer (`md:<file>`): one list row per block, as in a conversation. */
@Composable
private fun DemoMarkdown(file: String) {
    val blocks = remember(file) { markdownBlocks(runCatching { java.io.File(file).readText() }.getOrDefault("(no file)")) }
    ListScreen { ctx -> markdownItems("md", blocks, ctx) }
}

private fun filePart(uri: String, mime: String, name: String): Part =
    Part("file").apply { input = jsonOf("type" to "file", "uri" to uri, "mime" to mime, "name" to name); done = true }

/** A conversation carrying a picture, a film, a recording and a document. */
@Composable
private fun DemoFiles(dir: String, media: Boolean) {
    val shot = "file://$dir/shot.png"
    val anim = "file://$dir/anim.gif"
    val film = "file://$dir/demo.mp4"
    val sound = "file://$dir/note.mp3"
    val user = remember(dir) {
        jsonOf(
            "text" to "Have a look at these files on the watch",
            "files" to listOf(
                mapOf("name" to "shot.png", "mime" to "image/png", "source" to mapOf("type" to "uri", "uri" to shot)),
                mapOf("name" to "notes.pdf", "mime" to "application/pdf", "size" to 184320),
            ),
        )
    }
    ListScreen { ctx ->
        if (media) {
            item(key = "say") { Markdown("Here are the recording and the voice note:", reading(ctx).padding(horizontal = 4.dp)) }
            item(key = "film") { Column(morph(ctx.spec)) { AttachmentView(messageFile(filePart(film, "video/mp4", "demo.mp4")), large = true) } }
            item(key = "sound") { Column(morph(ctx.spec)) { AttachmentView(messageFile(filePart(sound, "audio/mpeg", "note.mp3")), large = true) } }
            item(key = "long") { Column(morph(ctx.spec)) { AttachmentView(messageFile(filePart("file://$dir/long.mp4", "video/mp4", "long.mp4")), large = true) } }
            return@ListScreen
        }
        item(key = "u") {
            Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Column(
                    Modifier.widthIn(max = 168.dp).clip(RoundedCornerShape(16.dp, 16.dp, 5.dp, 16.dp))
                        .background(T.c.accentDim.copy(alpha = 0.7f)).padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("Have a look at these files on the watch", style = T.t.body, color = T.c.text)
                    for (a in attachmentsOf(user)) AttachmentView(a, Modifier.padding(top = 4.dp))
                }
            }
        }
        item(key = "gif") { Column(morph(ctx.spec)) { AttachmentView(messageFile(filePart(anim, "image/gif", "anim.gif")), large = true) } }
    }
}

/** A tool whose result brought files back: a picture, a film, a document. */
@Composable
private fun DemoTool(dir: String) {
    val part = remember(dir) {
        Part("tool", "prt_t").apply {
            name = "read"
            status = "completed"
            done = true
            input = jsonOf("filePath" to "$dir/demo.mp4")
            content = listOf(
                jsonOf("type" to "text", "text" to "read 3 files"),
                jsonOf("type" to "file", "uri" to "file://$dir/shot.png", "mime" to "image/png", "name" to "shot.png"),
                jsonOf("type" to "file", "uri" to "file://$dir/demo.mp4", "mime" to "video/mp4", "name" to "demo.mp4"),
                jsonOf("type" to "file", "uri" to "file://$dir/notes.txt", "mime" to "text/plain", "name" to "notes.txt", "size" to 28),
            )
        }
    }
    ListScreen { ctx ->
        item(key = "say") { Markdown("Read these files:", reading(ctx).padding(horizontal = 4.dp)) }
        item(key = "tool") { Column(morph(ctx.spec)) { ToolLine(part) {} } }
    }
}

/** The card an agent leaves at the end of a turn, over the conversation and inside it. */
@Composable
private fun DemoCard() {
    val t = remember { Transcript("ses_demo") }
    val part = remember {
        Part("tool", "prt_demo").apply {
            name = NEXT_STEP
            status = "completed"
            done = true
            input = jsonOf(
                "recap" to "The gateway's media routes are in and the tests pass. Not installed on the real watch yet.",
                "ask" to "Install it on the watch now?",
                "options" to listOf(
                    mapOf("label" to "Install it", "message" to "Put this build on the watch"),
                    mapOf("label" to "Screenshots first", "message" to "Send me the screenshots first"),
                    mapOf("label" to "Not now"),
                ),
            )
        }
    }
    val msg = remember {
        Msg("msg_demo", jsonOf("id" to "msg_demo", "type" to "assistant")).also {
            it.parts.add(Part("text").apply { text = "The gateway's media routes are in."; done = true })
            it.parts.add(part)
        }
    }
    remember { t.items.add(msg); 0 }
    ListScreen { ctx ->
        item(key = "say") { Markdown("The gateway's media routes are in.", reading(ctx).padding(horizontal = 4.dp)) }
        item(key = "card") { Column(morph(ctx.spec)) { NextStepRow(t, msg, part) } }
        item(key = "answered") {
            val answered = remember { Transcript("ses_demo2") }
            remember {
                answered.items.add(msg)
                answered.items.add(Msg("msg_u", jsonOf("id" to "msg_u", "type" to "user", "metadata" to mapOf(NEXT_STEP_MARK to mapOf("partID" to "prt_demo", "option" to 0)))))
                0
            }
            Column(morph(ctx.spec)) { NextStepRow(answered, msg, part) }
        }
    }
}

/** A thought streaming word by word, then the answer below it: the row must not move or grow. */
@Composable
private fun DemoThink() {
    val nav = LocalNav.current
    val t = remember { Transcript("ses_think") }
    val thought = remember { Part("reasoning").apply { started = System.currentTimeMillis() } }
    val answer = remember { Part("text") }
    val msg = remember { Msg("msg_think", jsonOf("id" to "msg_think", "type" to "assistant")).also { it.parts.add(thought); it.parts.add(answer); t.items.add(it) } }
    // Streams on outside the screen, so the thought goes on while its own page is open.
    remember { kotlinx.coroutines.MainScope().launch {
        val words = ("**Reading the list code** The transcript follows the stream while the wearer is at the end. " +
            "A row that grows on every word pulls the view down. **Checking the thought row** It showed the newest 220 " +
            "characters while live, then folded away when done, so everything below jumped. A fixed height fixes that.")
            .split(' ')
        for (w in words) {
            kotlinx.coroutines.delay(120)
            thought.text += (if (thought.text.isEmpty()) "" else if (w.startsWith("**") && !thought.text.endsWith("**")) "\n\n" else " ") + w +
                (if (w.endsWith("**")) "\n\n" else "")
        }
        thought.ended = System.currentTimeMillis(); thought.done = true
        answer.text = "The thought is now one quiet row."; answer.done = true
    } }
    ListScreen { ctx ->
        item(key = "u") { Markdown("Why does the view jump?", reading(ctx).padding(horizontal = 4.dp)) }
        item(key = "think") { Column(morph(ctx.spec)) { ThinkRow(thought) { nav.go("thought", ThoughtArgs(t, msg.id, 0, thought)) } } }
        item(key = "a") { Column(morph(ctx.spec)) { if (answer.done) Markdown(answer.text) else Dots() } }
    }
}

/**
 * The real conversation screen over a made-up conversation: an earlier turn with every kind of row, then a turn
 * played live (thinking, tools running and failing, an answer streaming, the card at the end). `ocw_arg convo:` plays
 * it once; `convo:still` shows it finished.
 */
@Composable
private fun DemoConvo(mode: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val id = "ses_demo_convo"
    remember {
        val store = app.store
        val t = store.transcript(id)
        t.items.clear()
        if (store.sessions.none { it.id == id }) store.sessions.add(0, io.ocwatch.app.data.SessionInfo(jsonOf(
            "id" to id, "title" to "Smooth the conversation", "agent" to "build",
            "model" to mapOf("id" to "qwen4-35b", "variant" to "xhigh"), "location" to mapOf("directory" to "/home/alice/opencode-watch"),
        )))
        val now = System.currentTimeMillis()
        fun user(mid: String, text: String, at: Long) = Msg(mid, jsonOf("id" to mid, "type" to "user", "text" to text, "time" to mapOf("created" to at)))
        fun assistant(mid: String) = Msg(mid, jsonOf("id" to mid, "type" to "assistant"))
        fun tool(pid: String, name: String, input: Map<String, Any?>, status: String = "completed", error: String = "") = Part("tool", pid).apply {
            this.name = name; this.status = status; this.input = jsonOf(*input.entries.map { it.key to it.value }.toTypedArray())
            this.error = error; done = status == "completed" || status == "error"
        }
        t.items.add(user("msg_u1", "Why does the list jump when the answer streams?", now - 600_000))
        t.items.add(assistant("msg_a1").also { m ->
            m.parts.add(Part("reasoning").apply { text = "**Reading the list code**\n\nThe view follows the stream."; started = now - 590_000; ended = now - 583_000; done = true })
            m.parts.add(tool("prt_1", "read", mapOf("filePath" to "/home/alice/opencode-watch/wear/app/src/main/java/io/ocwatch/app/ui/Session.kt")))
            m.parts.add(tool("prt_2", "grep", mapOf("pattern" to "scrollToItem")))
            m.parts.add(tool("prt_3", "grep", mapOf("pattern" to "reasoning_effort"), "error", "Search path does not exist: /tmp/x"))
            m.parts.add(Part("text").apply { text = "## What happens\n\nThe thought row showed **the newest 220 characters**, so it grew on every word.\n\n- It folded when done\n- Everything below jumped\n\nThe fix keeps the row at `one height`."; done = true })
        })
        t.items.add(Msg("msg_s1", jsonOf("id" to "msg_s1", "type" to "shell", "command" to "git status --short", "status" to "completed", "exit" to 0,
            "output" to mapOf("output" to " M wear/app/src/main/java/io/ocwatch/app/ui/Session.kt\n?? wear/app/src/main/java/io/ocwatch/app/ui/Thought.kt"))))
        t.items.add(user("msg_u2", "Make the whole conversation feel smooth", now - 5_000))
        t.loaded = true
        if (mode == "still") {
            t.items.add(assistant("msg_a2").also { m ->
                m.parts.add(Part("reasoning").apply { text = "**Planning the motion**\n\nFade rows in."; started = now - 4_000; ended = now - 1_000; done = true })
                m.parts.add(tool("prt_4", "edit", mapOf("filePath" to "wear/app/src/main/java/io/ocwatch/app/ui/Session.kt")))
                m.parts.add(Part("text").apply { text = "Rows now fade in, tools share one card, and the footer says what is happening."; done = true })
                m.parts.add(tool("prt_card", NEXT_STEP, mapOf("recap" to "Motion and grouping are in; checked on the emulator.", "ask" to "Install it on the watch?",
                    "options" to listOf(mapOf("label" to "Install it"), mapOf("label" to "Not now")))))
            })
        } else kotlinx.coroutines.MainScope().launch {
            kotlinx.coroutines.delay(1500)
            store.busy[id] = "busy"
            val keep = launch { while (true) { store.busy[id] = "busy"; kotlinx.coroutines.delay(300) } }
            val m = assistant("msg_a2").also { it.live = true }
            t.items.add(m)
            val r = Part("reasoning").apply { started = System.currentTimeMillis() }
            m.parts.add(r)
            for (w in "**Planning the motion** Rows should fade in where they land. Tools belong in one card. The footer can say what runs.".split(' ')) {
                kotlinx.coroutines.delay(110); r.text += (if (r.text.isEmpty()) "" else " ") + w
            }
            r.ended = System.currentTimeMillis(); r.done = true
            val a = tool("prt_4", "read", mapOf("filePath" to "wear/app/src/main/java/io/ocwatch/app/ui/Components.kt"), "running")
            m.parts.add(a); kotlinx.coroutines.delay(1600); a.status = "completed"; a.done = true
            val b = tool("prt_5", "edit", mapOf("filePath" to "wear/app/src/main/java/io/ocwatch/app/ui/Session.kt"), "running")
            m.parts.add(b); kotlinx.coroutines.delay(1400); b.status = "completed"; b.done = true
            val c = tool("prt_6", "bash", mapOf("command" to "./gradlew :app:testDebugUnitTest"), "running")
            m.parts.add(c); kotlinx.coroutines.delay(1800); c.status = "error"; c.error = "1 test failed"; c.done = true
            val x = Part("text"); m.parts.add(x)
            for (w in "Rows now fade in where they land, the calls of a step share one card, and the footer says what is happening right now and for how long.\n\nPressing a card makes it sink a little.".split(' ')) {
                kotlinx.coroutines.delay(90); x.text += (if (x.text.isEmpty()) "" else " ") + w
            }
            x.done = true
            m.parts.add(tool("prt_card", NEXT_STEP, mapOf("recap" to "Motion and grouping are in; checked on the emulator.", "ask" to "Install it on the watch?",
                "options" to listOf(mapOf("label" to "Install it"), mapOf("label" to "Not now")))))
            m.live = false
            keep.cancel(); store.busy.remove(id)
        }
        0
    }
    LaunchedEffect(Unit) { nav.go("session", id) }
}

/** A listing of the PC's windows for 工作台 to show in place of the PC's own (debug builds only). */
object DemoDesktop { var windows: List<JsonObject>? = null }

/** 工作台 with a listing of desktop windows handed in as base64 JSON (`ocw_arg wb:<base64>`): the real screen, made-up windows. */
@Composable
private fun DemoWorkbench(b64: String) {
    val nav = LocalNav.current
    remember(b64) {
        DemoDesktop.windows = runCatching<List<JsonObject>> {
            val text = String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT))
            (io.ocwatch.app.net.LenientJson.parseToJsonElement(text) as JsonObject)["windows"].arr.mapNotNull { it.obj }
        }.getOrNull()
        0
    }
    LaunchedEffect(Unit) { nav.go("workbench", null as String?) }
}

/** What an agent asks of the wearer: leave to do something (`asks:permission`), or questions to answer (`asks:form`). */
@Composable
private fun DemoAsks(which: String) {
    if (which == "form") FormSheet(jsonOf(
        "id" to "form_demo", "sessionID" to "ses_demo", "title" to "Before I start",
        "fields" to listOf(
            mapOf("key" to "where", "type" to "string", "title" to "Where should it go?", "required" to true, "custom" to true,
                "options" to listOf(mapOf("value" to "a", "label" to "The settings page", "description" to "Beside the other switches"), mapOf("value" to "b", "label" to "A page of its own"))),
            mapOf("key" to "also", "type" to "multiselect", "title" to "What else?", "options" to listOf(mapOf("value" to "x", "label" to "Write tests"), mapOf("value" to "y", "label" to "Update the notes"))),
            mapOf("key" to "now", "type" to "boolean", "title" to "Start right away?"),
        ),
    )) else PermissionSheet(jsonOf(
        "id" to "per_demo", "sessionID" to "ses_demo", "action" to "shell", "resources" to listOf("npm install --save-dev vitest"), "save" to listOf("npm install *"),
        "metadata" to mapOf("command" to "npm install --save-dev vitest"),
    ))
}

/** A goal in each of its states (`goal:active|waiting|paused|blocked|stopped|review|done|none`). */
@Composable
private fun DemoGoal(which: String) {
    val rest = which !in listOf("active", "waiting", "done")
    val g = if (which == "none") jsonOf() else jsonOf(
        "state" to if (which == "blocked") "paused" else which,
        "condition" to "The new settings page opens in under a second, every switch keeps what it was set to after a restart, and all the tests pass on both machines.",
        "turns" to if (which == "stopped") 20 else 7, "maxTurns" to 20, "minutes" to 95, "maxMinutes" to 240,
        "milestones" to listOf(
            mapOf("id" to "a", "title" to "The page opens in under a second", "status" to "passed", "evidence" to "Opened ten times: 0.4 to 0.7 s."),
            mapOf("id" to "b", "title" to "Switches keep what they were set to", "status" to if (which == "review" || which == "done") "passed" else "in_progress"),
            mapOf("id" to "c", "title" to "Tests pass on both machines", "status" to if (which == "review" || which == "done") "passed" else if (which == "blocked") "failed" else "pending"),
        ),
        "passed" to if (which == "review" || which == "done") 3 else 1,
        "next" to "Restart the second machine and look at the switches again", "note" to if (which == "blocked") "The second machine is switched off: turn it on to go on" else "",
        "blocked" to (which == "blocked"), "exhausted" to (which == "stopped"), "verified" to (which == "done"),
        "actions" to when { which == "active" || which == "waiting" -> listOf("pause", "clear"); which == "review" -> listOf("confirm", "resume", "clear"); which == "stopped" -> listOf("clear"); rest -> listOf("resume", "clear"); else -> listOf("clear") },
    )
    GoalPage(g, onSet = {}, onAct = {})
}

/**
 * The real conversation screen over a made-up conversation that sent out three research agents and a reviewer and
 * left a watcher script running in the background (`ocw_arg agents:`); `agents:<window>` opens that window first
 * (r1, r2, r3, rv, or job).
 */
@Composable
private fun DemoAgents(open: String, navKey: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val root = "ses_demo_agents"
    val kids = listOf(
        Triple("ses_demo_r1", "research", "Check the leak timeline and spec rumours"),
        Triple("ses_demo_r2", "research", "Check NVIDIA's official word and earnings"),
        Triple("ses_demo_r3", "research", "Check Chinese coverage and the supply chain"),
        Triple("ses_demo_rv", "code-reviewer", "Review the summary against the sources"),
    )
    val job = "sh_demo_watch"
    // Opened once; coming back to the demo from it leaves the demo (which ends its made-up state), never sets it up again.
    val went = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (!went.value) remember {
        val store = app.store
        val now = System.currentTimeMillis()
        fun info(id: String, agent: String, title: String, parent: String?, outcome: String? = null, at: Long = now) = io.ocwatch.app.data.SessionInfo(jsonOf(
            "id" to id, "title" to title, "agent" to agent, "parentID" to parent, "outcome" to outcome,
            "model" to mapOf("id" to "qwen4-35b"), "location" to mapOf("directory" to "/home/alice"),
            "time" to mapOf("created" to at, "updated" to at),
        ))
        if (store.sessions.none { it.id == root }) store.sessions.add(0, info(root, "build", "RTX 60 rumours, checked across sources", null, at = now - 300_000))
        store.madeUpHelpers.addAll(kids.map { it.first })
        store.helpers["ses_demo_r1"] = info("ses_demo_r1", "research", kids[0].third, root, at = now - 260_000)
        store.helpers["ses_demo_r2"] = info("ses_demo_r2", "research", kids[1].third, root, outcome = "succeeded", at = now - 258_000)
        store.helpers["ses_demo_r3"] = info("ses_demo_r3", "research", kids[2].third, root, at = now - 255_000)
        store.helpers["ses_demo_rv"] = info("ses_demo_rv", "code-reviewer", kids[3].third, root, outcome = "failed", at = now - 90_000)
        fun user(mid: String, text: String, at: Long) = Msg(mid, jsonOf("id" to mid, "type" to "user", "text" to text, "time" to mapOf("created" to at)))
        fun tool(pid: String, name: String, input: Map<String, Any?>, meta: Map<String, Any?> = emptyMap(), status: String = "completed") = Part("tool", pid).apply {
            this.name = name; this.status = status; this.input = jsonOf(*input.entries.map { it.key to it.value }.toTypedArray())
            metadata = jsonOf(*meta.entries.map { it.key to it.value }.toTypedArray()); done = status == "completed" || status == "error"; started = now - 250_000
        }
        val t = store.transcript(root)
        t.items.clear()
        t.items.add(user("msg_u1", "Are the RTX 60 rumours real? Check several sources.", now - 300_000))
        t.items.add(Msg("msg_a1", jsonOf("id" to "msg_a1", "type" to "assistant")).also { m ->
            m.parts.add(Part("text").apply { text = "I'll send three researchers out in parallel and keep an eye on the feeds."; done = true })
            for ((i, k) in kids.take(3).withIndex()) m.parts.add(tool("prt_s$i", "subagent", mapOf("agent" to k.second, "description" to k.third, "prompt" to "…"), mapOf("sessionID" to k.first, "status" to "running"), "running"))
            m.parts.add(tool("prt_w", "bash", mapOf("command" to "while sleep 60; do curl -s https://videocardz.com/feed | grep -i rubin; done", "description" to "Watch the news feed for Rubin"),
                mapOf("shellID" to job, "status" to "running")))
            m.parts.add(tool("prt_r", "read", mapOf("filePath" to "/home/alice/notes/rtx60.md")))
        })
        t.items.add(Msg("msg_a2", jsonOf("id" to "msg_a2", "type" to "assistant")).also { m ->
            m.parts.add(tool("prt_v", "subagent", mapOf("agent" to "code-reviewer", "description" to kids[3].third), mapOf("sessionID" to "ses_demo_rv")))
        })
        t.loaded = true
        for ((i, k) in kids.withIndex()) {
            val c = store.transcript(k.first)
            c.items.clear()
            c.items.add(user("msg_k${i}u", "Today is 2026-12-04. Task: ${k.third}. Use websearch for leads and webfetch to read the articles themselves, not the summaries. Report a compact list of evidence: claim, source read, quote, supports or not.", now - 250_000))
            c.items.add(Msg("msg_k${i}a", jsonOf("id" to "msg_k${i}a", "type" to "assistant")).also { m ->
                m.parts.add(Part("reasoning").apply { text = "**Finding the first sources**"; started = now - 240_000; ended = now - 236_000; done = true })
                m.parts.add(tool("prt_k${i}1", "websearch", mapOf("query" to "kopite7kimi Rubin GeForce schedule")))
                m.parts.add(tool("prt_k${i}2", "webfetch", mapOf("url" to "https://videocardz.com/newz/nvidia-reportedly-has-a-release-schedule")))
                m.parts.add(Part("text").apply { text = if (i == 1) "## Findings\n\n- The earnings call **never mentions** RTX 60.\n- Revenue figures match the press release." else "Reading the second source…"; done = i == 1 })
            })
            c.loaded = true
        }
        store.shells[job] = jsonOf("id" to job, "status" to "running", "command" to "while sleep 60; do curl -s https://videocardz.com/feed | grep -i rubin; done",
            "metadata" to mapOf("sessionID" to root), "time" to mapOf("started" to now - 250_000))
        // Kept for as long as the demo's place in the navigation exists; when it goes, the made-up state goes too.
        val updater = kotlinx.coroutines.MainScope()
        nav.hold(navKey.ifEmpty { "demo-agents" }, create = { updater }, onGone = {
            (it as kotlinx.coroutines.CoroutineScope).coroutineContext[kotlinx.coroutines.Job]?.cancel()
            for (k in kids) { store.busy.remove(k.first); store.helpers.remove(k.first); store.madeUpHelpers.remove(k.first) }
            store.shells.remove(job)
            store.sessions.removeAll { s -> s.id == root }
        })
        updater.launch {
            // The PC's own lists do not know these: keep them as they are while the demo is up.
            while (true) {
                store.busy["ses_demo_r1"] = "running"; store.busy["ses_demo_r3"] = "running"
                if (store.sessions.none { it.id == root }) store.sessions.add(0, info(root, "build", "RTX 60 rumours, checked across sources", null, at = now - 300_000))
                // The PC has no such children, and a conversation's reload drops children it no longer has.
                for ((i, k) in kids.withIndex()) if (store.helpers[k.first] == null)
                    store.helpers[k.first] = info(k.first, k.second, k.third, root, outcome = listOf(null, "succeeded", null, "failed")[i], at = now - 260_000 + i * 1000)
                if (store.shells[job]?.get("status").let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } != "killed")
                    store.shells[job] = jsonOf("id" to job, "status" to "running", "command" to "while sleep 60; do curl -s https://videocardz.com/feed | grep -i rubin; done",
                        "metadata" to mapOf("sessionID" to root), "time" to mapOf("started" to now - 250_000))
                kotlinx.coroutines.delay(400)
            }
        }
        0
    }
    LaunchedEffect(Unit) {
        val id = when (open) { "r1" -> "ses_demo_r1"; "r2" -> "ses_demo_r2"; "r3" -> "ses_demo_r3"; "rv" -> "ses_demo_rv"; else -> root }
        if (went.value) { nav.back(); return@LaunchedEffect }
        if (open == "home") return@LaunchedEffect
        went.value = true
        nav.go("session", id)
    }
}
