package io.ocwatch.app.ui

import io.ocwatch.app.data.Engine
import io.ocwatch.app.data.engineOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Small texts the pages are made of. */
class WordsTest {
    private fun json(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun aWindowAsItsMakersSayIt() {
        assertEquals("1M", windowSize(1_000_000))
        assertEquals("1M", windowSize(1_048_576))
        assertEquals("2M", windowSize(2_000_000))
        assertEquals("262k", windowSize(262_144))
        assertEquals("200k", windowSize(200_000))
        assertEquals("", windowSize(0))
    }

    @Test fun aVersionWithItsBuildNumberOnly() {
        assertEquals("2.0.48 · 5.228", shortVersion("2.0.48+some.branch.5.228"))
        assertEquals("1.2.3", shortVersion("1.2.3"))
        assertEquals("1.2.3", shortVersion("1.2.3+dev"))
        assertEquals("", shortVersion(""))
    }

    @Test fun whatAConversationRunsOn() {
        val answer = json("""{"agent":"build","model":{"id":"local","providerID":"my-pc","variant":"default"}}""")
        // Never picked: what made its latest answer.
        assertEquals(Engine("my-pc", "local", "", "build"), engineOf(json("""{"id":"ses_x"}"""), answer))
        // Picked: that, whatever answered last; the default thinking level is no level.
        assertEquals(Engine("acme", "m-1", "max", "plan"), engineOf(json("""{"agent":"plan","model":{"id":"m-1","providerID":"acme","variant":"max"}}"""), answer))
        assertEquals("m-1 · max · plan", Engine("acme", "m-1", "max", "plan").words)
        assertEquals("", engineOf(null, null).words)
    }

    @Test fun quotesFromWhenTheAppSpokeChinese() {
        val (quotes, rest) = splitQuotes("> 引用自 notes.md：\n> two\n> lines\n\nwhat is this?")
        assertEquals(listOf(Quote("two\nlines", "notes.md")), quotes)
        assertEquals("what is this?", rest)
        assertEquals(listOf(Quote("one", "notes.md")), splitQuotes("> From notes.md:\n> one\n\nand?").first)
    }

    @Test fun aGoalInWords() {
        assertEquals("Working on it", goalWords(json("""{"state":"active"}""")))
        assertEquals("It needs you to go on", goalWords(json("""{"state":"paused","blocked":true}""")))
        assertEquals("Paused", goalWords(json("""{"state":"paused"}""")))
        assertEquals("Its budget is used up", goalWords(json("""{"state":"stopped","exhausted":true}""")))
        assertEquals("Done and checked", goalWords(json("""{"state":"done","verified":true}""")))
        assertEquals("45m", spanWords(45))
        assertEquals("4h", spanWords(240))
        assertEquals("1h 35m", spanWords(95))
        assertEquals("12h", spanWords(725))
    }

    @Test fun aModelReferenceInWords() {
        assertEquals("m-1 · max", refWords("acme/m-1#max"))
        assertEquals("m-1", refWords("acme/m-1"))
        assertEquals("", refWords(""))
    }

    @Test fun repliesInTheLanguageOfTheConversation() {
        assertEquals("继续", quickReplies("把 README 改一下").first())
        assertEquals("Carry on", quickReplies("tidy the README").first())
        assertEquals(quickReplies("好").size, quickReplies("ok").size)
    }
}
