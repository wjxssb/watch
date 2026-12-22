package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.focusable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.withLink
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.wear.compose.material3.Text

sealed class MdBlock {
    data class Para(val text: String) : MdBlock()
    data class Head(val level: Int, val text: String) : MdBlock()
    /** [piece]: 0 = a whole block, 1 = first piece, 2 = middle, 3 = last (long code is split so lists can recycle it). */
    data class Code(val lang: String, val text: String, val piece: Int = 0) : MdBlock()
    data class Image(val alt: String, val url: String) : MdBlock()
    data class Bullet(val indent: Int, val marker: String, val text: String) : MdBlock()
    data class Quote(val text: String) : MdBlock()
    data class Table(val rows: List<List<String>>) : MdBlock()
    data object Rule : MdBlock()
}

// Made once: an answer is read anew with every few words that come in, and making these took longer than reading it.
private val IMAGE_LINE = Regex("^!\\[[^\\]]*\\]\\([^)\\s]+\\)$")
private val HEAD_LINE = Regex("^#{1,6}\\s+.*")
private val RULE_LINE = Regex("^(-{3,}|\\*{3,}|_{3,})$")
private val LIST_LINE = Regex("^\\s*([-*+]|\\d+[.)])\\s+(.*)")
private val CHECK_BOX = Regex("^\\[([ xX])]\\s+(.*)")
private val TABLE_RULE = Regex("^\\|?\\s*:?-{2,}.*")
private val TABLE_RULE_CELL = Regex("^:?-{2,}:?$")
private val DIGIT_LETTER = Regex("\\d[a-zA-Z]")

fun parseMarkdown(src: String): List<MdBlock> = parseMarkdown(src, null)

/**
 * [blank] is told of every blank line that stands by itself, outside a code block, a formula and the like: its number
 * among the lines of [src], and how many blocks there are before it. What follows such a line reads the same whether
 * or not anything is before it.
 */
private fun parseMarkdown(src: String, blank: ((line: Int, blocks: Int) -> Unit)?): List<MdBlock> {
    val out = ArrayList<MdBlock>()
    val from = if (blank == null) null else ArrayList<Int>()
    val lines = splitDisplayMath(src.replace("\r\n", "\n").split('\n'), from)
    var i = 0
    val para = StringBuilder()
    fun flush() {
        if (para.isNotBlank()) out.add(MdBlock.Para(para.toString().trim()))
        para.setLength(0)
    }
    while (i < lines.size) {
        val line = lines[i]
        val t = line.trim()
        when {
            t.startsWith("```") || t.startsWith("~~~") -> {
                flush()
                val fence = t.take(3)
                val lang = t.drop(3).trim()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith(fence)) {
                    code.append(lines[i]).append('\n'); i++
                }
                out.add(MdBlock.Code(lang, code.toString().trimEnd('\n')))
            }
            t.startsWith("\\[") || t.startsWith("$$") || (t.startsWith("\\begin{") && MATH_ENV.containsMatchIn(t)) -> {
                flush()
                val kind = when { t.startsWith("\\[") -> 0; t.startsWith("$$") -> 1; else -> 2 }
                val open = when (kind) { 0 -> "\\["; 1 -> "$$"; else -> "" }
                val close = when (kind) { 0 -> "\\]"; 1 -> "$$"; else -> "\\end{" + t.substringAfter("\\begin{").substringBefore("}") + "}" }
                // The formula runs to its closing delimiter, on this line or a later one. Whatever follows the
                // delimiter on that line is put back as the next line, so no text after a formula is lost.
                val first = t.substring(open.length)
                val tex = StringBuilder()
                var tail = ""
                val sameLine = first.indexOf(close)
                if (sameLine >= 0) {
                    tex.append(first.substring(0, sameLine + if (kind == 2) close.length else 0))
                    tail = first.substring(sameLine + close.length)
                } else {
                    tex.append(first)
                    i++
                    while (i < lines.size && !lines[i].contains(close)) { tex.append('\n').append(lines[i]); i++ }
                    if (i < lines.size) {
                        val at = lines[i].indexOf(close)
                        tex.append('\n').append(lines[i].substring(0, at + if (kind == 2) close.length else 0))
                        tail = lines[i].substring(at + close.length)
                    }
                }
                out.add(MdBlock.Code("math", texToUnicode(tex.toString().trim())))
                if (tail.isNotBlank() && i < lines.size) { lines[i] = tail.trimStart(); i-- } // parsed next
            }
            t.isEmpty() -> {
                flush()
                if (from != null && from[i] >= 0) blank?.invoke(from[i], out.size)
            }
            // A diagram drawn with frame characters straight into the text: kept line for line, not run together.
            textArtRun(lines, i).let { n -> if (n > 0) { flush(); out.add(MdBlock.Code("", lines.subList(i, i + n).joinToString("\n"))); i += n - 1; true } else false } -> Unit
            IMAGE_LINE.matches(t) -> {
                flush()
                out.add(MdBlock.Image(t.substringAfter("![").substringBefore("]"), t.substringAfterLast("(").removeSuffix(")")))
            }
            HEAD_LINE.matches(t) -> {
                flush()
                val level = t.takeWhile { it == '#' }.length
                out.add(MdBlock.Head(level, t.drop(level).trim().trimEnd('#').trim()))
            }
            RULE_LINE.matches(t) -> { flush(); out.add(MdBlock.Rule) }
            t.startsWith(">") -> {
                flush()
                val q = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    q.append(lines[i].trim().removePrefix(">").trim()).append('\n'); i++
                }
                i--
                out.add(MdBlock.Quote(q.toString().trim()))
            }
            LIST_LINE.matches(line) -> {
                flush()
                val indent = line.takeWhile { it == ' ' || it == '\t' }.length / 2
                val m = LIST_LINE.find(line)!!
                val marker = m.groupValues[1].let { if (it.length == 1 && it[0] in "-*+") "•" else it }
                var body = m.groupValues[2]
                val box = CHECK_BOX.find(body)
                val mk = if (box != null) { body = box.groupValues[2]; if (box.groupValues[1] == " ") "☐" else "☑" } else marker
                out.add(MdBlock.Bullet(indent.coerceAtMost(3), mk, body))
            }
            t.startsWith("|") && i + 1 < lines.size && TABLE_RULE.matches(lines[i + 1].trim()) -> {
                flush()
                val rows = ArrayList<List<String>>()
                while (i < lines.size && lines[i].trim().startsWith("|")) {
                    val cells = lines[i].trim().trim('|').split('|').map { it.trim() }
                    if (!cells.all { TABLE_RULE_CELL.matches(it) }) rows.add(cells)
                    i++
                }
                i--
                out.add(MdBlock.Table(rows))
            }
            else -> {
                if (para.isNotEmpty()) para.append(if (line.endsWith("  ")) '\n' else ' ')
                para.append(t)
            }
        }
        i++
    }
    flush()
    return out
}

