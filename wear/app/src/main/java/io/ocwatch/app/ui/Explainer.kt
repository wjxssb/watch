package io.ocwatch.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.App
import io.ocwatch.app.net.LenientJson
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.text
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.long
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * OpenCode's step-by-step explainers ("opencode.explainer/v1"): a figure drawn frame by frame, each frame with a
 * caption, sometimes in variants chosen by switches (e.g. 残差 开/关). The TUI shows them as a stepper; the watch
 * shows the same thing natively: the frame, the switches, ‹ • • › and the caption, and the frame full screen
 * (zoom, pan, swipe to step) on a tap. Only the frame being looked at (and the next) is fetched, downscaled by the PC.
 */

class ExplainerDoc(
    val title: String,
    val badge: String,
    val controls: List<ExplainerControl>,
    val variants: List<ExplainerVariant>,
    val version: String = "", // the manifest file's version on the PC (changes when it is regenerated)
)

class ExplainerControl(val id: String, val label: String, val options: List<Pair<String, String>>) // value, label

class ExplainerVariant(val values: Map<String, String>, val steps: List<ExplainerStep>)

/** [frame]: absolute PC path; [version]: that file's version, so a regenerated frame is fetched again. */
class ExplainerStep(val frame: String, val caption: String, val version: String = "") {
    /** The frame as the PC scales it for the watch; the version makes a changed file a different picture. */
    fun uri(size: Int) = "gw:/watch/thumb?path=" + java.net.URLEncoder.encode(frame, "UTF-8").replace("+", "%20") + "&size=$size&v=" + version
}

/** An explainer link in text: the file name ends in .explainer.json (any "?query" or "#anchor" aside). */
fun isExplainerPath(p: String): Boolean = isExplainerFile(p.substringBefore('?').substringBefore('#'))

/** A file path, taken exactly as the filesystem spells it. */
fun isExplainerFile(p: String): Boolean = p.endsWith(".explainer.json", ignoreCase = true)

/**
 * Reads an explainer from the PC, whole and with versions (the gateway's /watch/explainer). The parsed copy is kept
 * for instant reopening, and [fresh] asks the PC again: a regenerated explainer replaces the kept one.
 */
suspend fun loadExplainer(app: App, path: String, fresh: Boolean = false): ExplainerDoc {
    if (!fresh) ScreenCache.get<ExplainerDoc>("explainer:$path")?.let { return it }
    val r = app.api.get("/watch/explainer", mapOf("path" to path)).obj ?: throw IllegalStateException("Cannot read this explainer")
    val manifest = r["manifest"].obj ?: throw IllegalStateException("This explainer's format is wrong")
    val frames = r["frames"].obj.orEmpty().mapValues { (it.value as? JsonPrimitive)?.content ?: "" }
    val doc = parseExplainer(manifest, parentOf(path), frames, r["version"].text)
    ScreenCache.put("explainer:$path", doc)
    return doc
}

