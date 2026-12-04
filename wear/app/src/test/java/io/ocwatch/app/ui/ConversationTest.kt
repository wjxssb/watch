package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.json.JsonObject

/** What a file in a conversation is, and how long it runs. */
class FileKindTest {
    @Test fun byTypeAndName() {
        assertEquals(FileKind.Image, fileKindOf("/a/shot.png"))
        assertEquals(FileKind.Image, fileKindOf("data:image/gif;base64,AAA"))
        assertEquals(FileKind.Video, fileKindOf("/a/demo.MP4"))
        assertEquals(FileKind.Video, fileKindOf("file:///a/screen.webm"))
        assertEquals(FileKind.Video, fileKindOf("/a/no-extension", "video/quicktime"))
        assertEquals(FileKind.Audio, fileKindOf("/a/note.m4a"))
        assertEquals(FileKind.Audio, fileKindOf("/a/voice", "audio/ogg"))
        assertEquals(FileKind.Doc, fileKindOf("/a/report.pdf", "application/pdf"))
        assertEquals(FileKind.Doc, fileKindOf("/a/notes.txt"))
        // A name with a dot in the folder but none in the file is not an extension.
        assertEquals(FileKind.Doc, fileKindOf("/a/v1.2/README"))
        // .ts is a TypeScript file as often as a transport stream: the type it comes with decides (Codex on #1).
        assertEquals(FileKind.Doc, fileKindOf("/a/main.ts", "text/plain"))
        assertEquals(FileKind.Doc, fileKindOf("file:///p/main.ts", "application/typescript"))
        assertEquals(FileKind.Video, fileKindOf("/a/stream.ts", "video/mp2t"))
        assertEquals(FileKind.Video, fileKindOf("/a/stream.ts"))
    }

    @Test fun momentsAndTheirPictures() {
        // The tenth is what tells one frame from the next.
        assertEquals("0:00.0", stampOf(0.0))
        assertEquals("0:12.4", stampOf(12.49))
        assertEquals("1:05.0", stampOf(65.0))
        assertEquals("0:00.0", stampOf(-3.0))
        // The picture of a moment comes from the file itself, with the moment in the query and the path encoded.
        val uri = mediaFrame("/home/x/a film.mp4", 12.45, 720)
        assertTrue(uri.startsWith("gw:/watch/media?op=frame&"))
        assertTrue(uri.contains("t=12.45"))
        assertTrue(uri.contains("size=720"))
        assertTrue(uri.contains("path=%2Fhome%2Fx%2Fa%20film.mp4"))
    }

    @Test fun aFileTheAgentPutInItsAnswerCanBeOpenedAndQuoted() {
        // A tool's result names the item inside it; the agent's own file part is the file itself, and asking for
        // an item that is not there would find nothing (Codex on #1).
        val own = toolFile(
            jsonOf(
                "type" to "file", "mime" to "application/pdf", "name" to "报告.pdf", "uri" to "",
                "ocw" to mapOf("session" to "ses_a", "message" to "msg_b", "part" to 2),
            ),
        )
        assertEquals("session=ses_a&message=msg_b&part=2", own.ref)
        val fromTool = toolFile(
            jsonOf(
                "type" to "file", "mime" to "image/png", "name" to "shot.png", "uri" to "",
                "ocw" to mapOf("session" to "ses_a", "message" to "msg_b", "part" to 2, "item" to 1),
            ),
        )
        assertEquals("session=ses_a&message=msg_b&part=2&item=1", fromTool.ref)
    }

    @Test fun aMarkSaysWhatItIsAPictureOf() {
        assertEquals("demo.mp4 第 0:12.4\n/home/x/demo.mp4", markSubject("demo.mp4 第 0:12.4", "/home/x/demo.mp4"))
        assertEquals("「微信」窗口", markSubject("「微信」窗口", null))
        assertEquals("「微信」窗口", markSubject("「微信」窗口", ""))
        // A subject that already names the file does not say it twice.
        assertEquals("《/home/x/a.pdf》第 3 页", markSubject("《/home/x/a.pdf》第 3 页", "/home/x/a.pdf"))
    }

