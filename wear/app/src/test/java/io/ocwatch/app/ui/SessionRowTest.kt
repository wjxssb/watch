package io.ocwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The conversation row's pieces: project from the folder, topic icon from the title, the short time. */
class SessionRowTest {
    @Test fun projectFromFolder() {
        assertEquals("opencode", projectName("/home/frank/opencode"))
        assertEquals("opencode", projectName("/home/frank/opencode/work/2026-11-30-x"))
        assertEquals("opencode-watch", projectName("/home/frank/opencode-watch-wt/home-rows"))
        assertEquals("myapp", projectName("/home/frank/src/myapp"))
        assertEquals("", projectName("/home/frank"))
        assertEquals("", projectName(""))
    }

    @Test fun topicByWords() {
        assertEquals(Ic.Gamepad, topicIcon("OpenCore 手表 GTA 五 bugs"))
        assertEquals(Ic.Wrench, topicIcon("Fixes the crash"))
        assertEquals(null, topicIcon("Prefix configuration"))
        assertEquals(null, topicIcon("Digital art"))
        assertEquals(null, topicIcon("Project print"))
        assertEquals(Ic.Branch, topicIcon("Open a PR for it"))
        assertEquals(Ic.Wrench, topicIcon("UI 细节优化与报错修复"))
        assertEquals(Ic.Sliders, topicIcon("UI polish"))
        assertEquals(Ic.Book, topicIcon("M116C 期中考试速查表优化"))
        assertEquals(Ic.Branch, topicIcon("处理Git问题"))
        assertEquals(Ic.Branch, topicIcon("处理PR问题"))
        assertEquals(Ic.File, topicIcon("整理docs目录"))
        assertEquals(null, topicIcon("Project print"))
        assertEquals(Ic.Wrench, topicIcon("修一个bug"))
    }

    @Test fun shortTimes() {
        val z = ZoneId.systemDefault()
        fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).atZone(z).toInstant().toEpochMilli()
        val now = at(2026, 3, 9, 12)
        assertEquals("just now", shortAgo(now - 30_000, now))
        assertEquals("5m", shortAgo(now - 5 * 60_000, now))
        assertEquals("3h", shortAgo(at(2026, 3, 9, 9), now))
        assertEquals("yesterday", shortAgo(at(2026, 3, 8, 10), now))
        assertEquals("4d", shortAgo(at(2026, 3, 5, 10), now))
        assertEquals("2/20", shortAgo(at(2026, 2, 20, 10), now))
        assertEquals("3/12", shortAgo(at(2026, 3, 12, 10), now))
        assertEquals("just now", shortAgo(now + 60_000, now))          // a minute ahead: clock skew
        assertEquals("3/9", shortAgo(now + 10 * 60_000, now))     // well ahead: its date
    }
}
