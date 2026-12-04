package io.ocwatch.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The writing screen around the keyboard. The writer's complaint of 2026-12-04: emptying the box and letting the
 * keyboard close blinked an empty bar over the message screen, and the box behind showed the old words for a moment
 * before jumping to the new ones.
 */
class TextEntryLineTest {
    @Test fun theLineIsNotDrawnBeforeTheKeyboardRises() {
        assertFalse(lineShown(keyboardUp = false, ended = false, noKeyboard = false))
    }

    @Test fun theLineIsDrawnWhileAKeyboardIsUp() {
        assertTrue(lineShown(keyboardUp = true, ended = false, noKeyboard = false))
    }

    @Test fun nothingIsDrawnOnceWritingHasEnded() {
        assertFalse(lineShown(keyboardUp = false, ended = true, noKeyboard = false))
        // Even with the keyboard's last frames still reported up, or on a watch with no keyboard.
        assertFalse(lineShown(keyboardUp = true, ended = true, noKeyboard = false))
        assertFalse(lineShown(keyboardUp = false, ended = true, noKeyboard = true))
    }

    @Test fun aWatchWithNoKeyboardWritesOnTheLineItself() {
        assertTrue(lineShown(keyboardUp = false, ended = false, noKeyboard = true))
    }

    @Test fun wordsHandedOverReachOnlyTheOpeningThatAsked() {
        val heard = mutableListOf<String>()
        val first = TextEntryLive.expect { heard += "first:$it" }
        val second = TextEntryLive.expect { heard += "second:$it" }
        TextEntryLive.post(second, "")
        TextEntryLive.post(first, "hi")
        assertEquals(listOf("second:", "first:hi"), heard)
        // Forgotten with the answer: a late post from that screen changes nothing any more.
        TextEntryLive.forget(first)
        TextEntryLive.post(first, "late")
        // A screen opened without asking for early words (id 0) never reaches anyone.
        TextEntryLive.post(0L, "nobody")
        assertEquals(listOf("second:", "first:hi"), heard)
        TextEntryLive.forget(second)
    }
}
