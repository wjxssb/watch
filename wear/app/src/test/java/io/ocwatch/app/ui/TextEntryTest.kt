package io.ocwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What the text box answers with. The writer's complaint of 2026-12-04: a box they had emptied on purpose came
 * back with the old words in it, because an empty answer was reported as a back-out and the draft was never cleared.
 */
class TextEntryTest {
    @Test fun anEmptiedBoxStaysEmptyWhereEmptyIsAnAnswer() {
        assertEquals("", textEntered(confirmed = true, text = "", raw = false, empty = true))
        assertEquals("", textEntered(confirmed = true, text = "   ", raw = false, empty = true))
    }

    @Test fun nothingTypedStartsNothingWhereEmptyIsNotAnAnswer() {
        assertNull(textEntered(confirmed = true, text = "", raw = false, empty = false))
        assertNull(textEntered(confirmed = true, text = "  ", raw = false, empty = false))
    }

    @Test fun aBackOutChangesNothing() {
        assertNull(textEntered(confirmed = false, text = "typed and then left", raw = false, empty = true))
        assertNull(textEntered(confirmed = false, text = null, raw = false, empty = true))
        assertNull(textEntered(confirmed = true, text = null, raw = false, empty = true))
    }

    @Test fun textComesBackTrimmedUnlessItIsRaw() {
        assertEquals("两个词", textEntered(confirmed = true, text = "  两个词 ", raw = false, empty = false))
        assertEquals(" a\nb ", textEntered(confirmed = true, text = " a\nb ", raw = true, empty = false))
        // Raw is pasted text: spaces are the text, so they are not "nothing".
        assertEquals("   ", textEntered(confirmed = true, text = "   ", raw = true, empty = false))
    }
}