fun parseExplainer(o: JsonObject, dir: String, frames: Map<String, String> = emptyMap(), version: String = ""): ExplainerDoc {
    fun abs(p: String) = normPath(if (p.startsWith("/")) p else "$dir/$p")
    val controls = (o["controls"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { c ->
        ExplainerControl(
            c["id"].text, c["label"].text,
            (c["options"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { it["value"].text to it["label"].text.ifEmpty { it["value"].text } },
        )
    }
    fun steps(a: JsonArray?) = a.orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { s ->
        s["frame"].text.takeIf { it.isNotEmpty() }?.let { f -> val p = abs(f); ExplainerStep(p, s["caption"].text, frames[p] ?: frames.entries.firstOrNull { normPath(it.key) == p }?.value ?: "") }
    }
    val variants = (o["variants"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.map { v ->
        ExplainerVariant((v["values"] as? JsonObject).orEmpty().mapValues { (it.value as? JsonPrimitive)?.content ?: "" }, steps(v["steps"] as? JsonArray))
    }?.filter { it.steps.isNotEmpty() }
        ?: listOf(ExplainerVariant(emptyMap(), steps(o["steps"] as? JsonArray))) // a single sequence without switches
    if (variants.isEmpty() || variants.all { it.steps.isEmpty() }) throw IllegalStateException("This explainer has no pictures")
    return ExplainerDoc(o["title"].text, o["badge"].text, controls.filter { it.options.size > 1 }, variants, version)
}

/** Where the wearer is in an explainer (switches and step), shared by the inline card and the full-screen view. */
class ExplainerPlace {
    val values = mutableStateMapOf<String, String>()
    var step by mutableIntStateOf(0)

    fun variant(doc: ExplainerDoc): ExplainerVariant =
        doc.variants.firstOrNull { v -> v.values.all { (k, x) -> (values[k] ?: doc.variants.first().values[k]) == x } } ?: doc.variants.first()

    fun choose(doc: ExplainerDoc, id: String, value: String) {
        values[id] = value
        // The same step in the other variant: comparing the two is the point of the switch.
        step = step.coerceIn(0, variant(doc).steps.lastIndex)
    }

    companion object {
        private val places = object : LinkedHashMap<String, ExplainerPlace>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ExplainerPlace>?) = size > 24
        }
        fun of(path: String): ExplainerPlace = synchronized(places) { places.getOrPut(path) { ExplainerPlace() } }

        /** Every place away from the start, for the next start of the app ([take] reads it back). */
        fun toJson(): JsonObject = synchronized(places) {
            JsonObject(places.filterValues { it.step > 0 || it.values.isNotEmpty() }.mapValues { (_, p) -> jsonOf("step" to p.step, "values" to p.values.toMap()) })
        }
        fun take(j: JsonElement?) = synchronized(places) {
            (j as? JsonObject)?.forEach { (path, o) ->
                places.getOrPut(path) { ExplainerPlace() }.apply { step = o["step"].long.toInt(); (o["values"] as? JsonObject)?.forEach { (k, v) -> values[k] = v.text } }
            }
        }
    }
}

private fun shortOption(label: String) = label.substringBefore('（').substringBefore('(').trim().ifEmpty { label }.take(6)

/** The explainer inside a message: frame, switches, stepper and caption, all within the width of the dial. */
@Composable
fun ExplainerCard(path: String, alt: String, modifier: Modifier = Modifier) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    var error by remember(path) { mutableStateOf<String?>(null) }
    var reloads by remember(path) { mutableIntStateOf(0) }
    val doc by produceState<ExplainerDoc?>(ScreenCache.get("explainer:$path"), path, reloads) {
        // What was kept shows at once; the PC is asked again, so a regenerated explainer replaces it.
        runCatching { loadExplainer(app, path, fresh = true) }
            .onSuccess { value = it }
            .onFailure { if (value == null) error = app.store.describe(it as? Exception ?: Exception(it)) }
    }
    val d = doc
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(T.c.surface).padding(6.dp).animateContentSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (d == null) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 8f).clip(RoundedCornerShape(11.dp)).background(T.c.bg), contentAlignment = Alignment.Center) {
                if (error == null) Dots() else Text(error!!, style = T.t.tiny, color = T.c.muted, textAlign = TextAlign.Center, modifier = Modifier.padding(8.dp))
            }
            if (alt.isNotBlank()) Text(alt, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
            return@Column
        }
        val place = remember(path) { ExplainerPlace.of(path) }
        val v = place.variant(d)
        val steps = v.steps
        val step = place.step.coerceIn(0, steps.lastIndex)
        val frame = steps[step]
        val fv = rememberFrame(frame.uri(520), 520)
        val bmp = fv.shown
        // A frame that cannot be had at its version was most likely regenerated: read the explainer again (once).
        // A frame the PC has in a newer version: the explainer is read again (each failed read can be retried).
        LaunchedEffect(fv.changed, frame.uri(520)) { if (fv.changed) reloads++ }
        // The next frame waits in the cache, so stepping is instant.
        LaunchedEffect(frame.uri(520)) { steps.getOrNull(step + 1)?.let { runCatching { loadImage(app, it.uri(520), 520) } } }
        fun go(to: Int) { val n = to.coerceIn(0, steps.lastIndex); if (n != place.step) { Haptics.tick(ctx); place.step = n } }

        // The frame: tap for full screen, long-press to quote this frame into the message being gathered.
        Box(
            Modifier.fillMaxWidth().aspectRatio(bmp?.let { it.width.toFloat() / it.height } ?: (16f / 8f)).clip(RoundedCornerShape(11.dp)).background(Color(0xFF0E0E10))
                .combinedClickable(
                    onClick = { nav.go("explainer", path) },
                    // Only the selected step's own pixels are quoted.
                    onLongClick = if (fv.current && bmp != null) ({ Haptics.click(ctx); quoteImage(app, frame.frame, bmp, origin = frame.frame) }) else null,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) Image(bmp, alt.ifEmpty { d.title }, Modifier.fillMaxSize().then(if (fv.current) Modifier else Modifier.alpha(0.35f)), contentScale = ContentScale.Fit)
            when {
                fv.failed -> Text("The picture did not load · tap to try again", style = T.t.tiny, color = T.c.muted, modifier = Modifier.clip(CircleShape).clickable { fv.retry() }.padding(horizontal = 8.dp, vertical = 4.dp))
                !fv.current -> Dots()
            }
            // A quiet sign that the frame opens full screen (to zoom into the numbers).
            Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).size(18.dp).clip(CircleShape).background(Color(0xB0151518)), contentAlignment = Alignment.Center) {
                Icon(Ic.Expand, "Full screen", Modifier.size(10.dp), tint = T.c.muted)
            }
        }
        for (c in d.controls) ExplainerSwitch(c, place.values[c.id] ?: v.values[c.id] ?: c.options.first().first, Modifier.padding(top = 6.dp)) {
            Haptics.tick(ctx); place.choose(d, c.id, it)
        }
        Stepper(step, steps.size, Modifier.padding(top = 5.dp), onStep = { go(it) })
        Caption(frame.caption, Modifier.padding(start = 6.dp, end = 6.dp, top = 3.dp, bottom = 4.dp))
    }
}

