package io.ocwatch.app.ui

import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.App
import io.ocwatch.app.Held
import io.ocwatch.app.net.ApiException
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.net.URLEncoder

/*
 * The workbench: OpenCode's side panel, on the wrist.
 *
 * It uses the same two mechanisms as the terminal UI. Files and documents are described and drawn by the
 * server's workbench (RPC `opencode.workbench`): PDF, office files, spreadsheets, images, text. Application
 * and web windows live on the PC's agent screen and are shown and driven through its window feed.
 */

internal const val WB = "opencode.workbench"

private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

fun pageUri(path: String, digest: String, page: Int, width: Int, trim: Boolean = false) =
    "gw:/watch/wb/page?path=${enc(path)}&digest=${enc(digest)}&page=$page" + if (trim) "&width=${width * 5 / 4}&out=$width&trim=1" else "&width=$width"

// --------------------------------------------------------------------- links

/** Opens whatever a link in a transcript, a document or a file list points at. */
fun openLink(app: App, nav: Nav, raw: String, baseDir: String? = null) {
    val target = raw.trim().trim('<', '>')
    when {
        (target.startsWith("http://") || target.startsWith("https://")) && isImageUri(target) ->
            nav.go("image", "gw:/watch/web/image?size=1400&url=" + enc(target))
        // A page is opened reflowed for the dial first; the live browser window is one tap from there.
        target.startsWith("http://") || target.startsWith("https://") -> nav.go("reader", target)
        // A step-by-step explainer opens as one, wherever the link to it appears.
        isExplainerPath(target) && !target.contains("://") || target.startsWith("file://") && isExplainerPath(target) ->
            pcPath(target, baseDir, app.ui.directory)?.let { nav.go("explainer", it) } ?: nav.go("open", OpenArgs(target, baseDir, link = true))
        target.startsWith("opencode://file") -> {
            // The path is a literal file name: decoded as a URI component ('+' stays), and carried on as a file URL
            // so nothing in it is later taken for a ":line" or "#anchor".
            val q = target.substringAfter('?', "").split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to pctDecode(it[1]) } }.toMap()
            val named = q["path"].orEmpty()
            val abs = pcPath(named, baseDir, app.ui.directory, literal = true)
            nav.go("open", OpenArgs(abs?.let { fileUri(it) } ?: named, baseDir))
        }
        target.startsWith("opencode://attachment") -> app.store.toast("The picture is in the tool output above; tap it to enlarge")
        target.startsWith("ssh://") || target.startsWith("opencode://ssh") -> app.store.toast("Open an SSH link in Terminals")
        target.startsWith("mailto:") || target.startsWith("tel:") -> app.store.toast(target)
        target.startsWith("#") -> Unit
        else -> nav.go("open", OpenArgs(target, baseDir, link = true))
    }
}

/**
 * [copyOf]: the file is a copy the watch had saved from a message attachment, which named this original.
 * [link]: [target] is link text (may carry "#anchor" or ":line", or be a file URL); otherwise it is a path as
 * the filesystem spells it, taken exactly.
 */
class OpenArgs(val target: String, val baseDir: String? = null, val copyOf: String? = null, val link: Boolean = false)

/** The attachment original of the document open on this screen (see [OpenArgs.copyOf]). */
val LocalOpenCopyOf = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** The file a link names, by the same rules as quoting it ([pcPath]): suffixes off before decoding a file URL. */
private fun cleanPath(target: String): String {
    return if (target.trim().startsWith("file://")) pcPath(target, null, null) ?: target
    else target.trim().replace(re("#[^/#]*$"), "").replace(re(":\\d+(:\\d+)?$"), "")
}

/** Finds the file a link means, asks the workbench what it is, and shows it the right way. */
@Composable
fun OpenScreen(args: OpenArgs) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val wanted = remember(args) { if (args.link || args.target.startsWith("file://")) cleanPath(args.target) else args.target }
    var info by remember(args) { mutableStateOf<JsonObject?>(ScreenCache.get("open:${args.baseDir}:$wanted")) }
    var candidates by remember(args) { mutableStateOf<List<String>>(emptyList()) }
    var error by remember(args) { mutableStateOf("") }
    var path by remember(args) { mutableStateOf(wanted) }

    LaunchedEffect(path) {
        error = ""
        val cacheKey = "open:${args.baseDir}:$path"
        // What it was last time is shown at once (so a list keeps its place); it is still checked again below,
        // and a file that changed meanwhile replaces it.
        val cached = ScreenCache.get<JsonObject>(cacheKey)?.takeIf { it["pending"].bool != true }
        info = cached
        try {
            var d: JsonObject? = null
            // Converted formats (office files) answer "pending" first: ask again until the pages exist.
            for (attempt in 0 until 80) {
                d = store.api.rpc(WB, "describe", jsonOf("path" to path), args.baseDir).obj
                if (d?.get("pending").bool != true) break
                if (cached == null) info = d
                delay(700)
            }
            // Any change in what the PC says about the file (size, time, digest, pages) replaces the old view.
            if (cached == null || d == null || d != cached) info = d
            if (d != null && d["pending"].bool != true) { ScreenCache.put(cacheKey, d); ScreenCache.put("open:${args.baseDir}:$wanted", d) }
        } catch (e: Exception) {
            if (cached != null) return@LaunchedEffect // offline: what was shown stays
            // Not found as written: the text may have named it relative to somewhere else. Look for it by its tail.
            if (path == wanted && !wanted.startsWith("/") && !wanted.startsWith("~")) {
                val found = runCatching {
                    store.api.get("/api/fs/find", store.api.loc(args.baseDir) + mapOf("query" to wanted.removePrefix("./"), "match" to "suffix", "type" to "file", "limit" to "8"))
                }.getOrNull()
                val base = found.path("location", "directory").text
                val hits = found["data"].arr.map { it["path"].text }.filter { it.isNotEmpty() }.map { if (it.startsWith("/")) it else "$base/$it" }
                when (hits.size) {
                    0 -> error = "Cannot find this file"
                    1 -> path = hits[0]
                    else -> candidates = hits
                }
            } else error = store.describe(e).let { if (it.contains("ENOENT") || it.contains("no such", true)) "Cannot find this file" else it }
        }
    }

    val d = info
    when {
        candidates.isNotEmpty() && d == null -> ListScreen { ctx ->
            item { Heading("Which one?", sub = wanted, modifier = morph(ctx.spec)) }
            items(candidates.size) { i ->
                Item(candidates[i].substringAfterLast('/'), sub = shortPath(candidates[i].substringBeforeLast('/')), icon = Ic.File, maxTitleLines = 1, modifier = morph(ctx.spec)) { val chosen = candidates[i]; candidates = emptyList(); path = chosen }
            }
        }
        error.isNotEmpty() -> Centered(Ic.Warn, wanted.substringAfterLast('/'), error, action = "Find in the file", onAction = { nav.go("wbFiles", args.baseDir ?: "") })
        d == null -> Centered(Ic.File, wanted.substringAfterLast('/'), "Opening", busy = true)
        d["pending"].bool -> Centered(Ic.File, shownName(d), "Turning it into pages you can leaf through…", busy = true)
        d["problem"].text.isNotEmpty() -> Centered(Ic.Warn, shownName(d), d["problem"].text)
        // Whichever way it was reached (a link, a file list), an explainer is shown as one.
        isExplainerFile(d["path"].text) -> ExplainerScreen(d["path"].text)
        else -> when (d["kind"].text) {
            "folder" -> WbFilesScreen(d["path"].text)
            "document", "notebook" -> DocScreen(d)
            "image" -> ImageScreen(pageUri(d["path"].text, d["digest"].text, 1, 1400))
            "table" -> WbTableScreen(d)
            "markdown", "text" -> WbTextScreen(d)
            else -> FileInfoScreen(d)
        }
    }
}

private fun kindIcon(kind: String, name: String = ""): ImageVector = when (kind) {
    "folder" -> Ic.Folder
    "document", "notebook" -> Ic.Book
    "image" -> Ic.Image
    "table" -> Ic.Chart
    "markdown", "text" -> Ic.Text
    "media" -> Ic.Play
    "archive" -> Ic.Stack
    else -> Ic.File
}

@Composable
private fun kindTint(kind: String): Color = when (kind) {
    "folder" -> T.c.blue
    "document", "notebook" -> T.c.red
    "image" -> T.c.purple
    "table" -> T.c.green
    "markdown", "text" -> T.c.cyan
    "media" -> T.c.yellow
    else -> T.c.muted
}

private fun humanBytes(n: Long): String = when {
    n >= 1 shl 30 -> String.format("%.1f GB", n / 1073741824.0)
    n >= 1 shl 20 -> String.format("%.1f MB", n / 1048576.0)
    n >= 1 shl 10 -> String.format("%.0f KB", n / 1024.0)
    else -> "$n B"
}

@Composable
private fun FileInfoScreen(d: JsonObject) {
    val app = LocalApp.current
    ListScreen { ctx ->
        item {
            Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(kindIcon(d["kind"].text), null, Modifier.size(30.dp), tint = kindTint(d["kind"].text))
                Text(d["name"].text, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOf(d["mime"].text, humanBytes(d["bytes"].long)).filter { it.isNotEmpty() }.joinToString(" · "), style = T.t.tiny, color = T.c.muted)
            }
        }
        item { Text("This kind of file has nothing to show on a watch.", style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(ctx.spec).padding(horizontal = 10.dp)) }
        item { Item("Open it on the PC's screen", icon = Ic.Computer, modifier = morph(ctx.spec)) { app.store.act("Open") { app.api.post("/watch/open", jsonOf("target" to d["path"].text)); app.store.toast("Opened on the PC") } } }
    }
}

// ----------------------------------------------------------------- documents

/**
 * One page of a document. Until the picture arrives the row holds the page's own proportions, so
 * the list does not jump; afterwards it takes the picture's (margins may have been cut away).
 */
@Composable
private fun PageImage(uri: String, ratio: Float, number: Int, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val bmp by produceState<ImageBitmap?>(null, uri) { value = loadImage(app, uri, 1600) }
    val b = bmp
    Box(
        modifier.fillMaxWidth().aspectRatio(if (b != null) b.width.toFloat() / b.height else ratio).clip(RoundedCornerShape(8.dp)).background(Color.White)
            .clickable(onClick = onOpen),
    ) {
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        else Dots(T.c.faint, Modifier.align(Alignment.Center))
        Text(
            "$number", style = T.t.tiny, color = Color.White,
            modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(CircleShape).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 1.dp),
        )
    }
}

/**
 * A document on the dial.
 *
 * Upright pages (reports, papers): the blank margins are cut away so the text column spans the dial,
 * and the pages run on as one strip to scroll with the bezel.
 * Wide pages (slides): one slide at a time, centred, the neighbours shrinking away along the curve;
 * the bezel steps from slide to slide.
 * Tapping any page opens it to pan and zoom.
 */
@Composable
fun DocScreen(d: JsonObject) {
    val copyOf = LocalOpenCopyOf.current
    val app = LocalApp.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    val path = d["path"].text
    val digest = d["digest"].text
    val pages = d["pages"].long.toInt().coerceAtLeast(1)
    val sizes = d["sizes"].arr
    fun ratioOf(i: Int): Float {
        val sz = sizes.getOrNull(i) ?: sizes.firstOrNull()
        return (sz["width"].double / sz["height"].double.coerceAtLeast(1.0)).toFloat().takeIf { it > 0.05f } ?: 0.75f
    }
    val slides = ratioOf(0) > 1.15f
    val state = rememberListPlace()
    val jump = rememberTextInput { text -> text.filter { it.isDigit() }.toIntOrNull()?.let { n -> scope.launch { state.scrollToItem((n.coerceIn(1, pages)) + 1) } } }
    val find = rememberTextInput { q -> nav.go("docFind", DocFind(path, digest, q)) }
    ListScreen(state = state, snap = slides) { ctx ->
        item {
            Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (slides) Ic.Image else Ic.Book, null, Modifier.size(18.dp), tint = if (slides) T.c.yellow else T.c.red)
                Text(d["title"].text.ifEmpty { shownName(d) }, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
                Text("${d["name"].text.substringAfterLast('.', "").uppercase()} · $pages ${if (slides) "slides" else "pages"} · ${humanBytes(d["bytes"].long)}", style = T.t.tiny, color = T.c.muted)
            }
        }
        item {
            Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Search, size = 34.dp, label = "Find") { find("Find in the document", null) }
                RoundAction(Ic.Forward, size = 34.dp, label = if (slides) "Go to" else "Go to page") { jump("Page 1–$pages", null) }
                RoundAction(Ic.Text, size = 34.dp, label = "Text") { nav.go("docText", DocFind(path, digest, pages.toString())) }
                RoundAction(Ic.Chat, size = 34.dp, label = "Ask about it", container = T.c.accentDim, tint = T.c.accent) { askAbout(nav, path, copyOf) }
            }
        }
        items(pages, key = { "p$it" }) { i ->
            // Tapping a page opens the page viewer there: zoom, pan, and turn pages without coming back.
            val open = { nav.go("pages", PagesArgs(path, digest, pages, i + 1, trim = !slides)) }
            if (slides) PageImage(pageUri(path, digest, i + 1, 800), ratioOf(i), i + 1, morph(ctx.spec).padding(horizontal = 4.dp), open)
            else PageImage(pageUri(path, digest, i + 1, 760, trim = true), ratioOf(i), i + 1, morph(ctx.spec), open)
        }
    }
}

class DocFind(val path: String, val digest: String, val query: String)

/** A file's name as the wearer knows it (attachments saved from messages carry a digest prefix on the PC). */
fun displayName(path: String): String = path.substringAfterLast('/').replace(re("^[0-9a-f]{24}-"), "")

/** A file's name as the wearer knows it: a copy saved from a message shows its original name, not the store's prefix. */
fun shownName(d: JsonObject): String {
    val name = d["name"].text
    return if (SavedCopies.isCopy(d["path"].text)) displayName(name) else name
}

/**
 * "问它" on a file: the file goes into the unsent new-conversation draft (kept like any other draft). That
 * draft's folder becomes the file's only while it holds nothing else, so a draft already in progress keeps its own.
 */
fun askAbout(nav: Nav, path: String, copyOf: String? = null) {
    val a = Drafts.forSession(null)
    // A copy saved from a message lives in a cache, which is no place to work in: its original's folder is
    // (the one this copy was opened for, else the registry's when unambiguous); otherwise the draft follows the wearer.
    val copy = copyOf != null || SavedCopies.isCopy(path)
    val home = (if (copy) copyOf ?: SavedCopies.originOf(path) else path)?.let { parentOf(it) }
    if (a.isEmpty() && !home.isNullOrEmpty()) { a.draft.directory = home; a.draft.directoryChosen = true }
    else a.followFolder(App.instance.ui.directory)
    a.draft.addFile(path, origin = copyOf)
    nav.go("compose", a)
}

/** Rebuilds running text from the words of a page and where they sit on it. */
private fun flowWords(words: List<JsonObject>): String {
    class W(val t: String, val x: Double, val y: Double, val h: Double, val r: Double)
    val ws = words.mapNotNull { w ->
        val b = w["box"].obj ?: return@mapNotNull null
        val t = w["text"].text
        if (t.isBlank()) null else W(t, b["x"].double, b["y"].double, b["height"].double, b["x"].double + b["width"].double)
    }
    if (ws.isEmpty()) return ""
    // Lines: words whose vertical centres are close. Paragraphs: a gap clearly larger than a line.
    val lines = ArrayList<MutableList<W>>()
    for (w in ws.sortedWith(compareBy({ it.y }, { it.x }))) {
        val last = lines.lastOrNull()
        if (last != null && kotlin.math.abs((last[0].y + last[0].h / 2) - (w.y + w.h / 2)) < maxOf(last[0].h, w.h) * 0.6) last.add(w) else lines.add(mutableListOf(w))
    }
    val sb = StringBuilder()
    var prevBottom = -1.0
    var prevH = 0.0
    for (line in lines) {
        line.sortBy { it.x }
        val top = line.minOf { it.y }
        val h = line.maxOf { it.h }
        if (prevBottom >= 0) sb.append(if (top - prevBottom > maxOf(h, prevH) * 0.9) "\n\n" else if (sb.lastOrNull()?.let { it.code > 0x2E80 } == true) "" else " ")
        line.forEachIndexed { i, w ->
            if (i > 0 && !(w.t.first().code > 0x2E80 && line[i - 1].t.last().code > 0x2E80)) sb.append(' ')
            sb.append(w.t)
        }
        prevBottom = top + h
        prevH = h
    }
    return sb.toString()
}

/** A document as running text, reflowed for the dial: for reading rather than looking. */
@Composable
fun DocTextScreen(args: DocFind) {
    QuoteSource(args.path.substringAfterLast('/'))
    val store = LocalApp.current.store
    val pages = args.query.toIntOrNull() ?: 1
    ListScreen { ctx ->
        item { Heading("Text", sub = "Set to the dial's width · ${many(pages, "page")}", modifier = morph(ctx.spec)) }
        items(pages, key = { "t$it" }) { i ->
            val text by produceState<String?>(null, args.path, i) {
                value = runCatching { flowWords(store.api.rpc(WB, "words", jsonOf("path" to args.path, "digest" to args.digest, "page" to i + 1)).arr.mapNotNull { it.obj }) }.getOrDefault("")
            }
            Column(reading(ctx).fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(14.dp).height(1.dp).background(T.c.line))
                    Text("  page ${i + 1}  ", style = T.t.tiny, color = T.c.faint)
                    Box(Modifier.weight(1f).height(1.dp).background(T.c.line))
                }
                Spacer(Modifier.height(3.dp))
                val t = text
                if (t == null) Dots(modifier = Modifier.padding(8.dp))
                else if (t.isBlank()) Text("(no text to take from this page)", style = T.t.small, color = T.c.faint)
                else androidx.compose.foundation.text.selection.SelectionContainer { Text(t, style = T.t.body, color = T.c.text) }
            }
        }
    }
}