/**
 * A line that starts a displayed formula and also closes it, with more text after ("$$x$$ where x is…",
 * "\\[ a \\] so…"), becomes two lines: the formula, then the text, which stays ordinary text.
 */
private fun splitDisplayMath(lines: List<String>, from: ArrayList<Int>?): ArrayList<String> {
    val out = ArrayList<String>(lines.size)
    var fence: String? = null
    for ((n, line) in lines.withIndex()) {
        val t = line.trimStart()
        // The number of the line each one was; in a code block (as far as is seen here) none.
        while (from != null && from.size < out.size) from.add(-1)
        from?.add(if (fence == null) n else -1)
        // Code blocks are kept exactly as written.
        if (fence == null && (t.startsWith("```") || t.startsWith("~~~"))) { fence = t.take(3); out.add(line); continue }
        if (fence != null) { if (t.startsWith(fence)) fence = null; out.add(line); continue }
        val (open, close) = when {
            t.startsWith("$$") -> "$$" to "$$"
            t.startsWith("\\[") -> "\\[" to "\\]"
            else -> { out.add(line); continue }
        }
        val end = t.indexOf(close, open.length)
        if (end < 0) { out.add(line); continue }
        val rest = t.substring(end + close.length)
        if (rest.isBlank()) { out.add(line); continue }
        out.add(t.substring(0, end + close.length))
        out.add(rest.trimStart())
    }
    while (from != null && from.size < out.size) from.add(-1)
    return out
}

/** Environments that open a displayed formula when a line starts with them. */
private val MATH_ENV = Regex("^\\\\begin\\{(equation|align|aligned|gather|gathered|multline|split|eqnarray|cases|[pbBvV]?matrix|array|alignat|flalign)\\*?\\}")

/** "$2x+1$" is maths, "$5 and $10" is money: a digit-led span counts only with something mathematical in it. */
private fun looksLikeMath(src: String, at: Int): Boolean {
    val end = src.indexOf('$', at + 1)
    if (end < 0 || end - at > 400) return false
    val body = src.substring(at + 1, end)
    if (body.endsWith(' ') || (end + 1 < src.length && src[end + 1].isDigit())) return false
    return body.any { it in "\\^_=+{}<>" } || DIGIT_LETTER.containsMatchIn(body)
}

/** Colours for inline Markdown. */
class MdColors(val strong: Color, val emph: Color, val code: Color, val codeBg: Color, val link: Color, val math: Color)

