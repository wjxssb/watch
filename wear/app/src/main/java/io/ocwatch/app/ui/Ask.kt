package io.ocwatch.app.ui

import androidx.compose.ui.layout.onGloballyPositioned
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import kotlin.math.roundToInt

/** A piece of text the wearer picked out to ask about, and where it came from. */
data class Quote(val text: String, val source: String = "", val origin: String = "") // origin: the screen (navigation entry) it was picked on

val LocalAskToolbar = staticCompositionLocalOf<AskToolbar?> { null }

/** Names where text selected on the current screen comes from ("这段对话", a file, a site), for the quote. */
@Composable
fun QuoteSource(name: String) {
    val t = LocalAskToolbar.current
    // Recorded for this navigation entry only, removed with it: text on a screen that names nothing is quoted
    // without a source, never with another screen's.
    val entry = (androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner.current as? androidx.navigation.NavBackStackEntry)?.id ?: return
    androidx.compose.runtime.DisposableEffect(t, entry, name) {
        t?.sources?.put(entry, name)
        onDispose { t?.sources?.remove(entry, name) }
    }
}

/**
 * Selecting text anywhere (answers, code, documents, pages read) shows one small capsule, "↪ 问问 OpenCode",
 * instead of the system Copy / Select all bar; it takes the selection straight into a new message as a quote.
 * (Compose asks this provider to show the selection menu; it stays shown until the menu is closed.)
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
class AskToolbar : androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider {
    var menu by mutableStateOf<androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider?>(null)
        private set
    private var open: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    /** Each screen's name for its text, by navigation entry: the quote takes the one of the screen it came from. */
    val sources = java.util.concurrent.ConcurrentHashMap<String, String>()

    override suspend fun showTextContextMenu(dataProvider: androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider) {
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        open = done
        menu = dataProvider
        try {
            done.await()
        } finally {
            if (open === done) { menu = null; open = null }
        }
    }

    fun close() {
        open?.complete(Unit)
        menu = null
        open = null
    }

    /** The selected text, through the selection's own Copy (which is how selection hands text out). */
    fun take(context: android.content.Context): String? {
        val data = menu?.data() ?: return null
        val copy = data.components.filterIsInstance<androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem>()
            .firstOrNull { it.key == androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys.CopyKey } ?: return null
        copy.onClick(object : androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession { override fun close() = this@AskToolbar.close() })
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return null
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        close()
        return text?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** The capsule next to the selection; tapping it opens a message with the selection quoted. */
@Composable
fun BoxScope.AskCapsule(toolbar: AskToolbar, sourceOf: () -> String?, onAsk: (Quote) -> Unit) {
    val menu = toolbar.menu ?: return
    val ctx = LocalContext.current
    val density = LocalDensity.current
    var coords by androidx.compose.runtime.remember { mutableStateOf<androidx.compose.ui.layout.LayoutCoordinates?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().onGloballyPositioned { coords = it }) {
        val c = coords ?: return@BoxWithConstraints
        val rect = runCatching { menu.contentBounds(c) }.getOrNull() ?: return@BoxWithConstraints
        val w = with(density) { maxWidth.toPx() }
        val h = with(density) { maxHeight.toPx() }
        val pillW = with(density) { 58.dp.toPx() }
        val pillH = with(density) { 24.dp.toPx() }
        val gap = with(density) { 4.dp.toPx() }
        // Above the selection (the handles hang below it), unless that would run into the top of the dial.
        val above = rect.top - gap - pillH > h * 0.12f
        val y = if (above) rect.top - gap - pillH else (rect.bottom + with(density) { 22.dp.toPx() }).coerceAtMost(h * 0.86f - pillH)
        val x = (rect.center.x - pillW / 2).coerceIn(w * 0.12f, w * 0.88f - pillW)
        Row(
            Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .height(24.dp).widthIn(min = 52.dp)
                .clip(CircleShape).background(Color(0xF02A2A31))
                .clickable {
                    Haptics.click(ctx)
                    val entry = sourceOf()
                    // Which selection this is: the screen and where on it (two equal passages are two quotes).
                    val origin = entry?.let { "$it@${rect.left.roundToInt()},${rect.top.roundToInt()}" }.orEmpty()
                    toolbar.take(ctx)?.let { onAsk(Quote(it, entry?.let { e -> toolbar.sources[e] }.orEmpty(), origin = origin)) }
                }
                .padding(horizontal = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Ic.Reply, null, Modifier.size(11.dp), tint = T.c.accent)
            Spacer(Modifier.width(4.dp))
            Text("问问", style = T.t.tiny.copy(fontSize = T.t.tiny.fontSize * 0.95f, fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1)
        }
    }
}


/** The message quotes and images are being gathered into, observed by the "↪ n · 去问" capsule. */
object AskState {
    var target by mutableStateOf<ComposeArgs?>(null)

    fun gather(sessionId: String?): ComposeArgs = Drafts.forSession(sessionId).also { target = it }

    private var last: Pair<Quote, String?>? = null
    private var lastAt = 0L

    /**
     * The same selection on the same screen, for the same conversation, again within a second and a half: a
     * double tap, not a second quote. Anything else (other screen, other file, other conversation) is kept.
     */
    fun isRepeat(q: Quote, sessionId: String?): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        val key = q to sessionId
        val repeat = q.origin.isNotEmpty() && key == last && now - lastAt < 1500
        last = key; lastAt = now
        return repeat
    }
}

/**
 * While quotes or images are gathered (and not yet asked), a small capsule at the top: how many, and the way to
 * the composer. The wearer can keep reading and picking out more before asking.
 */
@Composable
fun BoxScope.GatheredCapsule(onOpen: (ComposeArgs) -> Unit) {
    val t = AskState.target ?: return
    val n = t.draft.quotes.size + t.draft.files.size
    if (n == 0 || t.sent || t.sending || t.onScreen || t.draft.editors > 0) return
    val ctx = LocalContext.current
    Row(
        Modifier.align(Alignment.TopCenter).padding(top = 24.dp).height(24.dp).clip(CircleShape).background(Color(0xF02A2A31))
            .clickable { Haptics.click(ctx); onOpen(t) }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Ic.Reply, null, Modifier.size(11.dp), tint = T.c.accent)
        Spacer(Modifier.width(4.dp))
        Text("$n · 去问", style = T.t.tiny.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1)
    }
}

