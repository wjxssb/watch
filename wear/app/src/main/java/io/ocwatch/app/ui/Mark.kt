package io.ocwatch.app.ui

import kotlinx.coroutines.launch
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import io.ocwatch.app.Held
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonObject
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
class MarkArgs(
    val image: ImageBitmap, val subject: String, val sessionId: String?, val source: String? = null, val view: PictureView? = null,
    val id: String = java.lang.Long.toString(System.nanoTime(), 36),
) {
    /** What has been drawn so far. Kept here and not on the page, so it is written down with the rest (Kept). */
    internal val marks = mutableStateListOf<Mark>()

    internal fun toJson(): JsonObject = jsonOf(
        "subject" to subject, "session" to sessionId, "source" to source, "view" to view?.let { listOf(it.cx, it.cy, it.zoom) },
        "marks" to marks.map { mapOf("box" to it.box, "points" to pointsJson(it.points)) },
    )

    internal companion object {
        fun of(id: String, image: ImageBitmap, o: JsonObject): MarkArgs {
            val v = o["view"].arr.map { it.double.toFloat() }
            return MarkArgs(
                image, o["subject"].text, o["session"].text.ifEmpty { null }, o["source"].text.ifEmpty { null },
                if (v.size == 3) PictureView(v[0], v[1], v[2]) else null, id,
            ).apply { o["marks"].arr.forEach { m -> marks.add(Mark(m["box"].bool, pointsOf(m["points"]))) } }
        }
    }
}

/**
 * Where the wearer was looking at a picture: the picture's point at the middle of the dial ([cx], [cy], fractions of
 * its width and height) and how far in ([zoom], 1 = the whole picture fitted to the dial). Marking opens where the
 * wearer was, so zooming in to see a detail and then marking it is one motion, not two.
 */
data class PictureView(val cx: Float = 0.5f, val cy: Float = 0.5f, val zoom: Float = 1f) {
    val zoomed: Boolean get() = zoom > 1.01f
}

/** What a zoomable picture is showing right now, read at the moment it is asked (a press of ✎), never kept stale. */
class PictureLook {
    internal var now: () -> PictureView = { PictureView() }
    fun view(): PictureView = now()
}

/** As far in as a picture goes: a pixel of a 1400-pixel picture then covers a few of the dial's. */
const val PICTURE_MAX_ZOOM = 8f

/** What the agent is told a mark is a picture of: the subject, and under it the file it came from. */
fun markSubject(subject: String, source: String?): String =
    if (source.isNullOrEmpty() || subject.contains(source)) subject else "$subject\n$source"

private val INK = Color(0xFFFF6B5E)

internal class Mark(val box: Boolean, val points: List<Offset>) // points in picture fractions (0..1)

