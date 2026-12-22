package io.ocwatch.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.random.Random

/** An answer read on as it is written says what it says read from its beginning. */
class GrowingMarkdownTest {
    private val pieces = listOf(
        "Plain words. ", "more\n", "\n", "\n\n", "  \n", "# Head\n", "- one\n- two\n", "1. first\n", "> said\n", "```kt\nval x = 1\n\nval y\n```\n", "```", "~~~\n", "\n```\n",
        "| a | b |\n|---|---|\n| 1 | 2 |\n", "| a |\n", "\$\$", "\$\$\nx^2\n\ny\n\$\$\n", "\\[ a+b \\] so\n", "\\[", "\\]\n", "\$\$x\$\$ where\n", "\\begin{align}\na\n\\end{align} tail\n", "\\begin{align}\n",
        "┌──┐\n│ a│\n└──┘\n", "┌─┐\n", "---\n", "![p](a.png)\n", "**bold** `code`", " ", "中文，句子。", "\r\n", "- [x] done\n", "\$5 and \$10\n",
    )

    @Test fun readOnIsTheSameAsReadWhole() {
        repeat(600) { seed ->
            val r = Random(seed)
            val g = GrowingMarkdown()
            var text = ""
            repeat(r.nextInt(5, 60)) {
                val more = if (r.nextInt(25) == 0) "x\n".repeat(20) else pieces.random(r)
                // In bits, as words come in.
                for (bit in more.chunked(r.nextInt(1, 12))) {
                    text += bit
                    if (r.nextInt(3) > 0) assertEquals("seed $seed: ${text.replace("\n", "⏎")}", markdownBlocks(text), g.read(text))
                }
                // Now and then it turns out to say something else.
                if (r.nextInt(30) == 0) { text = text.drop(r.nextInt(text.length + 1)); assertEquals(markdownBlocks(text), g.read(text)) }
            }
            assertEquals(markdownBlocks(text), g.read(text))
        }
    }

    @Test fun whatIsSettledStaysTheVeryBlocks() {
        val g = GrowingMarkdown()
        val a = g.read("One.\n\n- two\n\nThr")
        val b = g.read("One.\n\n- two\n\nThree and")
        assertEquals(3, b.size)
        assertSame(a[0], b[0])
        assertSame(a[1], b[1])
        assertEquals(MdBlock.Para("Three and"), b[2])
        assertSame(b, g.read("One.\n\n- two\n\nThree and"))
    }
}