@Composable
fun DocFindScreen(args: DocFind) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    Loaded("find${args.path}${args.query}", "Find", load = { store.api.rpc(WB, "find", jsonOf("path" to args.path, "digest" to args.digest, "query" to args.query)).arr.mapNotNull { it.obj } }) { hits, _ ->
        ListScreen { ctx ->
            item { Heading("\"${args.query}\"", sub = if (hits.isEmpty()) "Nothing found" else many(hits.size, "hit"), modifier = morph(ctx.spec)) }
            items(hits.size.coerceAtMost(80)) { i ->
                val h = hits[i]
                Item(h["text"].text.take(90), trailing = "page ${h["page"].long}", icon = Ic.Search, tint = T.c.muted, maxTitleLines = 3, modifier = morph(ctx.spec)) {
                    nav.go("image", pageUri(args.path, args.digest, h["page"].long.toInt(), 1400))
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- text

@Composable
private fun WbTextScreen(d: JsonObject) {
    val copyOf = LocalOpenCopyOf.current
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val path = d["path"].text
    val markdown = d["kind"].text == "markdown"
    // Keyed by the file's version as well: an edited file is read afresh, an unchanged one keeps its place.
    val version = sha256Hex(d.toString()).take(32)
    val kept = remember(path, version) { ScreenCache.get<Triple<String, Int, Int>>("text:$path:$version") }
    var text by remember(path, version) { mutableStateOf(kept?.first ?: "") }
    var total by remember(path, version) { mutableIntStateOf(kept?.second ?: 0) }
    var loadedLines by remember(path, version) { mutableIntStateOf(kept?.third ?: 0) }
    var loading by remember(path, version) { mutableStateOf(kept == null) }
    suspend fun more() {
        loading = true
        try {
            val r = store.api.rpc(WB, "text", jsonOf("path" to path, "first" to loadedLines + 1, "lines" to 400)).obj
            val part = r["text"].text
            text = if (text.isEmpty()) part else text + "\n" + part
            total = r["total"].long.toInt()
            loadedLines += part.count { it == '\n' } + 1
            ScreenCache.put("text:$path:$version", Triple(text, total, loadedLines))
        } catch (e: Exception) {
            store.toast(store.describe(e))
        } finally {
            loading = false
        }
    }
    LaunchedEffect(path, version) { if (kept == null) more() }
    val dir = parentOf(path)
    QuoteSource(d["name"].text)
    val lang = remember(path) { languageForPath(path) }
    val blocks = remember(text, markdown) { if (markdown) markdownBlocks(text) else emptyList() }
    val chunks = remember(text, markdown) { if (markdown) emptyList() else text.lines().chunked(12).map { it.joinToString("\n") } }
    LinksIn(dir) {
        ListScreen(edgeLabel = "Ask about it", edgeIcon = Ic.Chat, onEdge = { askAbout(nav, path, copyOf) }) { ctx ->
            item { Heading(shownName(d), sub = shortPath(dir) + " · " + humanBytes(d["bytes"].long), modifier = morph(ctx.spec)) }
            if (markdown) markdownItems("f", blocks, ctx)
            else items(chunks.size, key = { "c$it" }) { i -> CodeBlock(chunks[i], if (i == 0) lang else lang, reading(ctx), piece = if (chunks.size == 1) 0 else if (i == 0) 1 else if (i == chunks.lastIndex) 3 else 2) }
            if (loading) item { Dots(modifier = Modifier.padding(8.dp)) }
            else if (loadedLines < total) item { PillButton("More ($loadedLines / $total lines read)", primary = false, icon = Ic.Down) { store.scope.launch { more() } } }
        }
    }
}

// --------------------------------------------------------------------- table

@Composable
private fun WbTableScreen(d: JsonObject) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val path = d["path"].text
    var sheet by rememberSaveable(path) { mutableStateOf<String?>(null) }
    var first by rememberSaveable(path, sheet) { mutableIntStateOf(0) }
    Loaded("table$path$sheet$first", d["name"].text, load = { store.api.rpc(WB, "table", jsonOf("path" to path, "sheet" to sheet, "first" to first, "rows" to 40)).obj ?: JsonObject(emptyMap()) }) { t, _ ->
        val sheets = t["sheets"].arr.map { it.text }
        val columns = t["columns"].arr.map { it.text }
        val body = t["rows"].arr.map { r -> r.arr.map { it.text } }
        val total = t["total"].long.toInt()
        // Spreadsheets name columns A, B, C…: then the first row is the real header.
        val lettered = columns.isNotEmpty() && columns.all { it.length <= 2 && it.all { c -> c in 'A'..'Z' } }
        val rows = if (lettered && first == 0) body else listOf(columns) + body
        ListScreen { ctx ->
            item { Heading(shownName(d), sub = listOf(t["sheet"].text, "${many(total, "row")} · ${many(columns.size, "column")}").filter { it.isNotEmpty() }.joinToString(" · "), modifier = morph(ctx.spec)) }
            if (sheets.size > 1) item {
                Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)) {
                    for (s in sheets.take(4)) Tag(s, if (s == t["sheet"].text) T.c.accent else T.c.muted) { sheet = s }
                }
            }
            item { LinksIn(parentOf(path)) { TableBlock(rows) } }
            item { PillButton("Row by row", primary = false, icon = Ic.Stack) { nav.go("table", TableArgs(rows, parentOf(path))) } }
            if (first > 0) item { Item("Earlier rows", sub = "From row ${(first - 40).coerceAtLeast(0) + 1}", icon = Ic.Up, tint = T.c.muted, modifier = morph(ctx.spec)) { first = (first - 40).coerceAtLeast(0) } }
            if (first + body.size < total) item { Item("More rows", sub = "From row ${first + body.size + 1}", icon = Ic.Down, tint = T.c.muted, modifier = morph(ctx.spec)) { first += 40 } }
        }
    }
}

// --------------------------------------------------------------------- files

@Composable
fun WbFilesScreen(start: String) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var hidden by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val search = rememberTextInput(empty = true, live = true) { query = it }
    val at = start.ifEmpty { app.ui.directory.ifEmpty { "~" } }
    Loaded("wbfiles$at$hidden$query", "Files", load = {
        if (query.isNotEmpty()) JsonObject(mapOf("path" to kotlinx.serialization.json.JsonPrimitive(at), "entries" to kotlinx.serialization.json.JsonArray(store.api.rpc(WB, "search", jsonOf("path" to at, "query" to query, "limit" to 40)).arr)))
        else store.api.rpc(WB, "list", jsonOf("path" to at, "hidden" to hidden)).obj ?: JsonObject(emptyMap())
    }) { r, _ ->
        val here = r["path"].text.ifEmpty { at }
        val entries = r["entries"].arr.mapNotNull { it.obj }.sortedWith(compareBy({ it["kind"].text != "folder" }, { it["name"].text.lowercase() }))
        ListScreen { ctx ->
            item { Heading(if (query.isEmpty()) here.trimEnd('/').substringAfterLast('/').ifEmpty { "/" } else "\"$query\"", sub = shortPath(here), modifier = morph(ctx.spec)) }
            item {
                Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                    val parent = r["parent"].text
                    RoundAction(Ic.Up, size = 34.dp, label = "Up") { if (parent.isNotEmpty()) nav.go("wbFiles", parent) }
                    RoundAction(if (query.isEmpty()) Ic.Search else Ic.Close, size = 34.dp, label = if (query.isEmpty()) "Search" else "Clear") { if (query.isEmpty()) search("File name", null) else query = "" }
                    RoundAction(Ic.Eye, size = 34.dp, label = if (hidden) "Hidden shown" else "Hidden", container = if (hidden) T.c.accentDim else T.c.surfaceHi) { hidden = !hidden }
                }
            }
            items(entries.size, key = { entries[it]["path"].text }) { i ->
                val e = entries[i]
                val kind = e["kind"].text
                Item(
                    e["name"].text, icon = kindIcon(kind), tint = kindTint(kind), maxTitleLines = 1,
                    sub = if (query.isNotEmpty()) shortPath(e["path"].text.substringBeforeLast('/')) else if (kind == "folder") null else relativeTime(e["modifiedAt"].long),
                    trailingIcon = if (kind == "folder") Ic.Forward else null, modifier = morph(ctx.spec),
                ) { if (kind == "folder") nav.go("wbFiles", e["path"].text) else nav.go("open", OpenArgs(e["path"].text)) }
            }
            if (entries.isEmpty()) item { Text(if (query.isEmpty()) "Empty" else "Nothing found", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(10.dp)) }
        }
    }
}

// ----------------------------------------------------------------- workbench