/**
 * A frame decoded at [size]. While the selected frame loads, the last one stays on screen dimmed under a spinner
 * (no flash to empty), but it is never taken for the selected step: [current] says whether the pixels are the
 * selected frame's, and only then may they be quoted or marked.
 */
/** [changed]: the PC no longer has this version of the frame (HTTP 409): the explainer itself must be read again. */
private class FrameView(val shown: ImageBitmap?, val current: Boolean, val failed: Boolean, val changed: Boolean, val retry: () -> Unit)

@Composable
private fun rememberFrame(path: String, size: Int): FrameView {
    val app = LocalApp.current
    var shown by remember { mutableStateOf<Pair<String, ImageBitmap>?>(null) }
    var failedPath by remember { mutableStateOf<String?>(null) }
    // Bumped to ask again for the same frame (after a dropped connection): the same URI must load anew.
    var attempt by remember(path) { mutableIntStateOf(0) }
    var changedPath by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(path, size, attempt) {
        failedPath = null; changedPath = null
        // A brief network drop is retried by itself, a few times with growing pauses; then a tap retries.
        // A changed frame (409) is not retried here: only reading the explainer again gives its new version.
        for (i in 0..2) {
            val r = try { Result.success(loadImageOrThrow(app, path, size)) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            r.getOrNull()?.let { shown = path to it; return@LaunchedEffect }
            if ((r.exceptionOrNull() as? io.ocwatch.app.net.ApiException)?.status == 409) { changedPath = path; break }
            if (i < 2) kotlinx.coroutines.delay(1500L * (i + 1))
        }
        failedPath = path
    }
    val s = shown
    return FrameView(s?.second, s?.first == path, failedPath == path, changedPath == path) { attempt++ }
}

/** A switch between an explainer's variants, as a small segmented capsule: its label, then each option. */
@Composable
private fun ExplainerSwitch(c: ExplainerControl, selected: String, modifier: Modifier = Modifier, onChoose: (String) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(c.label, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 70.dp))
        Spacer(Modifier.width(6.dp))
        Row(Modifier.height(24.dp).clip(CircleShape).background(T.c.bg).padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
            for ((value, label) in c.options) {
                val on = value == selected
                Box(
                    Modifier.height(20.dp).clip(CircleShape).background(if (on) T.c.accentDim else Color.Transparent)
                        .clickable(enabled = !on) { onChoose(value) }.padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(shortOption(label), style = T.t.tiny.copy(fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal), color = if (on) T.c.accent else T.c.muted, maxLines = 1)
                }
            }
        }
    }
}

