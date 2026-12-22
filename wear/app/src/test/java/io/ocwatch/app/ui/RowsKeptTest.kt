package io.ocwatch.app.ui

import androidx.compose.runtime.derivedStateOf
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The rows of a conversation are kept from one word to the next: whatever happens in it, they are what they would be if made from nothing. */
class RowsKeptTest {
    private fun Part.copy() = Part(kind, id).also {
        it.text = text; it.done = done; it.name = name; it.status = status; it.input = input; it.inputText = inputText
        it.content = content; it.metadata = metadata; it.error = error; it.failure = failure; it.started = started; it.ended = ended
    }
    private fun Transcript.copy() = Transcript(sessionId).also { t ->
        t.items.addAll(items.map { m -> Msg(m.id, m.json).also { n -> n.live = m.live; n.parts.addAll(m.parts.map { it.copy() }) } })
        t.inbox.addAll(inbox)
    }
    private fun told(p: Part) = listOf(p.kind, p.id, p.text, p.status)
    private fun List<TRow>.said() = map { r ->
        listOf(r.javaClass.simpleName, r.key, r.msg.id, when (r) {
            is TRow.Block -> r.block
            is TRow.Tools -> r.parts.map(::told)
            is TRow.Helpers -> r.parts.map(::told)
            is TRow.Files -> r.parts.map(::told)
            is TRow.Say -> told(r.part)
            is TRow.Think -> told(r.part)
            is TRow.Card -> told(r.part)
            is TRow.Returned -> r.window
            is TRow.End -> r.ending
            is TRow.User, is TRow.Note -> ""
        })
    }

    private class Talk(seed: Int) {
        val r = Random(seed)
        val t = Transcript("ses_a")
        private var n = 5000
        private val words = listOf("the ", "watch\n\n", "- one\n", "## Head\n", "keeps ", "| a | b |\n|---|---|\n| 1 | 2 |\n", "```kt\nval x\n```\n", "**all** ", "\n")
        private fun part(): Part = when (r.nextInt(8)) {
            0, 1, 2 -> Part("text").apply { text = words.random(r); done = r.nextBoolean() }
            3 -> Part("reasoning").apply { text = if (r.nextBoolean()) "**Plan**" else ""; done = r.nextBoolean() }
            4 -> Part("file").apply { input = jsonOf("name" to "a.png", "n" to n++); done = true }
            5 -> Part("tool", "call_${n++}").apply { name = "subagent"; status = "running"; metadata = jsonOf("sessionID" to "ses_k$n") }
            6 -> Part("tool", "call_${n++}").apply { name = NEXT_STEP; status = "completed"; done = true; input = jsonOf("ask" to "Go on?") }
            else -> Part("tool", "call_${n++}").apply { name = "bash"; status = "streaming"; inputText = "ls" }
        }
        private fun json(type: String, id: String) = when (r.nextInt(6)) {
            0 -> jsonOf("id" to id, "type" to type, "error" to mapOf("type" to "aborted", "message" to "Step interrupted"))
            1 -> jsonOf("id" to id, "type" to type, "outcome" to "interrupted", "error" to mapOf("code" to "recovery_paused", "message" to "Paused"))
            2 -> jsonOf("id" to id, "type" to type, "error" to mapOf("message" to "It broke"))
            3 -> jsonOf("id" to id, "type" to type, "metadata" to mapOf("source" to "subagent", "childID" to "ses_k1"))
            else -> jsonOf("id" to id, "type" to type, "outcome" to "succeeded", "text" to "x")
        }
        private fun message(id: String) = Msg(id, json(listOf("user", "assistant", "assistant", "assistant", "idle", "system", "synthetic", "shell").random(r), id))
            .also { m -> if (m.type == "assistant") m.parts.addAll(List(r.nextInt(4)) { part() }) }
        private fun some() = t.items.filter { it.type == "assistant" }.randomOrNull(r)
        fun step() {
            when (r.nextInt(14)) {
                0, 1 -> t.items.add(message("msg_${n++}"))
                2 -> t.items.add(0, message("msg_${1000 - t.items.size}"))
                3 -> if (t.items.size > 12) t.items.removeAt(r.nextInt(t.items.size))
                4 -> some()?.let { it.json = json("assistant", it.id) }
                5 -> some()?.let { m -> m.parts.clear(); m.parts.addAll(List(r.nextInt(4)) { part() }) }
                6 -> some()?.parts?.add(part())
                7 -> some()?.parts?.let { if (it.isNotEmpty()) it.removeAt(r.nextInt(it.size)) }
                8 -> some()?.parts?.let { if (it.isNotEmpty()) it[r.nextInt(it.size)] = part() }
                9 -> if (r.nextBoolean()) t.inbox.add(jsonOf("id" to "in_${n++}")) else t.inbox.clear()
                else -> some()?.parts?.randomOrNull(r)?.let { p ->
                    when (r.nextInt(7)) {
                        0 -> p.done = !p.done
                        1 -> p.status = listOf("running", "completed", "error").random(r)
                        2 -> p.error = if (p.error.isEmpty()) "No" else ""
                        3 -> p.metadata = jsonOf("sessionID" to if (r.nextBoolean()) "ses_k9" else null)
                        else -> p.text += words.random(r)
                    }
                }
            }
        }
    }