internal fun decodeIcon(pic: JsonObject?): ImageBitmap? = runCatching {
    val bytes = Base64.decode(pic["data"].text, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

/** A small live picture of a window, for lists. */
@Composable
private fun CardThumb(cardId: String, modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val bmp by produceState<ImageBitmap?>(null, cardId) {
        value = runCatching {
            app.api.feed(jsonOf("op" to "card", "card" to cardId, "max" to listOf(240, 160), "quality" to 60)).second?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }.getOrNull()
    }
    Box(modifier.clip(RoundedCornerShape(8.dp)).background(T.c.surfaceHi), contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        else Icon(Ic.Computer, null, Modifier.size(16.dp), tint = T.c.faint)
    }
}

@Composable
fun WorkbenchScreen(sessionId: String?) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val dir = sessionId?.let { store.session(it)?.directory?.ifEmpty { null } } ?: app.ui.directory
    var cards by remember { mutableStateOf<List<JsonObject>?>(null) }
    var feedError by remember { mutableStateOf("") }
    val closing = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val refused = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    var hidden by remember { mutableStateOf(app.prefs.hiddenCards) }
    val url = rememberTextInput { text ->
        val t = text.trim()
        nav.go("web", if (t.startsWith("http")) t else if (t.contains('.') && !t.contains(' ')) "https://$t" else "https://www.google.com/search?q=" + enc(t))
    }
    // The PC's terminals belong to the side panel as much as its windows do, so they are in this one list.
    var ptys by remember { mutableStateOf<List<JsonObject>?>(null) }
    var idleMinutes by remember { mutableStateOf(0L) }
    val ptyClosing = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    val ptyRefused = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    // Terminals live per project directory: ask for every directory in use, not just the default one.
    val dirs = remember(store.sessions.size, dir) { (listOfNotNull(dir) + store.sessions.map { it.directory }).filter { it.isNotEmpty() }.distinct().take(10) }
    AskWhileSeen(8_000, dirs) {
        runCatching {
            val u = store.api.url("/watch/ptys")!!.newBuilder().apply { dirs.forEach { addQueryParameter("dir", it) } }.build()
            store.api.get(u.encodedPath + "?" + (u.encodedQuery ?: ""))
        }.onSuccess { r ->
            ptys = r["data"].arr.mapNotNull { it.obj }
            idleMinutes = r["idleMinutes"].long
        }.onFailure { if (ptys == null) ptys = emptyList() }
        true
    }
    fun newTerminal() = store.act("Open a terminal") {
        val r = store.api.post("/api/pty", jsonOf("title" to "Terminal", "cwd" to dir, "env" to mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor")))
        val pty = r["data"].obj ?: return@act
        nav.go("terminal", TermArgs(pty["id"].text, shortPath(pty["cwd"].text).ifEmpty { "Terminal" }, directory = r.path("location", "directory").text.ifEmpty { null }))
    }
    LaunchedEffect(Unit) {
        var stamp: Long? = null
        while (isActive) {
            try {
                val (r, _) = app.api.feed(if (stamp == null) jsonOf("op" to "cards") else jsonOf("op" to "cards", "since" to stamp, "wait" to 20))
                // The side panel's 「整个桌面」 card is always there on the PC; on the watch the desktop is 应用 → 桌面
                // (the whole screen, streamed), so it is not listed as one more window.
                // A long poll that ran out with nothing new answers {"changed": false} and no list at all: what is
                // shown stays (read as an empty list, every window dropped off this screen 20 s after it opened, and
                // the PC's windows were left as rows that open another one).
                val listed = r["cards"] as? kotlinx.serialization.json.JsonArray
                if (listed != null || cards == null) cards = (listed ?: kotlinx.serialization.json.JsonArray(emptyList()))
                    .mapNotNull { it.obj }.filter { !it["hidden"].bool && it["kind"].text != "desktop" }
                stamp = r["stamp"].long.takeIf { it > 0 } ?: stamp
                feedError = ""
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                feedError = store.describe(e)
                if (cards == null) cards = emptyList()
                delay(4000)
            }
        }
    }
    // A game still running on the PC (left with 离开): listed like a window, so it can be gone back to or quit.
    var pcGame by remember { mutableStateOf("") }
    var pcClosing by remember { mutableStateOf("") }      // a quit still at work on the PC (may wait out a launch)
    var pcSeenAt by remember { mutableStateOf(0L) }       // when the PC last answered (a failed poll answers nothing)
    // Three checks in a row without an answer: the PC's game state is not known here, and none is shown as if it were.
    var pcMissed by remember { mutableStateOf(0) }
    val pcSilent = pcMissed >= 3
    var pcQuitFailed by remember { mutableStateOf("") }   // a quit the PC could not confirm (the game's name)
    // The PC's one record of the game (scripts/game-state.py): its phase, the game, who, why, when (null: an older PC).
    var pcState by remember { mutableStateOf<kotlinx.serialization.json.JsonObject?>(null) }
    // Games being quit (kept for the app, not this screen: the confirmation screen comes and goes in between).
    AskWhileSeen(4_000) {
        runCatching { app.api.get("/watch/game").obj }.getOrNull()?.let { g ->
            // The record when it could tell what runs; when not (its scans failed), the live checks decide.
            val st = (g["state"] as? kotlinx.serialization.json.JsonObject)?.takeIf { it["phase"].text.isNotEmpty() && it["known"]?.toString() != "false" }
            // The record could not tell what runs (its scans failed): no answer about the game, never an empty one.
            if (st == null) { pcMissed++; return@let }
            pcState = st
            if (st != null) {
                // Shown as the PC's record says, nothing pieced together here.
                val phase = st["phase"].text; val name = st["app"].text
                pcGame = if (phase in listOf("launching", "preparing", "running", "quit_failed")) name else ""
                pcClosing = if (phase == "quitting") name else ""
                pcQuitFailed = if (phase == "quit_failed") name else ""
            } else {
                // Up, being launched from the watch, or being prepared by its launcher (started on the PC too).
                pcGame = g["gameApp"].text.ifEmpty { g["launching"].text }.ifEmpty { g["preparing"].text }
                pcClosing = g["cancelling"].text
                pcQuitFailed = g["quitFailed"].text
            }
            pcSeenAt = android.os.SystemClock.uptimeMillis()
            pcMissed = 0
        } ?: run { pcMissed++ }
        true
    }
    // A game being quit: hidden at first, then shown as closing while the PC's quit is at work (a launch still starting
    // is waited out); once that is done and the game is still there, its row comes back and says so.
    // Waited out only while the screen is looked at, like the asking itself: in the dark nothing is asked, and "no answer"
    // would be said about a PC that was never spoken to.
    val seenBy = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(GameQuits.asked.toMap()) {
        val (name, at) = GameQuits.asked.entries.minByOrNull { it.value }?.toPair() ?: return@LaunchedEffect
        seenBy.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            delay((15_000 - (android.os.SystemClock.uptimeMillis() - at)).coerceAtLeast(0))
            // Judged only on an answer from the PC given after its quit was seen to have ended (no answer: still waiting).
            // No answer at all for 90 s: not known; the row comes back and the wearer is told so (never hidden for good).
            var unknown = false
            while (true) {
                val asked = android.os.SystemClock.uptimeMillis()
                while (pcSeenAt <= asked && android.os.SystemClock.uptimeMillis() - asked < 90_000) delay(1000)
                if (pcSeenAt <= asked) { unknown = true; break }
                if (pcClosing != name) break
            }
            GameQuits.asked.remove(name)
            when {
                unknown -> store.toast("No answer from the PC: no telling whether $name closed")
                pcQuitFailed == name -> store.toast("$name was not confirmed closed: have a look on the PC")
                pcGame == name -> store.toast("$name is still running: it did not close; you can try again")
            }
        }
    }
    // Everything open on the PC's own desktop, newest used first (scripts/desktop-windows.py): listed as it is, not only
    // what was opened from here (2026-12-04, the user: 「直接显示当前电脑上所有打开的窗口和应用」). Asked again every few seconds
    // while this screen is in front; an older PC that does not know the question answers nothing and nothing changes.
    var pcWindows by remember { mutableStateOf<List<JsonObject>?>(null) }
    AskWhileSeen(4_000) {
        // Debug builds: a listing handed in by the demo stands in for the PC's (Demo.kt, "wb:").
        DemoDesktop.windows?.takeIf { io.ocwatch.app.BuildConfig.DEBUG }?.let { pcWindows = it; return@AskWhileSeen true }
        runCatching { app.api.get("/watch/desktop/windows") }.onSuccess { r ->
            pcWindows = if (r["known"].bool) r["windows"].arr.mapNotNull { it.obj } else emptyList()
        }.onFailure { if (pcWindows == null) pcWindows = emptyList() }
        true
    }
    // The programs' own icons (the list 应用 shows), by desktop id.
    val appIcons by produceState<Map<String, ImageBitmap?>>(emptyMap()) {
        value = runCatching { desktopApps(app).associate { (a, icon, _) -> a["id"].text to icon } }.getOrDefault(emptyMap())
    }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val openPtys = ptys?.filter { it["id"].text !in ptyClosing }
        ?.sortedWith(compareBy({ it["status"].text != "running" }, { !it["busy"].bool }, { it["idleSeconds"].long }))
    // What is open on the PC arrives a moment after the screen does, and a list that grows under the first row
    // carries it off the top of the dial. Once both lists are in, the screen starts where it should: at the top, unless
    // the wearer has moved it by then.
    val listState = rememberListPlace()
    var placed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) { androidx.compose.runtime.snapshotFlow { listState.isScrollInProgress }.first { it }; placed = true }
    LaunchedEffect(cards != null, ptys != null) {
        if (!placed && cards != null && ptys != null) {
            placed = true
            runCatching { listState.scrollToItem(0) }
        }
    }
    ListScreen(state = listState) { ctx ->
        item(key = "head") {
            val counts = listOfNotNull(
                ((cards?.count { it["id"].text !in closing && it["id"].text !in hidden } ?: 0) +
                    (pcWindows?.count { it["card"].text.isEmpty() } ?: 0)).takeIf { it > 0 }?.let { many(it, "window") },
                (openPtys?.size ?: 0).takeIf { it > 0 }?.let { many(it, "terminal") },
            ).joinToString(" · ")
            Heading("Workbench", sub = counts.ifEmpty { shortPath(dir).ifEmpty { "~" } }, modifier = morph(ctx.spec))
        }
        item(key = "acts") {
            // Everything that opens something new is here, at the top; everything already open is the list below.
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundAction(Ic.Folder, size = 40.dp, label = "Files", container = T.c.blue.copy(alpha = 0.22f), tint = T.c.blue) { nav.go("wbFiles", dir) }
                RoundAction(Ic.Apps, size = 40.dp, label = "Apps", container = T.c.purple.copy(alpha = 0.22f), tint = T.c.purple) { nav.go("apps", sessionId ?: "") }
                RoundAction(Ic.Globe, size = 40.dp, label = "Web", container = T.c.green.copy(alpha = 0.22f), tint = T.c.green) { url("Address or search", null) }
                RoundAction(Ic.Terminal, size = 40.dp, label = "Terminal", container = T.c.cyan.copy(alpha = 0.22f), tint = T.c.cyan) { newTerminal() }
            }
        }
        val all = cards?.filter { it["id"].text !in closing }
        val list = all?.filter { it["id"].text !in hidden }
        val hiddenHere = (all?.size ?: 0) - (list?.size ?: 0)
        // Nothing open at all: a faint mark in its place (rows close by swiping left, as everywhere on the watch).
        if (list != null && list.isEmpty() && pcWindows.isNullOrEmpty() && openPtys?.isEmpty() != false && pcGame.isEmpty()) {
            item(key = "none") { Icon(Ic.Windows, "Nothing is open on the PC", morph(ctx.spec).padding(10.dp).size(24.dp), tint = T.c.faint) }
        }
        if (list == null) item(key = "wait") { Dots(modifier = morph(ctx.spec).padding(8.dp)) }
        if (feedError.isNotEmpty()) item(key = "feed-error") { Text(feedError, style = T.t.tiny, color = T.c.yellow, textAlign = TextAlign.Center, modifier = morph(ctx.spec).padding(horizontal = 12.dp)) }
        if (pcSilent) item(key = "pc-silent") {
            Row(morph(ctx.spec).fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Warn, null, Modifier.size(14.dp), tint = T.c.yellow)
                Spacer(Modifier.width(6.dp))
                Text("No answer from the PC · the game's state is unknown", style = T.t.tiny, color = T.c.muted, maxLines = 2)
            }
        } else if (pcClosing.isNotEmpty() && (pcClosing == pcGame || pcGame.isEmpty())) item(key = "pc-closing") {
            Row(morph(ctx.spec).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Dots(T.c.red, Modifier.size(22.dp, 6.dp))
                Spacer(Modifier.width(9.dp))
                Text("Closing $pcClosing", style = T.t.small, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (pcGame.isNotEmpty() && pcGame !in GameQuits.asked) item(key = "pc-game") {
            val g = GameHub.games.firstOrNull { it.appName == pcGame }
            val poster = g?.let { GameHub.posters[it.appId] }
            var unsure by remember { mutableStateOf(0) }
            SwipeRow(label = "Quit", icon = Ic.Power, modifier = morph(ctx.spec), resetKey = unsure.takeIf { it > 0 }, onAction = {
                // The game and its run as the row showed them when swiped (whatever polls change while the confirmation
                // is open): the PC refuses the stop if that very run is over.
                val name = pcGame
                val rec = pcState?.takeIf { it["app"].text == name }
                val gen = rec?.get("gen")?.long; val epoch = rec?.get("epoch")?.text
                if (gen == null || epoch.isNullOrEmpty()) { unsure++; store.toast("The game's state on the PC is unknown; try again shortly"); return@SwipeRow }
                nav.go("quitConfirm", QuitAsk(name, game = true) {
                    GameQuits.asked[name] = android.os.SystemClock.uptimeMillis()
                    store.act("Quit the game") {
                        try {
                            app.api.post("/watch/game/stop", jsonOf("app" to name, "gen" to gen, "epoch" to epoch))
                            store.toast("Closing $name")
                        } catch (e: io.ocwatch.app.net.ApiException) {
                            GameQuits.asked.remove(name)
                            // That run is over (the game was started again since): this quit is not for the new one.
                            if (e.code == "stale") store.toast("$name was opened again since: this close does not count")
                            else if (e.code == "busy") store.toast("The PC is busy: close $name again shortly") else throw e
                        } catch (e: Exception) {
                            GameQuits.asked.remove(name)
                            throw e
                        }
                    }
                })
            }) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface)
                    .clickable {
                        if (g != null) store.act {
                            // The record's step number read now, right before: the loading screen judges what comes after.
                            val base = GameHub.stateNow(store) ?: run { store.toast("No answer from the PC; try again shortly"); return@act }
                            val q = GameQuality.saved(app)
                            io.ocwatch.app.game.GameActivity.start(app, app.ui.targetHost, app.ui.mode == "direct", GameHub.httpsPort, g, q.width, q.height, q.kbps, fps = q.fps, base = base)?.let { store.toast(it) }
                        } else nav.go("apps", sessionId ?: "")
                    }
                    .padding(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (poster != null) androidx.compose.foundation.Image(poster.asImageBitmap(), null, Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                    else IconDisc(Ic.Gamepad, T.c.accent, size = 46.dp)
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pcGame, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val phase = pcState?.get("phase")?.text ?: "running"
                        val failed = phase == "quit_failed"
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (phase == "launching" || phase == "preparing") Dots(modifier = Modifier.size(16.dp, 5.dp))
                            else Box(Modifier.size(5.dp).clip(CircleShape).background(if (failed) T.c.red else T.c.accent))
                            Spacer(Modifier.width(4.dp))
                            Text(when (phase) {
                                "launching" -> "Starting"
                                "preparing" -> "The launcher is getting it ready"
                                "quit_failed" -> "Did not close · swipe to try again"
                                else -> if (pcState?.get("by")?.text == "pc") "Opened on the PC" else "Runs on the PC"
                            }, style = T.t.tiny, color = if (failed) T.c.red else T.c.muted, maxLines = 1)
                        }
                    }
                }
            }
        }
        // Nothing of a game on the PC now: nothing is said about it (the user, 2026-11-30: a closed game is closed; a
        // line saying so stayed for minutes, also after the screen was built anew, and only got in the way).
        // One list of what is open: windows of the side panel first (pages, the agent's), then every window on the PC's
        // desktop, the one used last first, a window the panel shows already as that card. Three at a glance; the rest
        // fold into one row, as tool calls do in a conversation.
        val cardIds = list?.map { it["id"].text }?.toSet() ?: emptySet()
        val shownOnDesktop = pcWindows?.mapNotNull { it["card"].text.ifEmpty { null } }?.toSet() ?: emptySet()
        val entries: List<Pair<String, JsonObject>> = buildList {
            list?.filter { it["id"].text !in shownOnDesktop }?.forEach { add("card" to it) }
            pcWindows?.forEach { w ->
                val card = list?.firstOrNull { it["id"].text == w["card"].text }
                when {
                    card != null -> add("card" to card)
                    // A window shown by a card hidden from the watch, or one being closed: not listed again.
                    w["card"].text.isNotEmpty() && (w["card"].text in hidden || w["card"].text in closing) -> {}
                    else -> add("win" to w)
                }
            }
        }
        val folded = entries.size > WB_AT_A_GLANCE && !showAll
        val visible = if (folded) entries.take(WB_AT_A_GLANCE) else entries
        items(visible.size, key = { visible[it].let { (k, j) -> if (k == "card") j["id"].text else "w" + j["window"].text } }) { i ->
            val (kind, c) = visible[i]
            Box(Modifier.animateItem(fadeInSpec = androidx.compose.animation.core.tween(240), placementSpec = null, fadeOutSpec = null)) {
            if (kind == "win") {
                val sameApp = pcWindows?.count { it["app"].text == c["app"].text && c["app"].text.isNotEmpty() } ?: 0
                DesktopWindowRow(c, appIcons[c["app"].text], morph(ctx.spec)) {
                    val appId = c["app"].text
                    // OpenCode's own screen is never mirrored (it would show the panel inside itself): the conversation
                    // it shows opens here, on the watch, as the watch's own.
                    c["opencode"].obj?.let { oc -> openOpencodeWindow(app, nav, oc); return@DesktopWindowRow }
                    if (!c["openable"].bool || appId.isEmpty()) { store.toast(if (appId.isEmpty()) "This window opens only on the PC" else "This one runs OpenCode itself: open it on the PC"); return@DesktopWindowRow }
                    openDesktopWindow(app, nav, c, sessionId ?: "", others = sameApp > 1)
                }
            } else {
            val id = c["id"].text
            val web = c["kind"].text == "web"
            val ctx2 = LocalContext.current
            // Every window can be closed from here, the agent's too (as in the side panel): closing ends its program.
            val mine = c["owner"].text == "user" || c["source"].text == "panel"
            val row: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface).clickable { Haptics.tick(ctx2); nav.go("card", id) }.padding(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CardThumb(id, Modifier.size(66.dp, 46.dp).border(1.dp, T.c.line, RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(9.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c["title"].text.ifEmpty { c.path("program", "name").text.ifEmpty { "Window" } }, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(5.dp).clip(CircleShape).background(if (web) T.c.green else T.c.purple))
                            Spacer(Modifier.width(4.dp))
                            // Every row says what it is: a page, a program, a terminal — as the side panel does.
                            // The program's name only where the window's own title does not already say it.
                            val program = c.path("program", "name").text
                            val title = c["title"].text
                            Text(
                                (if (web) "Web · " + c["url"].text.removePrefix("https://").removePrefix("http://").substringBefore('/').ifEmpty { "Browser" }
                                else if (program.isEmpty() || title.contains(program, true)) "Program"
                                else "Program · $program") + if (mine) "" else " · the agent's",
                                style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            SwipeRow(
                label = if (mine) "Quit" else "Close", icon = Ic.Power, modifier = morph(ctx.spec), resetKey = refused[id],
                onAction = {
                    // Swiped and tapped: asked once more on a screen of its own, then the program is quit on the PC
                    // completely (not only this window): memory and processor given back.
                    refused[id] = (refused[id] ?: 0) + 1           // slid shut again behind the question
                    nav.go("quitConfirm", QuitAsk(cardName(c), game = false, agent = !mine) {
                        closing.add(id)
                        store.act("Quit the program") {
                            try {
                                val r = app.api.post("/watch/program/quit", jsonOf("card" to id))
                                store.toast(when {
                                    r["program"].bool -> "${cardName(c)} ended"
                                    r["agent"].bool && r["running"].bool -> "The window closed; ${cardName(c)} is still running"
                                    r["agent"].bool -> "${cardName(c)} closed"
                                    else -> "The window closed; ${cardName(c)}'s program was not found on the PC"
                                })
                            } catch (e: Exception) {
                                closing.remove(id)
                                throw e
                            }
                        }
                    })
                },
            ) { row() }
            }
            }
        }
        if (entries.size > WB_AT_A_GLANCE) item(key = "fold") {
            val rest = entries.drop(WB_AT_A_GLANCE)
            FoldRow(
                open = showAll, count = rest.size,
                icons = rest.take(4).map { (k, j) -> if (k == "win" && j["opencode"] == null) appIcons[j["app"].text] else null },
                names = rest.take(3).map { (k, j) -> if (k == "win") j["opencode"].obj?.get("session")?.text?.ifEmpty { null } ?: j["appName"].text.ifEmpty { j["title"].text } else cardName(j) },
                modifier = morph(ctx.spec),
            ) { showAll = !showAll }
        }
        // The PC's terminals, in the same list and with the same swipe: every one its OpenCode knows, whoever
        // opened it. Ones the watch used close by themselves once they have been idle long enough.
        items(openPtys?.size ?: 0, key = { "pty" + openPtys!![it]["id"].text }) { i ->
            val p = openPtys!![i]
            val id = p["id"].text
            SwipeRow(
                label = "Close", icon = Ic.Close, modifier = morph(ctx.spec), resetKey = ptyRefused[id],
                onAction = {
                    ptyClosing.add(id)
                    store.act("Close the terminal") {
                        try {
                            // The terminal's own project location, as listed: terminals live per directory.
                            store.api.delete("/watch/ptys/$id", listOfNotNull(p["directory"].text.ifEmpty { null } ?: dirs.firstOrNull()).associateBy { "dir" })
                        } catch (e: Exception) {
                            ptyClosing.remove(id)
                            ptyRefused[id] = (ptyRefused[id] ?: 0) + 1
                            throw e
                        }
                    }
                },
            ) { TerminalRow(p) { nav.go("terminal", TermArgs(id, shortPath(p["cwd"].text).ifEmpty { "Terminal" }, directory = p["directory"].text.ifEmpty { null })) } }
        }
        if (hiddenHere > 0) item(key = "hidden") {
            Item(many(hiddenHere, "hidden window"), icon = Ic.Eye, tint = T.c.muted, modifier = morph(ctx.spec)) {
                app.prefs.hiddenCards = emptySet(); hidden = emptySet()
            }
        }
        if (!openPtys.isNullOrEmpty() && idleMinutes > 0) item(key = "pty-note") {
            Text(
                "A terminal opened from the watch closes itself after $idleMinutes idle minutes", style = T.t.tiny, color = T.c.faint,
                textAlign = TextAlign.Center, modifier = morph(ctx.spec).padding(horizontal = 18.dp, vertical = 2.dp),
            )
        }
    }
}

/** Rows shown before the rest of what is open folds away. */
private const val WB_AT_A_GLANCE = 3

/**
 * A window open on the PC's desktop that is not on the watch yet: the program's icon, the window's title, which program
 * it is and whether it is the one in front. A tap opens that very window in the side panel (never a second copy).
 */
@Composable
private fun DesktopWindowRow(w: JsonObject, icon: ImageBitmap?, modifier: Modifier, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress()
    val opencode = w["opencode"].obj
    val openable = w["openable"].bool || opencode != null
    val name = if (opencode != null) "OpenCode" else w["appName"].text.ifEmpty { w["wmClass"].text }
    Row(
        modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(20.dp)).background(T.c.surface)
            .pressClick(press) { Haptics.tick(ctx); onClick() }.padding(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(66.dp, 46.dp).clip(RoundedCornerShape(8.dp)).background(T.c.surfaceHi), contentAlignment = Alignment.Center) {
            if (opencode != null) Icon(Ic.Chat, null, Modifier.size(24.dp), tint = T.c.accent)
            else if (icon != null) androidx.compose.foundation.Image(icon, null, Modifier.size(30.dp))
            else Text(name.take(1).uppercase().ifEmpty { "·" }, style = T.t.title, color = T.c.accent)
        }
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            val title = opencode?.get("session")?.text?.ifEmpty { null } ?: w["title"].text.ifEmpty { name }
            Text(title, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = if (openable) T.c.text else T.c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Computer, null, Modifier.size(10.dp), tint = if (w["active"].bool) T.c.green else T.c.faint)
                Spacer(Modifier.width(4.dp))
                Text(
                    listOfNotNull(name.ifEmpty { null }, if (w["active"].bool) "in front" else null, if (!openable) "PC only" else null).joinToString(" · ").ifEmpty { "On the PC" },
                    style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** What folded away, in one row: how many, their icons and first names; a tap unfolds it (and folds it again). */
@Composable
private fun FoldRow(open: Boolean, count: Int, icons: List<ImageBitmap?>, names: List<String>, modifier: Modifier, onToggle: () -> Unit) {
    val ctx = LocalContext.current
    val press = rememberPress()
    val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f, androidx.compose.animation.core.tween(220), label = "fold")
    Row(
        modifier.fillMaxWidth().pressScale(press).clip(RoundedCornerShape(20.dp)).background(T.c.surface)
            .pressClick(press) { Haptics.tick(ctx); onToggle() }.padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!open) {
            // The folded programs' icons, overlapping a little, like a stack.
            Box(Modifier.width((16 + 10 * (icons.size - 1).coerceAtLeast(0)).dp).height(16.dp)) {
                icons.forEachIndexed { i, ic ->
                    Box(Modifier.padding(start = (10 * i).dp).size(16.dp).clip(CircleShape).background(T.c.surfaceHi).border(1.dp, T.c.surface, CircleShape), contentAlignment = Alignment.Center) {
                        if (ic != null) androidx.compose.foundation.Image(ic, null, Modifier.size(12.dp)) else Box(Modifier.size(5.dp).clip(CircleShape).background(T.c.faint))
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(if (open) "Fold" else "$count more", style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1)
            if (!open && names.isNotEmpty()) Text(names.joinToString(" · "), style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Ic.Down, null, Modifier.size(14.dp).graphicsLayer { rotationZ = turn }, tint = T.c.faint)
    }
}

/** A terminal of the PC in the side panel's list: what runs in it, where it is, how long it has been quiet. */
@Composable
private fun TerminalRow(p: JsonObject, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val running = p["status"].text == "running"
    val busy = p["busy"].bool
    val tint = if (!running) T.c.faint else if (busy) T.c.green else T.c.cyan
    // A program started through the shell ("bash -lc 'exec htop'") is named by the program, not by "bash".
    val argv = p["args"].arr.map { it.text }
    val program = argv.indexOfFirst { it == "-lc" || it == "-c" }.takeIf { it >= 0 }?.let { argv.getOrNull(it + 1) }
        ?.removePrefix("exec ")?.replace("'", "")?.trim()?.takeIf { it.isNotEmpty() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp).clip(RoundedCornerShape(20.dp)).background(T.c.surface)
            .clickable { Haptics.tick(ctx); onClick() }.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconDisc(Ic.Terminal, tint, size = 38.dp)
        Spacer(Modifier.width(9.dp))
        Column(Modifier.weight(1f)) {
            Text(program ?: shortPath(p["cwd"].text).ifEmpty { "~" }, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
                Spacer(Modifier.width(4.dp))
                Text(
                    "Terminal · " + when {
                        !running -> "Ended"
                        busy -> "Something is running"
                        p["fromWatch"].bool -> idleText(p["idleSeconds"].long)
                        else -> "Idle"
                    } + if (program != null) " · " + shortPath(p["cwd"].text) else "",
                    style = T.t.tiny, color = if (busy) T.c.green else T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Game quits asked from 工作台 (name -> when): the app's, so a 工作台 made anew still follows them. */
object GameQuits { val asked = androidx.compose.runtime.mutableStateMapOf<String, Long>() }

class QuitAsk(val name: String, val game: Boolean, val agent: Boolean = false, val onYes: () -> Unit)

/**
 * The second, deliberate step before a program is quit on the PC: what it means, said plainly, and two round answers
 * set far apart (✕ to keep it, a red ✓ to quit it), as the watch's own confirmations are.
 */
@Composable
fun QuitConfirmScreen(a: QuitAsk) {
    val nav = LocalNav.current
    val ctx = LocalContext.current
    Box(Modifier.fillMaxSize().background(T.c.bg), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 26.dp)) {
            IconDisc(Ic.Power, T.c.red, size = 34.dp)
            Spacer(Modifier.height(8.dp))
            Text((if (a.agent) "Close " else "Quit ") + "${a.name}?", style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Text(when {
                a.game -> "The game closes on the PC and gives back the card and the memory; anything unsaved is lost"
                a.agent -> "A window the agent opened, closed as it would be in the side panel"
                else -> "The whole program closes on the PC and gives back its memory; anything unsaved is lost"
            },
                style = T.t.tiny, color = T.c.muted, textAlign = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(34.dp)) {
                RoundAction(Ic.Close, size = 46.dp, description = "Cancel", container = T.c.surfaceHi, tint = T.c.text) { Haptics.tick(ctx); nav.back() }
                RoundAction(Ic.Check, size = 46.dp, description = if (a.agent) "Close" else "Quit", container = T.c.red, tint = Color.White) { Haptics.done(ctx); nav.back(); a.onYes() }
            }
        }
    }
}

private fun cardName(c: JsonObject) = c["title"].text.ifEmpty { c.path("program", "name").text.ifEmpty { "Window" } }

/**
 * Asks the PC to close a window the way its own close button would. True when it is gone; false when the
 * program asked something first (unsaved work, "退出登录就无法再发送消息") and is still open.
 */
suspend fun closeCard(app: io.ocwatch.app.App, id: String, force: Boolean = false): Boolean {
    val r = app.api.feed(jsonOf("op" to "close", "card" to id, "force" to if (force) true else null)).first
    return r["closed"].bool || !r["asks"].bool
}

class CardClose(val id: String, val name: String, val fromCard: Boolean, val onHidden: () -> Unit = {})

/**
 * The program would not just close: it put up a question of its own (a chat app warns that quitting logs
 * out). Three clear ways on: answer it on the window, keep it running but off the watch, or end it.
 */
@Composable
fun CardCloseScreen(a: CardClose) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var confirmForce by remember { mutableStateOf(false) }
    fun leave() {
        nav.back()
        if (a.fromCard) nav.back()
    }
    ListScreen { ctx ->
        item {
            Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                IconDisc(Ic.Warn, T.c.yellow, size = 30.dp)
                Spacer(Modifier.height(4.dp))
                Text("${a.name} is asking", style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp))
                
            }
        }
        item {
            Item("Take it off the watch only", sub = "The program keeps running", icon = Ic.Eye, tint = T.c.accent, modifier = morph(ctx.spec)) {
                store.act("Remove") {
                    // Dismiss the question it just asked, so the program is left as it was.
                    runCatching { app.api.feed(jsonOf("op" to "key", "card" to a.id, "key" to "Escape")) }
                    app.prefs.hiddenCards = app.prefs.hiddenCards + a.id
                    a.onHidden()
                    store.toast("Taken off the watch")
                    leave()
                }
            }
        }
        item {
            Item("See what it asked", sub = null, icon = Ic.Image, modifier = morph(ctx.spec)) {
                nav.back()
                if (!a.fromCard) nav.go("card", a.id)
            }
        }
        item {
            Item(
                if (confirmForce) "Tap again: end ${a.name}" else "End the program", sub = "It signs out",
                icon = Ic.Power, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec),
            ) {
                if (!confirmForce) confirmForce = true
                else store.act("End the program") {
                    closeCard(app, a.id, force = true)
                    store.toast("${a.name} ended")
                    leave()
                }
            }
        }
    }
}

/**
 * Opens a desktop program as a window of the wearer's own: the one already open (any window of it, a mirror or not)
 * when there is one, never a second copy of a program that keeps one; at a desktop's size, so a program laid out for
 * a desktop is whole (QQ音乐 was cut off at 760x760), shown fitted to the dial and zoomed from there.
 */
internal fun openDesktopApp(app: io.ocwatch.app.App, nav: Nav, a: JsonObject, sessionId: String) {
    val store = app.store
    val id = a["id"].text
    // A second tap while the first is still opening is the same open (never two windows of one app).
    if (!openingApps.add(id)) return
    store.act("Open an app") {
        val open = app.api.feed(jsonOf("op" to "cards")).first["cards"].arr.mapNotNull { it.obj }
            .firstOrNull { it["owner"].text == "user" && it.path("program", "id").text == id }
        if (open != null) { nav.go("card", open["id"].text); return@act }
        store.toast("Opening ${a["name"].text}…")
        val body = jsonOf("op" to "open_app", "desktop_id" to id, "width" to APP_WIDTH, "height" to APP_HEIGHT,
            "session" to sessionId.ifEmpty { null }, "opener" to "user")
        app.api.feed(body).first["card"].obj?.get("id").text.takeIf { it.isNotEmpty() }?.let { nav.go("card", it) }
    }.invokeOnCompletion { openingApps.remove(id) }
}

/**
 * Opens one window of the PC's desktop in the side panel, in one request to the PC (desktop.ts): that window is made the
 * active one and the panel takes it; a window closed since the list was read is said to be gone, never replaced by a
 * new copy of its program. Should the panel show another window of the program (focus moved on the PC meanwhile), the
 * wearer is told which one opened.
 */
internal fun openDesktopWindow(app: io.ocwatch.app.App, nav: Nav, w: JsonObject, sessionId: String, others: Boolean) {
    val store = app.store
    val key = "w" + w["window"].text
    if (!openingApps.add(key)) return
    store.act("Open the window") {
        store.toast("Opening ${w["appName"].text.ifEmpty { w["title"].text }}…")
        val r = app.api.post("/watch/desktop/open", jsonOf(
            "window" to w["window"].text, "app" to w["app"].text, "width" to APP_WIDTH, "height" to APP_HEIGHT,
            "session" to sessionId.ifEmpty { null },
        ))
        val id = r.path("card", "id").text
        if (id.isEmpty()) { store.toast("The side panel did not open it"); return@act }
        if (others && !r["exact"].bool) store.toast("Another window of ${w["appName"].text.ifEmpty { "it" }} came forward and opened")
        nav.go("card", id)
    }.invokeOnCompletion { openingApps.remove(key) }
}

/**
 * A terminal on the PC that runs OpenCode: the side panel never mirrors it, so the conversation it shows (its title,
 * "OC | <title>", cut at 38 characters with "…") opens on the watch: the one of that title in its folder, else of that
 * title anywhere, newest first. On its home screen (no title) the watch's own list of conversations is shown.
 */
internal fun openOpencodeWindow(app: io.ocwatch.app.App, nav: Nav, oc: JsonObject) {
    val store = app.store
    val shown = oc["session"].text.trim()
    val dir = oc["dir"].text
    if (shown.isEmpty()) { nav.home(); return }
    store.act("Open the conversation") {
        val cut = shown.endsWith("…")
        val wanted = shown.removeSuffix("…").trim()
        fun fits(t: String) = if (cut) t.startsWith(wanted) else t == wanted
        // Any conversation, a helper's too (the terminal may show a subagent's).
        val r = app.api.get("/api/session", mapOf("limit" to "20", "order" to "desc", "search" to wanted))
        val found = r["data"].arr.mapNotNull { it.obj }.filter { fits(it["title"].text.trim()) }
            .sortedWith(compareBy<JsonObject>({ it.path("location", "directory").text != dir }, { -maxOf(it.path("time", "updated").long, it.path("time", "created").long) }))
            .firstOrNull()
        if (found == null) { store.toast("“$wanted” was not found on the PC"); return@act }
        nav.go("session", found["id"].text)
    }
}

// ------------------------------------------------------------- live windows

/** A web page the watch opens: desktop-sized window, page at 80 % (see WebScreen). */
/** Apps being opened right now (by desktop id), for as long as the app runs: leaving the list does not forget them. */
private val openingApps: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet<String>())

private const val APP_WIDTH = 1600
private const val APP_HEIGHT = 1000
private const val WEB_WIDTH = 1280
private const val WEB_HEIGHT = 1000
private const val WEB_PAGE_ZOOM = 80

/** The window a WebScreen opened, and whether the wearer has already gone back past that screen. */
private class OpenedPage {
    /** The window, once it is ready to show (observed by the screen). */
    var id by mutableStateOf<String?>(null)
    /** Why it could not be opened (observed); empty while fine. */
    var error by mutableStateOf("")
    /** The window's id as soon as the PC answered, before it is ready to show. */
    @Volatile var pending: String? = null
    @Volatile var left = false
    @Volatile var opening = false
}

/** Opens a web page as a live browser window on the PC and shows it. */
@Composable
fun WebScreen(url: String, navKey: String? = null) {
    val app = LocalApp.current
    val nav = LocalNav.current
    // The page belongs to this screen's place in the navigation: kept while that place exists (another screen opened
    // on top, such as marking or reading mode, comes back to the same window).
    // Its window on the PC outlives the app itself, which may be ended while away (App.leave): shown again, not opened twice.
    var window by rememberSaveable(url) { mutableStateOf("") }
    val page = remember(url, navKey) {
        fun opened() = OpenedPage().also { if (window.isNotEmpty()) it.id = window }
        if (navKey == null) opened()
        // Leaving keeps the page (it stays in 工作台, where swiping it closes it): leaving never ends what was opened
        // (2026-11-29, the user).
        else nav.hold(navKey, ::opened) { p -> p.left = true }
    }
    LaunchedEffect(page.id) { window = page.id ?: "" }
    // Observed, so a screen that came back while the window was still opening shows it (or why it failed) at once.
    val cardId = page.id ?: ""
    val error = page.error
    LaunchedEffect(url) {
        if (page.id != null || page.opening) return@LaunchedEffect // already open (back from a screen on top)
        page.opening = true
        page.error = "" // a retry shows the spinner, then whichever result arrives
        try {
            // Opened at desktop size with the page at 80 %: the whole site fits its window (a narrow window made
            // wide sites cut themselves off and scroll sideways). The watch shows the window whole and the wearer
            // zooms into the part to read or work on. The answer is awaited even if the wearer leaves meanwhile, so
            // a window opened on the PC is always known, and closed.
            val id = withContext(NonCancellable) { Held.during {
                val opened = app.api.feed(jsonOf("op" to "open_web", "url" to url, "width" to WEB_WIDTH, "height" to WEB_HEIGHT)).first.path("card", "id").text
                // The page is set to 80 % before it is shown (no flash at 100 %); its id is kept the moment it is
                // known (in [pending]) so leaving meanwhile still closes it.
                page.pending = opened.ifEmpty { null }
                if (opened.isNotEmpty() && !page.left) runCatching { app.api.feed(jsonOf("op" to "zoom", "card" to opened, "to" to WEB_PAGE_ZOOM)) }
                page.id = opened.ifEmpty { null }
                opened
            } }
            if (id.isNotEmpty() && page.left) return@LaunchedEffect       // opened after leaving: kept, in 工作台
            if (id.isEmpty()) { page.opening = false; page.error = "No window opened" }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            page.opening = false // not opened: coming back tries again
            page.error = app.store.describe(e)
        }
    }
    when {
        cardId.isNotEmpty() -> CardScreen(cardId, closeOnLeave = true)
        // No window service: the reading view still works.
        error.isNotEmpty() -> WebReaderScreen(url)
        else -> Centered(Ic.Globe, url.removePrefix("https://").removePrefix("http://").substringBefore('/'), "Opening the page on the PC", busy = true)
    }
}

@Composable
fun WebReaderScreen(url: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    QuoteSource(url.removePrefix("https://").removePrefix("http://").substringBefore('/'))
    Loaded("reader$url", "Read", load = { app.api.get("/watch/web/read", mapOf("url" to url)).obj ?: JsonObject(emptyMap()) }) { r, _ ->
        val blocks = remember(r) { markdownBlocks(r["markdown"].text.ifEmpty { "(this page has no text to read)" }) }
        androidx.compose.runtime.CompositionLocalProvider(LocalLinks provides { t -> openLink(app, nav, t) }, LocalLinkQuote provides { t -> quoteLink(app, t, null) }) {
            ListScreen { ctx ->
                item { Heading(r["title"].text.ifEmpty { "Web" }, sub = r["url"].text.removePrefix("https://").substringBefore('/'), modifier = morph(ctx.spec)) }
                item {
                    Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        RoundAction(Ic.Globe, size = 34.dp, label = "Live page") { nav.go("web", url) }
                        RoundAction(Ic.Chat, size = 34.dp, label = "Ask about it", container = T.c.accentDim, tint = T.c.accent) {
                            val a = Drafts.forSession(null)
                            a.followFolder(app.ui.directory) // the folder the wearer is in when it gets its first words
                            val line = "Have a look at this page: $url"
                            if (!a.draft.text.contains(url)) a.draft.text = listOf(a.draft.text.trim(), line).filter { it.isNotEmpty() }.joinToString("\n")
                            nav.go("compose", a)
                        }
                    }
                }
                markdownItems("w", blocks, ctx)
                item { Item("Open it on the PC's screen", icon = Ic.Computer, tint = T.c.muted, modifier = morph(ctx.spec)) { app.store.act { app.api.post("/watch/open", jsonOf("target" to url)); app.store.toast("Opened on the PC") } } }
            }
        }
    }
}

/**
 * Keeps a drag's way within 400 points (what the program is sent, and what is drawn). Past that, the whole way is
 * simplified by its shape (Ramer-Douglas-Peucker, tolerance raised until it fits in 300 points): turns anywhere
 * along it and both ends survive, straight runs lose their redundant points.
 */
internal fun thinPath(path: ArrayList<Offset>) {
    if (path.size <= 400) return
    var tolerance = 1f
    var kept = simplify(path, tolerance)
    while (kept.size > 300) { tolerance *= 1.5f; kept = simplify(path, tolerance) }
    path.clear(); path.addAll(kept)
}

private fun simplify(points: List<Offset>, tolerance: Float): List<Offset> {
    if (points.size < 3) return points.toList()
    val keep = BooleanArray(points.size).also { it[0] = true; it[points.lastIndex] = true }
    val stack = ArrayDeque<Pair<Int, Int>>().apply { addLast(0 to points.lastIndex) }
    while (stack.isNotEmpty()) {
        val (a, b) = stack.removeLast()
        if (b - a < 2) continue
        val pa = points[a]; val pb = points[b]
        val dx = pb.x - pa.x; val dy = pb.y - pa.y
        val len2 = dx * dx + dy * dy
        var far = -1; var dist = -1f
        for (i in a + 1 until b) {
            val p = points[i]
            // Distance to the segment itself (not the infinite line), so going past an end and back is kept.
            val t = if (len2 == 0f) 0f else (((p.x - pa.x) * dx + (p.y - pa.y) * dy) / len2).coerceIn(0f, 1f)
            val d = (p - Offset(pa.x + t * dx, pa.y + t * dy)).getDistance()
            if (d > dist) { dist = d; far = i }
        }
        if (dist > tolerance) { keep[far] = true; stack.addLast(a to far); stack.addLast(far to b) }
    }
    return points.filterIndexed { i, _ -> keep[i] }
}

/** The one click waiting to be told from a double-tap (see CardScreen), outliving restarts of the touch handler. */
private class ClickWait {
    var job: kotlinx.coroutines.Job? = null
    var send: (() -> Unit)? = null
    var lastAt = 0L
    var lastPos = Offset.Zero

    fun clear() { job?.cancel(); job = null; send = null; lastAt = 0L }
}

/**
 * One application or web window, live. Tap to click; pinch (or double-tap) to zoom into a part of it and drag to
 * move around; locked, drags scroll the program right where the finger is. Long-press then move for a precise
 * drag (select text, move a slider), long-press alone for a right-click. The bezel scrolls the part in view.
 * Typing and the rarer actions are in ⋯.
 */
@Composable
fun CardScreen(cardId: String, closeOnLeave: Boolean = false) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val density = LocalDensity.current
    var frame by remember(cardId) { mutableStateOf<ImageBitmap?>(null) }
    var title by remember(cardId) { mutableStateOf("") }
    var kind by remember(cardId) { mutableStateOf("") }
    var pageUrl by remember(cardId) { mutableStateOf("") }
    var status by remember(cardId) { mutableStateOf("") }
    /** The last request to the PC failed on the way (no answer, the link gone): said by the signal dots, not in words. */
    var linkDown by remember(cardId) { mutableStateOf(false) }
    /** A paired mouse's place on the dial and whether a button is held (read only where the ring is drawn). */
    val mouseAt = remember(cardId) { mutableStateOf<Offset?>(null) }
    val mouseDown = remember(cardId) { mutableStateOf(false) }
    var zoom by rememberSaveable(cardId) { mutableFloatStateOf(1f) }
    var pan by rememberSaveable(cardId, stateSaver = PointSaver) { mutableStateOf(Offset.Zero) }
    // Where on the window the wearer is looking, for marking: the mark screen opens zoomed in on the same spot.
    val look = remember(cardId) { PictureLook() }
    var menu by remember { mutableStateOf(false) }
    /** The key pad (copy, paste, Enter, arrows...) over the window. */
    var keys by rememberSaveable { mutableStateOf(false) }
    var program by remember(cardId) { mutableStateOf("") }
    // The click waiting to be told from a double-tap, and the tap it may pair with: kept for the whole screen, so
    // neither a restart of the touch handler nor a visit to the menu loses track of them.
    val wait = remember(cardId) { ClickWait() }
    val hostView = androidx.compose.ui.platform.LocalView.current
    // Opening the menu drops a waiting click (what it would hit is no longer what the wearer is looking at).
    LaunchedEffect(menu) { if (menu) wait.clear() }
    BackHandler(enabled = menu) { menu = false }
    BackHandler(enabled = keys) { keys = false }
    // Locked: the watch view stays put and every drag goes to the program (a chat list, a document) as scrolling.
    // The lock (童锁) also hides the tools: locked, the dial is all window and every touch is the program's; the lock
    // comes up on a touch and fades again. Unlocked, the tools are out and a drag moves the view.
    val chrome = rememberChrome(cardId, shown = !app.prefs.cardLock)
    val locked = !chrome.shown
    var lockHint by remember { mutableStateOf(0) }
    var lastTap by remember { mutableStateOf<Offset?>(null) }
    var pageZoom by remember(cardId) { mutableIntStateOf(if (closeOnLeave) WEB_PAGE_ZOOM else 100) }
    var cardHeight by remember(cardId) { mutableIntStateOf(0) }
    /** The window's own size (pixels on the PC), from the live stream or the still pictures. */
    var stillW by remember(cardId) { mutableIntStateOf(0) }
    val focus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    // The window live: its picture decoded by the watch's video hardware, its sound on the watch's speaker. Still
    // pictures (below) are only the first look and the fallback when the live way cannot run.
    val live = remember(cardId) { io.ocwatch.app.net.LiveStream(ctx, app.api, cardId) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(live, lifecycle) {
        val watcher = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) live.resume()
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) live.pause() // screen off: the PC stops capturing
        }
        lifecycle.lifecycle.addObserver(watcher)
        if (lifecycle.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) live.connect()
        // A dark screen keeps the app resumed on a watch (dimmed, ready to come back): it is told by the screen itself.
        val screen = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                if (i.action == android.content.Intent.ACTION_SCREEN_OFF) live.screenOff() else live.screenOn()
            }
        }
        androidx.core.content.ContextCompat.registerReceiver(
            ctx, screen, android.content.IntentFilter().apply { addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_SCREEN_ON) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { runCatching { ctx.unregisterReceiver(screen) }; lifecycle.lifecycle.removeObserver(watcher); live.close() }
    }
    var sound by remember { mutableStateOf(app.prefs.cardSound) }
    val audioManager = remember { ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager }
    val volumeMax = remember { audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) }
    var volume by remember { mutableIntStateOf(audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)) }
    // Kept current while the menu shows it (the wearer may change it elsewhere: the quick panel, earbuds).
    // The screen can be seen: in front, lit; [looking] also means the picture (not the menu) is on it.
    val inFront = lifecycle.lifecycle.currentStateAsState().value.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    val seen = inFront && !live.dark
    val looking = seen && !menu
    LaunchedEffect(menu, seen, sound) { while (isActive && menu && seen && sound) { volume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC); delay(1500) } }
    fun setVolume(direction: Int) {
        Haptics.tick(ctx)
        audioManager.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, direction, 0)
        volume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
    }
    LaunchedEffect(live, sound) { live.setAudio(sound) }
    val liveOk = live.shown != null && live.videoError == null && !live.stale
    // Closed on the PC (or by the agent it belongs to) while it was being looked at: said in the middle of the dial, with
    // the way back. It stood as four letters in the top capsule over dots that turned for ever.
    var feedGone by remember(cardId) { mutableStateOf(false) }
    val over = live.gone || feedGone
    // A request that got no answer while the live picture kept (or got back) its connection: once the picture's link
    // has held for a while, the link is fine again (the next failing request says otherwise), never poor for good.
    LaunchedEffect(linkDown, live.connected) { if (linkDown && live.connected) { delay(8000); linkDown = false } }
    // How well the window comes through, for the signal dots in the unlocked tools (a live picture being connected
    // again, or a request that got no answer, is the lowest level; never words over the window).
    val linkLevel = when {
        linkDown -> 1
        live.videoError != null -> 4                                  // still pictures, and they come
        !live.connected -> if (live.shown == null && !live.stale) 0 else 1
        live.stale -> 1
        else -> 4 - live.step.coerceIn(0, 2)                          // the PC's quality step for this link
    }
    // A video playing (frames keep coming, or sound): the screen stays on, as in a video player; a still page lets it
    // sleep as usual. (Held by the picture's own view, so it never touches the app's other reasons to stay awake.)
    var playing by remember { mutableStateOf(false) }
    // Sound is coming but the watch's media volume is 0: said once, briefly (the menu has the volume).
    // Its own state, below any real message (a status always wins); only while the picture (and so the line) is shown.
    var volumeHint by remember { mutableStateOf(false) }
    var volumeHinted by rememberSaveable(cardId) { mutableStateOf(false) } // for the window's whole place in the back stack
    // Waits (and counts its seconds) only while it could be seen: the picture on a lit screen, no message over it.
    // Once it has appeared, it has been said (an interruption does not bring it back).
    val statusFree = status.isEmpty()
    // (Not keyed on [volumeHinted]: marking it shown must not end the four seconds it is shown for.)
    // Only unlocked (where it is shown, in the tools): locked, nothing is said over the window.
    LaunchedEffect(live, sound, looking, statusFree, chrome.shown) {
        if (!sound || !looking || !statusFree || volumeHinted || !chrome.shown) return@LaunchedEffect
        try {
            while (isActive) {
                delay(2000)
                if (android.os.SystemClock.uptimeMillis() - live.lastSound > 3000) continue
                volume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                if (volume == 0) { volumeHint = true; volumeHinted = true; delay(4000); break }
            }
        } finally { volumeHint = false }
    }
    /** What the status line says: a real message first, else the volume hint. */
    val shownStatus = status.ifEmpty { if (volumeHint) "The watch's media volume is 0 · turn it up under ⋯" else "" }
    LaunchedEffect(live) {
        var before = live.frames
        while (isActive) {
            delay(2000)
            val now = live.frames
            playing = now - before >= 3 || android.os.SystemClock.uptimeMillis() - live.lastSound < 3000
            before = now
        }
    }

    // Every operation on the window goes out in order, one after another (a click then a drag never arrive swapped).
    // The line outlives the screen: what was clicked or typed just before leaving still reaches the PC, in order;
    // leaving closes it, and it ends once everything in it went out.
    val ops = remember(cardId) {
        kotlinx.coroutines.channels.Channel<JsonObject>(kotlinx.coroutines.channels.Channel.UNLIMITED).also { ch ->
            store.scope.launch {
                var next: JsonObject? = null
                while (true) {
                    // Held while there is anything in the line: the app does not end itself before it is out (App.leave).
                    next = next ?: ch.tryReceive().getOrNull()
                    if (next == null) Held.off(ch)
                    var body = next ?: ch.receiveCatching().getOrNull() ?: break
                    Held.on(ch)
                    next = null
                    // A held mouse moving: of the moves waiting in a row only the newest goes (the PC follows the hand,
                    // never a backlog of where it was); whatever else comes next keeps its place.
                    if (body["action"].text == "move") while (true) {
                        val r = ch.tryReceive().getOrNull() ?: break
                        if (r["op"].text == "pointer" && r["action"].text == "move") body = r else { next = r; break }
                    }
                    // Pointer, keys and text over the live picture's socket while it is up: in order, never waiting for
                    // each answer (a double-click keeps its timing on a slow link). Otherwise a request each.
                    val madeAt = body["t"].long
                    body = JsonObject(body - "t")
                    if (body["op"].text in LIVE_INPUT && live.input(body, madeAt)) continue
                    // Going the other way: after whatever went over the socket has been done (never overtaking it);
                    // still not done after a minute, it does not go at all (said), rather than out of order.
                    if (!live.inputSettled()) { status = "Not sent: the window is still busy with what came before"; continue }
                    runCatching { app.api.feed(body) }
                        .onSuccess { linkDown = false }
                        .onFailure { if (store.isLinkTrouble(it)) linkDown = true else status = store.describe(it) }
                }
            }
        }
    }
    // Each carries when it was made ("t", taken off before it goes): the PC keeps the spacing of clicks that arrive bunched.
    fun act(body: JsonObject) { ops.trySend(JsonObject(body + ("t" to kotlinx.serialization.json.JsonPrimitive(android.os.SystemClock.uptimeMillis())))) }
    // What the window refused of the input sent over the live socket: said like any refusal.
    LaunchedEffect(live) { snapshotFlow { live.inputRefusals }.collect { if (it > 0) status = live.inputRefused } }
    /** A mouse button held on the window now: the "up" that lets it go (kept at the newest place), sent if the screen goes. */
    val mouseHeld = remember(cardId) { arrayOfNulls<JsonObject>(1) }
    // Leaving: a held mouse button is let go of, a tap still waiting goes out, then the line closes (and drains).
    DisposableEffect(ops) {
        onDispose {
            mouseHeld[0]?.let { ops.trySend(it) }; mouseHeld[0] = null
            // A tap still waiting to be told from a double-tap is a click too: it goes out first.
            wait.job?.let { j -> if (j.isActive) { j.cancel(); wait.send?.invoke() } }
            wait.job = null; wait.send = null
            ops.close()
        }
    }
    val typing = rememberTextInput { text -> act(jsonOf("op" to "text", "card" to cardId, "text" to text)) }
    val address = rememberTextInput { text ->
        val t = text.trim()
        act(jsonOf("op" to "navigate", "card" to cardId, "url" to if (t.startsWith("http")) t else if (t.contains('.') && !t.contains(' ')) "https://$t" else "https://www.google.com/search?q=" + enc(t)))
    }

    // Zoomed in, the window comes at its full resolution (sharp details for fine work); otherwise dial-sized.
    val sharp = zoom > 1.01f
    LaunchedEffect(cardId) { runCatching { focus.requestFocus() } }
    // Still pictures only while there is a picture to look at: not with the screen dark, the app in the background or
    // the menu over it.
    LaunchedEffect(cardId, sharp, liveOk, looking) {
        // Live: no still pictures at all (the stream carries every change, smaller and sooner).
        if (liveOk || !looking) return@LaunchedEffect
        var stamp: Long? = null
        while (isActive) {
            try {
                // The feed never enlarges and allows up to 4096 a side: zoomed, that is the window's own resolution.
                val max = if (sharp) listOf(4096, 4096) else listOf(680, 900)
                val (meta, bytes) = app.api.feed(jsonOf("op" to "card", "card" to cardId, "max" to max, "since" to stamp, "wait" to if (stamp == null) null else 20, "quality" to if (sharp) 80 else 72))
                if (bytes != null) {
                    // A very large window (over ~2.5 MP) is decoded at 16-bit colour: half the memory on a watch, text as sharp.
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val opts = BitmapFactory.Options().apply { if (bounds.outWidth.toLong() * bounds.outHeight > 2_500_000L) inPreferredConfig = android.graphics.Bitmap.Config.RGB_565 }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()?.let { frame = it }
                }
                stamp = meta["stamp"].long.takeIf { it > 0 } ?: stamp
                meta["size"].arr.getOrNull(1).long.toInt().takeIf { it > 0 }?.let { cardHeight = it }
                meta["size"].arr.getOrNull(0).long.toInt().takeIf { it > 0 }?.let { stillW = it }
                status = ""; linkDown = false
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (store.isLinkTrouble(e)) linkDown = true else status = store.describe(e)
                if ((e as? ApiException)?.code in setOf("NO_CARD", "GONE", "UNKNOWN_CARD")) { status = ""; feedGone = true; break }
                delay(2500)
            }
        }
    }
    LaunchedEffect(cardId, live.connected) {
        while (isActive) {
            runCatching {
                val c = app.api.feed(jsonOf("op" to "cards")).first["cards"].arr.mapNotNull { it.obj }.firstOrNull { it["id"].text == cardId }
                if (c != null) {
                    kind = c["kind"].text
                    // Once the live stream describes the window, it decides (a late answer here must not undo it).
                    if (!live.described) { title = c["title"].text; pageUrl = c["url"].text; program = c.path("program", "name").text }
                }
            }
            // Live, the stream says when the title or address changes: once is enough here (for the kind).
            if (live.connected) break
            delay(4000)
        }
    }
    LaunchedEffect(live.title, live.url, live.program, live.described) {
        if (!live.described) return@LaunchedEffect
        title = live.title
        pageUrl = live.url
        // The program behind the window (another one may take the card's place), unknown included (then its title
        // tells a terminal): the key pad's keys follow it.
        program = live.program
    }
    DisposableEffect(cardId) {
        // A page the watch opened for itself is closed by the screen that opened it (WebScreen), when the wearer
        // goes back past it; nothing to do here.
        onDispose { }
    }

    // A keyboard paired with the watch types into this window, in order (the key pad's queue), only while the window
    // is the screen in front and its menu is closed: covered by another screen or the menu, the keys are the watch's.
    val resumed = lifecycle.lifecycle.currentStateAsState().value.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    DisposableEffect(cardId, resumed && !menu) {
        if (!resumed || menu) return@DisposableEffect onDispose { }
        val hook: (android.view.KeyEvent) -> Boolean = hook@{ e ->
            val dev = e.device ?: return@hook false
            if (dev.keyboardType != android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC || dev.supportsSource(android.view.InputDevice.SOURCE_GAMEPAD)) return@hook false
            if (e.action != android.view.KeyEvent.ACTION_DOWN) return@hook true
            val op = hardwareKey(e) ?: return@hook true
            // In the window's one ordered line with the clicks (a click into a field, then typing, arrive in that order).
            act(op.let { (kind, v) -> jsonOf("op" to kind, "card" to cardId, kind to v) })
            true
        }
        app.keyHook = hook
        onDispose { if (app.keyHook === hook) app.keyHook = null }
    }

    // Holds the screen on while something plays, also while the menu covers the picture (a view of its own, so the
    // app's other reasons to stay awake are left alone).
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c -> android.view.View(c) },
        update = { v -> v.keepScreenOn = playing },
        modifier = Modifier.size(1.dp),
    )
    if (keys) {
        KeyPad(cardId = cardId, program = program, title = title, window = live.window, onClose = { keys = false }, act = { act(it) })
        return
    }
    if (menu) {
        ListScreen { lc ->
            item { Heading(title.ifEmpty { "Window" }, sub = pageUrl.removePrefix("https://").take(40).ifEmpty { null }, modifier = morph(lc.spec)) }
            item {
                Row(morph(lc.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    RoundAction(Ic.Keyboard, label = "Type") { menu = false; typing("Type into the window", null) }
                    RoundAction(Ic.Keys, label = "Keys") { menu = false; keys = true }
                    if (kind == "web" && pageUrl.startsWith("http")) RoundAction(Ic.Book, label = "Read") { menu = false; nav.go("reader", pageUrl) }
                }
            }
            if (kind == "web") {
                item {
                    Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        RoundAction(Ic.Back, label = "Page back") { act(jsonOf("op" to "back", "card" to cardId)); menu = false }
                        RoundAction(Ic.Refresh, label = "Reload") { act(jsonOf("op" to "reload", "card" to cardId)); menu = false }
                        RoundAction(Ic.Globe, label = "Address") { menu = false; address("Address or search", null) }
                    }
                }
            }
            if (kind == "web") item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(Ic.Shrink, size = 36.dp, label = "Smaller") { pageZoom = (pageZoom - 25).coerceAtLeast(50); act(jsonOf("op" to "zoom", "card" to cardId, "to" to pageZoom)) }
                    Text("$pageZoom%", style = T.t.small, color = T.c.muted)
                    RoundAction(Ic.Expand, size = 36.dp, label = "Bigger") { pageZoom = (pageZoom + 25).coerceAtMost(300); act(jsonOf("op" to "zoom", "card" to cardId, "to" to pageZoom)) }
                }
            }
            item {
                Item(
                    "Sound", sub = live.audioError ?: if (!sound) "Off" else if (volume == 0) "The watch's volume is 0; turn it up below" else "On this watch",
                    icon = if (sound) Ic.Volume else Ic.Mute, tint = if (sound) T.c.accent else T.c.muted, modifier = morph(lc.spec),
                ) { sound = !sound; app.prefs.cardSound = sound }
            }
            // The watch's own media volume, right here (at 0 the window's sound is there but silent).
            if (sound) item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(Ic.Mute, size = 36.dp, label = "Quieter") { setVolume(android.media.AudioManager.ADJUST_LOWER) }
                    Text("Volume $volume/$volumeMax", style = T.t.small, color = if (volume == 0) T.c.yellow else T.c.muted)
                    RoundAction(Ic.Volume, size = 36.dp, label = "Louder") { setVolume(android.media.AudioManager.ADJUST_RAISE) }
                }
            }
            // Only leaving here (the window stays in 工作台); quitting the program is 工作台's: swipe it, confirm twice,
            // so the two never sit side by side (2026-11-29, the user).
            item { Item("Leave the window", sub = "It keeps running", icon = Ic.Back, modifier = morph(lc.spec)) { menu = false; nav.back() } }
            if (!swipeClosesMenus) item { Item("Close this menu", icon = Ic.Windows, tint = T.c.muted, modifier = morph(lc.spec)) { menu = false } }
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).pokesChrome(chrome)) {
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val b = frame
        // The window's own size: everything below is in its terms, whatever the size of the picture showing it.
        val bw = if (live.windowW > 0) live.windowW else if (stillW > 0 && cardHeight > 0) stillW else b?.width ?: 0
        val bh = if (live.windowH > 0) live.windowH else if (stillW > 0 && cardHeight > 0) cardHeight else b?.height ?: 0
        // At [zoom] 1 the whole window is in view, like a video's "完整画面": fitted so its diagonal matches the dial's
        // diameter, so even its corners are inside the round screen (some of the dial stays unused). Pinch or
        // double-tap to work on a part of it.
        val dial = kotlin.math.min(w, h)
        val scale0 = if (bw > 0 && bh > 0) dial / kotlin.math.sqrt(bw.toFloat() * bw + bh.toFloat() * bh) else 1f
        fun imgW(z: Float = zoom) = (if (bw > 0) bw else 1) * scale0 * z
        fun imgH(z: Float = zoom) = (if (bh > 0) bh else 1) * scale0 * z
        /** The zoom at which the window is as wide as the dial (a page's text becomes readable around here). */
        val fillZoom = if (bw > 0) (w / imgW(1f)).coerceAtLeast(1f) else 1f
        val maxZoom = kotlin.math.max(8f, fillZoom * 4f)
        // Zoomed past the dial, the view may move a little beyond the window's edges, so its corners can be brought
        // into the round screen.
        val margin = dial * 0.146f
        /** [pan] is measured from the centred position; a side that fits on the dial stays centred. */
        fun clampPan(p: Offset, z: Float = zoom): Offset {
            // Whole (zoom 1): centred. Zoomed in: each side may go [margin] past the dial on both axes, so any corner
            // of the window can be brought inside the round screen (even along an axis that fits).
            fun axis(v: Float, size: Float, screen: Float): Float {
                if (z <= 1.01f) return 0f
                val lim = kotlin.math.max(0f, size - screen) / 2f + margin
                return v.coerceIn(-lim, lim)
            }
            return Offset(axis(p.x, imgW(z), w), axis(p.y, imgH(z), h))
        }
        /** The window's top-left corner on the dial. */
        fun posX(z: Float = zoom) = (w - imgW(z)) / 2f + pan.x
        fun posY(z: Float = zoom) = (h - imgH(z)) / 2f + pan.y
        /** Zoom to [z] keeping the window's point under [c] where it is (pinch, double-tap). */
        fun zoomAt(c: Offset, z: Float) {
            val n = z.coerceIn(1f, maxZoom)
            val u = (c.x - posX()) / imgW()
            val v = (c.y - posY()) / imgH()
            val px = c.x - u * imgW(n) - (w - imgW(n)) / 2f
            val py = c.y - v * imgH(n) - (h - imgH(n)) / 2f
            zoom = if (n <= 1.01f) 1f else n
            pan = if (n <= 1.01f) Offset.Zero else clampPan(Offset(px, py), n)
        }
        androidx.compose.runtime.SideEffect {
            look.now = now@{
                if (zoom <= 1.01f || bw <= 0 || bh <= 0) return@now PictureView()
                // The mark screen's zoom 1 is the window fitted to the dial (not by its diagonal, as here).
                val markFit = kotlin.math.min(w / bw, h / bh) * bw
                PictureView((w / 2 - posX()) / imgW(), (h / 2 - posY()) / imgH(), imgW() / markFit)
            }
        }
        /** The nearest point on the window to [p]: a drag carried past its edge ends at the edge, not before it. */
        fun onWindow(p: Offset): Offset = Offset(
            p.x.coerceIn(posX(), posX() + imgW()),
            p.y.coerceIn(posY(), posY() + imgH()),
        )
        /** Where on the window (as fractions of it) a point on the dial is, at the current zoom and position. */
        fun fractionAt(p: Offset): Offset? {
            val x = (p.x - posX()) / imgW()
            val y = (p.y - posY()) / imgH()
            return if (x in 0f..1f && y in 0f..1f) Offset(x, y) else null
        }
        fun pointer(action: String, f: Offset, extra: Map<String, Any?> = emptyMap()) =
            act(jsonOf("op" to "pointer", "card" to cardId, "action" to action, "x" to f.x, "y" to f.y, "unit" to "fraction", *extra.toList().toTypedArray()))
        // A precise press-and-drag in progress (long-press, then move): drawn on the dial, sent when the finger lifts.
        var dragPath by remember { mutableStateOf<List<Offset>>(emptyList()) }
        // The live picture's view, and a count of the parts it has put in place (for the backdrop behind it).
        var surfaceView by remember(cardId) { mutableStateOf<LiveSurface?>(null) }
        var placedTick by remember(cardId) { mutableIntStateOf(0) }
        Box(
            Modifier.fillMaxSize()
                .edgeBackOnly() // a drag across the window is the program's (or the view's), not "go back"
                .onRotaryScrollEvent { e ->
                    // The bezel scrolls what is in the middle of the dial (the part being looked at when zoomed in).
                    val f = fractionAt(Offset(w / 2, h / 2)) ?: Offset(0.5f, 0.5f)
                    pointer("scroll", f, mapOf("amount" to if (e.verticalScrollPixels > 0) 3 else -3))
                    true
                }
                .focusRequester(focus).focusable()
                // A mouse paired to the watch works the program as at the PC itself: a button goes down and up when it
                // does (a double-click is two clicks, as the PC counts them), a held button drags live, the wheel scrolls
                // under the pointer, and Ctrl / Shift / Alt / Super held on the keyboard go with each (Ctrl + wheel zooms
                // a page on the PC, Shift + click selects). The view here is zoomed by the watch's own ways only.
                .pointerInput(cardId, bw, bh, w, h) {
                    val P = androidx.compose.ui.input.pointer.PointerEventPass.Initial
                    fun mods(ev: androidx.compose.ui.input.pointer.PointerEvent): List<String>? = ev.keyboardModifiers.let { k ->
                        buildList {
                            if (k.isCtrlPressed) add("ctrl"); if (k.isShiftPressed) add("shift")
                            if (k.isAltPressed) add("alt"); if (k.isMetaPressed) add("super")
                        }.ifEmpty { null }
                    }
                    awaitPointerEventScope {
                        while (true) {
                            val ev = awaitPointerEvent(P)
                            val ch = ev.changes.firstOrNull() ?: continue
                            if (ch.type != androidx.compose.ui.input.pointer.PointerType.Mouse) continue
                            mouseAt.value = ch.position
                            when (ev.type) {
                                androidx.compose.ui.input.pointer.PointerEventType.Scroll -> {
                                    val dy = ch.scrollDelta.y; val dx = ch.scrollDelta.x
                                    fractionAt(ch.position)?.let { f ->
                                        if (dy != 0f || dx != 0f) pointer("scroll", f, mapOf("amount" to kotlin.math.sign(dy).toInt() * 3, "dx" to kotlin.math.sign(dx).toInt() * 3, "modifiers" to mods(ev)))
                                    }
                                    ch.consume()
                                }
                                androidx.compose.ui.input.pointer.PointerEventType.Press -> {
                                    val b = ev.buttons
                                    val button = when { b.isSecondaryPressed -> 3; b.isTertiaryPressed -> 2; else -> 1 }
                                    ev.changes.forEach { it.consume() }
                                    // A drag with the mouse is the program's: the watch's swipe-to-go-back (which takes any
                                    // rightward drag as "back") keeps out of it until the button comes up.
                                    hostView.parent?.requestDisallowInterceptTouchEvent(true)
                                    // Pressed outside the window (the dial's empty edge): nothing goes to the PC.
                                    val f = fractionAt(ch.position)
                                    // Ctrl / Shift / Alt / Super as they are now (taken again from every event of the press).
                                    var curMods = mods(ev)
                                    fun held() = mapOf("button" to button, "modifiers" to curMods)
                                    var lastSent = android.os.SystemClock.uptimeMillis()
                                    if (f != null) {
                                        pointer("down", f, held() + ("take" to true))
                                        mouseHeld[0] = jsonOf("op" to "pointer", "card" to cardId, "action" to "up", "x" to f.x, "y" to f.y, "unit" to "fraction", "button" to button)
                                    }
                                    mouseDown.value = true
                                    var last = ch.position
                                    var at = f
                                    // However this ends (let go, or the handler stopped: the window resized, the menu
                                    // opened over it), the button comes up on the PC, never left held.
                                    try {
                                    while (true) {
                                        // Nothing sent for 5 s while held (still, or moving less than the step): the PC is
                                        // told again where (the gateway lets go of a button whose watch fell silent for
                                        // 15 s; a held one never does). Timed from what was sent, not from events.
                                        val quiet = android.os.SystemClock.uptimeMillis() - lastSent
                                        val e2 = withTimeoutOrNull((5_000 - quiet).coerceAtLeast(1)) { awaitPointerEvent(P) }
                                        if (e2 == null) { at?.let { g -> pointer("move", g, held()) }; lastSent = android.os.SystemClock.uptimeMillis(); continue }
                                        val c2 = e2.changes.firstOrNull() ?: break
                                        e2.changes.forEach { it.consume() }
                                        mouseAt.value = c2.position
                                        curMods = mods(e2)
                                        // Moving with the button held: the PC drags with it, live (carried past the edge: at the edge).
                                        if (f != null && (c2.position - last).getDistance() > 2f) {
                                            last = c2.position
                                            fractionAt(onWindow(last))?.let { g -> at = g; pointer("move", g, held()); lastSent = android.os.SystemClock.uptimeMillis(); mouseHeld[0] = mouseHeld[0]?.let { JsonObject(it + mapOf("x" to kotlinx.serialization.json.JsonPrimitive(g.x), "y" to kotlinx.serialization.json.JsonPrimitive(g.y))) } }
                                        } else if (f != null && android.os.SystemClock.uptimeMillis() - lastSent >= 5_000) {
                                            at?.let { g -> pointer("move", g, held()) }; lastSent = android.os.SystemClock.uptimeMillis()
                                        }
                                        // Let go when nothing is pressed any more (the pointer's own state: some mice and
                                        // injected input report no button state while held).
                                        if (e2.changes.none { it.pressed }) break
                                    }
                                    } finally {
                                        mouseDown.value = false
                                        at?.let { g -> pointer("up", g, held()) }
                                        mouseHeld[0] = null
                                    }
                                }
                                else -> {}
                            }
                        }
                    }
                }
                .pointerInput(cardId, bw, bh, locked, w, h) {
                    // One handler for every gesture, so they never fight:
                    //  tap = click · double-tap = zoom in there / back out · two fingers = zoom and move the view
                    //  drag = move the view (unlocked) or scroll the program right where the finger is (locked)
                    //  long-press = a precise drag on the program (select text, move a slider, drag a file); lifting
                    //  without moving = right-click.
                    val slop = viewConfiguration.touchSlop
                    val longPress = viewConfiguration.longPressTimeoutMillis
                    val step = 46f
                    var lastTapAt: Long by wait::lastAt
                    var lastTapPos: Offset by wait::lastPos
                    // At most one click waits (to tell it from a double-tap); a new tap elsewhere sends it at once.
                    // Kept outside this handler (in [wait]) so a restart of the handler can still cancel it.
                    var pendingClick: kotlinx.coroutines.Job? by wait::job
                    var pendingSend: (() -> Unit)? by wait::send
                    val edge = 24.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.type == androidx.compose.ui.input.pointer.PointerType.Mouse) return@awaitEachGesture     // the mouse's own handler
                        // A touch at the very left edge is "go back" (the dial's swipe), not the window's.
                        if (down.position.x < edge) return@awaitEachGesture
                        // Anywhere else the touch is the window's: the watch's own swipe-to-dismiss (which would take
                        // any rightward drag as "back") is told to keep out of it until the finger lifts.
                        hostView.parent?.requestDisallowInterceptTouchEvent(true)
                        val startF = fractionAt(down.position)
                        var travel = Offset.Zero
                        var moved = false
                        var multi = false
                        var held = false
                        var accY = 0f
                        var accX = 0f
                        val path = ArrayList<Offset>()
                        while (true) {
                            val waitFor = if (!held && !moved && !multi) longPress - (android.os.SystemClock.uptimeMillis() - down.uptimeMillis) else -1L
                            val event = if (waitFor >= 0) withTimeoutOrNull(waitFor.coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
                            if (event == null) {
                                // Long-press: from here the finger is the mouse with its button held.
                                if (startF != null) { held = true; Haptics.click(ctx); path.add(down.position); dragPath = path.toList() }
                                continue
                            }
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.size > 1 && !held) {
                                // Moving the view: a click still waiting (from a tap just before) is dropped, not sent to
                                // whatever ends up under that spot.
                                if (!multi) { pendingClick?.cancel(); pendingClick = null; pendingSend = null; lastTapAt = 0L }
                                multi = true
                                val z = event.calculateZoom()
                                val c = event.calculateCentroid(useCurrent = true)
                                if (z != 1f && c != Offset.Unspecified) zoomAt(c, zoom * z)
                                pan = clampPan(pan + event.calculatePan())
                                event.changes.forEach { it.consume() }
                            } else if (pressed.size == 1 && !multi) {
                                val ch = pressed[0]
                                val d = ch.position - ch.previousPosition
                                travel += d
                                if (!moved && travel.getDistance() > slop) { moved = true; if (!held) { pendingClick?.cancel(); pendingClick = null; pendingSend = null; lastTapAt = 0L } }
                                if (held) {
                                    // Drawing the drag's way, a point every few pixels (the program gets all of them at the end).
                                    val at = onWindow(ch.position)
                                    if (path.isEmpty() || (at - path.last()).getDistance() > 6f) { path.add(at); thinPath(path); dragPath = path.toList() }
                                } else if (moved) {
                                    val before = pan
                                    if (!locked) pan = clampPan(pan + d)
                                    // What moving the view could not use scrolls the program, at the finger; locked, all of it.
                                    accY += d.y - (pan.y - before.y)
                                    accX += d.x - (pan.x - before.x)
                                    val at = fractionAt(ch.position) ?: startF ?: Offset(0.5f, 0.5f)
                                    val ny = (accY / step).toInt()
                                    val nx = (accX / step).toInt()
                                    if (ny != 0 || nx != 0) {
                                        accY -= ny * step; accX -= nx * step
                                        pointer("scroll", at, mapOf("amount" to -ny, "dx" to -nx))
                                    }
                                }
                                ch.consume()
                            }
                            if (event.changes.none { it.pressed }) {
                                // The drag ends exactly where the finger was lifted.
                                if (held) event.changes.firstOrNull()?.position?.let { onWindow(it) }?.let { p -> if (path.isEmpty() || path.last() != p) path.add(p); thinPath(path); dragPath = path.toList() }
                                break
                            }
                        }
                        if (held) {
                            // Every point is on the window (see onWindow), so every point is sent: what is drawn is the drag.
                            val pts = path.map { p -> Offset(((p.x - posX()) / imgW()).coerceIn(0f, 1f), ((p.y - posY()) / imgH()).coerceIn(0f, 1f)) }
                            dragPath = emptyList()
                            val first = pts.firstOrNull() ?: return@awaitEachGesture
                            if (!moved || pts.size < 2) {
                                // Held without moving: the other button (a context menu).
                                Haptics.tick(ctx); lastTap = down.position
                                pointer("click", first, mapOf("button" to 3, "clicks" to 1, "take" to true))
                            } else {
                                Haptics.tick(ctx)
                                pointer("drag", first, mapOf("button" to 1, "take" to true, "to" to pts.drop(1).map { listOf(it.x, it.y) }))
                            }
                            return@awaitEachGesture
                        }
                        if (moved || multi || startF == null) return@awaitEachGesture
                        // A tap on the lock's place while the lock was away only brings the lock up: it never clicks
                        // what happens to lie under it.
                        val (spot, r) = lockSpot(w, density.density)
                        if (chrome.touchedHidden && (down.position - spot).getDistance() <= r) return@awaitEachGesture
                        // A tap: wait a moment for a second one (double-tap zooms), else it is a click.
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastTapAt < 300 && (down.position - lastTapPos).getDistance() < slop * 4) {
                            pendingClick?.cancel(); pendingClick = null; pendingSend = null; lastTapAt = 0L
                            Haptics.tick(ctx)
                            // In: to about the window's width, where a page reads; out: the whole window again.
                            if (zoom > 1.01f) { zoom = 1f; pan = Offset.Zero } else zoomAt(down.position, kotlin.math.max(2f, fillZoom * 1.4f))
                        } else {
                            lastTapAt = now; lastTapPos = down.position
                            val p = down.position
                            // Where on the window was tapped is decided now, at the tap (the view may move meanwhile).
                            val f = startF
                            // A click still waiting from a tap elsewhere was a click: it goes now, so none is ever
                            // left where a pan or pinch could not cancel it.
                            pendingClick?.cancel(); pendingSend?.invoke()
                            val send = { Haptics.tick(ctx); lastTap = p; pointer("click", f, mapOf("button" to 1, "clicks" to 1, "take" to true)); Unit }
                            pendingSend = send
                            pendingClick = scope.launch {
                                delay(300)
                                pendingSend = null
                                send()
                            }
                        }
                    }
                },
        ) {
            // Laid out at its true size (not squeezed into the dial, which would happen to anything larger than it),
            // then magnified and moved by the GPU: smooth while pinching.
            if (b != null) Image(
                b, null, contentScale = ContentScale.FillBounds,
                modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                    .requiredSize(with(density) { imgW(1f).toDp() }, with(density) { imgH(1f).toDp() })
                    .graphicsLayer {
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                        scaleX = zoom; scaleY = zoom
                        translationX = posX(); translationY = posY()
                    },
            ) else if (!liveOk) Dots(modifier = Modifier.align(Alignment.Center))
            if (live.videoError == null && bw > 0 && bh > 0) {
                // The live picture: the view stands for the whole window, placed and moved exactly like the still above
                // (by the GPU: pinching stays smooth); each frame is laid where its part of the window is by the view
                // itself, in the draw that shows it (LiveSurface), so a new part never appears where the old one was.
                androidx.compose.ui.viewinterop.AndroidView(
                    factory = { c -> LiveSurface(c, live).also { surfaceView = it; it.onPlaced = { placedTick++ } } },
                    modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                        .requiredSize(with(density) { imgW(1f).toDp() }, with(density) { imgH(1f).toDp() })
                        .graphicsLayer {
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
                            scaleX = zoom; scaleY = zoom
                            translationX = posX(); translationY = posY()
                            // Kept (its surface is how the live picture comes back) but hidden while still pictures stand in.
                            alpha = if (liveOk) 1f else 0f
                        },
                )
                // Behind it, the newest pixels of every part seen so far: refreshed when a new part has come in and now
                // and then while the picture plays, so moving past the part being sent shows the window as it is.
                // Only while the picture is looked at (lit screen, in front, no menu over it): nothing is read back for a
                // dark or hidden screen.
                LaunchedEffect(live, liveOk, looking, bw, bh) {
                    if (!liveOk || !looking) return@LaunchedEffect
                    val bdW = kotlin.math.min(bw, 960).coerceAtLeast(16)
                    val bdH = (bdW.toLong() * bh / bw).toInt().coerceAtLeast(16)
                    val bd = Backdrop(bdW, bdH)
                    frame = bd.seed(frame?.asAndroidBitmap())
                    var seenTick = -1
                    while (isActive) {
                        val sv = surfaceView
                        if (sv != null && placedTick != seenTick) delay(250)     // a few frames of the new part first
                        if (sv != null) runCatching { bd.take(sv) }.getOrNull()?.let { frame = it; seenTick = placedTick }
                        // Every 2 s while it plays; at once when another part has come in.
                        val until = android.os.SystemClock.uptimeMillis() + 2000
                        while (isActive && placedTick == seenTick && android.os.SystemClock.uptimeMillis() < until) delay(100)
                    }
                }
                // Which part to send, at what size: settled a moment after the view stops moving. Whole (zoom 1): all
                // of it at the dial's size. Zoomed: what is in view and a wide margin around it (so most moves stay
                // inside it and nothing has to change), at the dial's sharpness. Read through a flow, not as keys: a
                // key changing on every move of the finger made the whole screen compose again at every move.
                LaunchedEffect(live, w, h, bw, bh) {
                  snapshotFlow { Triple(zoom, pan, live.connected) }.collectLatest {
                    if (live.shown != null) delay(150)
                    fun even(v: Float) = (kotlin.math.round(v / 2f) * 2).toInt().coerceAtLeast(16)
                    if (zoom <= 1.01f) { live.requestVideo(null, even(imgW(1f)), even(imgH(1f))); return@collectLatest }
                    val per = imgW() / bw // dial pixels per window pixel now
                    val vx0 = ((0f - posX()) / per).coerceIn(0f, bw.toFloat()); val vx1 = ((w - posX()) / per).coerceIn(0f, bw.toFloat())
                    val vy0 = ((0f - posY()) / per).coerceIn(0f, bh.toFloat()); val vy1 = ((h - posY()) / per).coerceIn(0f, bh.toFloat())
                    if (vx1 - vx0 < 4f || vy1 - vy0 < 4f) return@collectLatest
                    val sharpness = kotlin.math.min(1f, per)
                    val cur = live.requestedRegion()
                    if (cur != null && cur.w > 0 && cur.x <= vx0 && cur.y <= vy0 && cur.x + cur.w >= vx1 && cur.y + cur.h >= vy1 &&
                        kotlin.math.abs(cur.outW.toFloat() / cur.w - sharpness) / sharpness < 0.2f) return@collectLatest
                    val mx = (vx1 - vx0) * 0.4f; val my = (vy1 - vy0) * 0.4f
                    val x0 = (vx0 - mx).coerceAtLeast(0f).toInt(); val x1 = (vx1 + mx).coerceAtMost(bw.toFloat()).toInt()
                    val y0 = (vy0 - my).coerceAtLeast(0f).toInt(); val y1 = (vy1 + my).coerceAtMost(bh.toFloat()).toInt()
                    live.requestVideo(intArrayOf(x0, y0, x1 - x0, y1 - y0), even((x1 - x0) * sharpness), even((y1 - y0) * sharpness))
                  }
                }
            }
            lastTap?.let { p ->
                LaunchedEffect(p) { delay(350); lastTap = null }
                Box(Modifier.graphicsLayer { translationX = p.x - 9.dp.toPx(); translationY = p.y - 9.dp.toPx() }.size(18.dp).clip(CircleShape).border(2.dp, T.c.accent, CircleShape))
            }
            // The drag being drawn: its way, and a ring where the button is held.
            val accent = T.c.accent
            if (dragPath.isNotEmpty()) androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val pts = dragPath
                for (i in 1 until pts.size) drawLine(accent, pts[i - 1], pts[i], strokeWidth = 3.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                drawCircle(accent, radius = 10.dp.toPx(), center = pts.last(), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                drawCircle(accent, radius = 3.dp.toPx(), center = pts.first())
            }
            // A mouse on the window: its place, one small ring of the same size at any zoom, from its first move (its
            // events say it is there, whatever the watch's device list calls it); gone with the last mouse.
            rememberDeskInput(onRemoved = { mouseAt.value = null })
            PointerRing({ mouseAt.value }, { mouseDown.value })
        }
        val hideTools = !chrome.shown
        if (!hideTools) TopFade()
        // Locked: only the lock (when it is up), and what went wrong if anything did.
        ChromeLock(chrome, whenShown = false) { shown -> app.prefs.cardLock = !shown; lockHint++ }
        // Locked: only what the wearer must know now (the window closed, an operation refused); how the link is doing
        // and hints wait for the tools.
        // Locking says what it means, once, under the lock.
        var lockNote by remember { mutableStateOf("") }
        LaunchedEffect(lockHint) {
            if (lockHint == 0) return@LaunchedEffect
            lockNote = if (locked) "Locked · every touch goes to the app" else ""
            delay(1600)
            lockNote = ""
        }
        // One line under the lock at a time: the lock's own note while it shows (1.6 s), then the message (never the
        // two drawn over each other).
        if (hideTools && status.isNotEmpty() && lockNote.isEmpty()) Text(
            status, style = T.t.tiny, color = T.c.yellow, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 36.dp, start = 40.dp, end = 40.dp).clip(CircleShape).background(Color(0xE6151518)).padding(horizontal = 8.dp, vertical = 2.dp),
        )
        // Unlocked: the lock, marking, and the window's name (or what just changed), in one dark capsule.
        // (It shares the top with the lone lock: the one coming waits for the one going, never both drawn at once.)
        androidx.compose.animation.AnimatedVisibility(!hideTools, Modifier.align(Alignment.TopCenter),
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(180, delayMillis = LOCK_SWAP_MS)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(LOCK_SWAP_MS))) {
        Row(
            Modifier.padding(top = 8.dp, start = 40.dp, end = 40.dp)
                .clip(CircleShape).background(Color(0xE6151518)).padding(start = 2.dp, end = 9.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF2E2E35))
                    .clickable {
                        Haptics.click(ctx)
                        chrome.toggle()
                        app.prefs.cardLock = !chrome.shown
                        lockHint++
                    },
                contentAlignment = Alignment.Center,
            ) { Icon(Ic.Unlock, "Lock and fold the tools", Modifier.size(11.dp), tint = T.c.text) }
            Spacer(Modifier.width(4.dp))
            // Mark up what is on screen for the agent.
            Box(
                Modifier.size(22.dp).clip(CircleShape).background(Color(0xFF2E2E35))
                    .clickable(enabled = frame != null || liveOk) {
                        Haptics.click(ctx)
                        val label = "${title.ifEmpty { "Window" }} window (card $cardId)"
                        if (!liveOk) frame?.let { f -> nav.go("mark", MarkArgs(f, label, store.lastSessionId, view = look.view())) }
                        // Live, the still picture is old: mark up the window as it is now.
                        else scope.launch {
                            runCatching {
                                val (_, bytes) = app.api.feed(jsonOf("op" to "card", "card" to cardId, "max" to listOf(1600, 1600), "quality" to 85))
                                bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
                            }.onFailure { status = store.describe(it) }.getOrNull()?.let { f -> frame = f; nav.go("mark", MarkArgs(f, label, store.lastSessionId, view = look.view())) }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) { Icon(Ic.Pencil, "Mark the picture", Modifier.size(11.dp), tint = T.c.text) }
            Spacer(Modifier.width(6.dp))
            var hint by remember { mutableStateOf("") }
            LaunchedEffect(lockHint) {
                if (lockHint == 0) return@LaunchedEffect
                hint = if (locked) "Locked · swipes go to the app" else "Unlocked · drag the picture"
                delay(1800)
                hint = ""
            }
            val text = hint.ifEmpty { shownStatus.ifEmpty { title.ifEmpty { "Window" } } }
            val tone = if (hint.isNotEmpty()) (if (locked) T.c.accent else T.c.text) else if (shownStatus.isEmpty()) T.c.text else T.c.yellow
            Text(text, style = T.t.tiny.copy(fontWeight = if (hint.isNotEmpty()) FontWeight.SemiBold else null), color = tone, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(5.dp))
            SignalDots(rememberSteadyLevel(linkLevel))
        }
        }
        // One slim capsule at the bottom edge, like the page viewer and the mark tools: more · type · back (unlocked only).
        if (!hideTools) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(58.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black))))
        androidx.compose.animation.AnimatedVisibility(!hideTools, Modifier.align(Alignment.BottomCenter), enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
        Row(
            Modifier.padding(bottom = 6.dp).height(26.dp).clip(CircleShape).background(Color(0xF0151518)).padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(Modifier.size(22.dp).clip(CircleShape).clickable { Haptics.tick(ctx); menu = true }, contentAlignment = Alignment.Center) {
                Icon(Ic.More, "More", Modifier.size(12.dp), tint = T.c.text)
            }
            Box(Modifier.size(22.dp).clip(CircleShape).clickable { Haptics.tick(ctx); keys = true }, contentAlignment = Alignment.Center) {
                Icon(Ic.Keys, "Keys", Modifier.size(12.dp), tint = T.c.text)
            }
            Row(
                Modifier.height(20.dp).clip(CircleShape).background(T.c.accent).clickable { Haptics.click(ctx); typing("Type into the window", null) }.padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Ic.Keyboard, null, Modifier.size(11.dp), tint = T.c.onAccent)
                Spacer(Modifier.width(3.dp))
                Text("Type", style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.onAccent)
            }
            if (kind == "web") Box(Modifier.size(22.dp).clip(CircleShape).clickable { Haptics.tick(ctx); act(jsonOf("op" to "back", "card" to cardId)) }, contentAlignment = Alignment.Center) {
                Icon(Ic.Back, "Back", Modifier.size(12.dp), tint = T.c.text)
            }
        }
        }
        if (lockNote.isNotEmpty() && hideTools) Text(
            lockNote, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 36.dp).clip(CircleShape).background(Color(0xE6151518)).padding(horizontal = 8.dp, vertical = 2.dp),
        )
        if (over) Column(
            Modifier.fillMaxSize().background(Color(0xD0000000)).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("The window closed", style = T.t.title, color = T.c.text)
            Spacer(Modifier.height(9.dp))
            PillButton("Back", icon = Ic.Back) { nav.back() }
        }
    }
}

