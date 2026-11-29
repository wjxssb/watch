package io.ocwatch.app.ui

import org.junit.Assert.assertFalse
import org.junit.Test

/** Formulas from school to research level\\; each must come out with no TeX left in it. */
class TexMathTest {
    private val samples = listOf(
        // school / undergraduate
        "x = \\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}",
        "\\sin^2\\theta + \\cos^2\\theta = 1",
        "e^{i\\pi} + 1 = 0",
        "\\lim_{x \\to 0} \\frac{\\sin x}{x} = 1",
        "\\int_0^1 x^2 \\, dx = \\frac{1}{3}",
        "\\sum_{i=1}^{n} i = \\frac{n(n+1)}{2}",
        "\\binom{n}{k} = \\frac{n!}{k!(n-k)!}",
        "f'(x) = \\lim_{h\\to 0}\\frac{f(x+h)-f(x)}{h}",
        "\\sqrt[3]{27} = 3, \\quad \\sqrt[n]{a}",
        "a_{n+1} = a_n + d, \\; S_n = \\frac{n}{2}(a_1 + a_n)",
        "\\log_2 8 = 3",
        "|x| \\le 1 \\iff -1 \\le x \\le 1",
        // physics
        "\\vec{F} = m\\vec{a}",
        "E = mc^2",
        "\\nabla \\cdot \\vec{E} = \\frac{\\rho}{\\varepsilon_0}",
        "\\nabla \\times \\vec{B} = \\mu_0 \\vec{J} + \\mu_0\\varepsilon_0 \\frac{\\partial \\vec{E}}{\\partial t}",
        "i\\hbar \\frac{\\partial}{\\partial t}\\Psi = \\hat{H}\\Psi",
        "\\langle \\psi | \\hat{A} | \\psi \\rangle",
        "\\oint_C \\vec{B} \\cdot d\\vec{l} = \\mu_0 I_{\\text{enc}}",
        "\\Delta x \\, \\Delta p \\geq \\frac{\\hbar}{2}",
        "\\gamma = \\frac{1}{\\sqrt{1 - v^2/c^2}}",
        "S = k_B \\ln \\Omega",
        // chemistry
        "\\ce{2H2 + O2 -> 2H2O}",
        "\\ce{N2 + 3H2 <=> 2NH3}",
        "\\ce{SO4^2-}",
        "\\ce{Fe^{3+} + 3OH- -> Fe(OH)3 v}",
        "\\ce{CaCO3 ->[\\Delta] CaO + CO2 ^}",
        "K_a = \\frac{[\\ce{H+}][\\ce{A-}]}{[\\ce{HA}]}",
        // graduate / research
        "\\mathbb{E}[X] = \\int_{\\mathbb{R}} x \\, dP(x)",
        "\\forall \\epsilon > 0 \\, \\exists \\delta > 0 : |x - a| < \\delta \\implies |f(x) - f(a)| < \\epsilon",
        "\\mathcal{L}(\\theta) = \\prod_{i=1}^{N} p(x_i \\mid \\theta)",
        "\\hat{\\theta}_{\\text{MLE}} = \\arg\\max_{\\theta} \\log \\mathcal{L}(\\theta)",
        "\\nabla_W \\mathcal{L} = \\frac{\\partial \\mathcal{L}}{\\partial W}",
        "A = \\begin{pmatrix} a & b \\\\ c & d \\end{pmatrix}, \\quad \\det A = ad - bc",
        "\\begin{bmatrix} 1 & 0 & 0 \\\\ 0 & 1 & 0 \\\\ 0 & 0 & 1 \\end{bmatrix}",
        "f(x) = \\begin{cases} x^2, & x \\ge 0 \\\\ -x, & x < 0 \\end{cases}",
        "\\begin{aligned} a &= b + c \\\\ &= d \\end{aligned}",
        "\\mathfrak{g} = \\mathfrak{su}(2), \\quad G \\cong SU(2)",
        "H^n(X\\; \\mathbb{Z}) \\cong \\operatorname{Hom}(H_n(X), \\mathbb{Z})",
        "\\| x \\|_2 = \\left( \\sum_i |x_i|^2 \\right)^{1/2}",
        "\\lfloor x \\rfloor \\le x < \\lceil x \\rceil + 1",
        "\\overline{z} = a - bi, \\quad \\tilde{x}, \\dot{x}, \\ddot{x}",
        "P(A \\mid B) = \\frac{P(B \\mid A) P(A)}{P(B)}",
        "\\mathrm{KL}(p \\| q) = \\sum_x p(x) \\log \\frac{p(x)}{q(x)}",
        "x \\in \\mathbb{R}^{n \\times m}, \\; W \\in \\mathbb{R}^{d_{\\text{model}} \\times d_k}",
        "\\text{softmax}(z)_i = \\frac{e^{z_i}}{\\sum_j e^{z_j}}",
        "\\operatorname{Attention}(Q,K,V) = \\operatorname{softmax}\\left(\\frac{QK^\\top}{\\sqrt{d_k}}\\right)V",
        "\\iint_D f(x,y)\\,dA = \\int_a^b \\int_{g(x)}^{h(x)} f \\, dy\\, dx",
        "\\zeta(s) = \\sum_{n=1}^{\\infty} \\frac{1}{n^s} = \\prod_p \\frac{1}{1 - p^{-s}}",
        "R_{\\mu\\nu} - \\frac{1}{2} R g_{\\mu\\nu} + \\Lambda g_{\\mu\\nu} = \\frac{8\\pi G}{c^4} T_{\\mu\\nu}",
        "\\frac{\\partial^2 u}{\\partial t^2} = c^2 \\nabla^2 u",
        "x \\xrightarrow{f} y, \\quad A \\hookrightarrow B, \\quad \\{ x : x > 0 \\}",
        "\\text{速度 } v = \\frac{\\Delta s}{\\Delta t}",
        "100\\% \\text{ 的概率}, \\; \\$5",
    )