    @Test fun keptRowsAreTheRowsMadeFromNothing() {
        repeat(40) { seed ->
            val talk = Talk(seed)
            val t = talk.t
            var thinking = false
            var verbose = false
            val seen = HashSet<String>()
            // As the page holds them: worked out again only when the conversation says that something changed.
            val rows = derivedStateOf { t.workedOut { buildRows(t, thinking, verbose, seen) } }
            val book = RimBook()
            repeat(120) { i ->
                talk.step()
                if (i % 29 == 0) { thinking = !thinking; t.items.firstOrNull()?.tell() }
                if (i % 37 == 0) { verbose = !verbose; t.items.firstOrNull()?.tell() }
                val before = HashSet(seen)
                val fresh = t.copy()
                val now = rows.value
                val made = buildRows(fresh, thinking, verbose, before)
                assertEquals("seed $seed step $i", made.said(), now.said())
                assertEquals(before, seen)
                assertEquals("made again at once", now, buildRows(t, thinking, verbose, seen))
                val open = now.filter { talk.r.nextInt(4) == 0 }.map { it.key }
                val rim = book.read(t, now, open, listOf(i / 3), listOf("foot"))
                assertEquals(RimBook().read(fresh, made, open, listOf(i / 3), listOf("foot")).map { it.key to it.what.toString().replace(Regex("@[0-9a-f]+"), "") },
                    rim.map { it.key to it.what.toString().replace(Regex("@[0-9a-f]+"), "") })
            }
        }
    }

    @Test fun onlyWhatIsSaidInIsMadeAnew() {
        val t = Transcript("ses_a")
        fun answer(id: String, text: String) = Msg(id, jsonOf("id" to id, "type" to "assistant")).also { it.parts.add(Part("text").apply { this.text = text; done = true }) }
        t.items.add(answer("msg_1", "One.\n\nTwo."))
        t.items.add(answer("msg_2", "Three.\n\nFour"))
        val rows = derivedStateOf { t.workedOut { buildRows(t, false, false) } }
        val book = RimBook()
        val a = rows.value
        val rimA = book.read(t, a, emptyList(), listOf(1), listOf(2))
        rimA.forEach { it.height = 50 }
        t.items[1].parts[0].text += " and more"
        val b = rows.value
        assertEquals(listOf("One.", "Two.", "Three.", "Four and more"), b.map { ((it as TRow.Block).block as MdBlock.Para).text })
        for (i in 0..2) assertSame(a[i], b[i])
        assertNotSame(a[3], b[3])
        // The heights measured stand, but for the paragraph that grew.
        assertEquals(listOf(50, 50, 50, 50, 0, 50), book.read(t, b, emptyList(), listOf(1), listOf(2)).map { it.height })
        // Set to what it was: told of, and yet the same rows.
        t.items[0].parts[0].done = true
        assertEquals(b, rows.value)
        assertSame(b[0], rows.value[0])
    }

    @Test fun aPartTellsTheMessageItIsIn() {
        val m = Msg("msg_1", jsonOf("id" to "msg_1", "type" to "assistant"))
        val p = Part("text")
        m.parts.add(p)
        val at = m.toldAt
        p.text = "a"
        assertTrue(m.toldAt > at)
        assertEquals(p.toldAt, m.toldAt)
        val again = m.toldAt
        m.parts.clear()
        assertTrue(m.toldAt > again)
    }
}