/** The window input that may go over the live picture's socket (gateway live.ts / hands.ts HANDS_OPS). */
private val LIVE_INPUT = setOf("pointer", "key", "text")

/** The live window's picture: a TextureView whose surface the stream decodes into (moved and scaled with the view). */
private class LiveSurface(context: android.content.Context, private val live: io.ocwatch.app.net.LiveStream) : android.view.TextureView(context) {
    private var surface: android.view.Surface? = null
    /** The part of the window the frame on the surface shows; the view itself stands for the whole window. */
    var placed: io.ocwatch.app.net.LiveStream.Region? = null; private set
    /** Told (on the main thread) when a frame of another part has just been put in its place. */
    var onPlaced: (() -> Unit)? = null

    /**
     * Lays the frame's part where it is in the window: the view covers the whole window, so its size and place never
     * change with the part being sent, and only this transform does, in the same draw as the frame it is for.
     */
    private fun place() {
        val r = placed ?: return
        if (width <= 0 || height <= 0 || r.winW <= 0 || r.winH <= 0) return
        val m = android.graphics.Matrix()
        m.setScale(r.w.toFloat() / r.winW, r.h.toFloat() / r.winH)
        m.postTranslate(r.x.toFloat() / r.winW * width, r.y.toFloat() / r.winH * height)
        setTransform(m)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        place()
    }