    @Test
    fun noTexLeft() {
        val bad = ArrayList<String>()
        for (s in samples) {
            val u = TexMath.toUnicode(s)
            println("$s\n    → $u\n")
            val bracesAllowed = s.contains("\\{") || s.contains("cases")
            if (u.contains('\\') || (!bracesAllowed && (u.contains('{') || u.contains('}')))) bad.add("$s → $u")
        }
        assertFalse("TeX left over:\n" + bad.joinToString("\n"), bad.isNotEmpty())
    }
}

class DisplayMathSplitTest {
    @Test
    fun textAfterClosingDelimiterStaysText() {
        val blocks = markdownBlocks("\$\$x^2\$\$ where x is the side.\n\nNext paragraph.")
        val math = blocks.filterIsInstance<MdBlock.Code>().filter { it.lang == "math" }
        org.junit.Assert.assertEquals(1, math.size)
        org.junit.Assert.assertEquals("x²", math[0].text)
        org.junit.Assert.assertTrue(blocks.any { it is MdBlock.Para && it.text.contains("where x is the side") })
        org.junit.Assert.assertTrue(blocks.any { it is MdBlock.Para && it.text.contains("Next paragraph") })
    }
}

class DisplayMathBlocksTest {
    private fun paras(md: String) = markdownBlocks(md).filterIsInstance<MdBlock.Para>().joinToString("|") { it.text }
    private fun maths(md: String) = markdownBlocks(md).filterIsInstance<MdBlock.Code>().filter { it.lang == "math" }.map { it.text }

    @Test
    fun multilineCloseKeepsTrailingText() {
        val md = "\\[\nx^2\n\\] where x is real.\n\$\$\ny_1\n\$\$ and more."
        org.junit.Assert.assertEquals(listOf("x²", "y₁"), maths(md))
        val p = paras(md)
        org.junit.Assert.assertTrue(p, p.contains("where x is real.") && p.contains("and more."))
    }

    @Test
    fun environmentWithTrailingText() {
        val md = "\\begin{aligned} a &= b \\end{aligned} so a equals b."
        org.junit.Assert.assertEquals(1, maths(md).size)
        org.junit.Assert.assertTrue(paras(md).contains("so a equals b."))
    }

    @Test
    fun fencedCodeIsVerbatim() {
        val md = "```\n  \$\$x\$\$ suffix\n```"
        val code = markdownBlocks(md).filterIsInstance<MdBlock.Code>().first { it.lang != "math" }
        org.junit.Assert.assertEquals("  \$\$x\$\$ suffix", code.text)
    }
}

class QuoteTest {
    @Test
    fun quotesRoundTrip() {
        val text = quotesToText(listOf(Quote("第一行\n第二行", "这段对话"), Quote("x = 1"))) + "\n\n这是什么意思？"
        val (quotes, rest) = splitQuotes(text)
        org.junit.Assert.assertEquals(listOf(Quote("第一行\n第二行", "这段对话"), Quote("x = 1", "")), quotes)
        org.junit.Assert.assertEquals("这是什么意思？", rest)
    }