@Composable
fun MarkScreen(a: MarkArgs) {
    NoClock() // the picture being marked gets the whole dial
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val marks = a.marks
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    // The tool in hand: pen, box, or none (tap the active tool again to put it down; drags then do nothing).
    var tool by rememberSaveable { mutableStateOf<String?>("pen") }
    val box = tool == "box"
    var busy by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    fun done() {
        if (busy || marks.isEmpty()) return
        busy = true
        val here = app.ui.directory // where the wearer is now, for a new conversation's folder
        // Tied to this screen: leaving it cancels the upload, so nothing navigates from under the wearer later.
        scope.launch {
            Held.during { try {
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
            } }
        }
    }

    // Where on the picture the wearer is looking: opened where they were (zoomed in on a detail, the detail is what
    // fills the dial here too), then pinch, two-finger drag or the bezel to look elsewhere. One finger draws.
    var zoom by rememberSaveable { mutableFloatStateOf((a.view?.zoom ?: 1f).coerceIn(1f, PICTURE_MAX_ZOOM)) }
    var cx by rememberSaveable { mutableFloatStateOf(if ((a.view?.zoom ?: 1f) > 1.01f) a.view!!.cx else 0.5f) }
    var cy by rememberSaveable { mutableFloatStateOf(if ((a.view?.zoom ?: 1f) > 1.01f) a.view!!.cy else 0.5f) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val hostView = androidx.compose.ui.platform.LocalView.current

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val img = a.image
        val fit = min(w / img.width, h / img.height)
        val dw = img.width * fit
        val dh = img.height * fit
        // Zoomed in, the picture may go a little past the dial's edges, so its corners can be brought into the round
        // screen and its bottom edge up above the tools (the same reach a live window has).
        val margin = min(w, h) * 0.146f
        // Read at the moment of use (gestures, drawing), never captured from an older composition.
        fun pw() = dw * zoom
        fun ph() = dh * zoom
        fun left() = w / 2 - cx * pw()
        fun top() = h / 2 - cy * ph()
        fun toPicture(p: Offset) = Offset(((p.x - left()) / pw()).coerceIn(0f, 1f), ((p.y - top()) / ph()).coerceIn(0f, 1f))
        fun toScreen(p: Offset) = Offset(left() + p.x * pw(), top() + p.y * ph())
        fun clampAxis(c: Float, size: Float, screen: Float): Float {
            if (zoom <= 1.01f) return 0.5f
            val lim = (max(0f, size - screen) / 2f + margin) / size
            return c.coerceIn(0.5f - lim, 0.5f + lim)
        }
        fun settle() { cx = clampAxis(cx, pw(), w); cy = clampAxis(cy, ph(), h) }
        fun panBy(d: Offset) { if (zoom > 1.01f) { cx -= d.x / pw(); cy -= d.y / ph(); settle() } }
        /** Zoom to [z] keeping the picture's point under [p] where it is. */
        fun zoomAt(p: Offset, z: Float) {
            val u = (p.x - left()) / pw()
            val v = (p.y - top()) / ph()
            val n = z.coerceIn(1f, PICTURE_MAX_ZOOM)
            if (n <= 1.01f) { zoom = 1f; cx = 0.5f; cy = 0.5f; return }
            zoom = n
            cx = u - (p.x - w / 2) / pw()
            cy = v - (p.y - h / 2) / ph()
            settle()
        }

        Image(
            img, null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom; scaleY = zoom
                translationX = (0.5f - cx) * dw * zoom; translationY = (0.5f - cy) * dh * zoom
            },
        )
        Canvas(
            Modifier.fillMaxSize()
                .onRotaryScrollEvent { e -> zoomAt(Offset(w / 2, h / 2), zoom * (1f + e.verticalScrollPixels / 500f)); true }
                .focusRequester(focus).focusable()
                .pointerInput(tool, img) {
                    val slop = viewConfiguration.touchSlop
                    val edge = 24.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Strokes and drags go every way here: away from the left edge they are kept from the watch's
                        // swipe-to-dismiss (the edge still goes back).
                        if (down.position.x >= edge) hostView.parent?.requestDisallowInterceptTouchEvent(true)
                        var travel = Offset.Zero
                        var drawing = false
                        var multi = false // two fingers: this gesture moves and zooms the picture, it never draws
                        while (true) {
                            val event = awaitPointerEvent()
                            if (!multi && event.changes.count { it.pressed } >= 2) {
                                multi = true
                                current = emptyList() // a stroke that was the first finger of a pinch is no mark
                            }
                            if (multi || tool == null) {
                                val c = event.calculateCentroid(useCurrent = true)
                                val z = event.calculateZoom()
                                if (z != 1f && c != Offset.Unspecified) zoomAt(c, zoom * z)
                                panBy(event.calculatePan())
                                event.changes.forEach { it.consume() }
                            } else {
                                val ch = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                                travel += ch.position - ch.previousPosition
                                if (!drawing && travel.getDistance() > slop) { drawing = true; current = listOf(toPicture(down.position)) }
                                if (drawing) { current = current + toPicture(ch.position); ch.consume() }
                            }
                            if (event.changes.none { it.pressed }) break
                        }
                        val pts = current
                        current = emptyList()
                        if (drawing && !multi && pts.size >= 2) {
                            // A real mark, not a stray touch: measured on the dial, so a small mark made zoomed in counts.
                            val span = (pts.maxOf { it.x } - pts.minOf { it.x }) * pw() + (pts.maxOf { it.y } - pts.minOf { it.y }) * ph()
                            if (span > 0.03f * min(dw, dh) + 6.dp.toPx()) {
                                marks.add(Mark(box, if (box) listOf(pts.first(), pts.last()) else pts))
                                Haptics.tick(ctx)
                            }
                        }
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
                val full = Path().apply { addRect(androidx.compose.ui.geometry.Rect(left(), top(), left() + pw(), top() + ph())) }
                drawPath(Path.combine(androidx.compose.ui.graphics.PathOperation.Difference, full, holes), Color.Black.copy(alpha = 0.55f))
            }
            for (m in marks) draw(m.box, m.points)
            draw(box, if (box && current.size >= 2) listOf(current.first(), current.last()) else current)
        }
        // Numbers beside the marks when there are several, as in the picture that is sent; they ride with the picture.
        if (marks.size > 1) marks.forEachIndexed { i, m ->
            val corner = Offset(m.points.minOf { it.x }, m.points.minOf { it.y })
            Box(
                Modifier.graphicsLayer { val p = toScreen(corner); translationX = p.x - 8.dp.toPx(); translationY = p.y - 8.dp.toPx() }
                    .size(16.dp).clip(CircleShape).background(INK),
                contentAlignment = Alignment.Center,
            ) { Text("${i + 1}", style = T.t.tiny, color = Color.White) }
        }

        // Top: what to do, until the first mark is made.
        if (marks.isEmpty() && current.isEmpty()) Text(
            when (tool) {
                "box" -> "Box what matters"
                "pen" -> "Circle what matters"
                else -> if (zoom > 1.01f) "Drag to look around" else "Pick a tool"
            },
            style = T.t.tiny, color = T.c.text,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 22.dp).clip(CircleShape).background(Color(0xE6151518)).padding(horizontal = 11.dp, vertical = 4.dp),
        )
        // Bottom: one slim capsule with the tools, in reach of the thumb and clear of the picture's middle. It belongs
        // to the dial, not the picture: at every zoom it stays where it is, and so does the zoom chip above it.
        Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            ZoomChip(zoom) { Haptics.tick(ctx); zoom = 1f; cx = 0.5f; cy = 0.5f }
            Row(
                Modifier.height(28.dp).clip(CircleShape).background(Color(0xF0151518)).padding(horizontal = 2.dp),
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
}

/**
 * How far in the picture is, while it is zoomed: a small chip that also takes it back to the whole picture with a
 * tap. Comes and goes with a short fade, so it never pops.
 */
@Composable
fun ZoomChip(zoom: Float, onFit: () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        zoom > 1.01f,
        enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(160)),
        exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(140)) + androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(140)),
    ) {
        Text(
            zoomLabel(zoom), style = T.t.tiny, color = T.c.text, maxLines = 1,
            modifier = Modifier.padding(bottom = 4.dp).height(20.dp).clip(CircleShape).background(Color(0xE6151518))
                .clickable(onClickLabel = "Whole picture") { onFit() }.padding(horizontal = 9.dp).wrapContentHeight(Alignment.CenterVertically),
        )
    }
}

/** "2.6×", "8×": one decimal below 10, whole numbers above, never a trailing ".0". */
fun zoomLabel(z: Float): String {
    val r = kotlin.math.round(z * 10f) / 10f
    return (if (r >= 10f || r % 1f == 0f) "${r.toInt()}" else "$r") + "×"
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
