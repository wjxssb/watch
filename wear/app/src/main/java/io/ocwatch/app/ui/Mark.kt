package io.ocwatch.app.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.max
import kotlin.math.min

/**
 * What the wearer is looking at, frozen, to mark up for the agent: circle something with a finger, or drag a
 * box. Done puts the marked picture into a message with each mark's place in words, ready to send.
 *
 * [subject] says what the picture is ("「微信」窗口", "《报告.pdf》第 3 页", "demo.mp4 第 0:12.4"), [source] where
 * it came from on the PC when there is such a file; [sessionId] is the conversation it goes to (a new one when
 * null). Both travel with the picture: a marked frame without its moment, or a page without its document, is a
 * picture of nothing in particular, and the agent cannot go back to the thing itself.
 */
class MarkArgs(val image: ImageBitmap, val subject: String, val sessionId: String?, val source: String? = null)

/** What the agent is told a mark is a picture of: the subject, and under it the file it came from. */
fun markSubject(subject: String, source: String?): String =
    if (source.isNullOrEmpty() || subject.contains(source)) subject else "$subject\n$source"

private val INK = Color(0xFFFF6B5E)

private class Mark(val box: Boolean, val points: List<Offset>) // points in picture fractions (0..1)

@Composable
fun MarkScreen(a: MarkArgs) {
    NoClock() // the picture being marked gets the whole dial
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val marks = remember { mutableStateListOf<Mark>() }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    // The tool in hand: pen, box, or none (tap the active tool again to put it down; drags then do nothing).
    var tool by remember { mutableStateOf<String?>("pen") }
    val box = tool == "box"
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun done() {
        if (busy || marks.isEmpty()) return
        busy = true
        val here = app.ui.directory // where the wearer is now, for a new conversation's folder
        // Tied to this screen: leaving it cancels the upload, so nothing navigates from under the wearer later.
        scope.launch {
            try {
                val bytes = render(a.image, marks.toList())
                val path = app.api.postBytes("/watch/mark", bytes).let { io.ocwatch.app.net.LenientJson.parseToJsonElement(String(it)) }
                    .let { (it as? kotlinx.serialization.json.JsonObject)?.get("path") as? JsonPrimitive }?.content
                    ?: throw IllegalStateException("Not saved")
                // The marked picture, like any attached image, and above it what it is a picture of: the window,
                // the page, the moment of the recording — with the file it came from, so the agent can open it.
                val draft = Drafts.forSession(a.sessionId)
                draft.followFolder(here)
                draft.draft.addFile(path)
                if (a.subject.isNotEmpty()) draft.draft.addQuote(Quote(markSubject(a.subject, a.source), "Mark"))
                nav.back()
                nav.go("compose", draft)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                store.toast(store.describe(e, "Mark"))
            } finally {
                busy = false
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val img = a.image
        val fit = min(w / img.width, h / img.height)
        val dw = img.width * fit
        val dh = img.height * fit
        val left = (w - dw) / 2
        val top = (h - dh) / 2
        fun toPicture(p: Offset) = Offset(((p.x - left) / dw).coerceIn(0f, 1f), ((p.y - top) / dh).coerceIn(0f, 1f))
        fun toScreen(p: Offset) = Offset(left + p.x * dw, top + p.y * dh)

        Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Canvas(
            Modifier.fillMaxSize().pointerInput(tool) {
                if (tool == null) return@pointerInput
                detectDragGestures(
                    onDragStart = { p -> current = listOf(toPicture(p)) },
                    onDragEnd = {
                        val pts = current
                        current = emptyList()
                        // A real mark, not a stray touch.
                        val span = pts.maxOfOrNull { it.x }!! - pts.minOf { it.x } + pts.maxOf { it.y } - pts.minOf { it.y }
                        if (pts.size >= 2 && span > 0.03f) {
                            marks.add(Mark(box, if (box) listOf(pts.first(), pts.last()) else pts))
                            Haptics.tick(ctx)
                        }
                    },
                    onDragCancel = { current = emptyList() },
                ) { change, _ ->
                    change.consume()
                    current = current + toPicture(change.position)
                }
            },
        ) {
            val inkW = 3.dp.toPx()
            val haloW = inkW + 2.5.dp.toPx()
            fun draw(isBox: Boolean, pts: List<Offset>) {
                if (pts.size < 2) return
                if (isBox) {
                    val p1 = toScreen(pts.first()); val p2 = toScreen(pts.last())
                    val tl = Offset(min(p1.x, p2.x), min(p1.y, p2.y))
                    val sz = Size(kotlin.math.abs(p1.x - p2.x), kotlin.math.abs(p1.y - p2.y))
                    drawRect(Color.White.copy(alpha = 0.85f), tl, sz, style = Stroke(haloW, join = StrokeJoin.Round))
                    drawRect(INK, tl, sz, style = Stroke(inkW, join = StrokeJoin.Round))
                } else {
                    val path = Path().apply { pts.forEachIndexed { i, p -> val s = toScreen(p); if (i == 0) moveTo(s.x, s.y) else lineTo(s.x, s.y) } }
                    drawPath(path, Color.White.copy(alpha = 0.85f), style = Stroke(haloW, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    drawPath(path, INK, style = Stroke(inkW, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            // The same shading the agent will see: everything outside the marks dimmed.
            if (marks.isNotEmpty()) {
                val holes = Path()
                for (m in marks) holes.addPath(Path().apply {
                    if (m.box) {
                        val p1 = toScreen(m.points.first()); val p2 = toScreen(m.points.last())
                        addRect(androidx.compose.ui.geometry.Rect(min(p1.x, p2.x), min(p1.y, p2.y), max(p1.x, p2.x), max(p1.y, p2.y)))
                    } else {
                        m.points.forEachIndexed { i, p -> val q = toScreen(p); if (i == 0) moveTo(q.x, q.y) else lineTo(q.x, q.y) }
                        close()
                    }
                })
                val full = Path().apply { addRect(androidx.compose.ui.geometry.Rect(left, top, left + dw, top + dh)) }
                drawPath(Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, full, holes), Color.Black.copy(alpha = 0.55f))
            }
            for (m in marks) draw(m.box, m.points)
            draw(box, if (box && current.size >= 2) listOf(current.first(), current.last()) else current)
        }
        // Numbers beside the marks when there are several, as in the picture that is sent.
        if (marks.size > 1) marks.forEachIndexed { i, m ->
            val p = toScreen(Offset(m.points.minOf { it.x }, m.points.minOf { it.y }))
            Box(
                Modifier.offset(with(density) { (p.x - 8.dp.toPx()).toDp() }, with(density) { (p.y - 8.dp.toPx()).toDp() })
                    .size(16.dp).clip(CircleShape).background(INK),
                contentAlignment = Alignment.Center,
            ) { Text("${i + 1}", style = T.t.tiny, color = Color.White) }
        }

        // Top: what to do, until the first mark is made.
        if (marks.isEmpty() && current.isEmpty()) Text(
            when (tool) { "box" -> "Box what matters"; "pen" -> "Circle what matters"; else -> "Pick a tool" }, style = T.t.tiny, color = T.c.text,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp).clip(CircleShape).background(Color(0xE6151518)).padding(horizontal = 11.dp, vertical = 4.dp),
        )
        // Bottom: one slim capsule with the tools, in reach of the thumb and clear of the picture's middle.
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).height(28.dp).clip(CircleShape).background(Color(0xF0151518)).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // Leave marking without the side key.
            ToolDot(Ic.Close, "Leave marking") { nav.back() }
            ToolDot(Ic.Pencil, "Circle", selected = tool == "pen") { tool = if (tool == "pen") null else "pen" }
            ToolDot(Ic.Expand, "Box", selected = tool == "box") { tool = if (tool == "box") null else "box" }
            ToolDot(Ic.Undo, "Undo", enabled = marks.isNotEmpty()) { if (marks.isNotEmpty()) marks.removeAt(marks.lastIndex) }
            Box(
                Modifier.size(24.dp).clip(CircleShape).background(if (marks.isNotEmpty() && !busy) T.c.accent else Color(0xFF2E2E35))
                    .clickable(enabled = marks.isNotEmpty() && !busy) { Haptics.click(ctx); done() },
                contentAlignment = Alignment.Center,
            ) {
                if (busy) Dots(T.c.onAccent) else Icon(Ic.Check, "Done", Modifier.size(12.dp), tint = if (marks.isNotEmpty()) T.c.onAccent else T.c.faint)
            }
        }
    }
}

@Composable
private fun ToolDot(icon: ImageVector, label: String, selected: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Box(
        Modifier.size(24.dp).clip(CircleShape).background(if (selected) Color(0xFF3A3A42) else Color.Transparent)
            .clickable(enabled = enabled) { Haptics.tick(ctx); onClick() },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(12.dp), tint = if (!enabled) T.c.faint else if (selected) INK else T.c.text) }
}

/**
 * The picture with the marks made plain: everything outside them shaded, the marked places left bright and
 * outlined (a closed circle or a box), numbered only when there is more than one. JPEG for the message.
 */
private fun render(image: ImageBitmap, marks: List<Mark>): ByteArray {
    val src = image.asAndroidBitmap().copy(android.graphics.Bitmap.Config.ARGB_8888, true)
    val c = android.graphics.Canvas(src)
    val w = src.width.toFloat(); val h = src.height.toFloat()
    val unit = max(w, h) / 220f
    fun shape(m: Mark): android.graphics.Path = android.graphics.Path().apply {
        if (m.box) {
            val a = m.points.first(); val b = m.points.last()
            addRect(min(a.x, b.x) * w, min(a.y, b.y) * h, max(a.x, b.x) * w, max(a.y, b.y) * h, android.graphics.Path.Direction.CW)
        } else {
            m.points.forEachIndexed { k, pt -> if (k == 0) moveTo(pt.x * w, pt.y * h) else lineTo(pt.x * w, pt.y * h) }
            close() // a circle drawn by hand rarely meets itself: close it
        }
    }
    // Shade: the whole picture minus the marked shapes.
    val shade = android.graphics.Path().apply {
        fillType = android.graphics.Path.FillType.EVEN_ODD
        addRect(0f, 0f, w, h, android.graphics.Path.Direction.CW)
    }
    val holes = android.graphics.Path()
    marks.forEach { holes.addPath(shape(it)) }
    val dim = android.graphics.Path().apply { op(shade, holes, android.graphics.Path.Op.DIFFERENCE) }
    c.drawPath(dim, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0x8C000000.toInt() })
    val halo = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE; color = 0xCCFFFFFF.toInt(); strokeWidth = unit * 2.2f
        strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
    }
    val ink = android.graphics.Paint(halo).apply { color = 0xFFFF6B5E.toInt(); strokeWidth = unit * 1.2f }
    marks.forEach { m -> val p = shape(m); c.drawPath(p, halo); c.drawPath(p, ink) }
    if (marks.size > 1) {
        val badge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF6B5E.toInt() }
        val num = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE; textSize = unit * 4.2f; textAlign = android.graphics.Paint.Align.CENTER; isFakeBoldText = true
        }
        marks.forEachIndexed { i, m ->
            val bx = m.points.minOf { it.x } * w; val by = m.points.minOf { it.y } * h
            c.drawCircle(bx, by, unit * 3.8f, badge)
            c.drawText("${i + 1}", bx, by + unit * 1.5f, num)
        }
    }
    val out = java.io.ByteArrayOutputStream()
    src.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
    return out.toByteArray()
}