/** What happens when a link, URL or file path in text is tapped. */
val LocalLinks = staticCompositionLocalOf<(String) -> Unit> { {} }
/** The folder relative links on this screen mean (a conversation's or a file's), carried to tables and code opened from it. */
val LocalLinkBase = staticCompositionLocalOf<String?> { null }

/** Links on [content] open and quote relative to [base]. */
@Composable
fun LinksIn(base: String?, content: @Composable () -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    androidx.compose.runtime.CompositionLocalProvider(
        LocalLinks provides { t -> openLink(app, nav, t, base ?: app.ui.directory.ifEmpty { null }) },
        LocalLinkQuote provides { t -> quoteLink(app, t, base ?: app.ui.directory.ifEmpty { null }) },
        LocalLinkBase provides base,
        content = content,
    )
}

/** Long-press on a link: the whole link (a page, a file, a document) goes into the message being gathered. */
val LocalLinkQuote = staticCompositionLocalOf<((String) -> Unit)?> { null }

/**
 * Text whose links answer both ways: a tap opens the link, a long press quotes the whole of it (no word-by-word
 * selection of a URL). A press anywhere else is left alone, so selecting ordinary words, scrolling and the
 * surrounding row's own tap work as before.
 */
@Composable
fun LinkedText(
    text: AnnotatedString, style: androidx.compose.ui.text.TextStyle, color: Color, modifier: Modifier = Modifier,
    softWrap: Boolean = true, maxLines: Int = Int.MAX_VALUE, overflow: androidx.compose.ui.text.style.TextOverflow = androidx.compose.ui.text.style.TextOverflow.Clip,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
) {
    val quote = LocalLinkQuote.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var layout by remember { androidx.compose.runtime.mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val press = if (quote == null || text.getLinkAnnotations(0, text.length).isEmpty()) Modifier else Modifier.pointerInput(text, quote) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val l = layout ?: return@awaitEachGesture
            val at = l.getOffsetForPosition(down.position)
            // Only a press right on a link's own words (not on empty space at the end of its line).
            val box = runCatching { l.getBoundingBox(at.coerceAtMost(text.length - 1)) }.getOrNull()
            val link = text.getLinkAnnotations(at, at + 1).firstOrNull()?.item as? LinkAnnotation.Clickable
            if (link == null || box == null || down.position.x > box.right + 24f || down.position.x < box.left - 24f) return@awaitEachGesture
            // This press is the link's: the selection and the link's own click must not see it.
            down.consume()
            val slop = viewConfiguration.touchSlop
            val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val c = e.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                    if (!c.pressed) { c.consume(); return@withTimeoutOrNull true } // a tap
                    if ((c.position - down.position).getDistance() > slop) return@withTimeoutOrNull false // a scroll: let it go
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            when (held) {
                true -> link.linkInteractionListener?.onClick(link)
                null -> {
                    Haptics.click(ctx); quote(link.tag)
                    // Swallow the rest of this press, so lifting the finger does not also open the link.
                    while (true) {
                        val e = awaitPointerEvent(PointerEventPass.Initial)
                        e.changes.forEach { it.consume() }
                        if (e.changes.none { it.pressed }) break
                    }
                }
                false -> Unit
            }
        }
    }
    Text(
        text, style = style, color = color, modifier = modifier.then(press), softWrap = softWrap, maxLines = maxLines,
        overflow = overflow, textAlign = textAlign, onTextLayout = { layout = it },
    )
}

private val URL_RE = Regex("https?://[^\\s<>\"'）)\\]】」，。；]+")
private val PATH_RE = Regex("(?<![\\w/.~-])(?:~|/(?:home|tmp|etc|usr|var|opt|mnt|srv|root|data|media))(?:/[\\w.@+\\-]+)+(?::\\d+)?")
private val CODE_PATH_RE = Regex("^(?:~/|\\.{0,2}/)?[\\w.@+\\-]+(?:/[\\w.@+\\-]+)*\\.[A-Za-z0-9]{1,8}(?::\\d+(?::\\d+)?)?$")

/** A path-looking code span such as `src/app/Main.kt:42`. */
fun looksLikePath(text: String): Boolean =
    text.length in 3..200 && CODE_PATH_RE.matches(text) && (text.contains('/') || text.substringAfterLast('.').substringBefore(':').lowercase() in OPENABLE_EXT)

val OPENABLE_EXT = setOf(
    "md", "txt", "pdf", "ppt", "pptx", "doc", "docx", "xls", "xlsx", "csv", "tsv", "odt", "odp", "ods", "rtf", "png", "jpg", "jpeg", "webp", "gif", "svg", "bmp",
    "json", "yaml", "yml", "toml", "kt", "kts", "java", "py", "ts", "tsx", "js", "jsx", "go", "rs", "c", "h", "cpp", "sh", "html", "css", "xml", "log", "sql", "ipynb", "tex",
)

