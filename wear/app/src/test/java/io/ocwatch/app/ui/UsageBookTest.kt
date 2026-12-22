package io.ocwatch.app.ui

import io.ocwatch.app.data.UsageBook
import io.ocwatch.app.data.sumUsage
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class UsageBookTest {
    private val zone = ZoneId.of("America/Los_Angeles")
    private fun day(d: String) = LocalDate.parse(d)
    private fun at(d: String, hour: Int = 0) = day(d).atStartOfDay(zone).plusHours(hour.toLong()).toInstant().toEpochMilli()

    private fun used(input: Long, model: String = "glm", variant: String? = null, steps: Long = 1, cost: Double = 0.5) = jsonOf(
        "steps" to steps, "prompts" to 2, "sessions" to 1, "cost" to cost,
        "tokens" to mapOf("input" to input, "output" to 1, "reasoning" to 0, "cache" to mapOf("read" to 10, "write" to 0)),
        "models" to listOf(mapOf("model" to jsonOf("providerID" to "p", "id" to model, "variant" to variant), "steps" to steps, "cost" to cost,
            "tokens" to mapOf("input" to input, "output" to 1, "reasoning" to 0, "cache" to mapOf("read" to 10, "write" to 0)))),
    )

    @Test fun `only days that can still change are asked for again`() {
        val asked = mapOf(
            "2026-12-21" to at("2026-12-21", 9),       // today, this morning
            "2026-12-20" to at("2026-12-21", 9),       // yesterday: a turn may have run past midnight
            "2026-12-19" to at("2026-12-21", 9),       // settled: a whole day had passed since it ended
            "2026-12-18" to at("2026-12-19", 9),       // asked the morning after, before it had settled
        )
        assertEquals(
            listOf("2026-12-21", "2026-12-20", "2026-12-18", "2026-12-17", "2026-12-16"),
            UsageBook.daysDue(asked, first = day("2026-12-16"), today = day("2026-12-21"), zone = zone).map { it.toString() },
        )
        // No conversation yet, or a clock set back: today, never nothing at all.
        assertEquals(listOf("2026-12-21"), UsageBook.daysDue(emptyMap(), day("2027-01-02"), day("2026-12-21"), zone).map { it.toString() })
    }

    @Test fun `days are kept on the watch, per PC, and asked for one at a time`() = runBlocking {
        val file = File.createTempFile("usage", ".json")
        val today = LocalDate.now(zone)
        var pc = "100.64.0.1"
        val asks = ArrayList<LocalDate>()
        fun book() = UsageBook(file, owner = { pc }, oldest = { today.minusDays(11).atStartOfDay(zone).plusHours(3).toInstant().toEpochMilli() }) { from, to ->
            val d = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
            assertEquals("one day at a time", d.plusDays(1), Instant.ofEpochMilli(to).atZone(zone).toLocalDate())
            asks.add(d)
            if (d == today.minusDays(5)) jsonOf("steps" to 0, "sessions" to 0, "prompts" to 0) else used(100)
        }
        try {
            val a = book()
            a.update(today, zone)
            assertEquals((0L..11L).map { today.minusDays(it) }, asks)
            assertEquals(0, a.left)
            assertEquals(11 * 100L, sumUsage(a.days.values.toList()).path("tokens", "input").long)
            // The next opening: a new process reads what was kept, and asks for today and yesterday alone.
            asks.clear()
            val b = book()
            b.update(today, zone)
            assertEquals(listOf(today, today.minusDays(1)), asks)
            assertEquals(12, b.days.size)
            // A day that is over comes from the book; today is asked for.
            asks.clear()
            assertEquals(100L, b.day(today.minusDays(4), zone).path("tokens", "input").long)
            assertTrue(asks.isEmpty())
            b.day(today, zone)
            assertEquals(listOf(today), asks)
            // Another PC: its own book, from the start.
            asks.clear(); pc = "100.64.0.2"
            b.update(today, zone)
            assertEquals(12, asks.size)
        } finally { file.delete() }
    }

    @Test fun `days add up by kind and by model`() {
        val s = sumUsage(listOf(used(100, "glm", "max"), used(50, "glm", "max", steps = 3), used(7, "qwen", "default"), used(5, "qwen"), jsonOf("at" to 1)))
        assertEquals(162L, s.path("tokens", "input").long)
        assertEquals(40L, s.path("tokens", "cache", "read").long)
        assertEquals(6L, s["steps"].long)
        assertEquals(8L, s["prompts"].long)
        assertEquals(2.0, s["cost"].double, 1e-9)
        val models = s["models"].arr.map { it.obj as JsonObject }
        // The most tokens first; "default" and no thinking level are one model.
        assertEquals(listOf("glm · max", "qwen"), models.map { modelName(it) })
        assertEquals(4L, models[0]["steps"].long)
        assertEquals(12L, models[1].path("tokens", "input").long)
        assertEquals("p", models[1].path("model", "providerID").text)
    }
}
