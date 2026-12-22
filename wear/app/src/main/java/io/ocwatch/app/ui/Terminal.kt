package io.ocwatch.app.ui

import androidx.activity.compose.BackHandler
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.height
import io.ocwatch.app.net.long
import io.ocwatch.app.net.bool
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.terminal.TextStyle
import com.termux.terminal.WcWidth
import io.ocwatch.app.data.Store
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// --------------------------------------------------------------- terminals

/** How long a terminal has been quiet, in words. */
internal fun idleText(seconds: Long): String = when {
    seconds < 90 -> "used just now"
    seconds < 3600 -> "idle ${seconds / 60} min"
    seconds < 86400 -> "idle ${seconds / 3600} h"
    else -> "idle ${seconds / 86400} d"
}

class TermArgs(val ptyId: String, val title: String, val cols: Int = 0, val directory: String? = null)

// ----------------------------------------------------------------- session

private class TermSession(val store: Store, val ptyId: String, directory: String?) {
    /** Every request about this terminal names its project location: terminals are kept per directory. */
    private val loc = store.api.loc(directory)
    val handler = Handler(Looper.getMainLooper())
    var ws: WebSocket? = null
    var version by mutableIntStateOf(0)
    /** What there is to say about the link ("" while it is up), and whether the terminal itself is over. */
    var status by mutableStateOf("Connecting")
    var linking by mutableStateOf(true)
        private set
    var ended by mutableStateOf(false)
        private set
    var closed = false
    var cols = 40
    var rows = 16

