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

private fun idleText(seconds: Long): String = when {
    seconds < 90 -> "刚刚用过"
    seconds < 3600 -> "空闲 ${seconds / 60} 分钟"
    seconds < 86400 -> "空闲 ${seconds / 3600} 小时"
    else -> "空闲 ${seconds / 86400} 天"
}

/**
 * Terminals: plain shells on the PC. Every terminal the PC's OpenCode knows is listed, whoever opened
 * it, and any of them can be swiped away. Ones the watch used close by themselves once they have been
 * idle long enough, so nothing is left running by accident.
 */
@Composable
fun TerminalsScreen(sessionId: String?) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val dir = sessionId?.let { store.session(it)?.directory?.ifEmpty { null } } ?: app.ui.directory.ifEmpty { null }
    val closing = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val refused = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    fun open() = store.act("打开终端") {
        val r = store.api.post("/api/pty", jsonOf("title" to "终端", "cwd" to dir, "env" to mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor")))
        val pty = r["data"].obj ?: return@act
        nav.go("terminal", TermArgs(pty["id"].text, shortPath(pty["cwd"].text).ifEmpty { "终端" }, directory = r.path("location", "directory").text.ifEmpty { null }))
    }
    // Terminals live per project directory: ask for every directory in use, not just the default one.
    val dirs = remember(store.sessions.size) { (listOfNotNull(dir) + store.sessions.map { it.directory }).filter { it.isNotEmpty() }.distinct().take(10) }
    Loaded("ptys$sessionId", "终端", load = {
        val u = store.api.url("/watch/ptys")!!.newBuilder().apply { dirs.forEach { addQueryParameter("dir", it) } }.build()
        store.api.get(u.encodedPath + "?" + (u.encodedQuery ?: ""))
    }) { r, reload ->
        val ptys = r["data"].arr.mapNotNull { it.obj }.filter { it["id"].text !in closing }
            .sortedWith(compareBy({ it["status"].text != "running" }, { !it["busy"].bool }, { it["idleSeconds"].long }))
        val limit = r["idleMinutes"].long
        ListScreen(edgeLabel = "新终端", edgeIcon = Ic.Plus, onEdge = { open() }) { ctx ->
            item {
                Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("终端", style = T.t.title, color = T.c.text)
                    Text(
                        if (ptys.isEmpty()) "电脑上的命令行" else "${ptys.size} 个打开" + ptys.count { it["busy"].bool }.let { if (it > 0) " · $it 个有程序在跑" else "" },
                        style = T.t.tiny, color = T.c.muted,
                    )
                }
            }
            if (ptys.isEmpty()) item {
                Column(morph(ctx.spec).fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    IconDisc(Ic.Terminal, T.c.green, size = 46.dp)
                    Spacer(Modifier.height(6.dp))
                    Text("没有打开的终端", style = T.t.small, color = T.c.muted)
                }
            } else item {
                Row(morph(ctx.spec).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.weight(1f))
                    Icon(Ic.Back, null, Modifier.size(10.dp), tint = T.c.faint)
                    Text("左滑关闭", style = T.t.tiny, color = T.c.faint)
                }
            }
            items(ptys.size, key = { ptys[it]["id"].text }) { i ->
                val p = ptys[i]
                val id = p["id"].text
                val running = p["status"].text == "running"
                val busy = p["busy"].bool
                val tint = if (!running) T.c.faint else if (busy) T.c.green else T.c.blue
                val c = LocalContext.current
                // A program started through the shell ("bash -lc 'exec htop'") is named by the program, not by "bash".
                val argv = p["args"].arr.map { it.text }
                val program = argv.indexOfFirst { it == "-lc" || it == "-c" }.takeIf { it >= 0 }?.let { argv.getOrNull(it + 1) }
                    ?.removePrefix("exec ")?.replace("'", "")?.trim()?.takeIf { it.isNotEmpty() }
                SwipeRow(
                    label = "关闭", icon = Ic.Close, modifier = morph(ctx.spec), resetKey = refused[id],
                    onAction = {
                        closing.add(id)
                        store.act("关闭终端") {
                            try {
                                // The terminal's own project location, as listed: terminals live per directory.
                                store.api.delete("/watch/ptys/$id", listOfNotNull(p["directory"].text.ifEmpty { null } ?: dirs.firstOrNull()).associateBy { "dir" })
                            } catch (e: Exception) {
                                closing.remove(id)
                                refused[id] = (refused[id] ?: 0) + 1
                                throw e
                            }
                        }
                    },
                ) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(24.dp)).background(T.c.surface)
                            .clickable { Haptics.tick(c); nav.go("terminal", TermArgs(id, shortPath(p["cwd"].text).ifEmpty { "终端" }, directory = p["directory"].text.ifEmpty { null })) }.padding(start = 8.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconDisc(Ic.Terminal, tint, size = 34.dp)
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f)) {
                            Text(program ?: shortPath(p["cwd"].text).ifEmpty { "~" }, style = T.t.body.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                when {
                                    !running -> "已退出"
                                    busy -> "有程序在跑"
                                    p["fromWatch"].bool -> idleText(p["idleSeconds"].long)
                                    else -> "空闲"
                                } + if (program != null) " · " + shortPath(p["cwd"].text) else "",
                                style = T.t.tiny, color = if (busy) T.c.green else T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Ic.Forward, null, Modifier.size(14.dp), tint = T.c.faint)
                    }
                }
            }
            if (ptys.isNotEmpty() && limit > 0) item {
                Text("手表用过的终端，空闲超过 $limit 分钟会自动关闭", style = T.t.tiny, color = T.c.faint, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = morph(ctx.spec).padding(horizontal = 18.dp, vertical = 2.dp))
            }
        }
    }
}