    init {
        isClickable = false
        isFocusable = false
        isOpaque = false
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, width: Int, height: Int) {
                surface = android.view.Surface(st).also { live.setSurface(it) }
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, width: Int, height: Int) {}
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                live.setSurface(null)
                surface?.release(); surface = null
                return true
            }
            // Called as the newest frame is taken for the draw that shows it: its part is placed in that same draw.
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {
                val r = live.regionOfFrame(st.timestamp) ?: live.shown ?: return
                if (r == placed) return
                placed = r
                place()
                onPlaced?.invoke()
            }
        }
    }
}

/**
 * What stands behind the live picture where it does not reach (the view moved past the part being sent): the newest
 * pixels seen there, not the still from when the window was opened, which showed old content at every edge until the
 * new part came (2026-12-04, the user: 残影). Two pictures, drawn one into the other, so the one on screen is never
 * written while it is drawn.
 */
private class Backdrop(val w: Int, val h: Int) {
    private var front = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    private var back = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    private val shot = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    private val all = android.graphics.Rect(0, 0, w, h)
    private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)

    /** Starts from a picture of the whole window (a still), laid over all of it. */
    fun seed(still: android.graphics.Bitmap?): androidx.compose.ui.graphics.ImageBitmap {
        if (still != null) android.graphics.Canvas(front).drawBitmap(still, null, all, paint)
        return front.asImageBitmap()
    }

    /** Lays what the live view shows now over what was seen before; null when it shows nothing yet. */
    fun take(view: LiveSurface): androidx.compose.ui.graphics.ImageBitmap? {
        val r = view.placed ?: return null
        if (!view.isAvailable || r.winW <= 0 || r.winH <= 0) return null
        shot.eraseColor(0)
        view.getBitmap(shot)
        val c = android.graphics.Canvas(back)
        c.drawBitmap(front, 0f, 0f, null)
        // The frame is drawn the way the view draws it (its part, in place) when the copy keeps the transform;
        // else it fills the copy, and goes where its part is.
        val dst = android.graphics.RectF(r.x.toFloat() / r.winW * w, r.y.toFloat() / r.winH * h, (r.x + r.w).toFloat() / r.winW * w, (r.y + r.h).toFloat() / r.winH * h)
        if (keepsTransform(r)) c.drawBitmap(shot, 0f, 0f, null) else c.drawBitmap(shot, null, dst, paint)
        val t = front; front = back; back = t
        return front.asImageBitmap()
    }

    /** Whether the copy came with the part in its place (the corner outside it left clear) rather than stretched. */
    private fun keepsTransform(r: io.ocwatch.app.net.LiveStream.Region): Boolean {
        if (r.x == 0 && r.y == 0 && r.w >= r.winW && r.h >= r.winH) return true          // the whole window: alike either way
        val px = if (r.x > 0) 0 else w - 1
        val py = if (r.y > 0) 0 else h - 1
        return android.graphics.Color.alpha(shot.getPixel(px, py)) == 0
    }
}