    val output = object : TerminalOutput() {
        override fun write(data: ByteArray, offset: Int, count: Int) { ws?.send(data.toByteString(offset, count)) }
        override fun titleChanged(oldTitle: String?, newTitle: String?) {}
        override fun onCopyTextToClipboard(text: String?) {}
        override fun onPasteTextFromClipboard() {}
        override fun onBell() {}
        override fun onColorsChanged() {}
    }
    /** The emulator reports unknown escape sequences through this; full-screen programs send many. */
    val client = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {}
        override fun onTitleChanged(changedSession: TerminalSession) {}
        override fun onSessionFinished(finishedSession: TerminalSession) {}
        override fun onCopyTextToClipboard(session: TerminalSession, text: String?) {}
        override fun onPasteTextFromClipboard(session: TerminalSession?) {}
        override fun onBell(session: TerminalSession) {}
        override fun onColorsChanged(session: TerminalSession) {}
        override fun onTerminalCursorStateChange(state: Boolean) {}
        override fun getTerminalCursorStyle(): Int? = null
        override fun logError(tag: String?, message: String?) {}
        override fun logWarn(tag: String?, message: String?) {}
        override fun logInfo(tag: String?, message: String?) {}
        override fun logDebug(tag: String?, message: String?) {}
        override fun logVerbose(tag: String?, message: String?) {}
        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {}
        override fun logStackTrace(tag: String?, e: Exception?) {}
    }
    var emulator = TerminalEmulator(output, cols, rows, 2000, client).also { tint(it) }

    /** A calmer palette than the 1980s default: readable on OLED black, in keeping with the rest of the app. */
    private fun tint(e: TerminalEmulator) {
        val ansi = intArrayOf(
            0xFF26262B.toInt(), 0xFFFF6B6B.toInt(), 0xFF7FD88F.toInt(), 0xFFF5C261.toInt(), 0xFF7CB7FF.toInt(), 0xFFC49BFF.toInt(), 0xFF5CCFE6.toInt(), 0xFFD5D5DB.toInt(),
            0xFF6C6C76.toInt(), 0xFFFF8E8E.toInt(), 0xFF9BE8A8.toInt(), 0xFFFFD98A.toInt(), 0xFFA3CCFF.toInt(), 0xFFD8BCFF.toInt(), 0xFF8FE3F2.toInt(), 0xFFFFFFFF.toInt(),
        )
        for (i in ansi.indices) e.mColors.mCurrentColors[i] = ansi[i]
    }

    fun send(text: String) { ws?.send(text) }

    /**
     * Words from the keyboard. With no way to the PC just now (it comes back a moment after the watch is looked at again)
     * they wait for it; a key pressed meanwhile does not, for it would arrive when nobody expects it any more.
     */
    fun type(text: String) { if (status.isNotEmpty() || ws?.send(text) != true) waiting += text }
    private var waiting = ""

    fun feed(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        if (bytes[0].toInt() == 0) return // control frame: {cursor}
        handler.post {
            // A malformed sequence must never take the app down: skip that chunk and carry on.
            runCatching { emulator.append(bytes, bytes.size) }
            version++
        }
    }

    suspend fun resize(c: Int, r: Int) {
        if (c == cols && r == rows) return
        cols = c; rows = r
        emulator.resize(c, r)
        version++
        tellSize()
    }

    /** Tells the PC the size it has by then, one at a time: whatever is told last is what is on the dial. */
    private suspend fun tellSize() = telling.withLock {
        runCatching { store.api.put("/api/pty/$ptyId", jsonOf("size" to mapOf("rows" to rows, "cols" to cols)), loc) }
    }
    private val telling = Mutex()

    suspend fun connect() {
        fun over() { ended = true; linking = false; status = "The terminal ended" }
        while (!closed) {
            status = "Connecting"; linking = true
            try {
                tellSize()
                val ticket = store.api.call("POST", "/api/pty/$ptyId/connect-token", null, loc, mapOf("x-opencode-ticket" to "1")).path("data", "ticket").text
                emulator = TerminalEmulator(output, cols, rows, 2000, client).also { tint(it) }
                val done = kotlinx.coroutines.CompletableDeferred<String>()
                ws = store.api.webSocket("/api/pty/$ptyId/connect", mapOf("ticket" to ticket, "cursor" to "0") + loc, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        handler.post {
                            status = ""; linking = false
                            if (waiting.isNotEmpty() && webSocket.send(waiting)) waiting = ""
                        }
                    }
                    override fun onMessage(webSocket: WebSocket, text: String) { feed(text.toByteArray()) }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) { feed(bytes.toByteArray()) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(if (code == 4404) "Ended" else "") }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); done.complete(if (code == 4404) "Ended" else "") }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.complete(if (response?.code == 404) "Ended" else "") }
                })
                val why = done.await()
                if (why == "Ended") { over(); return }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? io.ocwatch.app.net.ApiException)?.status == 404) { over(); return }
                // Said while it tries again: why, not only that it does.
                status = store.describe(e); linking = false
                delay(1500)
            }
            if (closed) return
            status = "Reconnecting…"; linking = true
            delay(1500)
        }
    }

    fun close() {
        closed = true
        runCatching { ws?.close(1000, null) }
    }
}

// ------------------------------------------------------------------ screen

private data class Key(val label: String, val seq: String)

/** The text size a terminal opens at (sp). */
private const val TERMINAL_TEXT = 8.4f

