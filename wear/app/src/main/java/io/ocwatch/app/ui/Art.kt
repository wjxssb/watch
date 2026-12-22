package io.ocwatch.app.ui

import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/*
 * Diagrams drawn with box-drawing characters (┌─┐ │ ├── ▼), as answers often contain them. In a terminal they sit
 * on a grid of cells; wrapped like code on the watch, the frames and the words inside them fell apart. Here they stay
 * on their grid and are painted as a picture: every character in its cell (Chinese and other wide characters take
 * two, as in the terminal), and the frame characters drawn as lines from cell edge to cell edge, so they always join.
 */

const val ART_FONT = 13f

/** Is [c] a box-drawing character (the frames and tree branches). */
private fun isBox(c: Int) = c in 0x2500..0x257F

/** Characters that may sit on a diagram's line: frames, arrows and geometric shapes. */
private fun isArtChar(c: Int) = isBox(c) || c in 0x2190..0x21FF || c in 0x25A0..0x25FF

private val LIST_ITEM = Regex("^([-*+]|\\d+[.)])\\s")

private val ART_LANGS = setOf("", "text", "txt", "plain", "plaintext", "ascii", "art", "diagram", "tree", "output", "console")

/** True for a code block that is really a diagram: a plain-text block where frame characters carry the lines. */
fun isTextArt(lang: String, text: String): Boolean {
    if (lang.trim().substringBefore(' ').lowercase() !in ART_LANGS) return false
    val lines = text.lines().filter { it.isNotBlank() }
    val framed = lines.count { l -> l.any { isBox(it.code) } }
    return framed >= 2 && framed * 4 >= lines.size
}

/**
 * Where a run of lines starting at [from] is a diagram written straight into the text (not fenced): consecutive
 * non-blank lines that each carry frame, arrow or shape characters, at least two of them, one with a frame. Returns
 * the number of lines, or 0.
 */
fun textArtRun(lines: List<String>, from: Int): Int {
    var n = 0
    var framed = false
    while (from + n < lines.size) {
        val l = lines[from + n]
        // First what ends it for nearly every line there is: this is asked of all of an answer as it comes in.
        if (l.none { isArtChar(it.code) }) break
        val t = l.trim()
        if (t.startsWith("|") || t.startsWith("```") || LIST_ITEM.containsMatchIn(t)) break
        if (l.any { isBox(it.code) }) framed = true
        n++
    }
    return if (n >= 2 && framed) n else 0
}

/** Terminal cell width of a character: 2 for wide (East Asian, emoji), 0 for joiners and marks, else 1. */
private fun cells(c: Int): Int = when {
    c in 0x0300..0x036F || c in 0x200B..0x200F || c == 0xFE0F -> 0
    c in 0x1100..0x115F || c in 0x2E80..0x303E || c in 0x3041..0x33FF || c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF ||
        c in 0xA000..0xA4CF || c in 0xAC00..0xD7A3 || c in 0xF900..0xFAFF || c in 0xFE30..0xFE4F || c in 0xFF00..0xFF60 ||
        c in 0xFFE0..0xFFE6 || c in 0x1F300..0x1F64F || c in 0x1F900..0x1F9FF || c in 0x20000..0x3FFFD -> 2
    else -> 1
}

class ArtColors(val bg: Int, val text: Int, val frame: Int, val mark: Int)

@Composable
fun artColors(bg: Color): ArtColors = ArtColors(bg.toArgb(), T.c.text.toArgb(), T.c.mdHeading.copy(alpha = 0.85f).toArgb(), T.c.muted.toArgb())

/** Arms of a frame character: up, right, down, left; 1 light, 2 heavy, 3 double; [round] corner, [dash] dashed. */
private class Arms(val u: Int, val r: Int, val d: Int, val l: Int, val round: Boolean = false, val dash: Boolean = false)

private val ARMS: Map<Char, Arms> = HashMap<Char, Arms>().apply {
    fun put(chars: String, w: Int, round: Boolean = false) {
        // Order of each set: ─ │ ┌ ┐ └ ┘ ├ ┤ ┬ ┴ ┼
        val shapes = listOf(
            intArrayOf(0, 1, 0, 1), intArrayOf(1, 0, 1, 0), intArrayOf(0, 1, 1, 0), intArrayOf(0, 0, 1, 1), intArrayOf(1, 1, 0, 0),
            intArrayOf(1, 0, 0, 1), intArrayOf(1, 1, 1, 0), intArrayOf(1, 0, 1, 1), intArrayOf(0, 1, 1, 1), intArrayOf(1, 1, 0, 1), intArrayOf(1, 1, 1, 1),
        )
        chars.forEachIndexed { i, ch -> if (ch != ' ') { val s = shapes[i]; this[ch] = Arms(s[0] * w, s[1] * w, s[2] * w, s[3] * w, round) } }
    }
    put("─│┌┐└┘├┤┬┴┼", 1)
    put("━┃┏┓┗┛┣┫┳┻╋", 2)
    put("═║╔╗╚╝╠╣╦╩╬", 3)
    put("  ╭╮╰╯     ", 1, round = true)
    for (ch in "┄┈╌") this[ch] = Arms(0, 1, 0, 1, dash = true)
    for (ch in "┅┉╍") this[ch] = Arms(0, 2, 0, 2, dash = true)
    for (ch in "┆┊╎") this[ch] = Arms(1, 0, 1, 0, dash = true)
    for (ch in "┇┋╏") this[ch] = Arms(2, 0, 2, 0, dash = true)
    this['╴'] = Arms(0, 0, 0, 1); this['╵'] = Arms(1, 0, 0, 0); this['╶'] = Arms(0, 1, 0, 0); this['╷'] = Arms(0, 0, 1, 0)
}

