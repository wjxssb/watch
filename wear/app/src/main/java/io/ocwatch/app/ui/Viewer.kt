package io.ocwatch.app.ui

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A picture to look at closely: pinch, double-tap where you want to look, or turn the bezel to zoom; drag to
 * move around once zoomed (never so far that the picture leaves the screen). When [onPage] is given and the
 * picture is not zoomed, a swipe turns the page (left/up for the next one, right/down for the previous).
 */
@Composable
fun ZoomableImage(
    bitmap: ImageBitmap?, resetKey: Any?, onPage: ((Int) -> Unit)? = null, onZoomChanged: (Boolean) -> Unit = {},
    onMark: ((ImageBitmap) -> Unit)? = null, onLongPress: (() -> Unit)? = null,
) {
    var scale by remember(resetKey) { mutableFloatStateOf(1f) }
    var offset by remember(resetKey) { mutableStateOf(Offset.Zero) }
    val focus = remember { FocusRequester() }
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val hostView = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    LaunchedEffect(scale > 1.01f) { onZoomChanged(scale > 1.01f) }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val b = bitmap
        // The picture as drawn at scale 1 (fitted inside the screen).
        val fit = if (b != null) min(w / b.width, h / b.height) else 1f
        val dw = (b?.width ?: 1) * fit
        val dh = (b?.height ?: 1) * fit
        val center = Offset(w / 2, h / 2)
        fun clamp(o: Offset, s: Float): Offset {
            val mx = max(0f, (dw * s - w) / 2)
            val my = max(0f, (dh * s - h) / 2)
            return Offset(o.x.coerceIn(-mx, mx), o.y.coerceIn(-my, my))
        }
        /** Zoom to [s2] keeping the content under [p] where it is. */
        fun zoomAt(p: Offset, s2: Float) {
            val s1 = scale
            val n = s2.coerceIn(1f, 8f)
            offset = clamp(p - center - (p - center - offset) * (n / s1), n)
            scale = n
            if (n <= 1.01f) { scale = 1f; offset = Offset.Zero }
        }
        val swipe = with(density) { 48.dp.toPx() }

        Box(
            Modifier.fillMaxSize()
                // Zoomed in, dragging moves the picture; swiping back then starts only at the left edge.
                .then(if (scale > 1.01f) Modifier.edgeBackOnly() else Modifier)
                .onRotaryScrollEvent { e -> zoomAt(center, scale * (1f + e.verticalScrollPixels / 500f)); true }
                .focusRequester(focus).focusable()
                .pointerInput(resetKey, b, onLongPress) {
                    // One handler for everything, so a tap and a drag never fight: a press that barely moves and is
                    // short is a tap, two taps close together a double-tap (zoom in at that point, or back out).
                    val slop = viewConfiguration.touchSlop
                    var lastTapAt = 0L
                    var lastTapPos = Offset.Zero
                    val edge = 24.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Zoomed in, a touch at the very left edge is "go back", not a pan.
                        if (scale > 1.01f && down.position.x < edge) return@awaitEachGesture
                        // Where sideways drags mean something here (panning a zoomed picture, turning pages), a touch
                        // away from the left edge is kept from the watch's swipe-to-dismiss; the edge still goes back.
                        if (down.position.x >= edge && (scale > 1.01f || onPage != null)) hostView.parent?.requestDisallowInterceptTouchEvent(true)
                        var travel = Offset.Zero
                        var moved = false
                        var pinched = false
                        var multi = false
                        var held = false // a long press happened: this gesture is done being a tap or a swipe
                        while (true) {
                            // A press that stays put long enough is a long press (when the screen has a use for one).
                            val waitFor = if (onLongPress != null && !held && !moved && !multi && !pinched)
                                viewConfiguration.longPressTimeoutMillis - (android.os.SystemClock.uptimeMillis() - down.uptimeMillis) else -1L
                            val event = if (waitFor >= 0) withTimeoutOrNull(waitFor.coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
                            if (event == null) { held = true; onLongPress?.invoke(); continue }
                            if (event.changes.size > 1) multi = true
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            if (zoom != 1f) pinched = true
                            travel += pan
                            if (!moved && travel.getDistance() > slop) moved = true
                            if (pinched || (scale > 1.01f && moved)) {
                                val c = event.calculateCentroid(useCurrent = true)
                                if (zoom != 1f && c != Offset.Unspecified) zoomAt(c, scale * zoom)
                                offset = clamp(offset + pan, scale)
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                            if (event.changes.none { it.pressed }) break
                        }
                        if (held) return@awaitEachGesture
                        val now = System.currentTimeMillis()
                        if (!moved && !pinched && !multi) {
                            val isDouble = now - lastTapAt < 350 && (down.position - lastTapPos).getDistance() < slop * 4
                            if (isDouble) {
                                lastTapAt = 0L
                                if (scale > 1.2f) zoomAt(center, 1f) else zoomAt(down.position, 2.6f)
                            } else { lastTapAt = now; lastTapPos = down.position }
                            return@awaitEachGesture
                        }
                        if (onPage != null && !pinched && scale <= 1.01f && moved) {
                            when {
                                travel.x < -swipe && abs(travel.x) > abs(travel.y) -> onPage(1)
                                travel.x > swipe && abs(travel.x) > abs(travel.y) -> onPage(-1)
                                travel.y < -swipe -> onPage(1)
                                travel.y > swipe -> onPage(-1)
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (b == null) Dots()
            else Image(
                b, null, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
            )
        }
        if (b != null && scale <= 1.01f && onMark != null) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).height(24.dp).clip(CircleShape).background(Color(0xE6151518))
                .clickable { onMark(b) }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.Pencil, null, Modifier.size(11.dp), tint = T.c.text)
            Text(" marked", style = T.t.tiny, color = T.c.text)
        }
    }
}

private fun androidx.compose.ui.input.pointer.PointerInputChange.positionChanged() = position != previousPosition

/** One picture, zoomable. */
@Composable
fun ImageScreen(uri: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val bmp by produceState<ImageBitmap?>(null, uri) { value = loadImage(app, uri, 1400) }
    // All picture; the mark tool waits behind the lock (see Chrome.kt).
    val chrome = rememberChrome(uri)
    Box(Modifier.fillMaxSize().pokesChrome(chrome)) {
        ZoomableImage(
            bmp, uri,
            onMark = if (chrome.shown) ({ b ->
                // A picture that is a file on the PC is named by it, and a picture of a web page by its address,
                // so the agent can open the thing itself and not only the pixels that were marked.
                val page = uri.substringAfter("/watch/web/image?", "").split('&')
                    .firstOrNull { it.startsWith("url=") }?.let { pctDecode(it.removePrefix("url=")) }
                val from = page ?: uri.takeIf { it.startsWith("/") || it.startsWith("file://") }?.let { pcPath(it, null, null) }
                val what = when {
                    page != null -> "Web"
                    from != null -> from.substringAfterLast('/')
                    else -> "This picture"
                }
                nav.go("mark", MarkArgs(b, what, app.store.lastSessionId, source = from))
            }) else null,
        )
        ChromeLock(chrome)
    }
}

/** A document's pages, one at a time, each zoomable like a picture. */
class PagesArgs(val path: String, val digest: String, val pages: Int, val start: Int, val trim: Boolean)

@Composable
fun PagesScreen(a: PagesArgs) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    var page by rememberSaveable(a.path) { mutableStateOf(a.start.coerceIn(1, a.pages.coerceAtLeast(1))) }
    var zoomed by remember { mutableStateOf(false) }
    fun uri(n: Int) = pageUri(a.path, a.digest, n, 1200, trim = a.trim)
    // Cleared the moment the page changes: never the old page under the new number while the new one loads.
    val bmp by produceState<ImageBitmap?>(null, page) { value = null; value = loadImage(app, uri(page), 1200) }
    // The next page is fetched in the background so turning to it is instant.
    LaunchedEffect(page) { if (page < a.pages) runCatching { loadImage(app, uri(page + 1), 1200) } }
    fun turn(d: Int) {
        val n = (page + d).coerceIn(1, a.pages)
        if (n != page) { Haptics.tick(ctx); page = n }
    }
    // All page: the page controls wait behind the lock (see Chrome.kt); turning a page says where you are for a moment.
    val chrome = rememberChrome(a.path)
    Box(Modifier.fillMaxSize().pokesChrome(chrome)) {
        ZoomableImage(bmp, page, onPage = { turn(it) }, onZoomChanged = { zoomed = it })
        ChromeLock(chrome)
        if (a.pages > 1) ChromeNote("$page / ${a.pages}", page, chrome)
        // Page controls: slim, at the bottom edge, and out of the way while zoomed in. The ✎ is there for every
        // document, one page or many.
        if (!zoomed && chrome.shown) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).height(24.dp).clip(CircleShape).background(Color(0xE6151518)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            if (a.pages > 1) {
                Box(Modifier.size(24.dp).clip(CircleShape).clickable(enabled = page > 1) { turn(-1) }, contentAlignment = Alignment.Center) {
                    Icon(Ic.Back, "Back", Modifier.size(12.dp), tint = if (page > 1) T.c.text else T.c.faint)
                }
                Text("$page / ${a.pages}", style = T.t.tiny, color = T.c.text, modifier = Modifier.padding(horizontal = 4.dp))
                Box(Modifier.size(24.dp).clip(CircleShape).clickable(enabled = page < a.pages) { turn(1) }, contentAlignment = Alignment.Center) {
                    Icon(Ic.Forward, "Next", Modifier.size(12.dp), tint = if (page < a.pages) T.c.text else T.c.faint)
                }
            }
            Box(Modifier.size(24.dp).clip(CircleShape).clickable(enabled = bmp != null) {
                bmp?.let { b -> nav.go("mark", MarkArgs(b, "${a.path.substringAfterLast('/')}, page $page", app.store.lastSessionId, source = a.path)) }
            }, contentAlignment = Alignment.Center) { Icon(Ic.Pencil, "Mark this page", Modifier.size(11.dp), tint = T.c.text) }
        }
    }
}