    @Test fun lengths() {
        assertEquals("", clockOf(0.0))
        assertEquals("0:07", clockOf(7.4))
        assertEquals("1:05", clockOf(65.0))
        assertEquals("12:00", clockOf(720.0))
        assertEquals("1:02:30", clockOf(3750.0))
    }
}

/** Files a message carries: what they are, what stands for them, and what opens them. */
class AttachmentTest {
    private fun userFiles(vararg files: JsonObject) = attachmentsOf(jsonOf("files" to files.toList()))

    @Test fun aPictureKeepsItsLargeVersion() {
        val a = userFiles(jsonOf("name" to "shot.png", "mime" to "image/png", "source" to mapOf("type" to "uri", "uri" to "file:///home/f/shot.png"))).single()
        assertEquals(FileKind.Image, a.kind)
        assertEquals("/home/f/shot.png", a.path)
        assertEquals("/home/f/shot.png", a.thumb)
        assertEquals("/home/f/shot.png", a.zoom)
    }

    @Test fun aFilmIsStoodForByAFrameOfItself() {
        val a = userFiles(jsonOf("name" to "demo.mp4", "mime" to "video/mp4", "source" to mapOf("type" to "uri", "uri" to "file:///home/f/demo.mp4"))).single()
        assertEquals(FileKind.Video, a.kind)
        assertTrue(a.media)
        assertTrue(a.thumb!!.startsWith("gw:/watch/media?op=poster"))
        assertTrue(a.thumb!!.contains("%2Fhome%2Ff%2Fdemo.mp4"))
        assertNull(a.zoom)
    }

    @Test fun aRecordingOfSoundIsStoodForByItsWave() {
        val a = userFiles(jsonOf("name" to "note.m4a", "mime" to "audio/mp4", "source" to mapOf("type" to "uri", "uri" to "file:///home/f/note.m4a"))).single()
        assertEquals(FileKind.Audio, a.kind)
        assertTrue(a.thumb!!.startsWith("gw:/watch/media?op=poster"))
    }

    @Test fun aFilmWhoseBytesAreInTheMessageHasNoFrameUntilItIsSaved() {
        val a = userFiles(jsonOf(
            "name" to "clip.mp4", "mime" to "video/mp4", "size" to 900000,
            "ocw" to mapOf("session" to "ses_1", "message" to "msg_1", "index" to 0),
        )).single()
        assertEquals(FileKind.Video, a.kind)
        assertNull(a.thumb)
        assertNull(a.path)
        assertEquals("session=ses_1&message=msg_1&index=0", a.ref)
    }

    @Test fun aDocumentIsALineThatSaysWhatItIs() {
        val a = userFiles(jsonOf("name" to "报告.pdf", "mime" to "application/pdf", "size" to 2048)).single()
        assertEquals(FileKind.Doc, a.kind)
        assertEquals(Ic.Book, attachmentIcon(a))
        assertNull(a.thumb)
        assertEquals("报告.pdf", a.name)
    }

    @Test fun aToolResultFileIsTheSameKindOfThing() {
        val film = toolFile(jsonOf("type" to "file", "uri" to "file:///home/f/run.mov", "mime" to "video/quicktime", "name" to "run.mov"))
        assertEquals(FileKind.Video, film.kind)
        assertTrue(film.thumb!!.startsWith("gw:/watch/media?op=poster"))
        val shot = toolFile(jsonOf(
            "type" to "file", "uri" to "", "mime" to "image/png", "name" to "screen.png",
            "ocw" to mapOf("session" to "ses_1", "message" to "msg_2", "call" to "call_9", "item" to 1),
        ))
        assertEquals(FileKind.Image, shot.kind)
        assertEquals("gw:/watch/attachment?session=ses_1&message=msg_2&call=call_9&item=1&size=420", shot.thumb)
        assertEquals("gw:/watch/attachment?session=ses_1&message=msg_2&call=call_9&item=1&size=1200", shot.zoom)
    }