/** ‹ • ━ • • › : where in the sequence, and the way through it. Many steps show "n / N" instead of dots. */
@Composable
private fun Stepper(step: Int, count: Int, modifier: Modifier = Modifier, onStep: (Int) -> Unit) {
    Row(modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically) {
        StepArrow(Ic.Back, "Back", step > 0) { onStep(step - 1) }
        if (count <= 9) Row(Modifier.padding(horizontal = 4.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            for (i in 0 until count) {
                val w by animateDpAsState(if (i == step) 14.dp else 5.dp, label = "dot")
                Box(Modifier.size(width = w, height = 5.dp).clip(CircleShape).background(if (i == step) T.c.accent else T.c.faint).clickable { onStep(i) })
            }
        } else Text("${step + 1} / $count", style = T.t.tiny, color = T.c.text, modifier = Modifier.padding(horizontal = 8.dp))
        StepArrow(Ic.Forward, "Next", step < count - 1) { onStep(step + 1) }
    }
}

@Composable
private fun StepArrow(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(28.dp).clip(CircleShape).background(if (enabled) T.c.surfaceHi else Color.Transparent).clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(13.dp), tint = if (enabled) T.c.text else T.c.faint)
    }
}

/** The caption: its first line is the step's name, the rest explains it. */
@Composable
private fun Caption(caption: String, modifier: Modifier = Modifier) {
    val head = caption.substringBefore('\n').trim()
    val rest = caption.substringAfter('\n', "").trim()
    Column(modifier.fillMaxWidth()) {
        if (head.isNotEmpty()) Text(head, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text)
        if (rest.isNotEmpty()) Text(rest, style = T.t.small, color = T.c.muted, modifier = Modifier.padding(top = 2.dp))
    }
}