/** What was copied from a window on the watch: pasted into this window or another (the watch's own clipboard). */
/**
 * The key pad's operations, done one after another in the order they were pressed (a paste's text is all in before the
 * Enter pressed after it), on the app's own scope.
 */
object KeyQueue {
    /** One press: what it does, what is undone if it is dropped before it ran, and whether it is a paste. */
    private class Op(val run: suspend () -> Unit, val dropped: () -> Unit, val paste: Boolean)
    private val ops = kotlinx.coroutines.channels.Channel<Op>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private var running = false

    /** Drops what was pressed after an operation that failed half-way (an Enter after a paste that broke off). */
    fun abandon(keepPastes: Boolean = false) {
        val kept = ArrayList<Op>()
        while (true) {
            val o = ops.tryReceive().getOrNull() ?: break
            if (keepPastes && o.paste) kept += o else { Held.off(o); runCatching { o.dropped() } }
        }
        kept.forEach { ops.trySend(it) }
    }

    fun send(scope: kotlinx.coroutines.CoroutineScope, dropped: () -> Unit = {}, paste: Boolean = false, op: suspend () -> Unit) {
        synchronized(this) {
            if (!running) {
                running = true
                scope.launch { for (o in ops) { runCatching { o.run() }; Held.off(o) } }
            }
        }
        // The app does not end itself while keys are on their way (App.leave).
        ops.trySend(Op(op, dropped, paste).also { Held.on(it) })
    }
}