/** The same text with its URLs and absolute paths made tappable, keeping whatever colouring it already has. */
fun AnnotatedString.withLinks(color: androidx.compose.ui.graphics.Color, onLink: (String) -> Unit): AnnotatedString {
    val hits = (URL_RE.findAll(text) + PATH_RE.findAll(text)).sortedBy { it.range.first }.toList()
    if (hits.isEmpty()) return this
    val style = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
    return AnnotatedString.Builder(this).apply {
        var pos = 0
        for (m in hits) {
            if (m.range.first < pos) continue
            val t = m.value.trimEnd('.', ',', ';', ':', '"', '\'', '。', '，', '）', ')')
            if (t.isEmpty()) continue
            addLink(LinkAnnotation.Clickable(t, style) { onLink(t) }, m.range.first, m.range.first + t.length)
            pos = m.range.first + t.length
        }
    }.toAnnotatedString()
}

/** Plain text (a message the wearer typed) with its URLs and absolute paths made tappable; nothing else is interpreted. */
fun linkifiedText(text: String, c: MdColors, onLink: (String) -> Unit): AnnotatedString = buildAnnotatedString {
    val linkStyle = SpanStyle(color = c.link, textDecoration = TextDecoration.Underline)
    var pos = 0
    val hits = (URL_RE.findAll(text) + PATH_RE.findAll(text)).sortedBy { it.range.first }.toList()
    for (m in hits) {
        if (m.range.first < pos) continue
        append(text, pos, m.range.first)
        val t = m.value.trimEnd('.', ',', ';', ':', '。', '，', '）', ')')
        withLink(LinkAnnotation.Clickable(t, TextLinkStyles(linkStyle)) { onLink(t) }) { append(t) }
        pos = m.range.first + t.length
    }
    if (pos < text.length) append(text, pos, text.length)
}