    @Test fun somethingWithNoNameStillSaysWhatItIs() {
        assertEquals("Video", userFiles(jsonOf("mime" to "video/mp4")).single().name)
        assertEquals("Sound", userFiles(jsonOf("mime" to "audio/mpeg")).single().name)
        assertEquals("Picture", userFiles(jsonOf("mime" to "image/png")).single().name)
    }
}

/** The card an agent leaves at the end of a turn. */
class NextStepTest {
    private fun card(vararg options: Pair<String, String?>) = jsonOf(
        "recap" to "改好了，测试过了。",
        "ask" to "现在要发布吗？",
        "options" to options.map { (label, message) -> if (message == null) mapOf("label" to label) else mapOf("label" to label, "message" to message) },
    )

    @Test fun whatTheAgentWroteIsWhatIsShown() {
        val c = parseNextStep(card("发布" to "把这次改动发布到线上", "先别" to null))
        assertEquals("改好了，测试过了。", c.recap)
        assertEquals("现在要发布吗？", c.ask)
        assertEquals(listOf("发布", "先别"), c.options.map { it.label })
        // A key with no words of its own sends its own name; one with other words must show them.
        assertEquals("先别", c.options[1].message)
        assertTrue(c.options[0].spellsOut)
        assertTrue(!c.options[1].spellsOut)
    }

    @Test fun atMostThreeAnswers() {
        val c = parseNextStep(card("一" to null, "二" to null, "三" to null, "四" to null))
        assertEquals(3, c.options.size)
    }

    @Test fun anEmptyKeyIsNoKey() {
        assertEquals(listOf("好"), parseNextStep(jsonOf("recap" to "x", "ask" to "y", "options" to listOf(mapOf("label" to " "), mapOf("label" to "好")))).options.map { it.label })
        assertEquals(0, parseNextStep(null).options.size)
        assertEquals("", parseNextStep(null).ask)
    }

    private fun user(mark: Map<String, Any?>? = null) =
        if (mark == null) jsonOf("id" to "msg_u", "type" to "user") else jsonOf("id" to "msg_u", "type" to "user", "metadata" to mapOf("opencode.next_step" to mark))

    @Test fun aCardWithNothingAfterItIsStillWaiting() {
        assertNull(nextStepAnswer(emptyList(), "prt_1"))
        // A note or another answer is not an answer to the card.
        assertNull(nextStepAnswer(listOf(jsonOf("id" to "msg_a", "type" to "assistant")), "prt_1"))
    }

    @Test fun aTappedKeyIsRecordedOnTheMessageItSent() {
        assertEquals(1, nextStepAnswer(listOf(user(mapOf("messageID" to "msg_1", "partID" to "prt_1", "option" to 1))), "prt_1"))
        assertEquals(0, nextStepAnswer(listOf(user(mapOf("messageID" to "msg_1", "partID" to "prt_1", "option" to 0))), "prt_1"))
    }

    @Test fun anythingElseTheWearerSaidAnswersItTooAndTheKeysStop() {
        assertEquals(ANSWERED_IN_CHAT, nextStepAnswer(listOf(user()), "prt_1"))
        // A tap that belongs to another card does not answer this one, but it did move the session on.
        assertEquals(ANSWERED_IN_CHAT, nextStepAnswer(listOf(user(mapOf("partID" to "prt_other", "option" to 0))), "prt_1"))
        // Only the first message after the card counts: later ones never reopen it.
        assertEquals(ANSWERED_IN_CHAT, nextStepAnswer(listOf(user(), user(mapOf("partID" to "prt_1", "option" to 2))), "prt_1"))
    }
}

/** The rows a message becomes: files where they were put, the card as the card. */
class TranscriptRowsTest {
    private fun assistant(id: String, vararg parts: Part): Msg =
        Msg(id, jsonOf("id" to id, "type" to "assistant")).also { it.parts.addAll(parts) }

    private fun text(s: String) = Part("text").apply { text = s; done = true }
    private fun file(uri: String, mime: String) = Part("file").apply { input = jsonOf("type" to "file", "uri" to uri, "mime" to mime); done = true }
    private fun tool(name: String, id: String = "prt_$name") = Part("tool", id).apply {
        this.name = name
        status = "completed"
        done = true
        input = jsonOf("recap" to "做完了", "ask" to "接着做吗？", "options" to listOf(mapOf("label" to "继续")))
    }