object WindowClipboard {
    /** One thing copied: its text (perhaps edited since) and when it was copied. */
    data class Entry(val text: String, val at: Long)

    /** What 粘贴 types. */
    var text by mutableStateOf("")
    /** What was copied, newest first (kept on the watch, also across restarts). */
    val history = androidx.compose.runtime.mutableStateListOf<Entry>()
    /** Copies and pastes waiting or under way (in any window; they run one after another, in order). */
    var pending by androidx.compose.runtime.mutableIntStateOf(0)
    val busy: Boolean get() = pending > 0
    /** A paste of several lines into a terminal waiting for its second tap: when, of exactly what, into which window. */
    data class Armed(val at: Long, val text: String, val session: Long)
    var armed: Armed? = null
    /** The key pad open now (one opening of it, for one window behind one card): 0 when none is. */
    @Volatile var session = 0L
    private var store: android.content.SharedPreferences? = null
    private const val MOST = 30
    private const val LONGEST = 100_000

    fun load(context: android.content.Context) {
        if (store != null) return
        val sp = context.applicationContext.getSharedPreferences("ocw-clipboard", android.content.Context.MODE_PRIVATE)
        store = sp
        runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(sp.getString("history", "[]")!!).arr.mapNotNull { it.obj }
                .forEach { history.add(Entry(it["text"].text, it["at"].long)) }
        }
        text = sp.getString("current", null) ?: history.firstOrNull()?.text ?: ""
    }

    private fun save() {
        val all = kotlinx.serialization.json.JsonArray(history.map { jsonOf("text" to it.text, "at" to it.at) })
        store?.edit()?.putString("history", all.toString())?.putString("current", text)?.apply()
    }

    /** Copied just now: on top (once: the same text again moves up), and what 粘贴 types. Returns what was kept. */
    fun copied(new: String): String {
        val t = keep(new)
        history.removeAll { it.text == t }
        history.add(0, Entry(t, System.currentTimeMillis()))
        while (history.size > MOST) history.removeAt(history.lastIndex)
        text = t
        save()
        return t
    }

    /** At most [LONGEST] characters, never half a character. */
    private fun keep(t: String): String {
        if (t.length <= LONGEST) return t
        var end = LONGEST
        if (Character.isHighSurrogate(t[end - 1])) end--
        return t.substring(0, end)
    }

    fun use(e: Entry) { text = e.text; save() }

    /** Changes an entry; false (nothing changed) when the new text is longer than the watch keeps. */
    fun edit(e: Entry, new: String): Boolean {
        val i = history.indexOf(e)
        if (i < 0 || new.isEmpty()) return true
        if (new.length > LONGEST) return false
        history[i] = e.copy(text = new)
        if (text == e.text) text = new
        save()
        return true
    }

    fun forget(e: Entry) {
        history.remove(e)
        if (text == e.text) text = history.firstOrNull()?.text ?: ""
        save()
    }

    fun clear() { history.clear(); text = ""; save() }
}

private val TERMINALS = listOf("terminal", "终端", "kitty", "alacritty", "konsole", "xterm", "tilix", "wezterm", "foot", "terminator", "ghostty", "urxvt", "st-")

/**
 * The keys a desktop needs, for the window under it: copy and paste that work in every program (a terminal's are
 * Ctrl+Shift+C/V, everyone else's Ctrl+C/V: neither is guessed), Enter, Backspace, Tab, Esc, the arrows and page keys,
 * undo, select all, line start and end. A key goes at once and the pad stays, so a key can be pressed again. No Delete
 * (2026-12-21, the user): Backspace takes text out, and beside it Delete was only a key to hit by mistake.
 *
 * Copy takes the text selected in the window (a long-press drag selects): the X selection holds it in any program; with
 * nothing selected, the program's own copy key and then its clipboard. Paste types that text into the window (the same
 * in a terminal, an editor or a page), also into another window than the one it came from.
 */
