package io.ocwatch.app.ui

import android.graphics.Bitmap
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Mermaid flowcharts drawn on the watch itself. OpenCode's terminal draws a ```mermaid block as a graph; here the
 * same block was only its source. The chart is parsed, laid out in layers (ranks, crossings reduced, each node
 * pulled towards its neighbours), and painted as a picture in the watch's own colours, so it zooms, pans and can
 * be marked like any other picture. Anything that is not a flowchart, or does not parse, stays a code block.
 */

// ------------------------------------------------------------------------------------------------- model

enum class FlowDir { TD, BT, LR, RL }
enum class NodeShape { Rect, Round, Stadium, Diamond, Circle, Hexagon }
enum class EdgeLine { Solid, Dotted, Thick, Invisible }

class FlowNode(val id: String) {
    var label: String = id
    var shape: NodeShape = NodeShape.Rect
}

class FlowEdge(val from: String, val to: String, val label: String, val line: EdgeLine, val headEnd: Boolean, val headStart: Boolean)

class FlowGroup(val title: String, val members: MutableSet<String> = LinkedHashSet())

class Flowchart(val dir: FlowDir, val nodes: Map<String, FlowNode>, val edges: List<FlowEdge>, val groups: List<FlowGroup>)

/** True for a fenced block this file draws (a flowchart that parsed). */
fun isDiagram(lang: String, src: String): Boolean = lang.trim().lowercase() == "mermaid" && parseMermaid(src) != null

// ------------------------------------------------------------------------------------------------- parser

private val HEADER = Regex("^(flowchart|graph)\\b\\s*(TD|TB|BT|LR|RL)?", RegexOption.IGNORE_CASE)
private val ID = Regex("^[\\p{L}\\p{N}_][\\p{L}\\p{N}_]*")
// An edge whose text sits inside the operator: A -- text --> B, A -. text .-> B, A == text ==> B.
private val EDGE_TEXT = Regex("^\\s*(<?)(--|==|-\\.)\\s+([^\\s>\\-=.][^\\n]*?)\\s*(-{2,}>|-{3,}|={2,}>|={3,}|\\.-+>|\\.-+)")
private val EDGE = Regex("^\\s*(<?)(-\\.+-|-{2,}|={2,}|~{3,})(>|x|o)?")
private val SHAPES = listOf(
    "(((" to ")))", "((" to "))", "([" to "])", "[[" to "]]", "[(" to ")]", "[/" to "/]", "[\\" to "\\]",
    "{{" to "}}", "(" to ")", "[" to "]", "{" to "}", ">" to "]",
)