    private fun rows(vararg messages: Msg): List<TRow> {
        val t = Transcript("ses_1")
        t.items.addAll(messages)
        return buildRows(t, showThinking = true, verbose = false)
    }

    @Test fun aFileInTheAnswerBecomesARowOfItsOwn() {
        val r = rows(assistant("msg_1", text("看这个"), file("file:///a/demo.mp4", "video/mp4"), text("好了")))
        assertEquals(listOf("Block", "Files", "Block"), r.map { it::class.simpleName })
        val files = r[1] as TRow.Files
        assertEquals(FileKind.Video, messageFile(files.parts.single()).kind)
    }

    @Test fun filesSideBySideShareOneRow() {
        val r = rows(assistant("msg_1", file("file:///a/1.png", "image/png"), file("file:///a/2.png", "image/png")))
        assertEquals(1, r.size)
        assertEquals(2, (r.single() as TRow.Files).parts.size)
    }

    @Test fun theCardIsNotOneMoreToolLine() {
        val r = rows(assistant("msg_1", text("改好了"), tool("read", "prt_read"), tool(NEXT_STEP, "prt_card")))
        assertEquals(listOf("Block", "Tools", "Card"), r.map { it::class.simpleName })
        assertEquals(listOf("read"), (r[1] as TRow.Tools).parts.map { it.name })
        assertEquals("prt_card", (r[2] as TRow.Card).part.id)
    }

    @Test fun aCardOnItsOwnLeavesNoEmptyToolGroup() {
        val r = rows(assistant("msg_1", tool(NEXT_STEP, "prt_card")))
        assertEquals(listOf("Card"), r.map { it::class.simpleName })
    }

    @Test fun aCardIsOpenUntilSomethingAnswersIt() {
        val t = Transcript("ses_1")
        val card = tool(NEXT_STEP, "prt_card")
        val msg = assistant("msg_1", card)
        t.items.add(msg)
        assertTrue(nextStepOpen(t, msg, card))
        assertEquals(msg.id, liveNextStep(t)?.first?.id)
        t.items.add(Msg("msg_2", jsonOf("id" to "msg_2", "type" to "user")))
        assertTrue(!nextStepOpen(t, msg, card))
        assertNull(liveNextStep(t))
    }

    @Test fun aNoteAfterTheCardIsNotAnAnswer() {
        val t = Transcript("ses_1")
        val card = tool(NEXT_STEP, "prt_card")
        val msg = assistant("msg_1", card)
        t.items.add(msg)
        // The run ending, the model changing: the turn is over, the card still waits.
        t.items.add(Msg("msg_i", jsonOf("id" to "msg_i", "type" to "idle", "outcome" to "succeeded")))
        assertEquals(msg.id, liveNextStep(t)?.first?.id)
        assertTrue(nextStepOpen(t, msg, card))
    }

    @Test fun theCardCanBeQuotedInsteadOfAnswered() {
        val card = parseNextStep(
            jsonOf(
                "recap" to "网关的媒体接口加好了。",
                "ask" to "现在要装到手表上吗？",
                "options" to listOf(mapOf("label" to "装上去", "message" to "把这个版本装到手表上"), mapOf("label" to "先不装")),
            ),
        )
        assertEquals("网关的媒体接口加好了。\n现在要装到手表上吗？\n· 装上去\n· 先不装", nextStepQuote(card))
        // Nothing to quote from a card with no words at all.
        assertEquals("", nextStepQuote(parseNextStep(jsonOf("options" to emptyList<Any>()))))
    }

    @Test fun aCardStillBeingWrittenOffersNothingYet() {
        val t = Transcript("ses_1")
        val card = tool(NEXT_STEP, "prt_card").apply { status = "running" }
        val msg = assistant("msg_1", card)
        t.items.add(msg)
        assertTrue(!nextStepOpen(t, msg, card))
    }
}