fun inlineMarkdown(src: String, c: MdColors, onLink: ((String) -> Unit)? = null): AnnotatedString = buildAnnotatedString {
    val linkStyle = SpanStyle(color = c.link, textDecoration = TextDecoration.Underline)
    fun link(target: String, body: AnnotatedString.Builder.() -> Unit) {
        if (onLink == null) withStyle(linkStyle) { body() }
        else withLink(LinkAnnotation.Clickable(target, TextLinkStyles(linkStyle)) { onLink(target) }) { body() }
    }
    /** Plain text, with bare URLs and absolute file paths turned into links. */
    fun plain(text: String) {
        var pos = 0
        val hits = (URL_RE.findAll(text) + PATH_RE.findAll(text)).sortedBy { it.range.first }.toList()
        for (m in hits) {
            if (m.range.first < pos) continue
            append(text, pos, m.range.first)
            val t = m.value.trimEnd('.', ',', ';', ':')
            // A full path would fill the dial; show where it ends, keep the whole thing as the target.
            val shown = if (t.startsWith("http")) t.removePrefix("https://").removePrefix("http://").let { if (it.length > 42) it.take(40) + "…" else it }
            else t.split('/').filter { it.isNotEmpty() }.let { parts -> if (parts.size <= 2) t else "…/" + parts.takeLast(2).joinToString("/") }
            link(t) { append(shown) }
            pos = m.range.first + t.length
        }
        if (pos < text.length) append(text, pos, text.length)
    }
    var i = 0
    val n = src.length
    val buf = StringBuilder()
    fun flush() { if (buf.isNotEmpty()) { plain(buf.toString()); buf.setLength(0) } }
    fun matchAt(token: String) = src.startsWith(token, i)
    while (i < n) {
        val ch = src[i]
        when {
            // An escaped character, except "\\(" and "\\[" that open inline maths (handled below).
            ch == '\\' && i + 1 < n && src[i + 1] in "*_`[]()#$~" &&
                !((src[i + 1] == '(' && src.indexOf("\\)", i + 2) > 0) || (src[i + 1] == '[' && src.indexOf("\\]", i + 2) > 0)) -> { buf.append(src[i + 1]); i += 2 }
            ch == '`' -> {
                val ticks = src.substring(i).takeWhile { it == '`' }.length
                val end = src.indexOf("`".repeat(ticks), i + ticks)
                if (end < 0) { buf.append(ch); i++ } else {
                    flush()
                    val body = src.substring(i + ticks, end)
                    val style = SpanStyle(fontFamily = FontFamily.Monospace, color = c.code, background = c.codeBg, fontSize = 0.92.em)
                    if (onLink != null && looksLikePath(body)) withLink(LinkAnnotation.Clickable(body, TextLinkStyles(style.copy(textDecoration = TextDecoration.Underline))) { onLink(body) }) { append(body) }
                    else withStyle(style) { append(body) }
                    i = end + ticks
                }
            }
            matchAt("**") || matchAt("__") -> {
                val tok = src.substring(i, i + 2)
                val end = src.indexOf(tok, i + 2)
                if (end < 0) { buf.append(tok); i += 2 } else {
                    flush()
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = c.strong)) { append(inlineMarkdown(src.substring(i + 2, end), c, onLink)) }
                    i = end + 2
                }
            }
            matchAt("~~") -> {
                val end = src.indexOf("~~", i + 2)
                if (end < 0) { buf.append("~~"); i += 2 } else {
                    flush()
                    withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(src.substring(i + 2, end)) }
                    i = end + 2
                }
            }
            (ch == '*' || ch == '_') && i + 1 < n && !src[i + 1].isWhitespace() && (ch == '*' || i == 0 || !src[i - 1].isLetterOrDigit()) -> {
                val end = src.indexOf(ch, i + 1)
                if (end < 0 || end == i + 1 || (ch == '_' && end + 1 < n && src[end + 1].isLetterOrDigit())) { buf.append(ch); i++ } else {
                    flush()
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = c.emph)) { append(inlineMarkdown(src.substring(i + 1, end), c, onLink)) }
                    i = end + 1
                }
            }
            ch == '\\' && i + 1 < n && (src[i + 1] == '(' || src[i + 1] == '[') -> {
                val closer = if (src[i + 1] == '(') "\\)" else "\\]"
                val end = src.indexOf(closer, i + 2)
                if (end < 0) { buf.append(ch); i++ } else {
                    flush()
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = c.math)) { append(texToUnicode(src.substring(i + 2, end))) }
                    i = end + 2
                }
            }
            ch == '$' && matchAt("$$") -> {
                val end = src.indexOf("$$", i + 2)
                if (end < 0) { buf.append("$$"); i += 2 } else {
                    flush()
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = c.math)) { append(texToUnicode(src.substring(i + 2, end))) }
                    i = end + 2
                }
            }
            ch == '$' && i + 1 < n && !src[i + 1].isWhitespace() && (!src[i + 1].isDigit() || looksLikeMath(src, i)) -> {
                val end = src.indexOf('$', i + 1)
                if (end < 0 || end - i > 400 || src[end - 1].isWhitespace() || (end + 1 < n && src[end + 1].isDigit())) { buf.append(ch); i++ } else {
                    flush()
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = c.math)) { append(texToUnicode(src.substring(i + 1, end))) }
                    i = end + 1
                }
            }
            ch == '[' -> {
                val close = src.indexOf("](", i)
                val end = if (close > 0) src.indexOf(')', close) else -1
                if (close < 0 || end < 0 || src.substring(i, close).contains('\n')) { buf.append(ch); i++ } else {
                    flush()
                    val target = src.substring(close + 2, end).trim().substringBefore(" \"")
                    link(target) { append(inlineMarkdown(src.substring(i + 1, close), MdColors(c.link, c.link, c.link, c.codeBg, c.link, c.link), null)) }
                    i = end + 1
                }
            }
            ch == '<' && (matchAt("<http://") || matchAt("<https://")) -> {
                val end = src.indexOf('>', i)
                if (end < 0) { buf.append(ch); i++ } else { flush(); val t = src.substring(i + 1, end); link(t) { append(t) }; i = end + 1 }
            }
            else -> { buf.append(ch); i++ }
        }
    }
    flush()
}

@Composable
fun mdColors(): MdColors = MdColors(T.c.mdStrong, T.c.mdEmph, T.c.mdCode, T.c.surfaceHi, T.c.mdLink, T.c.mdEmph)

/** Markdown as blocks sized for a lazy list: long code is cut into pieces so each row stays light. */
fun markdownBlocks(text: String): List<MdBlock> = ArrayList<MdBlock>().also { out -> for (b in parseMarkdown(text)) sized(b, out) }

private fun sized(b: MdBlock, out: ArrayList<MdBlock>) {
    if (b is MdBlock.Code && b.lang != "math" && !isDiagram(b.lang, b.text) && !isTextArt(b.lang, b.text)) {
        val lines = b.text.split('\n')
        if (lines.size > 16) {
            val chunks = lines.chunked(12)
            chunks.forEachIndexed { i, c -> out.add(MdBlock.Code(if (i == 0) b.lang else "", c.joinToString("\n"), if (i == 0) 1 else if (i == chunks.lastIndex) 3 else 2)) }
            return
        }
    }
    out.add(b)
}