    @Test
    fun linkPathsResolve() {
        fun eq(a: String?, b: String?) = org.junit.Assert.assertEquals(a, b)
        eq("/home/u/p/src/a.kt", pcPath("src/a.kt:12", "/home/u/p", null))
        eq("/home/u/notes.md", pcPath("~/notes.md", null, "/home/u/work"))
        eq(null, pcPath("~/notes.md", null, ""))
        eq(null, pcPath("a.md", null, "/home/u"))
        eq("/x/论文 模板.pdf", pcPath("file:///x/%E8%AE%BA%E6%96%87%20%E6%A8%A1%E6%9D%BF.pdf", null, null))
        eq("/home/u/a+b.txt", pcPath("file:///home/u/a+b.txt", null, null))
        eq("/home/u/c#1.md", pcPath("file:///home/u/c%231.md#top", null, null))
        eq("/home/u/project/report.pdf", pcPath("../project/report.pdf", "/home/u/project", null))
        eq("/home/u/a.md", pcPath("a.md#heading", "/home/u", null))
        eq("100%", pctDecode("100%"))
        val x = "/work/" + "x".repeat(190)
        org.junit.Assert.assertEquals((x + "Aa.png").hashCode(), (x + "BB.png").hashCode()) // the 32-bit hash collides
        org.junit.Assert.assertNotEquals(sha256Hex(x + "Aa.png"), sha256Hex(x + "BB.png"))
        eq("/work/My Project/demo.explainer.json", explainerSavedPath("Saved: /work/My Project/demo.explainer.json (12 frames)\n残差 +x 开"))
        eq("/a/b.explainer.json", explainerSavedPath("Saved: /a/b.explainer.json"))
        eq("/", parentOf("/report.pdf"))
        eq("/home/u", parentOf("/home/u/r.pdf"))
        eq("/home/u/report ", pcPath("file:///home/u/report%20", null, null))
        eq("/home/u/report ", pcPath("/home/u/report ", null, null, literal = true))
        eq("/home/u/report", pcPath("  /home/u/report  ", null, null))
        eq("/home/u/c#1.md", pcPath("/home/u/c#1.md", null, null, literal = true))
        eq("/home/u/report:123", pcPath("file:///home/u/report%3A123", null, null))
        eq("/home/u/a.kt", pcPath("file:///home/u/a.kt:12", null, null))
        eq("/home/u/\uD83D\uDE00 notes.txt", pcPath("file:///home/u/\uD83D\uDE00%20notes.txt", null, null))
    }

    @Test
    fun copyAndOriginAreOneFile() {
        val d = Draft()
        org.junit.Assert.assertTrue(d.addFile("/c/ab-r_final.pdf", origin = "/home/u/r final.pdf"))
        org.junit.Assert.assertFalse(d.addFile("/home/u/r final.pdf"))
        org.junit.Assert.assertTrue(d.hasFile("/home/u/r final.pdf"))
        d.removeFile("/home/u/r final.pdf")
        org.junit.Assert.assertTrue(d.files.isEmpty())
        org.junit.Assert.assertTrue(d.addFile("/home/u/p/../p/r.pdf"))
        org.junit.Assert.assertFalse(d.addFile("/home/u/p/r.pdf"))
        // One saved copy standing for two originals: it is the same file as the original it was quoted from
        // (recorded with it), never as both; with no recorded origin it is equated with neither.
        SavedCopies.put("/c/x-r.pdf", "/a/r.pdf"); SavedCopies.put("/c/x-r.pdf", "/b/r.pdf")
        val e = Draft()
        org.junit.Assert.assertTrue(e.addFile("/c/x-r.pdf", origin = "/a/r.pdf"))
        org.junit.Assert.assertFalse(e.addFile("/a/r.pdf"))
        org.junit.Assert.assertTrue(e.addFile("/b/r.pdf"))
        val e2 = Draft()
        org.junit.Assert.assertTrue(e2.addFile("/c/x-r.pdf"))
        org.junit.Assert.assertTrue(e2.addFile("/a/r.pdf"))
        org.junit.Assert.assertEquals(null, SavedCopies.originOf("/c/x-r.pdf"))
        // Copy <-> original only: two different originals, and two different copies of one original, stay distinct.
        val f = Draft()
        org.junit.Assert.assertTrue(f.addFile("/a/r.pdf"))
        org.junit.Assert.assertTrue(f.addFile("/b/r.pdf"))
        SavedCopies.put("/c/v1-w.pdf", "/work/w.pdf"); SavedCopies.put("/c/v2-w.pdf", "/work/w.pdf")
        val g = Draft()
        org.junit.Assert.assertTrue(g.addFile("/c/v1-w.pdf"))
        org.junit.Assert.assertTrue(g.addFile("/c/v2-w.pdf"))
        org.junit.Assert.assertFalse(g.addFile("/work/w.pdf"))
        org.junit.Assert.assertFalse(g.removeFile("/work/w.pdf")) // ambiguous: two versions, neither removed
        org.junit.Assert.assertEquals(2, g.files.size)
        org.junit.Assert.assertTrue(g.removeFile("/c/v1-w.pdf"))
        org.junit.Assert.assertTrue(g.removeFile("/work/w.pdf")) // now one copy left: that one
        org.junit.Assert.assertTrue(g.files.isEmpty())
        // A rejected re-quote does not change the original an attached copy stands for.
        SavedCopies.put("/c/x2-r.pdf", "/a2/r.pdf"); SavedCopies.put("/c/x2-r.pdf", "/b2/r.pdf")
        val h = Draft()
        org.junit.Assert.assertTrue(h.addFile("/c/x2-r.pdf", origin = "/a2/r.pdf"))
        org.junit.Assert.assertTrue(h.addFile("/b2/r.pdf"))
        org.junit.Assert.assertFalse(h.addFile("/c/x2-r.pdf", origin = "/b2/r.pdf"))
        org.junit.Assert.assertFalse(h.addFile("/a2/r.pdf"))
        // A removed copy's old origin does not linger: re-quoted from another original, it is that original's.
        val k = Draft()
        org.junit.Assert.assertTrue(k.addFile("/c/x2-r.pdf", origin = "/a2/r.pdf"))
        org.junit.Assert.assertTrue(k.removeFile("/c/x2-r.pdf"))
        org.junit.Assert.assertTrue(k.addFile("/b2/r.pdf"))
        org.junit.Assert.assertFalse(k.addFile("/c/x2-r.pdf", origin = "/b2/r.pdf"))
    }