/** A quote as a small card: the arrow and one line, nothing more (a watch has no room for paragraphs). */
@Composable
fun QuoteCard(q: Quote, modifier: Modifier = Modifier, onRemove: (() -> Unit)? = null) {
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF2A2A31)).padding(start = 7.dp, end = if (onRemove != null) 2.dp else 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Ic.Reply, null, Modifier.size(11.dp), tint = T.c.muted)
        Spacer(Modifier.width(5.dp))
        Text(
            q.text.replace(Regex("\\s+"), " "), style = T.t.tiny, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (onRemove != null) Box(Modifier.size(22.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(Ic.Close, "移除", Modifier.size(11.dp), tint = T.c.muted)
        }
    }
}

/** Several quotes as one chip: the first, and how many more. Tapping opens the list (when [onOpen] is given). */
@Composable
fun QuotesChip(quotes: List<Quote>, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null, onRemove: (() -> Unit)? = null) {
    if (quotes.isEmpty()) return
    Row(modifier.then(if (onOpen != null) Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        QuoteCard(quotes.first(), Modifier.weight(1f, fill = false), onRemove = if (quotes.size == 1) onRemove else null)
        if (quotes.size > 1) Text(
            "+${quotes.size - 1}", style = T.t.tiny, color = T.c.muted,
            modifier = Modifier.padding(start = 4.dp).clip(CircleShape).background(Color(0xFF2A2A31)).padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** The quotes of a draft, one row each, removable. */
@Composable
fun QuotesScreen(draft: Draft) {
    val nav = LocalNav.current
    EditingDraft(draft)
    val quotes = draft.quotes
    ListScreen { ctx ->
        item { Heading("引用", sub = "${quotes.size} 段", modifier = morph(ctx.spec)) }
        for (q in quotes.toList()) item {
            Item(q.text.replace(Regex("\\s+"), " "), sub = q.source.ifEmpty { null }, icon = Ic.Reply, trailingIcon = Ic.Close, maxTitleLines = 2, modifier = morph(ctx.spec)) {
                quotes.remove(q)
                if (quotes.isEmpty()) nav.back()
            }
        }
    }
}

/** How quotes travel in the message text, so the agent gets all of them. */
fun quotesToText(quotes: List<Quote>): String = quotes.joinToString("\n\n") { q ->
    val head = if (q.source.isNotEmpty()) "> 引用自${q.source}：\n" else ""
    head + q.text.lines().joinToString("\n") { "> $it" }
}

/** The reverse, for showing a sent message: leading quote lines become quotes, the rest is the message. */
fun splitQuotes(text: String): Pair<List<Quote>, String> {
    val lines = text.lines()
    var i = 0
    val quotes = ArrayList<Quote>()
    while (i < lines.size && lines[i].startsWith(">")) {
        var source = ""
        val body = StringBuilder()
        while (i < lines.size && lines[i].startsWith(">")) {
            val l = lines[i].removePrefix(">").removePrefix(" ")
            if (body.isEmpty() && source.isEmpty() && l.startsWith("引用自") && l.endsWith("：")) source = l.removePrefix("引用自").removeSuffix("：")
            else body.append(if (body.isEmpty()) "" else "\n").append(l)
            i++
        }
        if (body.isNotEmpty()) quotes.add(Quote(body.toString(), source))
        while (i < lines.size && lines[i].isBlank()) i++
    }
    return quotes to lines.drop(i).joinToString("\n")
}

@Suppress("unused")
private val keep = Modifier.width(0.dp)