/**
 * [markdownBlocks] of a text that grows, as an answer does while it is written: read on from the last blank line that
 * stands by itself, and what is before that stays the very blocks it was. (Read from its beginning with every few
 * words that came in, a long answer took longer to read than to show.)
 */
internal class GrowingMarkdown {
    private var text = ""
    private var blocks: List<MdBlock> = emptyList()
    /** How much of [text] is settled, and what it says. */
    private var settled = 0
    private var before: List<MdBlock> = emptyList()

    fun read(now: String): List<MdBlock> {
        if (now == text) return blocks
        if (settled > 0 && !now.regionMatches(0, text, 0, settled)) { settled = 0; before = emptyList() }
        val rest = if (settled == 0) now else now.substring(settled)
        var line = -1
        var count = 0
        // Line ends of two characters would put the places off; such a text is read whole each time.
        val parsed = if ('\r' in rest) parseMarkdown(rest) else parseMarkdown(rest) { l, n -> line = l; count = n }
        val out = ArrayList<MdBlock>(before.size + parsed.size)
        out.addAll(before)
        var known = before.size
        parsed.forEachIndexed { i, b -> sized(b, out); if (i == count - 1) known = out.size }
        if (line >= 0) {
            // Past the end of that blank line; the last line has no end yet, and more may still come into it.
            var end = 0
            repeat(line + 1) { end = if (end < 0) -1 else rest.indexOf('\n', end).let { if (it < 0) -1 else it + 1 } }
            if (end > 0) { settled += end; before = ArrayList(out.subList(0, known)) }
        }
        text = now
        blocks = out
        return out
    }
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier, color: Color = T.c.text) {
    val blocks = remember(text) { parseMarkdown(text) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        for (b in blocks) MarkdownBlock(b, color = color)
    }
}

/** One block of Markdown. Reading screens put each block in its own list row. */
@Composable
fun MarkdownBlock(b: MdBlock, modifier: Modifier = Modifier, color: Color = T.c.text) {
    val mc = mdColors()
    val onLink = LocalLinks.current
    // Long-press selects; the selection offers "问问 OpenCode" (see Ask.kt).
    androidx.compose.foundation.text.selection.SelectionContainer {
    Box(modifier.fillMaxWidth()) {
        when (b) {
            is MdBlock.Para -> LinkedText(inlineMarkdown(b.text, mc, onLink), style = T.t.body, color = color)
            is MdBlock.Head -> Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (b.level <= 2) {
                    Box(Modifier.width(3.dp).height(15.dp).clip(RoundedCornerShape(2.dp)).background(T.c.mdHeading))
                    Spacer(Modifier.width(6.dp))
                }
                LinkedText(
                    inlineMarkdown(b.text, mc, onLink),
                    style = if (b.level <= 2) T.t.title else T.t.body.copy(fontWeight = FontWeight.SemiBold),
                    color = if (b.level <= 3) T.c.mdHeading else color,
                )
            }
            is MdBlock.Code -> when {
                b.piece == 0 && b.lang.trim().equals("mermaid", true) -> DiagramBlock(b.text)
                b.piece == 0 && isTextArt(b.lang, b.text) -> ArtBlock(b.text)
                else -> CodeBlock(b.text, b.lang, piece = b.piece)
            }
            // OpenCode's step-by-step explainer: shown as one (stepper, switches, captions), not as a broken picture.
            is MdBlock.Image -> if (isExplainerPath(b.url)) {
                val base = LocalLinkBase.current
                val p = pcPath(b.url, base, LocalApp.current.ui.directory) ?: b.url
                ExplainerCard(p, b.alt)
            } else {
                val uri = if (b.url.startsWith("http")) "gw:/watch/web/image?size=660&url=" + java.net.URLEncoder.encode(b.url, "UTF-8") else b.url
                Column {
                    RemoteImage(uri, Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)), size = 900, scale = androidx.compose.ui.layout.ContentScale.FillWidth)
                    if (b.alt.isNotBlank()) Text(b.alt, style = T.t.tiny, color = T.c.muted, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            is MdBlock.Bullet -> Row(Modifier.padding(start = (b.indent * 8).dp)) {
                Text(b.marker, style = T.t.body.copy(fontWeight = FontWeight.Bold), color = if (b.marker == "☑") T.c.green else T.c.mdBullet, modifier = Modifier.width(if (b.marker.length > 1) 18.dp else 11.dp))
                LinkedText(inlineMarkdown(b.text, mc, onLink), style = T.t.body, color = color)
            }
            is MdBlock.Quote -> Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                Box(Modifier.width(3.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(T.c.mdQuote))
                LinkedText(inlineMarkdown(b.text, mc, onLink), style = T.t.body.copy(fontStyle = FontStyle.Italic), color = T.c.mdQuote.copy(alpha = 0.9f), modifier = Modifier.padding(start = 7.dp))
            }
            is MdBlock.Table -> TableBlock(b.rows)
            MdBlock.Rule -> Box(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(1.dp).background(T.c.line))
        }
    }
    }
}