/** A Mermaid flowchart, or null for any other kind of chart or text that is not one. */
fun parseMermaid(src: String): Flowchart? {
    val lines = src.replace("\r\n", "\n").split('\n').map { it.substringBefore("%%").trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return null
    val head = HEADER.find(lines[0]) ?: return null
    val dir = when (head.groupValues[2].uppercase()) { "BT" -> FlowDir.BT; "LR" -> FlowDir.LR; "RL" -> FlowDir.RL; else -> FlowDir.TD }
    val nodes = LinkedHashMap<String, FlowNode>()
    val edges = ArrayList<FlowEdge>()
    val groups = ArrayList<FlowGroup>()
    val open = ArrayList<FlowGroup>()
    // Whatever follows the header on its own line ("graph TD; A-->B") is read too.
    val rest = lines[0].substring(head.range.last + 1).trim().trimStart(';')
    val statements = (listOf(rest) + lines.drop(1)).flatMap { splitStatements(it) }.map { it.trim() }.filter { it.isNotEmpty() }
    for (st in statements) {
        val word = st.substringBefore(' ').lowercase()
        when (word) {
            "subgraph" -> {
                val t = st.substringAfter(' ', "").trim()
                val title = Regex("\\[(.*)]\\s*$").find(t)?.groupValues?.get(1) ?: t
                val g = FlowGroup(cleanLabel(title))
                groups.add(g); open.add(g); continue
            }
            "end" -> { if (open.isNotEmpty()) open.removeAt(open.lastIndex); continue }
            "classdef", "class", "style", "linkstyle", "click", "direction", "accTitle".lowercase(), "accdescr" -> continue
        }
        if (st.startsWith("accTitle") || st.startsWith("accDescr")) continue
        if (!parseStatement(st, nodes, edges, open)) return null
    }
    if (nodes.isEmpty() || nodes.size > 160) return null
    return Flowchart(dir, nodes, edges, groups.filter { it.members.isNotEmpty() })
}

/** Statements on one line are separated by ';' (outside quotes and brackets). */
private fun splitStatements(line: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    var quote = false
    var depth = 0
    for (ch in line) {
        when {
            ch == '"' -> { quote = !quote; cur.append(ch) }
            !quote && (ch == '[' || ch == '(' || ch == '{') -> { depth++; cur.append(ch) }
            !quote && (ch == ']' || ch == ')' || ch == '}') -> { depth = max(0, depth - 1); cur.append(ch) }
            !quote && depth == 0 && ch == ';' -> { out.add(cur.toString()); cur.setLength(0) }
            else -> cur.append(ch)
        }
    }
    out.add(cur.toString())
    return out
}

/** Reads "A[..] & B --> C -->|x| D"; false when the statement is not something a flowchart says. */
private fun parseStatement(st: String, nodes: MutableMap<String, FlowNode>, edges: MutableList<FlowEdge>, open: List<FlowGroup>): Boolean {
    var pos = 0
    fun skip() { while (pos < st.length && st[pos].isWhitespace()) pos++ }
    fun node(): String? {
        skip()
        val m = ID.find(st.substring(pos)) ?: return null
        val id = m.value
        pos += m.value.length
        val n = nodes.getOrPut(id) { FlowNode(id) }
        open.forEach { it.members.add(id) }
        // The shape is written right after the id, with no space.
        for ((o, c) in SHAPES) {
            if (!st.startsWith(o, pos)) continue
            val start = pos + o.length
            val end = if (st.startsWith("\"", start)) {
                val q = st.indexOf('"', start + 1)
                if (q < 0) -1 else st.indexOf(c, q + 1).let { if (it < 0 && c.length > 1) st.indexOf(c.last(), q + 1) else it }
            } else st.indexOf(c, start)
            if (end < 0) return null
            n.label = cleanLabel(st.substring(start, end))
            n.shape = when (o) {
                "(" -> NodeShape.Round
                "([", "[(" -> NodeShape.Stadium
                "((", "(((" -> NodeShape.Circle
                "{" -> NodeShape.Diamond
                "{{" -> NodeShape.Hexagon
                else -> NodeShape.Rect
            }
            pos = end + c.length
            break
        }
        // ":::className" styles the node; the watch keeps its own colours.
        if (st.startsWith(":::", pos)) { pos += 3; ID.find(st.substring(pos))?.let { pos += it.value.length } }
        return id
    }
    fun group(): List<String>? {
        val out = ArrayList<String>()
        out.add(node() ?: return null)
        while (true) {
            skip()
            if (pos < st.length && st[pos] == '&') { pos++; out.add(node() ?: return null) } else break
        }
        return out
    }
    var left = group() ?: return false
    while (true) {
        skip()
        if (pos >= st.length) return true
        val tail = st.substring(pos)
        var label = ""
        val op: String
        val both: Boolean
        val t = EDGE_TEXT.find(tail)
        if (t != null) {
            both = t.groupValues[1].isNotEmpty()
            label = t.groupValues[3]
            op = t.groupValues[2] + t.groupValues[4]
            pos += t.value.length
        } else {
            val e = EDGE.find(tail) ?: return false
            both = e.groupValues[1].isNotEmpty()
            op = e.groupValues[2] + e.groupValues[3]
            pos += e.value.length
            skip()
            if (pos < st.length && st[pos] == '|') {
                val close = st.indexOf('|', pos + 1)
                if (close < 0) return false
                label = st.substring(pos + 1, close)
                pos = close + 1
            }
        }
        val line = when {
            op.startsWith("~") -> EdgeLine.Invisible
            op.contains('.') -> EdgeLine.Dotted
            op.contains('=') -> EdgeLine.Thick
            else -> EdgeLine.Solid
        }
        val head = op.endsWith(">") || op.endsWith("x") || op.endsWith("o")
        val right = group() ?: return false
        for (a in left) for (b in right) edges.add(FlowEdge(a, b, cleanLabel(label), line, head, both && head))
        left = right
    }
}

/** A node's or edge's text as words: quotes, HTML line breaks, tags, entities and Markdown marks removed. */
private fun cleanLabel(raw: String): String {
    var s = raw.trim()
    if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s = s.substring(1, s.length - 1)
    if (s.length >= 2 && s.startsWith('`') && s.endsWith('`')) s = s.substring(1, s.length - 1)
    s = s.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n").replace("\\n", "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&quot;", "\"").replace("#quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace(Regex("#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }
        .replace("**", "").replace("__", "")
    return s.lines().joinToString("\n") { it.trim() }.trim()
}

// ------------------------------------------------------------------------------------------------- layout

/** Colours a chart is painted in (ARGB). */
class DiagramColors(
    val bg: Int, val node: Int, val border: Int, val title: Int, val text: Int,
    val edge: Int, val edgeLabel: Int, val group: Int, val groupTitle: Int,
)

@Composable
fun diagramColors(bg: androidx.compose.ui.graphics.Color): DiagramColors = DiagramColors(
    bg = bg.toArgb(), node = T.c.surfaceHi.toArgb(), border = T.c.mdHeading.copy(alpha = 0.75f).toArgb(),
    title = T.c.text.toArgb(), text = T.c.muted.toArgb(), edge = T.c.muted.copy(alpha = 0.8f).toArgb(),
    edgeLabel = T.c.mdEmph.toArgb(), group = T.c.line.toArgb(), groupTitle = T.c.faint.toArgb(),
)

private const val FONT = 13f
private const val FONT_2 = 11f
private const val FONT_EDGE = 10.5f
private const val PAD_X = 10f
private const val PAD_Y = 7f
private const val GAP_RANK = 15f       // between a row of nodes and the row of edge paths next to it
private const val SEP_NODE = 18f       // between neighbouring nodes in a row
private const val SEP_PATH = 9f        // beside an edge path passing through a row
private const val MARGIN = 14f

/** Something drawn in units (a chart, a text diagram), painted as a picture at any size. */
interface Drawing {
    val width: Float
    val height: Float
    val bg: Int
    /** Paints at unit size, from the top-left corner. */
    fun paint(cv: android.graphics.Canvas)
}

/** A chart placed on a plane, in drawing units, ready to paint at any size. */
class DiagramLayout internal constructor(
    override val width: Float, override val height: Float, internal val nodes: List<PlacedNode>, internal val edges: List<PlacedEdge>,
    internal val groups: List<PlacedGroup>, internal val colors: DiagramColors,
) : Drawing {
    val nodeCount: Int get() = nodes.size
    override val bg: Int get() = colors.bg
    override fun paint(cv: android.graphics.Canvas) = paintDiagram(this, cv)
}

internal class PlacedNode(val shape: NodeShape, val text: StaticLayout, val box: RectF)
internal class PlacedEdge(val points: List<PointF2>, val line: EdgeLine, val headEnd: Boolean, val headStart: Boolean, val label: StaticLayout?, val labelAt: PointF2?, val vertical: Boolean)
internal class PlacedGroup(val title: StaticLayout?, val box: RectF)
internal data class PointF2(val x: Float, val y: Float)

private class LNode(val id: Int, val real: FlowNode?, var b: Float, var m: Float) { // sizes along breadth (b) and main axis (m)
    var rank = 0
    var pos = 0f      // centre along the breadth
    var order = 0
    var text: StaticLayout? = null
    var label: StaticLayout? = null // an edge's label carried by this path node
    val up = ArrayList<LNode>()
    val down = ArrayList<LNode>()
}

private fun textPaint() = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT; textSize = FONT }

