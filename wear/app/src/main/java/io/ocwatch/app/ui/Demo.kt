package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text
import io.ocwatch.app.BuildConfig
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject

/**
 * Screens built from made-up content, for looking at them while the app is being worked on (debug builds only;
 * `am start --es ocw_route demo --es ocw_arg <what>:<folder of sample files>`). Nothing here is reachable from
 * the app itself, and nothing of the wearer's own conversations is in it.
 */
@Composable
fun DemoScreen(arg: String) {
    if (!BuildConfig.DEBUG) return
    val what = arg.substringBefore(':')
    val dir = arg.substringAfter(':', "")
    when (what) {
        "files" -> DemoFiles(dir, media = false)
        "media" -> DemoFiles(dir, media = true)
        "tool" -> DemoTool(dir)
        "card", "cardrow" -> DemoCard()
        "think" -> DemoThink()
    }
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

@Suppress("unused")
private val keepImports: JsonObject = JsonObject(emptyMap())