/** Adds Markdown to a reading list, one row per block, each following the curve of the dial. */
fun androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope.markdownItems(key: String, blocks: List<MdBlock>, ctx: ListCtx) {
    items(blocks.size, key = { "$key-$it" }) { i ->
        val b = blocks[i]
        // Pieces of one code block sit flush against each other; everything else keeps the list spacing.
        MarkdownBlock(b, reading(ctx))
    }
}

private fun cellWidth(text: String): Int = text.sumOf { ch -> (if (ch.code > 0x2E80) 2 else 1) as Int }

/**
 * A real grid: coloured header, ruled cells, striped rows. It scrolls sideways when it is wider
 * than the dial, and a tap opens it full screen as one card per row, which is easier to read here.
 */
@Composable
fun TableBlock(rows: List<List<String>>, modifier: Modifier = Modifier) {
    if (rows.isEmpty()) return
    val nav = LocalNav.current
    val base = LocalLinkBase.current
    val mc = mdColors()
    val colCount = rows.maxOf { it.size }
    val widths = remember(rows) { (0 until colCount).map { c -> rows.maxOf { cellWidth(stripInline(it.getOrNull(c) ?: "")) }.coerceIn(3, 22) } }
    val unit = 5.9.dp * T.t.scale
    Column(
        modifier.clip(RoundedCornerShape(10.dp)).border(1.dp, T.c.line, RoundedCornerShape(10.dp)).clickable { nav.go("table", TableArgs(rows, base)) }
            .horizontalScroll(rememberScrollState()),
    ) {
        rows.forEachIndexed { r, row ->
            Row(Modifier.background(if (r == 0) T.c.mdHeading.copy(alpha = 0.20f) else if (r % 2 == 0) T.c.surface else Color.Transparent).height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
                for (cIdx in 0 until colCount) {
                    if (cIdx > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(T.c.line))
                    Text(
                        inlineMarkdown(row.getOrNull(cIdx) ?: "", mc, null),
                        style = T.t.small.copy(fontWeight = if (r == 0) FontWeight.SemiBold else FontWeight.Normal),
                        color = if (r == 0) T.c.mdHeading else if (cIdx == 0) T.c.text else T.c.text.copy(alpha = 0.88f),
                        maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.width(unit * widths[cIdx] + 12.dp).padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }
            if (r < rows.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(T.c.line.copy(alpha = if (r == 0) 1f else 0.5f)))
        }
    }
}

private val INLINE_MARKS = Regex("[*_`~]")
private val INLINE_LINK = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
fun stripInline(s: String): String = s.replace(INLINE_MARKS, "").replace(INLINE_LINK, "$1")

/** A table opened on its own: every row becomes a card with labelled values. */
@Composable
fun TableScreen(args: TableArgs) = LinksIn(args.base) { TableBody(args.rows) }

@Composable
private fun TableBody(rows: List<List<String>>) {
    val header = rows.firstOrNull() ?: emptyList()
    val body = rows.drop(1)
    val mc = mdColors()
    val onLink = LocalLinks.current
    ListScreen { ctx ->
        item { Heading("Table", sub = "${many(body.size, "row")} · ${many(header.size, "column")}", modifier = morph(ctx.spec)) }
        items(body.size) { r ->
            val row = body[r]
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(T.c.surface).padding(horizontal = 11.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                LinkedText(inlineMarkdown(row.firstOrNull() ?: "", mc, onLink), style = T.t.body.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent)
                for (cIdx in 1 until maxOf(header.size, row.size)) {
                    val value = row.getOrNull(cIdx) ?: ""
                    if (value.isBlank()) continue
                    Row {
                        Text(stripInline(header.getOrNull(cIdx) ?: "#${cIdx + 1}"), style = T.t.tiny, color = T.c.muted, modifier = Modifier.width(58.dp).padding(top = 2.dp), maxLines = 2)
                        LinkedText(inlineMarkdown(value, mc, onLink), style = T.t.small, color = T.c.text, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/**
 * Code on a dial: lines wrap, because scrolling sideways inside a list that scrolls up and down is
 * awkward on a watch. A tap opens the same code unwrapped, to pan and zoom freely.
 */
@Composable
fun CodeBlock(code: String, lang: String = "", modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, piece: Int = 0) {
    val syntax = T.c.syntax
    val nav = LocalNav.current
    val base = LocalLinkBase.current
    val links = LocalLinks.current
    val linkColor = T.c.mdLink
    val shown = if (maxLines == Int.MAX_VALUE) code else code.lineSequence().take(maxLines).joinToString("\n")
    // Paths and URLs in code and command output open like any other link; the rest of the block opens it full size.
    val styled = remember(shown, lang, syntax, links) {
        if (lang == "math") AnnotatedString(shown)
        else (if (lang == "Arguments") AnnotatedString(shown) else highlightCode(shown, lang, syntax)).withLinks(linkColor, links)
    }
    val shape = when (piece) {
        1 -> RoundedCornerShape(10.dp, 10.dp, 0.dp, 0.dp)
        2 -> RoundedCornerShape(0.dp)
        3 -> RoundedCornerShape(0.dp, 0.dp, 10.dp, 10.dp)
        else -> RoundedCornerShape(10.dp)
    }
    Column(
        modifier.fillMaxWidth().clip(shape).background(T.c.surface)
            .then(if (lang != "math") Modifier.clickable { nav.go("code", CodeArgs(code, lang, base)) } else Modifier)
            .padding(horizontal = 8.dp, vertical = if (piece == 2 || piece == 3) 1.dp else 6.dp),
    ) {
        if (lang.isNotEmpty() && lang != "math") Text(lang, style = T.t.tiny, color = T.c.faint)
        // A displayed formula is set in the text face (with the maths fallbacks), centred: the monospaced code
        // face spaces accents and arrows badly.
        androidx.compose.foundation.text.selection.SelectionContainer {
            if (lang == "math") Text(styled, style = T.t.body, color = T.c.mdEmph, softWrap = true, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.fillMaxWidth())
            else LinkedText(styled, style = T.t.monoSmall, color = T.c.text, softWrap = true)
        }
    }
}

class CodeArgs(val code: String, val lang: String, val base: String? = null)

/** A table opened on its own, with the folder its links are relative to. */
class TableArgs(val rows: List<List<String>>, val base: String? = null)

/** Code at its real width: drag to pan, turn the bezel to change the size. */
@Composable
fun CodeScreen(args: CodeArgs) = LinksIn(args.base) { CodeBody(args) }

@Composable
private fun CodeBody(args: CodeArgs) {
    val syntax = T.c.syntax
    val links = LocalLinks.current
    val linkColor = T.c.mdLink
    val styled = remember(args) { highlightCode(args.code.lineSequence().take(600).joinToString("\n"), args.lang, syntax).withLinks(linkColor, links) }
    var size by remember { mutableFloatStateOf(9.5f) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Box(
            Modifier.fillMaxSize()
                .onRotaryScrollEvent { e -> size = (size + if (e.verticalScrollPixels > 0) 0.6f else -0.6f).coerceIn(6f, 18f); true }
                .focusRequester(focus).focusable()
                .verticalScroll(rememberScrollState()).horizontalScroll(rememberScrollState())
                .padding(start = 26.dp, end = 60.dp, top = 40.dp, bottom = 70.dp),
        ) {
            Text(styled, style = T.t.mono.copy(fontSize = size.sp, lineHeight = (size * 1.35f).sp), color = T.c.text, softWrap = false)
        }
        TopFade()
        Text("Drag to pan · turn the bezel for text size", style = T.t.tiny, color = T.c.faint, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp))
    }
}

/** Unified diff with coloured gutters; horizontally scrollable. */
@Composable
fun DiffBlock(diff: String, modifier: Modifier = Modifier, maxLines: Int = 400) {
    val lines = remember(diff) { diff.lineSequence().filterNot { it.startsWith("diff --git") || it.startsWith("index ") }.take(maxLines).toList() }
    val add = T.c.green; val del = T.c.red; val hunk = T.c.blue; val plain = T.c.muted; val head = T.c.accent
    val styled = remember(lines) {
        buildAnnotatedString {
            lines.forEachIndexed { i, l ->
                val color = when {
                    l.startsWith("+++") || l.startsWith("---") -> head
                    l.startsWith("@@") -> hunk
                    l.startsWith("+") -> add
                    l.startsWith("-") -> del
                    else -> plain
                }
                val bg = when {
                    l.startsWith("+++") || l.startsWith("---") -> Color.Transparent
                    l.startsWith("+") -> add.copy(alpha = 0.10f)
                    l.startsWith("-") -> del.copy(alpha = 0.10f)
                    else -> Color.Transparent
                }
                withStyle(SpanStyle(color = color, background = bg)) { append(l) }
                if (i < lines.lastIndex) append('\n')
            }
        }
    }
    Box(modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(T.c.surface).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Text(styled, style = T.t.monoSmall, softWrap = false, modifier = Modifier.horizontalScroll(rememberScrollState()))
    }
}
