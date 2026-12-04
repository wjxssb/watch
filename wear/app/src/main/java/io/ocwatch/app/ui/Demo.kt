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
        "card" -> DemoCard(sheet = true)
        "cardrow" -> DemoCard(sheet = false)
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
            "text" to "这几个文件在手表上看看",
            "files" to listOf(
                mapOf("name" to "shot.png", "mime" to "image/png", "source" to mapOf("type" to "uri", "uri" to shot)),
                mapOf("name" to "说明.pdf", "mime" to "application/pdf", "size" to 184320),
            ),
        )
    }
    ListScreen { ctx ->
        if (media) {
            item(key = "say") { Markdown("好的，录屏和语音在这里：", reading(ctx).padding(horizontal = 4.dp)) }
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
                    Text("这几个文件在手表上看看", style = T.t.body, color = T.c.text)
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
        item(key = "say") { Markdown("读了这几个文件：", reading(ctx).padding(horizontal = 4.dp)) }
        item(key = "tool") { Column(morph(ctx.spec)) { ToolLine(part) {} } }
    }
}

/** The card an agent leaves at the end of a turn, over the conversation and inside it. */
@Composable
private fun DemoCard(sheet: Boolean) {
    val t = remember { Transcript("ses_demo") }
    val part = remember {
        Part("tool", "prt_demo").apply {
            name = NEXT_STEP
            status = "completed"
            done = true
            input = jsonOf(
                "recap" to "网关的媒体接口加好了，测试都过了。还没有在真手表上装。",
                "ask" to "现在要装到手表上吗？",
                "options" to listOf(
                    mapOf("label" to "装上去", "message" to "把这个版本装到手表上"),
                    mapOf("label" to "先看截图", "message" to "先把截图发给我看看"),
                    mapOf("label" to "先不装"),
                ),
            )
        }
    }
    val msg = remember {
        Msg("msg_demo", jsonOf("id" to "msg_demo", "type" to "assistant")).also {
            it.parts.add(Part("text").apply { text = "网关的媒体接口加好了。"; done = true })
            it.parts.add(part)
        }
    }
    remember { t.items.add(msg); 0 }
    if (sheet) NextStepSheet("ses_demo", t, msg, part) {} else ListScreen { ctx ->
        item(key = "say") { Markdown("网关的媒体接口加好了。", reading(ctx).padding(horizontal = 4.dp)) }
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

@Suppress("unused")
private val keepImports: JsonObject = JsonObject(emptyMap())