/** The node's words: the first line is its name (bright), the rest its details (quieter, smaller). */
private fun nodeText(label: String, maxW: Float, c: DiagramColors, centred: Boolean): StaticLayout {
    val sb = SpannableStringBuilder(label)
    val nl = label.indexOf('\n')
    val firstEnd = if (nl < 0) label.length else nl
    sb.setSpan(ForegroundColorSpan(c.title), 0, firstEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    if (nl >= 0) {
        sb.setSpan(StyleSpan(Typeface.BOLD), 0, firstEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(c.text), nl + 1, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan(FONT_2.roundToInt()), nl + 1, label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    val p = textPaint()
    val want = label.split('\n').withIndex().maxOf { (i, l) ->
        p.textSize = if (i == 0) FONT else FONT_2
        p.typeface = if (i == 0 && nl >= 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        p.measureText(l)
    }
    p.textSize = FONT; p.typeface = Typeface.DEFAULT
    val w = min(want + 1f, maxW).coerceAtLeast(8f).roundToInt()
    return balanced(w) { width ->
        StaticLayout.Builder.obtain(sb, 0, sb.length, p, width)
            .setAlignment(if (centred) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(1.5f, 1f).setIncludePad(false).build()
    }
}

/**
 * Text that has to wrap is wrapped evenly: the narrowest width that still needs no more lines, so a label never
 * ends in one lonely character on a line of its own.
 */
private fun balanced(width: Int, build: (Int) -> StaticLayout): StaticLayout {
    val full = build(width)
    if (full.lineCount < 2) return full
    var lo = width / full.lineCount
    var hi = width
    while (lo < hi) {
        val mid = (lo + hi) / 2
        if (build(mid).lineCount <= full.lineCount) hi = mid else lo = mid + 1
    }
    return build(hi)
}

private fun smallText(s: String, maxW: Float, color: Int, size: Float = FONT_EDGE): StaticLayout {
    val p = textPaint().apply { textSize = size; this.color = color }
    val w = min(s.lines().maxOf { p.measureText(it) } + 1f, maxW).coerceAtLeast(4f).roundToInt()
    return balanced(w) { StaticLayout.Builder.obtain(s, 0, s.length, p, it).setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build() }
}

private fun StaticLayout.w(): Float = (0 until lineCount).maxOfOrNull { getLineWidth(it) } ?: width.toFloat()

/** Places [f]: ranks, an order in each rank with few crossings, then positions pulled towards neighbours. */
fun layoutDiagram(f: Flowchart, c: DiagramColors): DiagramLayout {
    val vertical = f.dir == FlowDir.TD || f.dir == FlowDir.BT
    val ids = f.nodes.keys.toList()
    val index = ids.withIndex().associate { it.value to it.index }
    val all = ArrayList<LNode>()
    for (id in ids) {
        val n = f.nodes.getValue(id)
        val maxW = if (vertical) 168f else 140f
        val t = nodeText(n.label, maxW, c, centred = true)
        var w = t.w() + PAD_X * 2
        var h = t.height + PAD_Y * 2f
        when (n.shape) {
            NodeShape.Diamond -> { w = w * 1.45f + 6f; h = h * 1.45f + 4f }
            NodeShape.Circle -> { val d = max(w, h) + 4f; w = d; h = d }
            NodeShape.Hexagon -> w += h * 0.6f
            NodeShape.Stadium -> w += h * 0.4f
            else -> Unit
        }
        all.add(LNode(all.size, n, if (vertical) w else h, if (vertical) h else w).also { it.text = t })
    }
    val real = all.toList()

    // Ranks: longest path from the sources, after turning around the edges that close a cycle.
    val links = f.edges.filter { it.from != it.to }.map { Triple(index.getValue(it.from), index.getValue(it.to), it) }
    val reversed = BooleanArray(links.size)
    run {
        val out = Array(real.size) { ArrayList<Int>() }
        links.forEachIndexed { i, (a, _, _) -> out[a].add(i) }
        val state = IntArray(real.size) // 0 new, 1 on the path, 2 done
        fun dfs(v: Int) {
            state[v] = 1
            for (e in out[v]) { val w = links[e].second; if (state[w] == 1) reversed[e] = true else if (state[w] == 0) dfs(w) }
            state[v] = 2
        }
        for (v in real.indices) if (state[v] == 0) dfs(v)
    }
    val dag = links.mapIndexed { i, (a, b, e) -> Triple(if (reversed[i]) b else a, if (reversed[i]) a else b, e) }
    val preds = Array(real.size) { ArrayList<Int>() }
    val succs = Array(real.size) { ArrayList<Int>() }
    dag.forEach { (a, b, _) -> succs[a].add(b); preds[b].add(a) }
    val rank = IntArray(real.size) { -1 }
    fun rankOf(v: Int): Int {
        if (rank[v] >= 0) return rank[v]
        rank[v] = 0
        rank[v] = preds[v].maxOfOrNull { rankOf(it) + 1 } ?: 0
        return rank[v]
    }
    real.indices.forEach { rankOf(it) }
    // A source sits just above the first node it leads to, not at the very top (shorter edges, as in the terminal).
    for (v in real.indices) if (preds[v].isEmpty() && succs[v].isNotEmpty()) rank[v] = succs[v].minOf { rank[it] } - 1
    real.forEach { it.rank = rank[it.id] * 2 }

    // Edges longer than one step pass through path nodes, one per row in between; a label rides on the middle one.
    class Route(val edge: FlowEdge, val chain: List<LNode>, val flipped: Boolean)
    val routes = ArrayList<Route>()
    for ((a, b, e) in dag) {
        val from = real[a]; val to = real[b]
        val chain = ArrayList<LNode>().apply { add(from) }
        val mid = (from.rank + to.rank) / 2 + if ((from.rank + to.rank) / 2 % 2 == 0) 1 else 0
        for (r in from.rank + 1 until to.rank) {
            val d = LNode(all.size, null, 0f, 0f).also { it.rank = r }
            if (e.label.isNotEmpty() && r == mid.coerceIn(from.rank + 1, to.rank - 1)) {
                val l = smallText(e.label, if (vertical) 120f else 110f, c.edgeLabel)
                d.label = l
                d.b = (if (vertical) l.w() else l.height.toFloat()) + 8f
                d.m = (if (vertical) l.height.toFloat() else l.w()) + 4f
            }
            all.add(d); chain.add(d)
        }
        chain.add(to)
        for (i in 0 until chain.size - 1) { chain[i].down.add(chain[i + 1]); chain[i + 1].up.add(chain[i]) }
        routes.add(Route(e, chain, a != index.getValue(e.from)))
    }

    // Order in each row: start in reading order, then sweep down and up by the mean position of neighbours,
    // keeping the order with the fewest crossings.
    val maxRank = all.maxOf { it.rank }
    val minRank = all.minOf { it.rank }
    val rows = (minRank..maxRank).map { r -> all.filter { it.rank == r }.toMutableList() }
    rows.forEach { row -> row.forEachIndexed { i, n -> n.order = i } }
    fun crossings(): Int {
        var x = 0
        for (r in 0 until rows.size - 1) {
            val pairs = rows[r].flatMap { a -> a.down.map { a.order to it.order } }
            for (i in pairs.indices) for (j in i + 1 until pairs.size) {
                val (a1, b1) = pairs[i]; val (a2, b2) = pairs[j]
                if ((a1 - a2) * (b1 - b2) < 0) x++
            }
        }
        return x
    }
    var best = rows.map { it.toList() }
    var bestX = crossings()
    for (sweep in 0 until 12) {
        val down = sweep % 2 == 0
        val range = if (down) 1 until rows.size else (rows.size - 2 downTo 0)
        for (r in range) {
            val row = rows[r]
            val key = row.associateWith { n ->
                val nb = if (down) n.up else n.down
                if (nb.isEmpty()) n.order.toFloat() else nb.map { it.order.toFloat() }.average().toFloat()
            }
            row.sortWith(compareBy<LNode> { key.getValue(it) }.thenBy { it.order })
            row.forEachIndexed { i, n -> n.order = i }
        }
        val x = crossings()
        if (x < bestX) { bestX = x; best = rows.map { it.toList() } }
    }
    rows.forEachIndexed { r, row -> row.clear(); row.addAll(best[r]); row.forEachIndexed { i, n -> n.order = i } }

    // Positions along the breadth: each row is packed, then nodes are pulled to the mean of their neighbours while
    // keeping order and spacing (an exact least-squares fit per row: pool-adjacent-violators).
    fun sep(a: LNode, b: LNode): Float = (a.b + b.b) / 2f + if (a.real != null && b.real != null) SEP_NODE else SEP_PATH
    rows.forEach { row -> var x = 0f; row.forEachIndexed { i, n -> if (i > 0) x += sep(row[i - 1], n); n.pos = x } }
    fun fit(row: List<LNode>, want: List<Float>) {
        if (row.isEmpty()) return
        val off = FloatArray(row.size)
        for (i in 1 until row.size) off[i] = off[i - 1] + sep(row[i - 1], row[i])
        val t = FloatArray(row.size) { want[it] - off[it] }
        // Blocks of equal value, merged while they break the order.
        val value = ArrayList<Float>(); val weight = ArrayList<Int>()
        for (v in t) {
            value.add(v); weight.add(1)
            while (value.size > 1 && value[value.size - 2] > value[value.size - 1]) {
                val w = weight[weight.size - 2] + weight.last()
                val m = (value[value.size - 2] * weight[weight.size - 2] + value.last() * weight.last()) / w
                value.removeAt(value.lastIndex); weight.removeAt(weight.lastIndex)
                value[value.lastIndex] = m; weight[weight.lastIndex] = w
            }
        }
        var i = 0
        value.forEachIndexed { k, v -> repeat(weight[k]) { row[i].pos = v + off[i]; i++ } }
    }
    fun pull(which: (LNode) -> List<LNode>) {
        for (row in rows) fit(row, row.map { n ->
            val nb = which(n)
            if (nb.isEmpty()) n.pos else nb.map { it.pos }.average().toFloat()
        })
    }
    repeat(8) {
        pull { it.up }
        pull { it.down }
        pull { it.up + it.down }
    }
    val minPos = all.minOf { it.pos - it.b / 2 }
    all.forEach { it.pos -= minPos - MARGIN }
    val breadth = all.maxOf { it.pos + it.b / 2 } + MARGIN

    // Rows along the main axis: a node row is as thick as its tallest node, a path row as its tallest label.
    val rowStart = FloatArray(rows.size)
    val rowSize = FloatArray(rows.size)
    var at = MARGIN
    rows.forEachIndexed { r, row ->
        val size = row.maxOfOrNull { it.m } ?: 0f
        rowStart[r] = at; rowSize[r] = size
        at += size + GAP_RANK
    }
    val length = at - GAP_RANK + MARGIN
    fun mainCentre(n: LNode): Float = rowStart[n.rank - minRank] + rowSize[n.rank - minRank] / 2f
    val flip = f.dir == FlowDir.BT || f.dir == FlowDir.RL
    fun place(b: Float, m: Float): PointF2 {
        val mm = if (flip) length - m else m
        return if (vertical) PointF2(b, mm) else PointF2(mm, b)
    }

    val placedNodes = real.map { n ->
        val ctr = place(n.pos, mainCentre(n))
        val w = if (vertical) n.b else n.m
        val h = if (vertical) n.m else n.b
        PlacedNode(n.real!!.shape, n.text!!, RectF(ctr.x - w / 2, ctr.y - h / 2, ctr.x + w / 2, ctr.y + h / 2))
    }
    // Spread ports: for each node side, the edges that use it, ordered by the other end's position.
    val outPorts = HashMap<Pair<LNode, LNode>, Float>()
    val inPorts = HashMap<Pair<LNode, LNode>, Float>()
    for (n in real) {
        fun spread(list: List<LNode>, into: HashMap<Pair<LNode, LNode>, Float>, outgoing: Boolean) {
            val sorted = list.sortedBy { it.pos }
            val k = sorted.size
            val span = min(n.b * 0.6f, 14f * (k - 1))
            sorted.forEachIndexed { i, o -> into[if (outgoing) n to o else o to n] = n.pos + if (k == 1) 0f else -span / 2 + span * i / (k - 1) }
        }
        spread(n.down, outPorts, true)
        spread(n.up, inPorts, false)
    }
    val placedEdges = routes.filter { it.edge.line != EdgeLine.Invisible }.map { r ->
        val pts = ArrayList<PointF2>()
        val ch = r.chain
        val first = ch.first(); val last = ch.last()
        pts.add(place(outPorts[first to ch[1]] ?: first.pos, mainCentre(first) + first.m / 2))
        for (i in 1 until ch.size - 1) pts.add(place(ch[i].pos, mainCentre(ch[i])))
        pts.add(place(inPorts[ch[ch.size - 2] to last] ?: last.pos, mainCentre(last) - last.m / 2))
        val holder = ch.firstOrNull { it.label != null }
        var label = holder?.label
        var labelAt = holder?.let { place(it.pos, mainCentre(it)) }
        // An edge with a label and no row between its ends (never with ranks doubled, but kept safe).
        if (label == null && r.edge.label.isNotEmpty()) {
            label = smallText(r.edge.label, 120f, c.edgeLabel)
            labelAt = PointF2((pts.first().x + pts.last().x) / 2, (pts.first().y + pts.last().y) / 2)
        }
        val ordered = if (r.flipped) pts.reversed() else pts
        PlacedEdge(ordered, r.edge.line, r.edge.headEnd, r.edge.headStart, label, labelAt, vertical)
    }
    // A subgraph gets a frame and its title when the frame holds only its own nodes (layers are not clustered).
    val boxes = real.associate { it.real!!.id to placedNodes[it.id].box }
    val placedGroups = f.groups.mapNotNull { g ->
        val mine = g.members.mapNotNull { boxes[it] }
        if (mine.isEmpty()) return@mapNotNull null
        val title = if (g.title.isNotBlank()) smallText(g.title, 160f, c.groupTitle, 10f) else null
        val box = RectF(mine.minOf { it.left } - 7f, mine.minOf { it.top } - 7f - (title?.height?.plus(2f) ?: 0f), mine.maxOf { it.right } + 7f, mine.maxOf { it.bottom } + 7f)
        val others = boxes.filterKeys { it !in g.members }.values
        if (others.any { RectF.intersects(box, it) }) null else PlacedGroup(title, box)
    }
    var w = if (vertical) breadth else length
    var h = if (vertical) length else breadth
    placedGroups.forEach { w = max(w, it.box.right + 4f); h = max(h, it.box.bottom + 4f) }
    return DiagramLayout(w, h, placedNodes, placedEdges, placedGroups, c)
}

// ------------------------------------------------------------------------------------------------- painting

/**
 * Paints [l] [scale] times its unit size (the bitmap is never larger than [maxPixels]). [round]: on a square
 * canvas whose side is the chart's diagonal, so a picture fitted to the dial shows the whole chart inside the circle.
 */
fun renderDrawing(l: Drawing, scale: Float, maxPixels: Int = 4_200_000, round: Boolean = false): Bitmap {
    val cw = if (round) sqrt(l.width * l.width + l.height * l.height) else l.width
    val ch = if (round) cw else l.height
    var s = scale
    if (cw * ch * s * s > maxPixels) s = sqrt(maxPixels / (cw * ch))
    val bw = (cw * s).roundToInt().coerceAtLeast(1)
    val bh = (ch * s).roundToInt().coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    val cv = android.graphics.Canvas(bmp)
    cv.drawColor(l.bg)
    cv.scale(s, s)
    cv.translate((cw - l.width) / 2f, (ch - l.height) / 2f)
    l.paint(cv)
    return bmp
}

private fun paintDiagram(l: DiagramLayout, cv: android.graphics.Canvas) {
    val c = l.colors
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }

    for (g in l.groups) {
        stroke.color = c.group; stroke.strokeWidth = 1f; stroke.pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
        cv.drawRoundRect(g.box, 9f, 9f, stroke)
        g.title?.let { t -> cv.save(); cv.translate(g.box.left + 8f, g.box.top + 4f); t.draw(cv); cv.restore() }
    }
    stroke.pathEffect = null

    for (e in l.edges) {
        val pts = e.points
        if (pts.size < 2) continue
        stroke.color = c.edge
        stroke.strokeWidth = if (e.line == EdgeLine.Thick) 2.4f else 1.3f
        stroke.pathEffect = if (e.line == EdgeLine.Dotted) DashPathEffect(floatArrayOf(3.5f, 3f), 0f) else null
        val head = 6.5f
        // The line stops where an arrowhead begins.
        val a = pts.toMutableList()
        if (e.headEnd) a[a.lastIndex] = toward(a[a.lastIndex], a[a.lastIndex - 1], head * 0.8f, e.vertical)
        if (e.headStart) a[0] = toward(a[0], a[1], head * 0.8f, e.vertical)
        val path = Path().apply {
            moveTo(a[0].x, a[0].y)
            // Smooth curves that leave and enter along the main axis, like a hand-drawn flowchart.
            for (i in 1 until a.size) {
                val p = a[i - 1]; val q = a[i]
                if (e.vertical) { val dy = (q.y - p.y) / 2; cubicTo(p.x, p.y + dy, q.x, q.y - dy, q.x, q.y) }
                else { val dx = (q.x - p.x) / 2; cubicTo(p.x + dx, p.y, q.x - dx, q.y, q.x, q.y) }
            }
        }
        cv.drawPath(path, stroke)
        stroke.pathEffect = null
        fill.color = c.edge
        if (e.headEnd) arrow(cv, pts.last(), pts[pts.size - 2], head, e.vertical, fill)
        if (e.headStart) arrow(cv, pts.first(), pts[1], head, e.vertical, fill)
    }
    // Labels over the lines, on a patch of background so the line does not run through the words.
    for (e in l.edges) {
        val t = e.label ?: continue
        val at = e.labelAt ?: continue
        val tw = t.w()
        val r = RectF(at.x - tw / 2 - 4f, at.y - t.height / 2f - 2f, at.x + tw / 2 + 4f, at.y + t.height / 2f + 2f)
        fill.color = c.bg
        cv.drawRoundRect(r, 4f, 4f, fill)
        cv.save(); cv.translate(at.x - t.width / 2f, at.y - t.height / 2f); t.draw(cv); cv.restore()
    }

    for (n in l.nodes) {
        val b = n.box
        val shape = Path()
        when (n.shape) {
            NodeShape.Rect -> shape.addRoundRect(b, 6f, 6f, Path.Direction.CW)
            NodeShape.Round -> shape.addRoundRect(b, 12f, 12f, Path.Direction.CW)
            NodeShape.Stadium -> shape.addRoundRect(b, b.height() / 2, b.height() / 2, Path.Direction.CW)
            NodeShape.Circle -> shape.addOval(b, Path.Direction.CW)
            NodeShape.Diamond -> { shape.moveTo(b.centerX(), b.top); shape.lineTo(b.right, b.centerY()); shape.lineTo(b.centerX(), b.bottom); shape.lineTo(b.left, b.centerY()); shape.close() }
            NodeShape.Hexagon -> {
                val k = b.height() * 0.3f
                shape.moveTo(b.left + k, b.top); shape.lineTo(b.right - k, b.top); shape.lineTo(b.right, b.centerY())
                shape.lineTo(b.right - k, b.bottom); shape.lineTo(b.left + k, b.bottom); shape.lineTo(b.left, b.centerY()); shape.close()
            }
        }
        fill.color = c.node
        cv.drawPath(shape, fill)
        stroke.color = c.border; stroke.strokeWidth = 1.2f
        cv.drawPath(shape, stroke)
        val t = n.text
        cv.save(); cv.translate(b.centerX() - t.width / 2f, b.centerY() - t.height / 2f); t.draw(cv); cv.restore()
    }
}

private fun toward(p: PointF2, from: PointF2, d: Float, vertical: Boolean): PointF2 =
    if (vertical) PointF2(p.x, p.y + if (from.y < p.y) -d else d) else PointF2(p.x + if (from.x < p.x) -d else d, p.y)

/** An arrowhead at [tip], pointing along the main axis (the way the curve enters it). */
private fun arrow(cv: android.graphics.Canvas, tip: PointF2, from: PointF2, size: Float, vertical: Boolean, paint: Paint) {
    val ang = if (vertical) (if (from.y < tip.y) Math.PI / 2 else -Math.PI / 2) else (if (from.x < tip.x) 0.0 else Math.PI)
    val back = ang + Math.PI
    val w = 0.42
    val p = Path().apply {
        moveTo(tip.x, tip.y)
        lineTo((tip.x + size * cos(back - w)).toFloat(), (tip.y + size * sin(back - w)).toFloat())
        lineTo((tip.x + size * cos(back + w)).toFloat(), (tip.y + size * sin(back + w)).toFloat())
        close()
    }
    cv.drawPath(p, paint)
}

// ------------------------------------------------------------------------------------------------- screens

/**
 * A chart or a text diagram in a reading list: the whole picture, fitted to the row (a tall one is kept to a little
 * more than a square, centred; a narrow one is never drawn larger than [maxUnit] pixels per unit). A tap opens it
 * full screen to zoom in, pan and mark.
 */
@Composable
private fun DrawingBlock(d: Drawing, label: String, open: DiagramArgs, modifier: Modifier, maxUnit: Float) {
    val nav = LocalNav.current
    val app = LocalApp.current
    val ctx = LocalContext.current
    BoxWithConstraints(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(T.c.surface)) {
        val density = LocalDensity.current
        val wPx = with(density) { maxWidth.toPx() }
        val scale = min(min(wPx / d.width, wPx * 1.2f / d.height), maxUnit * density.density)
        val hPx = d.height * scale
        val bmp by produceState<ImageBitmap?>(null, d, scale) {
            value = withContext(Dispatchers.Default) { renderDrawing(d, scale * 1.5f).asImageBitmap() }
        }
        Box(
            Modifier.fillMaxWidth().height(with(density) { hPx.toDp() })
                // A tap opens it full screen; a hold quotes it, as a hold does a picture, a file or a link: it is
                // drawn, so it could not be selected and quoted as words are (2026-12-07, the user: 无法复制，无法引用).
                .combinedClickable(
                    onClickLabel = "Open", onLongClickLabel = "Quote",
                    onLongClick = { Haptics.click(ctx); quoteDiagram(app, open) },
                ) { nav.go("diagram", open) }
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        }
    }
}

/** A Mermaid flowchart in a reading list (its code, when it does not parse). */
@Composable
fun DiagramBlock(src: String, modifier: Modifier = Modifier) {
    val colors = diagramColors(T.c.surface)
    val layout = remember(src) { parseMermaid(src)?.let { runCatching { layoutDiagram(it, colors) }.getOrNull() } }
    if (layout == null) { CodeBlock(src, "mermaid", modifier); return }
    DrawingBlock(layout, "Flowchart, ${layout.nodeCount} boxes", DiagramArgs(src, LocalLinkBase.current), modifier, maxUnit = 10f)
}

/** A diagram drawn with box-drawing characters, kept on its grid (never wrapped) and shown as a picture. */
@Composable
fun ArtBlock(src: String, modifier: Modifier = Modifier) {
    val colors = artColors(T.c.surface)
    val art = remember(src) { TextArt(src, colors) }
    // At most the size of ordinary small code, so a small diagram does not shout.
    DrawingBlock(art, "Text diagram", DiagramArgs(src, LocalLinkBase.current, art = true), modifier, maxUnit = 9.5f / ART_FONT)
}

class DiagramArgs(val src: String, val base: String? = null, val art: Boolean = false) {
    /** What it is called in a quote and a toast. */
    val kind: String get() = if (art) "Diagram" else "Flowchart"
}

/** A diagram joins the message being gathered as its source (what the agent reads), named for what it is. */
fun quoteDiagram(app: io.ocwatch.app.App, a: DiagramArgs) {
    val draft = AskState.gather(app.store.lastSessionId, app.ui.directory)
    app.store.toast(if (draft.draft.addQuote(Quote(a.src, a.kind))) "${a.kind} quoted" else "Already quoted")
}

/** A chart or text diagram full screen: the picture viewer's zoom, pan and marking, plus its source. */
@Composable
fun DiagramScreen(a: DiagramArgs) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val colors = diagramColors(androidx.compose.ui.graphics.Color.Black)
    val artColors = artColors(androidx.compose.ui.graphics.Color.Black)
    val bmp by produceState<ImageBitmap?>(null, a.src) {
        value = withContext(Dispatchers.Default) {
            val d: Drawing? = if (a.art) TextArt(a.src, artColors)
            else parseMermaid(a.src)?.let { f -> runCatching { layoutDiagram(f, colors) }.getOrNull() }
            d?.let { l ->
                // Sharp when zoomed in: about three pixels per unit, within the bitmap budget.
                val side = sqrt(l.width * l.width + l.height * l.height)
                renderDrawing(l, min(3f, 3000f / side).coerceAtLeast(1.2f), round = true).asImageBitmap()
            }
        }
    }
    val chrome = rememberChrome(a.src)
    val look = remember(a.src) { PictureLook() }
    Box(Modifier.fillMaxSize().pokesChrome(chrome)) {
        ZoomableImage(bmp, a.src, look = look)
        ChromeLock(chrome)
        PictureBar(chrome.shown && bmp != null) {
            PictureKey(Ic.Text, "Source") { nav.go("code", CodeArgs(a.src, if (a.art) "" else "mermaid", a.base)) }
            PictureKey(Ic.Reply, "Quote") { Haptics.click(ctx); quoteDiagram(app, a) }
            // Onto the watch's clipboard, which 粘贴 types into a window on the PC.
            PictureKey(Ic.Copy, "Copy") {
                Haptics.click(ctx)
                // Loaded first: loading later would put what was saved before back on top of this copy.
                WindowClipboard.load(ctx)
                val kept = WindowClipboard.copied(a.src)
                app.store.toast(if (kept.length < a.src.length) "Copied the first ${kept.length} characters" else "${a.kind} copied")
            }
            MarkKey(enabled = bmp != null) {
                val b = bmp ?: return@MarkKey
                nav.go("mark", MarkArgs(b, if (a.art) "Diagram" else "Flowchart", app.store.lastSessionId, view = look.view()))
            }
        }
    }
}
