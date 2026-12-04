package io.ocwatch.app.ui

import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.jsonOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** A thought is one quiet row: what it is about in one line, and a row that never vanishes while it is watched. */
class ThoughtTest {
    @Test fun theNewestHeadingNamesTheThought() {
        val text = "**Reading the code**\n\nThe list follows.\n\n**Checking the scroll**\n\nIt jumps when"
        assertEquals("Checking the scroll", thoughtTopic(text, done = false))
        assertEquals("Checking the scroll", thoughtTopic(text, done = true))
        assertEquals("Plan", thoughtTopic("### Plan\nfirst", done = true))
    }

    @Test fun aHeadingStillBeingWrittenDoesNotCount() {
        assertEquals("Reading the code", thoughtTopic("**Reading the code**\n\nok.\n\n**Check", done = false))
    }

    @Test fun whileThinkingTheNewestWholeSentenceNeverTheHalfWrittenOne() {
        assertEquals("The list follows the stream.", thoughtTopic("The list follows the stream. It jumps wh", done = false))
        assertEquals("", thoughtTopic("The list follows", done = false))
        // A full stop that is the last thing streamed may still become "..." — wait for what comes after it.
        assertEquals("One.", thoughtTopic("One. Two.", done = false))
        assertEquals("看一下代码。", thoughtTopic("看一下代码。然后", done = false))
    }

    @Test fun onceDoneTheFirstSentence() {
        assertEquals("The list follows the stream.", thoughtTopic("The list follows the stream. It jumps.", done = true))
        assertEquals("No full stop at all", thoughtTopic("No full stop at all", done = true))
        assertEquals("", thoughtTopic("   ", done = true))
    }

    @Test fun numbersAndMarksAreNotSentenceEnds() {
        assertEquals(listOf("Version 3.5 is out.", "Good"), sentences("Version 3.5 is out. Good", complete = false))
        assertEquals("Use the bold word here.", thoughtTopic("Use the **bold** `word` here.", done = true))
    }

    @Test fun spans() {
        assertEquals("8 s", spanText(8_400))
        assertEquals("1 m 12 s", spanText(72_000))
    }

    private fun thought(done: Boolean, text: String = "Thinking it over.") = Part("reasoning").apply { this.text = text; this.done = done }

    private fun transcript(vararg parts: Part): Transcript = Transcript("ses_1").also { t ->
        t.items.add(Msg("msg_1", jsonOf("id" to "msg_1", "type" to "assistant")).also { it.parts.addAll(parts) })
    }

    @Test fun aLiveThoughtIsARowEvenWithTheThinkingHidden() {
        val t = transcript(thought(done = false))
        assertEquals(listOf("Think"), buildRows(t, showThinking = false, verbose = false).map { it::class.simpleName })
    }

    @Test fun aThoughtSeenWhileLiveKeepsItsRowWhenDone() {
        val p = thought(done = false)
        val t = transcript(p, Part("text").apply { text = "Answer."; done = true })
        val seen = HashSet<String>()
        assertEquals(listOf("Think", "Block"), buildRows(t, false, false, seen).map { it::class.simpleName })
        p.done = true
        assertEquals(listOf("Think", "Block"), buildRows(t, false, false, seen).map { it::class.simpleName })
        // Opened later, a finished thought follows the setting.
        assertEquals(listOf("Block"), buildRows(t, false, false, HashSet()).map { it::class.simpleName })
    }

    @Test fun anEmptyFinishedThoughtIsNoRow() {
        val t = transcript(thought(done = true, text = ""))
        assertEquals(emptyList<String>(), buildRows(t, showThinking = true, verbose = false).map { it::class.simpleName })
    }
}