class TermArgs(val ptyId: String, val title: String, val cols: Int = 0, val directory: String? = null)

// ----------------------------------------------------------------- session

private class TermSession(val store: Store, val ptyId: String, directory: String?) {
    /** Every request about this terminal names its project location: terminals are kept per directory. */
    private val loc = store.api.loc(directory)
    val handler = Handler(Looper.getMainLooper())
    var ws: WebSocket? = null
    var version by mutableIntStateOf(0)
    var status by mutableStateOf("连接中")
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
        runCatching { store.api.put("/api/pty/$ptyId", jsonOf("size" to mapOf("rows" to r, "cols" to c)), loc) }
    }

    suspend fun connect() {
        while (!closed) {
            status = "连接中"
            try {
                runCatching { store.api.put("/api/pty/$ptyId", jsonOf("size" to mapOf("rows" to rows, "cols" to cols)), loc) }
                val ticket = store.api.call("POST", "/api/pty/$ptyId/connect-token", null, loc, mapOf("x-opencode-ticket" to "1")).path("data", "ticket").text
                emulator = TerminalEmulator(output, cols, rows, 2000, client).also { tint(it) }
                val done = kotlinx.coroutines.CompletableDeferred<String>()
                ws = store.api.webSocket("/api/pty/$ptyId/connect", mapOf("ticket" to ticket, "cursor" to "0") + loc, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) { handler.post { status = "" } }
                    override fun onMessage(webSocket: WebSocket, text: String) { feed(text.toByteArray()) }
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) { feed(bytes.toByteArray()) }
                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { done.complete(if (code == 4404) "已退出" else "") }
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); done.complete(if (code == 4404) "已退出" else "") }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { done.complete(if (response?.code == 404) "已退出" else "") }
                })
                val why = done.await()
                if (why == "已退出") { status = "终端已退出"; return }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? io.ocwatch.app.net.ApiException)?.status == 404) { status = "终端已退出"; return }
                status = store.describe(e)
            }
            if (closed) return
            status = "重新连接…"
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
    var confirmKill by remember { mutableStateOf(false) }
    var fontSp by remember { mutableFloatStateOf(0f) }
    var colsWanted by remember { mutableIntStateOf(if (args.cols > 0) args.cols else app.prefs.termCols) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var scrollBack by remember { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val input = rememberTextInput { text -> session.send(text) }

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
            val sp = if (fontSp > 0f) fontSp else 8.4f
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
                    .pointerInput(Unit) { detectTapGestures(onTap = { Haptics.tick(ctx); keys = true }, onLongPress = { input("发送到终端", null) }) },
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

        Bezel(busy = session.status == "连接中" || session.status == "重新连接…", track = false, color = T.c.green)
        // Title between the clock and the screen: what this terminal is, and whether it is connected.
        Row(Modifier.align(Alignment.TopCenter).padding(top = 23.dp, start = 40.dp, end = 40.dp), verticalAlignment = Alignment.CenterVertically) {
            val exited = session.status.contains("退出")
            val tone = if (session.status.isEmpty()) T.c.green else if (exited) T.c.faint else T.c.yellow
            IconDisc(Ic.Prompt, tone, size = 16.dp)
            Spacer(Modifier.width(5.dp))
            Text(session.status.ifEmpty { args.title.ifEmpty { "终端" } }, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = if (session.status.isEmpty() || exited) T.c.muted else T.c.yellow, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (scrollBack > 0) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp).clip(CircleShape).background(T.c.surfaceHi).clickable { scrollBack = 0 }.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.ArrowDown, null, Modifier.size(13.dp), tint = T.c.accent)
            Spacer(Modifier.width(4.dp))
            Text("回到底部 · 已回看 $scrollBack 行", style = T.t.tiny, color = T.c.text)
        }
        else if (!keys && !more) Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (session.status.contains("退出")) PillButton("关闭", icon = Ic.Close, primary = false) { store.act { runCatching { store.api.delete("/api/pty/${args.ptyId}", store.api.loc(args.directory)) }; nav.back() } }
            else {
                RoundAction(Ic.Mesh, size = 36.dp) { keys = true }
                PillButton("输入", icon = Ic.Keyboard) { input("发送到终端", null) }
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
                    "@text" -> { keys = false; input("发送到终端", null) }
                    "@more" -> more = true
                    else -> sendKey(k.seq)
                }
            },
        )

        // Rarely used keys and view settings: an ordinary list, so nothing here needs a small target.
        if (more) Box(Modifier.fillMaxSize().background(T.c.bg)) {
            ListScreen { lc ->
                item { Heading("终端", sub = "不常用的键和显示设置", modifier = morph(lc.spec)) }
                item { Item("← 左", icon = Ic.Back, modifier = morph(lc.spec)) { sendKey("\u001b[D") } }
                item { Item("→ 右", icon = Ic.Forward, modifier = morph(lc.spec)) { sendKey("\u001b[C") } }
                item { Item("Ctrl-D", sub = "结束输入 / 退出 shell", icon = Ic.Power, tint = T.c.muted, modifier = morph(lc.spec)) { sendKey("\u0004"); more = false; keys = false } }
                item { Item("Ctrl-Z", sub = "把当前程序挂到后台", icon = Ic.Pause, tint = T.c.muted, modifier = morph(lc.spec)) { sendKey("\u001a"); more = false; keys = false } }
                item { Section("显示", morph(lc.spec)) }
                item {
                    val cur = if (fontSp > 0) fontSp else 9.2f
                    Item("字号", sub = "点按放大，到最大后回到最小", trailing = String.format("%.0f", cur), icon = Ic.Text, modifier = morph(lc.spec)) {
                        fontSp = if (cur >= 15f) 7f else cur + 1f
                    }
                }
                item {
                    Item("列宽", sub = if (colsWanted == 0) "适配表盘" else "$colsWanted 列，可左右拖动", icon = Ic.Expand, modifier = morph(lc.spec)) {
                        colsWanted = when (colsWanted) { 0 -> 60; 60 -> 80; 80 -> 120; else -> 0 }
                        if (args.cols == 0) app.prefs.termCols = colsWanted
                    }
                }
                item { Section("", morph(lc.spec)) }
                item {
                    Item(if (confirmKill) "再点一次确认关闭" else "关闭这个终端", sub = "结束里面正在运行的程序", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(lc.spec)) {
                        if (!confirmKill) confirmKill = true else store.act("关闭终端") { store.api.delete("/api/pty/${args.ptyId}", store.api.loc(args.directory)); nav.back() }
                    }
                }
                item { Item("返回终端", icon = Ic.Back, tint = T.c.muted, modifier = morph(lc.spec)) { more = false; keys = false; confirmKill = false } }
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