/** An explainer full screen: the frame to zoom and pan, swipe sideways (or ‹ ›) to step, the caption one tap away. */
@Composable
fun ExplainerScreen(path: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    Loaded("explainer:$path", "Explainer", load = { loadExplainer(app, path, fresh = true) }) { d, reload ->
        val place = remember(path) { ExplainerPlace.of(path) }
        val v = place.variant(d)
        val steps = v.steps
        val step = place.step.coerceIn(0, steps.lastIndex)
        val frame = steps[step]
        val look = remember(path) { PictureLook() }
        var captionOpen by rememberSaveable { mutableStateOf(false) }
        val fv = rememberFrame(frame.uri(1400), 1400)
        val bmp = fv.shown?.takeIf { fv.current } // full screen shows only the selected step's pixels
        LaunchedEffect(fv.changed, frame.uri(1400)) { if (fv.changed) reload() }
        LaunchedEffect(frame.uri(1400)) { steps.getOrNull(step + 1)?.let { runCatching { loadImage(app, it.uri(1400), 1400) } } }
        fun go(to: Int) { val n = to.coerceIn(0, steps.lastIndex); if (n != place.step) { Haptics.tick(ctx); place.step = n } }
        // All frame: the step's caption and the controls wait behind the lock (see Chrome.kt); stepping names the
        // step for a moment.
        val chrome = rememberChrome(path)
        Box(Modifier.fillMaxSize().background(T.c.bg).pokesChrome(chrome)) {
            ZoomableImage(
                bmp, frame.frame, onPage = { go(step + it) }, look = look,
                // Long-press quotes this step's frame into the message being gathered, as on the card.
                onLongPress = bmp?.let { b -> { Haptics.click(ctx); quoteImage(app, frame.frame, b, origin = frame.frame) } },
            )
            if (fv.failed) Text(
                "The picture did not load · tap to try again", style = T.t.tiny, color = T.c.muted,
                modifier = Modifier.align(Alignment.Center).clip(CircleShape).background(Color(0xE6151518)).clickable { fv.retry() }.padding(horizontal = 10.dp, vertical = 5.dp),
            )
            ChromeLock(chrome)
            ChromeNote(frame.caption.substringBefore('\n').trim().ifEmpty { "Step ${step + 1}" }, "${frame.frame}", chrome)
            // The step's name at the top; a tap opens the whole caption over the frame (and closes it again).
            val head = frame.caption.substringBefore('\n').trim()
            androidx.compose.animation.AnimatedVisibility(
                chrome.shown && (head.isNotEmpty() || captionOpen), Modifier.align(Alignment.TopCenter).padding(top = 38.dp, start = 30.dp, end = 30.dp),
                enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
            ) {
                Column(
                    Modifier.clip(RoundedCornerShape(14.dp))
                        .background(Color(0xE6151518)).clickable { captionOpen = !captionOpen }.padding(horizontal = 10.dp, vertical = 5.dp).animateContentSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(head, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = if (captionOpen) 3 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                    if (captionOpen) {
                        val rest = frame.caption.substringAfter('\n', "").trim()
                        if (rest.isNotEmpty()) Text(rest, style = T.t.tiny, color = T.c.muted, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
            // Controls: slim, at the bottom edge like the page viewer, there at every zoom: ‹ n/N ›, a variant switch, ✎.
            PictureBar(chrome.shown) {
                PictureKey(Ic.Back, "Back", enabled = step > 0) { go(step - 1) }
                Text("${step + 1} / ${steps.size}", style = T.t.tiny, color = T.c.text, modifier = Modifier.padding(horizontal = 4.dp))
                PictureKey(Ic.Forward, "Next", enabled = step < steps.lastIndex) { go(step + 1) }
                // Each switch cycles through its options: one tap shows the other variant at the same step.
                for (c in d.controls) {
                    val cur = place.values[c.id] ?: v.values[c.id] ?: c.options.first().first
                    val label = c.options.firstOrNull { it.first == cur }?.second ?: cur
                    Text(
                        shortOption(label), style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.accent, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 2.dp).clip(CircleShape).background(T.c.accentDim).clickable {
                            val i = c.options.indexOfFirst { it.first == cur }
                            Haptics.tick(ctx); place.choose(d, c.id, c.options[(i + 1) % c.options.size].first)
                        }.padding(horizontal = 7.dp, vertical = 1.dp),
                    )
                }
                MarkKey(enabled = bmp != null) {
                    bmp?.let { b ->
                        // The frame of this step is a file on the PC: the agent can look at it whole.
                        val from = place.variant(d).steps.getOrNull(step)?.frame
                        nav.go("mark", MarkArgs(b, "${d.title.ifEmpty { "Explainer" }}, step ${step + 1}", app.store.lastSessionId, source = from, view = look.view()))
                    }
                }
            }
        }
    }
}

/**
 * The explainer an `explainer_render` tool call saved: from its structured result (metadata.figures), else from
 * its text, "Saved: <path> (n frames)", where the path runs to ".explainer.json" (spaces in it included).
 */
fun explainerOfTool(p: io.ocwatch.app.data.Part): String? {
    if (!p.name.contains("explainer")) return null
    (p.metadata?.get("figures") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }?.firstOrNull { isExplainerFile(it) }?.let { return it }
    val text = p.content.joinToString("\n") { (it as? JsonObject)?.get("text").text }
    return explainerSavedPath(text)
}

fun explainerSavedPath(text: String): String? =
    Regex("""Saved: (/.*?\.explainer\.json)(?=\s*\(\d+ frames?\)|\s*$)""", RegexOption.MULTILINE).find(text)?.groupValues?.get(1)