@Composable
fun TerminalScreen(args: TermArgs) {
    NoClock() // the terminal gets the whole dial
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val session = remember(args.ptyId) { TermSession(store, args.ptyId, args.directory) }
    var keys by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    // The edge swipe closes the key ring or the key list first, then leaves the terminal.
    BackHandler(enabled = keys || more) { if (more) more = false else keys = false }
    var fontSp by androidx.compose.runtime.saveable.rememberSaveable { mutableFloatStateOf(0f) }
    var colsWanted by remember { mutableIntStateOf(if (args.cols > 0) args.cols else app.prefs.termCols) }
    var pan by androidx.compose.runtime.saveable.rememberSaveable(stateSaver = PointSaver) { mutableStateOf(Offset.Zero) }
    var scrollBack by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val input = rememberTextInput { text -> session.type(text) }

    LaunchedEffect(session) { session.connect() }
    DisposableEffect(session) { onDispose { session.close() } }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    val fgDefault = T.c.text.toArgb()
    val cursorColor = T.c.accent.toArgb()
    val panelColor = Color(0xFF131316)
    val panelLine = T.c.line
    val accent = T.c.accent

    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            // The terminal is a rectangle; the dial is a circle. Instead of letting the round edge
            // slice the first and last rows, the screen is the largest comfortable rectangle that lies
            // wholly inside the dial (0.82 x 0.57 of the diameter): every cell is always fully visible.
            val panelW = widthPx * 0.82f
            val panelH = heightPx * 0.57f
            val panelLeft = (widthPx - panelW) / 2
            val panelTop = (heightPx - panelH) / 2
            val padX = with(density) { 9.dp.toPx() }
            val padY = with(density) { 7.dp.toPx() }
            val innerW = panelW - padX * 2
            val innerH = panelH - padY * 2
            val paint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE } }
            val sp = if (fontSp > 0f) fontSp else TERMINAL_TEXT
            paint.textSize = with(density) { sp.sp.toPx() }
            val cw = paint.measureText("M")
            val fm = paint.fontMetrics
            val ch = (fm.descent - fm.ascent) * 1.04f
            val fitCols = (innerW / cw).toInt().coerceAtLeast(16)
            val cols = if (colsWanted > 0) colsWanted else fitCols
            val rows = (innerH / ch).toInt().coerceIn(4, 60)
            LaunchedEffect(cols, rows) { session.resize(cols, rows) }
            val gridW = cols * cw
            val maxPanX = (gridW - innerW).coerceAtLeast(0f)
            val baseX = panelLeft + padX
            val gridTop = panelTop + padY + (innerH - rows * ch) / 2

            // Keep the cursor in view when the grid is wider than the screen.
            val version = session.version
            LaunchedEffect(version, maxPanX) {
                if (maxPanX > 0f) {
                    val cx = session.emulator.cursorCol * cw
                    if (cx < pan.x) pan = Offset((cx - innerW * 0.2f).coerceIn(0f, maxPanX), 0f)
                    else if (cx > pan.x + innerW - cw * 2) pan = Offset((cx - innerW * 0.7f).coerceIn(0f, maxPanX), 0f)
                } else pan = Offset.Zero
            }

            Canvas(
                Modifier.fillMaxSize()
                    .onRotaryScrollEvent { e ->
                        val em = session.emulator
                        if (em.isAlternateBufferActive) {
                            val up = e.verticalScrollPixels < 0
                            session.send(if (em.isCursorKeysApplicationMode) (if (up) "\u001bOA" else "\u001bOB") else (if (up) "\u001b[A" else "\u001b[B"))
                        } else {
                            val max = em.screen.activeTranscriptRows
                            scrollBack = (scrollBack - (e.verticalScrollPixels / ch).roundToInt().let { if (it == 0) (if (e.verticalScrollPixels > 0) 1 else -1) else it }).coerceIn(0, max)
                        }
                        true
                    }
                    .onKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        val n = ev.nativeKeyEvent
                        val seq = when (n.keyCode) {
                            android.view.KeyEvent.KEYCODE_ENTER -> "\r"
                            android.view.KeyEvent.KEYCODE_DEL -> "\u007f"
                            android.view.KeyEvent.KEYCODE_TAB -> "\t"
                            android.view.KeyEvent.KEYCODE_ESCAPE -> "\u001b"
                            android.view.KeyEvent.KEYCODE_DPAD_UP -> "\u001b[A"
                            android.view.KeyEvent.KEYCODE_DPAD_DOWN -> "\u001b[B"
                            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> "\u001b[C"
                            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> "\u001b[D"
                            else -> n.unicodeChar.takeIf { it != 0 }?.let { c -> if (n.isCtrlPressed) (c and 0x1f).toChar().toString() else String(Character.toChars(c)) }
                        } ?: return@onKeyEvent false
                        session.send(seq); scrollBack = 0
                        true
                    }
                    .focusRequester(focus).focusable()
                    .pointerInput(maxPanX) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            pan = Offset((pan.x - drag.x).coerceIn(0f, maxPanX), 0f)
                            if (!session.emulator.isAlternateBufferActive && kotlin.math.abs(drag.y) > kotlin.math.abs(drag.x)) {
                                scrollBack = (scrollBack + (drag.y / ch * 1.2f).roundToInt()).coerceIn(0, session.emulator.screen.activeTranscriptRows)
                            }
                        }
                    }
                    .pointerInput(Unit) { detectTapGestures(onTap = { Haptics.tick(ctx); keys = true }, onLongPress = { input("Send to the terminal", null) }) },
            ) {
                @Suppress("UNUSED_EXPRESSION") version
                val em = session.emulator
                val screen = em.screen
                val palette = em.mColors.mCurrentColors
                val c = drawContext.canvas.nativeCanvas
                val cursorRow = em.cursorRow
                val cursorCol = em.cursorCol
                // The screen is a soft card, like the watch's own panels: a fill a shade above black, large
                // corners, no outline.
                val corner = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx())
                drawRoundRect(panelColor, Offset(panelLeft, panelTop), androidx.compose.ui.geometry.Size(panelW, panelH), corner)
                clipRect(panelLeft + 2f, panelTop + 1f, panelLeft + panelW - 2f, panelTop + panelH - 1f) {
                    for (r in 0 until rows) {
                        val ext = r - scrollBack
                        val line = screen.allocateFullLineIfNecessary(screen.externalToInternalRow(ext))
                        val y = gridTop + r * ch
                        val text = line.mText
                        val used = line.spaceUsed
                        var col = 0
                        var i = 0
                        while (i < used && col < cols) {
                            val cp = Character.codePointAt(text, i)
                            val n = Character.charCount(cp)
                            val w = WcWidth.width(cp).coerceAtLeast(1)
                            val style = line.getStyle(col)
                            val effect = TextStyle.decodeEffect(style)
                            var fg = TextStyle.decodeForeColor(style)
                            var bgc = TextStyle.decodeBackColor(style)
                            fg = if (fg and 0xff000000.toInt() == 0xff000000.toInt()) fg else if (fg == TextStyle.COLOR_INDEX_FOREGROUND) fgDefault else palette[fg]
                            val defaultBg = bgc == TextStyle.COLOR_INDEX_BACKGROUND
                            bgc = if (bgc and 0xff000000.toInt() == 0xff000000.toInt()) bgc else if (defaultBg) 0 else palette[bgc]
                            if (effect and TextStyle.CHARACTER_ATTRIBUTE_INVERSE != 0) { val t0 = fg; fg = if (defaultBg) 0xFF131316.toInt() else bgc; bgc = t0 }
                            val x = baseX - pan.x + col * cw
                            val isCursor = scrollBack == 0 && ext == cursorRow && col == cursorCol && em.shouldCursorBeVisible()
                            if (x > panelLeft - cw * 2 && x < panelLeft + panelW) {
                                if (isCursor) { paint.color = cursorColor; paint.alpha = 255; c.drawRoundRect(x, y + 1f, x + cw * w, y + ch - 1f, cw * 0.28f, cw * 0.28f, paint) }
                                else if (bgc != 0) { paint.color = bgc; c.drawRect(x, y, x + cw * w, y + ch, paint) }
                                if (cp != ' '.code && effect and TextStyle.CHARACTER_ATTRIBUTE_INVISIBLE == 0) {
                                    paint.color = if (isCursor) 0xFF131316.toInt() else fg
                                    paint.isFakeBoldText = effect and TextStyle.CHARACTER_ATTRIBUTE_BOLD != 0
                                    paint.alpha = if (effect and TextStyle.CHARACTER_ATTRIBUTE_DIM != 0) 150 else 255
                                    paint.isUnderlineText = effect and TextStyle.CHARACTER_ATTRIBUTE_UNDERLINE != 0
                                    c.drawText(text, i, n, x, y - fm.ascent, paint)
                                    paint.isUnderlineText = false
                                }
                            }
                            col += w
                            i += n
                        }
                        if (scrollBack == 0 && ext == cursorRow && cursorCol >= col && em.shouldCursorBeVisible()) {
                            val x = baseX - pan.x + cursorCol * cw
                            paint.color = cursorColor; paint.alpha = 255
                            c.drawRoundRect(x, y + 1f, x + cw, y + ch - 1f, cw * 0.28f, cw * 0.28f, paint)
                        }
                    }
                }
                // Where the visible window sits inside a grid that is wider than the screen.
                if (maxPanX > 0f) {
                    val trackW = panelW * 0.5f
                    val trackX = panelLeft + (panelW - trackW) / 2
                    val y = panelTop + panelH + 5.dp.toPx()
                    drawLine(panelLine, Offset(trackX, y), Offset(trackX + trackW, y), 2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                    val thumb = trackW * (innerW / gridW)
                    val tx = trackX + (trackW - thumb) * (pan.x / maxPanX)
                    drawLine(accent, Offset(tx, y), Offset(tx + thumb, y), 2.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }

        Bezel(busy = session.linking, track = false, color = T.c.green)
        // Title between the clock and the screen: what this terminal is, and whether it is connected.
        Row(Modifier.align(Alignment.TopCenter).padding(top = 23.dp, start = 40.dp, end = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            val tone = if (session.ended) T.c.faint else if (session.status.isEmpty()) T.c.green else if (session.linking) T.c.muted else T.c.yellow
            IconDisc(Ic.Prompt, tone, size = 16.dp)
            Spacer(Modifier.width(5.dp))
            Text(session.status.ifEmpty { args.title.ifEmpty { "Terminal" } }, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = if (session.status.isEmpty() || session.ended || session.linking) T.c.muted else T.c.yellow, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (scrollBack > 0) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).clip(CircleShape).background(T.c.surfaceHi).clickable { scrollBack = 0 }.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.ArrowDown, "To the bottom", Modifier.size(13.dp), tint = T.c.accent)
            Spacer(Modifier.width(4.dp))
            Text(many(scrollBack, "line"), style = T.t.tiny, color = T.c.text)
        }
        else if (!keys && !more) Row(
            // Small enough to stand whole between the terminal and the rim (at 36 dp the dial cut both their corners off).
            Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (session.ended) PillButton("Close", icon = Ic.Close, primary = false, compact = true) { store.act { runCatching { store.api.delete("/api/pty/${args.ptyId}", store.api.loc(args.directory)) }; nav.back() } }
            else {
                RoundAction(Ic.Keys, size = 32.dp, description = "Keys") { keys = true }
                PillButton("Type", icon = Ic.Keyboard, compact = true) { input("Send to the terminal", null) }
            }
        }

        fun sendKey(seq: String) {
            // Arrow keys change their escape sequence when a full-screen program asks for "application" mode.
            val app0 = session.emulator.isCursorKeysApplicationMode
            session.send(if (app0 && seq.startsWith("\u001b[") && seq.length == 3) "\u001bO" + seq.last() else seq)
            scrollBack = 0
        }

        if (keys && !more) KeyRing(
            onKey = { k ->
                Haptics.tick(ctx)
                when (k.seq) {
                    "@close" -> keys = false
                    "@text" -> { keys = false; input("Send to the terminal", null) }
                    "@more" -> more = true
                    else -> sendKey(k.seq)
                }
            },
        )

        // Rarely used keys and view settings: an ordinary list, so nothing here needs a small target.
        if (more) Box(Modifier.fillMaxSize().background(T.c.bg)) {
            ListScreen { lc ->
                item { Heading("Terminal", sub = args.title.takeIf { it != "Terminal" }, modifier = morph(lc.spec)) }
                // Pressed over and over, each beside the other; the list stays open for the next press.
                item {
                    Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly) {
                        RoundAction(Ic.Back, label = "Left") { sendKey("\u001b[D") }
                        RoundAction(Ic.Power, label = "Ctrl-D") { sendKey("\u0004"); more = false; keys = false }
                        RoundAction(Ic.Pause, label = "Ctrl-Z") { sendKey("\u001a"); more = false; keys = false }
                        RoundAction(Ic.Forward, label = "Right") { sendKey("\u001b[C") }
                    }
                }
                item {
                    val cur = if (fontSp > 0) fontSp else TERMINAL_TEXT
                    Item("Text size", trailing = String.format("%.0f", cur), icon = Ic.Text, modifier = morph(lc.spec)) {
                        fontSp = if (cur >= 14.5f) 7f else kotlin.math.floor(cur) + 1f
                    }
                }
                item {
                    Item("Columns", sub = if (colsWanted == 0) "Fit the dial" else "$colsWanted columns, drag sideways", icon = Ic.Expand, modifier = morph(lc.spec)) {
                        colsWanted = when (colsWanted) { 0 -> 60; 60 -> 80; 80 -> 120; else -> 0 }
                        if (args.cols == 0) app.prefs.termCols = colsWanted
                    }
                }
                item {
                    ConfirmItem("Close this terminal", "Tap again to close it", sub = "What runs in it ends", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(lc.spec)) {
                        store.act("Close the terminal") { store.api.delete("/api/pty/${args.ptyId}", store.api.loc(args.directory)); nav.back() }
                    }
                }
                if (!swipeClosesMenus) item { Item("Back to the terminal", icon = Ic.Back, tint = T.c.muted, modifier = morph(lc.spec)) { more = false; keys = false } }
            }
        }
    }
}