    @Test
    fun sameWordsQuotedOnce() {
        val d = Draft()
        org.junit.Assert.assertTrue(d.addQuote(Quote("梯度  下降\n公式", "对话")))
        org.junit.Assert.assertFalse(d.addQuote(Quote("梯度 下降 公式", "另一处")))
        org.junit.Assert.assertFalse(d.addQuote(Quote("   ")))
        org.junit.Assert.assertTrue(d.addQuote(Quote("梯度下降公式")))
        org.junit.Assert.assertEquals(2, d.quotes.size)
    }

    @Test
    fun plainTextHasNoQuotes() {
        val (quotes, rest) = splitQuotes("没有引用的消息")
        org.junit.Assert.assertTrue(quotes.isEmpty())
        org.junit.Assert.assertEquals("没有引用的消息", rest)
    }
}

class DragPathTest {
    @Test
    fun longDragKeepsItsShape() {
        // An L-shaped drag: 600 points right, then 1400 points down. The corner and both ends must survive thinning.
        val path = ArrayList<androidx.compose.ui.geometry.Offset>()
        for (i in 0 until 2001) {
            path.add(if (i <= 600) androidx.compose.ui.geometry.Offset(i.toFloat(), 0f) else androidx.compose.ui.geometry.Offset(600f, (i - 600).toFloat()))
            thinPath(path)
        }
        org.junit.Assert.assertTrue(path.size <= 400)
        org.junit.Assert.assertEquals(androidx.compose.ui.geometry.Offset(0f, 0f), path.first())
        org.junit.Assert.assertEquals(androidx.compose.ui.geometry.Offset(600f, 1400f), path.last())
        org.junit.Assert.assertTrue(path.any { (it - androidx.compose.ui.geometry.Offset(600f, 0f)).getDistance() < 2f })
    }

    @Test
    fun overshootAndReturnSurvives() {
        // Right to 900, back to 300 along the same line: the far end (the reversal) must be kept.
        fun O(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x, y)
        val path = ArrayList<androidx.compose.ui.geometry.Offset>()
        for (i in 0..900) { path.add(O(i.toFloat(), 0f)); thinPath(path) }
        for (i in 899 downTo 300) { path.add(O(i.toFloat(), 0f)); thinPath(path) }
        org.junit.Assert.assertTrue(path.size <= 400)
        org.junit.Assert.assertEquals(O(300f, 0f), path.last())
        org.junit.Assert.assertTrue(path.any { (it - O(900f, 0f)).getDistance() < 2f })
    }
}