/** A text diagram on its cell grid, ready to paint. */
class TextArt(src: String, private val c: ArtColors) : Drawing {
    private val rows: List<String>
    private val font = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE; textSize = ART_FONT }
    private val cw = font.measureText("0")
    private val lh = ART_FONT * 1.3f
    private val pad = 8f
    override val width: Float
    override val height: Float
    override val bg: Int get() = c.bg

    init {
        // Tabs to the next stop of 4; the common indent and blank edges are dropped.
        val raw = src.replace("\t", "    ").lines().dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
        val indent = raw.filter { it.isNotBlank() }.minOfOrNull { l -> l.takeWhile { it == ' ' }.length } ?: 0
        rows = raw.map { it.drop(indent).trimEnd() }
        val cols = rows.maxOfOrNull { r -> r.codePoints().map { cells(it) }.sum() } ?: 1
        width = cols.coerceAtLeast(1) * cw + pad * 2
        height = rows.size.coerceAtLeast(1) * lh + pad * 2
    }

    /** Units per screen pixel: frame lines never get thinner than about one pixel, however small the picture. */
    private var px = 1f

    override fun paint(cv: Canvas) {
        val m = FloatArray(9).also { @Suppress("DEPRECATION") cv.matrix.getValues(it) }
        px = 1f / m[android.graphics.Matrix.MSCALE_X].coerceAtLeast(0.01f)
        val fm = font.fontMetrics
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = c.frame; strokeCap = Paint.Cap.BUTT }
        rows.forEachIndexed { r, row ->
            val top = pad + r * lh
            val base = top + (lh - (fm.descent - fm.ascent)) / 2 - fm.ascent
            var col = 0
            var i = 0
            while (i < row.length) {
                val cp = row.codePointAt(i)
                val w = cells(cp)
                val x = pad + col * cw
                val arms = if (Character.charCount(cp) == 1) ARMS[cp.toChar()] else null
                when {
                    arms != null -> drawArms(cv, arms, x, top, line)
                    cp == ' '.code || w == 0 -> Unit
                    else -> {
                        val s = String(Character.toChars(cp))
                        font.color = if (isArtChar(cp)) c.mark else c.text
                        val gw = font.measureText(s)
                        val room = w * cw
                        if (gw > room * 1.02f) {
                            // A glyph wider than its cells (a fallback font) is narrowed to fit, so the grid holds.
                            cv.save(); cv.scale(room / gw, 1f, x, base); cv.drawText(s, x, base, font); cv.restore()
                        } else cv.drawText(s, x + (room - gw) / 2, base, font)
                    }
                }
                col += w
                i += Character.charCount(cp)
            }
        }
    }

    private fun drawArms(cv: Canvas, a: Arms, x: Float, top: Float, p: Paint) {
        val cx = x + cw / 2
        val cy = top + lh / 2
        val right = x + cw
        val bottom = top + lh
        p.pathEffect = if (a.dash) DashPathEffect(floatArrayOf(2.5f, 2f), 0f) else null
        if (a.round) {
            // ╭ ╮ ╰ ╯: a quarter curve between the two arms.
            p.strokeWidth = maxOf(1.1f, px)
            val path = Path()
            val hx = if (a.r > 0) right else x
            val vy = if (a.d > 0) bottom else top
            path.moveTo(cx, vy); path.quadTo(cx, cy, hx, cy)
            cv.drawPath(path, p)
            return
        }
        fun arm(w: Int, x1: Float, y1: Float, x2: Float, y2: Float, horizontal: Boolean) {
            if (w == 0) return
            if (w == 3) {
                p.strokeWidth = maxOf(0.9f, px)
                val o = maxOf(1.6f, px * 1.5f)
                if (horizontal) { cv.drawLine(x1, y1 - o, x2, y2 - o, p); cv.drawLine(x1, y1 + o, x2, y2 + o, p) }
                else { cv.drawLine(x1 - o, y1, x2 - o, y2, p); cv.drawLine(x1 + o, y1, x2 + o, y2, p) }
            } else {
                p.strokeWidth = maxOf(if (w == 2) 2.2f else 1.1f, if (w == 2) px * 2 else px)
                cv.drawLine(x1, y1, x2, y2, p)
            }
        }
        // Arms meet at the centre; a horizontal arm reaches just past it so corners close without a notch.
        val v = maxOf(a.u, a.d).let { if (it == 2) 1.1f else if (it == 3) 1.6f else 0.55f }
        val h = maxOf(a.l, a.r).let { if (it == 2) 1.1f else if (it == 3) 1.6f else 0.55f }
        arm(a.u, cx, top, cx, cy + h, false)
        arm(a.d, cx, cy - h, cx, bottom, false)
        arm(a.l, x, cy, cx + v, cy, true)
        arm(a.r, cx - v, cy, right, cy, true)
        p.pathEffect = null
    }
}