/**
 * The few keys a watch terminal needs, as one ring of large targets round the
 * dial. The centre stays clear and the backdrop is translucent, so the effect
 * of each press is visible. Tapping anywhere else puts the ring away.
 *
 * Left: history up/down. Right: Tab and Enter. Top: Esc and Ctrl-C.
 * Bottom: the system keyboard/dictation, and everything else.
 */
@Composable
private fun KeyRing(onKey: (Key) -> Unit) {
    // Clockwise from the upper right; half a step off the vertical so no key sits under the clock.
    val keys = listOf(
        Key("^C", "\u0003"), Key("Tab", "\t"), Key("", "\r"), Key("", "@more"),
        Key("", "@text"), Key("", "\u001b[B"), Key("", "\u001b[A"), Key("Esc", "\u001b"),
    )
    val icons = mapOf("\r" to Ic.Enter, "@more" to Ic.More, "@text" to Ic.Keyboard, "\u001b[B" to Ic.ArrowDown, "\u001b[A" to Ic.ArrowUp)
    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(0x8C000000)).pointerInput(Unit) { detectTapGestures { onKey(Key("", "@close")) } },
    ) {
        val r = maxWidth / 2
        val size = 44.dp
        val radius = r - 30.dp
        keys.forEachIndexed { i, k ->
            val a = Math.toRadians(-67.5 + i * 45.0)
            val x = r + radius * cos(a).toFloat() - size / 2
            // Nudged down a little so the top pair clears the clock.
            val y = r + 10.dp + radius * sin(a).toFloat() - size / 2
            val primary = k.seq == "\r"
            Box(
                Modifier.offset(x, y).size(size).clip(CircleShape)
                    .background(if (primary) T.c.accent else if (k.seq == "\u0003") Color(0xFF3A1D21) else Color(0xFF2A2A30))
                    .clickable { onKey(k) },
                contentAlignment = Alignment.Center,
            ) {
                val icon = icons[k.seq]
                if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = if (primary) T.c.onAccent else T.c.text)
                else Text(k.label, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = if (k.seq == "\u0003") T.c.red else T.c.text, maxLines = 1)
            }
        }
    }
}

@Suppress("unused")
private fun keep(o: JsonObject) = o