@Composable
internal fun KeyPad(cardId: String, program: String, title: String, window: Long, onClose: () -> Unit, act: (JsonObject) -> Unit) {
    val app = LocalApp.current
    val store = app.store
    // A terminal is known by its program (what the PC says runs it), never by a page or document title that happens to
    // say "terminal"; only a window whose program is not known is judged by its title.
    val terminal = (program.ifEmpty { title }).lowercase().let { name -> TERMINALS.any { name.contains(it) } }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(note) { if (note.isNotEmpty()) { delay(2200); note = "" } }
    val ctx = LocalContext.current
    remember { WindowClipboard.load(ctx); 0 }
    var page by rememberSaveable { mutableStateOf("keys") }
    BackHandler(enabled = page == "clips") { page = "keys" }
    // This opening of the pad, for the window behind the card now: a confirmation belongs to it alone, and is void once the
    // pad closes or another window takes the card's place (a paste still queued then neither sets nor uses one).
    val session = remember(cardId, window) { System.nanoTime() }
    DisposableEffect(session) {
        WindowClipboard.session = session
        WindowClipboard.armed = null
        onDispose { if (WindowClipboard.session == session) WindowClipboard.session = 0L; WindowClipboard.armed = null }
    }

    /** Pressed in a pad that is gone, or for a window that is no longer behind the card: not done (its keys were for that one). */
    fun stale() = WindowClipboard.session != session
    /** Checked before each request that puts something into the window: a window changed half-way stops it there. */
    class Changed : Exception()
    fun still() { if (stale()) throw Changed() }
    fun key(k: String) = KeyQueue.send(store.scope) {
        if (stale()) { note = "The window changed; the keys were not sent"; return@send }
        // A key pressed after "再点一次粘贴" is the wearer's own choice (the note says nothing was pasted): it goes, and
        // the paste waiting for its second tap is given up (a later paste asks again).
        WindowClipboard.armed = null
        runCatching { app.api.feed(jsonOf("op" to "key", "card" to cardId, "key" to k)) }.onFailure { note = store.describe(it) }
    }
    /** The window's clipboard: its text, and whether the PC cut it (over a million characters: its length unknown). */
    suspend fun clip(): Pair<String, Boolean> =
        app.api.feed(jsonOf("op" to "clipboard", "card" to cardId, "action" to "get")).first.let { it["text"].text to it["cut"].bool }
    val busy = WindowClipboard.busy
    // Copy and paste run on the app's own scope: leaving the pad does not cut them off half-way (a mark left in the
    // PC's clipboard, half a paste).
    val work = store.scope
    // Every press is done, in order (none is dropped because another is under way): the queue sees to the order.
    fun copy() {
        WindowClipboard.pending++
        KeyQueue.send(work, dropped = { WindowClipboard.pending-- }) {
            try {
                if (stale()) { KeyQueue.abandon(); note = "The window changed; nothing was copied"; return@send }
                // The program's own copy (its key: a terminal's is Ctrl+Shift+C), seen by its clipboard changing. The
                // clipboard is only read, never written: nothing of the PC's clipboard is ever overwritten here.
                val before = clip().first
                still()
                app.api.feed(jsonOf("op" to "key", "card" to cardId, "key" to if (terminal) "ctrl+shift+c" else "ctrl+c"))
                var text = before
                var cut = false
                for (i in 0 until 12) {
                    delay(150)
                    val (t, c) = clip()
                    // Read for a window that is no longer the one: what it says is not this copy's.
                    still()
                    text = t; cut = c
                    if (text != before) break
                }
                still()
                when {
                    text != before && text.isNotEmpty() -> {
                        val kept = WindowClipboard.copied(text)
                        // Longer than the watch keeps (or than the PC hands out): said, with how much was kept.
                        note = when {
                            cut -> "The text was not read whole (too long or too slow); the first ${kept.length} characters were kept"
                            kept.length < text.length -> "Too long; the first ${kept.length} characters were kept (of ${text.length})"
                            else -> "Copied ${text.length} characters"
                        }
                    }
                    // Nothing changed: no copy can be told to have happened (nothing selected, or the program did not
                    // copy); never reported as one, and what was pressed after it (a paste of it) is not done.
                    else -> { KeyQueue.abandon(); note = "Nothing copied: hold and drag to select the text first (the keys after it were dropped)" }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Changed) {
                KeyQueue.abandon()
                note = "The window changed; nothing was copied"
            } catch (e: Exception) {
                KeyQueue.abandon()
                note = store.describe(e)
            } finally { WindowClipboard.pending-- }
        }
    }
    /** Pastes [picked] (a clipboard entry), else what 粘贴 types when its turn comes (a copy just before it counts). */
    fun paste(picked: String? = null) {
        // When it was pressed: a confirmation counts only if pressed after the warning was shown.
        val pressedAt = android.os.SystemClock.uptimeMillis()
        WindowClipboard.pending++
        KeyQueue.send(work, dropped = { WindowClipboard.pending-- }, paste = true) {
            val own = picked ?: WindowClipboard.text
            // A paste that does not paste (refused, or waiting for its second tap) takes with it what was pressed after
            // it: an Enter must never run what happened to be in the line instead.
            var sent = false
            try {
                runCatching {
                    if (stale()) { note = "The window changed; nothing was pasted"; return@runCatching }
                    // Decided when its turn comes, with the very text that would go in (nothing copied on the watch:
                    // what is on the PC's clipboard, read for this): several lines into a terminal may run as they
                    // arrive (a shell without bracketed paste), so that text goes only on a second tap within 3 s.
                    val fromPc = own.isEmpty() && terminal
                    val (text, cut) = if (fromPc) clip() else own to false
                    // A terminal gets only text that was checked whole: what the PC could not hand over whole is not sent.
                    if (fromPc && cut) { note = "The PC's clipboard was too long or not read whole; nothing was pasted"; return@runCatching }
                    if (fromPc && text.isEmpty()) { note = "The clipboard is empty"; return@runCatching }
                    if (terminal && text.any { it == '\n' || it == '\r' }) {
                        // The pad it was pressed in is gone (or now shows another window): nothing goes, nothing is armed.
                        if (WindowClipboard.session != session) { note = "The window changed; nothing was pasted"; return@runCatching }
                        // Which window is behind the card is not known right now (the live link is down): several lines
                        // go into a terminal only once it is known again.
                        if (window == 0L) { note = "The live link dropped; several lines are not pasted"; return@runCatching }
                        val a = WindowClipboard.armed
                        val now = android.os.SystemClock.uptimeMillis()
                        if (a == null || a.text != text || a.session != session || now - a.at > 3000 || pressedAt <= a.at) {
                            WindowClipboard.armed = WindowClipboard.Armed(now, text, session)
                            note = "Several lines: a terminal may run them one by one; tap again to paste"
                            return@runCatching
                        }
                        WindowClipboard.armed = null
                    }
                    if (own.isEmpty() && !terminal) {
                        // Nothing copied on the watch: the program's own paste (what was copied on the PC).
                        still()
                        app.api.feed(jsonOf("op" to "key", "card" to cardId, "key" to "ctrl+v"))
                        note = "The PC's clipboard was pasted"; sent = true
                        return@runCatching
                    }
                    // A terminal with nothing copied on the watch: the PC's clipboard text as just read and checked goes in
                    // like the watch's own (typed when it is one plain line), never "whatever the clipboard holds now".
                    if (text.any { it < ' ' || it == '\u007f' }) {
                        // Typed in, a control character is a key (a line break Enter, a tab Tab, a backspace Backspace,
                        // Esc...): it would change the text or send it. The program's own paste instead (its clipboard,
                        // then its paste key): the text goes in as text, as it is.
                        still()
                        app.api.feed(jsonOf("op" to "clipboard", "card" to cardId, "action" to "set", "text" to text))
                        still()
                        app.api.feed(jsonOf("op" to "key", "card" to cardId, "key" to if (terminal) "ctrl+shift+v" else "ctrl+v"))
                        // Said as what it is: the text handed over by the program's paste key (a program whose paste key is
                        // another one, such as Emacs, does not take it this way).
                        note = "Pasted with ${if (terminal) "Ctrl+Shift+V" else "Ctrl+V"}, ${text.length} characters"; sent = true
                        return@runCatching
                    }
                    // Typed in, in order, a piece at a time (the feed takes at most 20 000 characters a request).
                    var at = 0
                    while (at < text.length) {
                        var end = minOf(text.length, at + 4000)
                        if (end < text.length && Character.isHighSurrogate(text[end - 1])) end-- // never half a character
                        still()
                        app.api.feed(jsonOf("op" to "text", "card" to cardId, "text" to text.substring(at, end)))
                        at = end
                    }
                    note = "Pasted ${text.length} characters"; sent = true
                }.onFailure {
                    // Part of the text may be in: nothing pressed after it runs (an Enter would run half a command).
                    KeyQueue.abandon()
                    note = if (it is Changed) "The window changed; the paste stopped half way and the keys after it were dropped" else "The paste broke off and the keys after it were dropped: look at what is in the window"
                }
                // Everything pressed before the warning showed goes, pastes too: only a tap made after it confirms.
                if (!sent) KeyQueue.abandon()
            } finally { WindowClipboard.pending-- }
        }
    }
    if (page == "clips") {
        ClipboardPage(onPaste = { e -> WindowClipboard.use(e); paste(e.text); page = "keys" }, onBack = { page = "keys" })
        return
    }
    // What happened last (or is happening); else the clipboard, one tap away. Pinned at the bottom of the dial, above a
    // soft fade: the keys scroll under it, it never scrolls away (2026-11-29, the user: the copied text must stay in view).
    val status: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        val clipped = WindowClipboard.text
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp)
            .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(androidx.compose.ui.graphics.Color.Transparent, T.c.bg.copy(alpha = 0.92f), T.c.bg))))
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp).widthIn(max = 124.dp), contentAlignment = Alignment.Center) {
            when {
                busy -> Dots(modifier = Modifier.size(28.dp, 6.dp))
                note.isNotEmpty() -> Text(note, style = T.t.tiny, color = T.c.accent, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(T.c.surface).padding(horizontal = 10.dp, vertical = 4.dp))
                else -> Row(
                    Modifier.clip(CircleShape).background(T.c.surface).focusRing(CircleShape).clickable { Haptics.tick(ctx); page = "clips" }
                        .padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.Paste, "Clipboard", Modifier.size(11.dp), tint = T.c.accent)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (clipped.isEmpty()) "Clipboard" else clipped.replace('\n', ' ').trim(),
                        style = T.t.tiny, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    Icon(Ic.Forward, null, Modifier.size(10.dp), tint = T.c.muted)
                }
            }
        }
    }
    ListScreen(overlay = status) { lc ->
        item {
            Text("Keys", style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, modifier = morph(lc.spec).fillMaxWidth())
        }
        // Three to a row (the round edge cuts a fourth), the arrows as a cross; every key the same round cap.
        item {
            KeyRow(morph(lc.spec)) {
                KeyCap(Ic.Copy, "Copy", accent = true) { copy() }
                KeyCap(Ic.Paste, "Paste", accent = true) { paste() }
                KeyCap(Ic.Enter, "Enter") { key("Return") }
            }
        }
        item {
            KeyRow(morph(lc.spec)) {
                KeyCap(Ic.Backspace, "Backspace") { key("BackSpace") }
                KeyCap(Ic.Tab, "Tab") { key("Tab") }
                KeyCap("Esc", "Esc") { key("Escape") }
            }
        }
        item {
            KeyRow(morph(lc.spec)) {
                KeyCap(Ic.PageUp, "PgUp") { key("Prior") }
                KeyCap(Ic.Up, null) { key("Up") }
                KeyCap(Ic.PageDown, "PgDn") { key("Next") }
            }
        }
        item {
            KeyRow(morph(lc.spec)) {
                KeyCap(Ic.Back, null) { key("Left") }
                KeyCap(Ic.Down, null) { key("Down") }
                KeyCap(Ic.Forward, null) { key("Right") }
            }
        }
        // A terminal's Ctrl+A moves to the line's start and Ctrl+Z stops the program: there, its own keys instead.
        item {
            KeyRow(morph(lc.spec)) {
                if (!terminal) {
                    KeyCap(Ic.SelectAll, "Select all") { key("ctrl+a") }
                    KeyCap(Ic.Undo, "Undo") { key("ctrl+z") }
                    KeyCap(Ic.Redo, "Redo") { key("ctrl+shift+z") }
                } else {
                    KeyCap("^C", "Stop") { key("ctrl+c") }
                    KeyCap("^D", "Exit") { key("ctrl+d") }
                    KeyCap("^L", "Clear") { key("ctrl+l") }
                }
            }
        }
        item {
            KeyRow(morph(lc.spec)) {
                KeyCap(Ic.Home, "Line start") { key("Home") }
                KeyCap(Ic.End, "Line end") { key("End") }
            }
        }
        if (!swipeClosesMenus) item { Item("Back to the window", icon = Ic.Back, tint = T.c.muted, modifier = morph(lc.spec)) { onClose() } }
        item { Spacer(Modifier.height(44.dp)) }     // room under the pinned line: the last row is never hidden by it
    }
}

@Composable
private fun KeyRow(modifier: Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.Top, content = content,
    )
}

/** A key: a round cap with its sign (an icon, or a short word: Esc, ^C), its name under it (none for the arrows). */
@Composable
private fun KeyCap(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String?, accent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    KeyCapBase(label, accent, enabled, onClick) { tint -> Icon(icon, label, Modifier.size(17.dp), tint = tint) }

@Composable
private fun KeyCap(sign: String, label: String?, accent: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) =
    KeyCapBase(label, accent, enabled, onClick) { tint -> Text(sign, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = tint, maxLines = 1) }

@Composable
private fun KeyCapBase(label: String?, accent: Boolean, enabled: Boolean, onClick: () -> Unit, sign: @Composable (Color) -> Unit) {
    val ctx = LocalContext.current
    val tint = if (accent) T.c.onAccent else T.c.text
    Column(Modifier.width(56.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(40.dp).graphicsLayer { alpha = if (enabled) 1f else 0.45f }.clip(CircleShape)
                .background(if (accent) T.c.accent else T.c.surfaceHi)
                .clickable(enabled = enabled) { Haptics.tick(ctx); onClick() },
            contentAlignment = Alignment.Center,
        ) { sign(tint) }
        if (label != null) {
            Spacer(Modifier.height(3.dp))
            Text(label, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        }
    }
}


/**
 * What was copied on the watch, newest first, like a phone keyboard's clipboard: tap one to paste it into the window,
 * ✎ to change it (it is pasted as changed), swipe left to forget it. The one 粘贴 types is marked.
 */
@Composable
private fun ClipboardPage(onPaste: (WindowClipboard.Entry) -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    /** The one being changed, by when it was copied. */
    var editing by rememberSaveable { androidx.compose.runtime.mutableLongStateOf(0L) }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(note) { if (note.isNotEmpty()) { delay(2600); note = "" } }
    val edit = rememberTextInput(raw = true) { new ->
        WindowClipboard.history.firstOrNull { it.at == editing }?.let { if (!WindowClipboard.edit(it, new)) note = "Too long: 100000 characters at most, nothing saved" }
    }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(2500); confirm = false } }
    val items = WindowClipboard.history
    ListScreen { lc ->
        item { Heading("Clipboard", sub = note.ifEmpty { if (items.isEmpty()) "What you copy stays here" else "Tap one to paste · ✎ to change it · swipe to delete" }, modifier = morph(lc.spec)) }
        items(items.size, key = { "c" + items[it].at + "-" + items[it].text.hashCode() }) { i ->
            val e = items[i]
            SwipeRow("Delete", Ic.Trash, onAction = { WindowClipboard.forget(e) }, modifier = morph(lc.spec)) {
                ClipRow(e, current = e.text == WindowClipboard.text, onTap = { Haptics.click(ctx); onPaste(e) }, onEdit = { editing = e.at; edit("Change the clip", e.text) })
            }
        }
        if (items.isNotEmpty()) item {
            Item(
                if (confirm) "Tap again to empty it" else "Empty the clipboard", icon = Ic.Trash, tint = T.c.red, titleColor = if (confirm) T.c.red else T.c.text,
                modifier = morph(lc.spec),
            ) { if (!confirm) confirm = true else { WindowClipboard.clear(); confirm = false } }
        }
        item { Item("Back to the keys", icon = Ic.Back, tint = T.c.muted, modifier = morph(lc.spec)) { onBack() } }
    }
}

@Composable
private fun ClipRow(e: WindowClipboard.Entry, current: Boolean, onTap: () -> Unit, onEdit: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(22.dp)).background(T.c.surface).clickable { onTap() }
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The one 粘贴 types: an accent bar at its side.
        Box(Modifier.size(width = 3.dp, height = 26.dp).clip(CircleShape).background(if (current) T.c.accent else Color.Transparent))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(e.text.replace('\n', ' ').trim(), style = T.t.body, color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${e.text.length} characters · ${relativeTime(e.at)}", style = T.t.tiny, color = if (current) T.c.accent else T.c.muted, maxLines = 1)
        }
        Box(Modifier.size(30.dp).clip(CircleShape).background(T.c.surfaceHi).clickable { onEdit() }, contentAlignment = Alignment.Center) {
            Icon(Ic.Pencil, "Change", Modifier.size(13.dp), tint = T.c.text)
        }
    }
}

/**
 * A key of a paired keyboard as the feed's input: ("text", "x") for a character typed plainly, ("key", "ctrl+shift+Left")
 * for keys and chords (X key names, as the key pad sends them); null for a modifier on its own.
 */
internal fun hardwareKey(e: android.view.KeyEvent): Pair<String, String>? {
    val named = when (e.keyCode) {
        android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> "Return"
        android.view.KeyEvent.KEYCODE_DEL -> "BackSpace"
        android.view.KeyEvent.KEYCODE_FORWARD_DEL -> "Delete"
        android.view.KeyEvent.KEYCODE_TAB -> "Tab"
        android.view.KeyEvent.KEYCODE_ESCAPE -> "Escape"
        android.view.KeyEvent.KEYCODE_DPAD_LEFT -> "Left"
        android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> "Right"
        android.view.KeyEvent.KEYCODE_DPAD_UP -> "Up"
        android.view.KeyEvent.KEYCODE_DPAD_DOWN -> "Down"
        android.view.KeyEvent.KEYCODE_MOVE_HOME -> "Home"
        android.view.KeyEvent.KEYCODE_MOVE_END -> "End"
        android.view.KeyEvent.KEYCODE_PAGE_UP -> "Prior"
        android.view.KeyEvent.KEYCODE_PAGE_DOWN -> "Next"
        android.view.KeyEvent.KEYCODE_INSERT -> "Insert"
        android.view.KeyEvent.KEYCODE_SPACE -> "space"
        in android.view.KeyEvent.KEYCODE_F1..android.view.KeyEvent.KEYCODE_F12 -> "F" + (e.keyCode - android.view.KeyEvent.KEYCODE_F1 + 1)
        else -> null
    }
    val chord = e.isCtrlPressed || e.isAltPressed || e.isMetaPressed
    val ch = e.unicodeChar
    if (!chord && named == null && ch != 0 && !Character.isISOControl(ch)) return "text" to String(Character.toChars(ch))
    if (!chord && named == "space") return "text" to " "
    val base = named ?: e.getUnicodeChar(0).takeIf { it != 0 && !Character.isISOControl(it) }?.let { String(Character.toChars(it)) } ?: return null
    val mods = buildList {
        if (e.isCtrlPressed) add("ctrl")
        if (e.isAltPressed) add("alt")
        if (e.isMetaPressed) add("super")
        if (e.isShiftPressed && (named != null || chord)) add("shift")
    }
    return "key" to (mods + base).joinToString("+")
}
