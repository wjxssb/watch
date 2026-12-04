package io.ocwatch.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

/*
 * Pictures instead of rows of numbers. On a watch a shape is read in one glance;
 * a list of figures has to be read line by line.
 */

class Ring(val label: String, val fraction: Float, val color: Color, val value: String)

/** Concentric gauge rings with a legend: how loaded is the machine, at a glance. */
@Composable
fun RingGauge(rings: List<Ring>, center: String, sub: String, modifier: Modifier = Modifier, size: Dp = 94.dp) {
    val track = T.c.line
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // The name sits above the rings: with four rings the hole in the middle is too small for words.
        Text(center, style = T.t.title, color = T.c.text, maxLines = 1)
        Text(sub, style = T.t.tiny, color = T.c.muted, maxLines = 1)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(size)) {
                val w = 6.5.dp.toPx()
                val gap = 2.5.dp.toPx()
                rings.forEachIndexed { i, r ->
                    val inset = w / 2 + i * (w + gap)
                    val tl = Offset(inset, inset)
                    val sz = Size(this.size.width - inset * 2, this.size.height - inset * 2)
                    drawArc(track, -90f, 360f, false, tl, sz, style = Stroke(w))
                    drawArc(r.color, -90f, 360f * r.fraction.coerceIn(0.012f, 1f), false, tl, sz, style = Stroke(w, cap = StrokeCap.Round))
                }
            }
            Icon(Ic.Computer, null, Modifier.size(16.dp), tint = T.c.faint)
        }
        Spacer(Modifier.height(5.dp))
        for (pair in rings.chunked(2)) {
            // The legend sits low on the dial, where the glass has narrowed: it keeps its words off the curve
            // instead of having them sliced (looked at 2026-12-03, 内存 97% lost its last character).
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (r in pair) Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(r.color))
                    Spacer(Modifier.width(4.dp))
                    Text(r.label, style = T.t.tiny, color = T.c.muted)
                    Spacer(Modifier.width(4.dp))
                    Text(r.value, style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = T.c.text)
                }
            }
        }
    }
}

/** Daily activity as bars; the last bar (today) is highlighted. */
@Composable
fun ActivityBars(values: List<Long>, modifier: Modifier = Modifier, height: Dp = 54.dp) {
    val color = T.c.accent
    val dim = T.c.accentDim
    val max = (values.maxOrNull() ?: 1L).coerceAtLeast(1L).toFloat()
    Canvas(modifier.fillMaxWidth().height(height)) {
        if (values.isEmpty()) return@Canvas
        val n = values.size
        val gap = 2.dp.toPx()
        val bw = ((size.width - gap * (n - 1)) / n).coerceAtLeast(1f)
        values.forEachIndexed { i, v ->
            val h = (size.height * (v / max)).coerceAtLeast(if (v > 0) 2.dp.toPx() else 1f)
            drawRoundRect(
                if (i == n - 1) color else if (v > 0) color.copy(alpha = 0.55f) else dim.copy(alpha = 0.5f),
                Offset(i * (bw + gap), size.height - h), Size(bw, h), CornerRadius(bw / 2.5f),
            )
        }
    }
}

/** One horizontal bar split by share, with a legend. */
@Composable
fun ShareBar(parts: List<Triple<String, Long, Color>>, modifier: Modifier = Modifier) {
    val total = parts.sumOf { it.second }.coerceAtLeast(1L).toFloat()
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(10.dp).clip(CircleShape)) {
            for ((_, v, c) in parts) if (v > 0) Box(Modifier.weight((v / total).coerceAtLeast(0.01f)).fillMaxHeight().background(c))
        }
        for ((label, v, c) in parts) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(c))
            Spacer(Modifier.width(5.dp))
            Text(label, style = T.t.tiny, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text("${(v * 100 / total).toInt()}%", style = T.t.tiny, color = T.c.muted)
        }
    }
}

/** Additions and deletions as one two-colour bar. */
@Composable
fun ChangeBar(additions: Long, deletions: Long, files: Int, modifier: Modifier = Modifier) {
    val total = (additions + deletions).coerceAtLeast(1L).toFloat()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (files == 0) Text("Clean", style = T.t.tiny, color = T.c.green)
        else {
            Row(Modifier.width(44.dp).height(6.dp).clip(CircleShape).background(T.c.line)) {
                if (additions > 0) Box(Modifier.weight(additions / total).fillMaxHeight().background(T.c.green))
                if (deletions > 0) Box(Modifier.weight(deletions / total).fillMaxHeight().background(T.c.red))
            }
            Spacer(Modifier.width(5.dp))
            Text("+$additions", style = T.t.tiny, color = T.c.green)
            Spacer(Modifier.width(3.dp))
            Text("−$deletions", style = T.t.tiny, color = T.c.red)
        }
    }
}

// ----------------------------------------------------------------- worktrees

private class Tree(val directory: String, val root: Boolean, val branch: String, val files: Int, val additions: Long, val deletions: Long, val sessions: Int, val running: Int, val git: Boolean)

/**
 * Worktrees as a branch graph: a trunk for the main checkout, a branch curving off for each worktree,
 * the node coloured by state (running, changed, clean) and the size of the change drawn as a bar.
 */
@Composable
fun WorktreesScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    var picked by remember { mutableStateOf<Tree?>(null) }
    Loaded("worktrees", "Worktrees", load = {
        val projects = store.api.get("/api/project").arr.mapNotNull { it.obj }
            .filter { p -> val c = p["canonical"].text; !c.contains("/.local/") && !c.startsWith("/tmp") && c != "/" }
            .sortedByDescending { it.path("time", "active").long }.take(8)
        coroutineScope {
            projects.map { p ->
                async {
                    val dirs = runCatching { store.api.get("/api/worktree", mapOf("projectID" to p["id"].text)).arr.mapNotNull { it.obj } }.getOrDefault(emptyList())
                        .ifEmpty { listOf(JsonObject(mapOf("directory" to kotlinx.serialization.json.JsonPrimitive(p["canonical"].text)))) }.take(8)
                    p to dirs.map { d ->
                        async {
                            val dir = d["directory"].text
                            val vcs = runCatching { store.api.data("/api/vcs", store.api.loc(dir)).obj }.getOrNull()
                            val status = runCatching { store.api.data("/api/vcs/status", store.api.loc(dir)).arr.mapNotNull { it.obj } }.getOrDefault(emptyList())
                            val mine = store.sessions.filter { it.directory == dir }
                            Tree(
                                dir, d["strategy"].text.isEmpty(), vcs.path("branch", "current").text, status.size,
                                status.sumOf { it["additions"].long }, status.sumOf { it["deletions"].long }, mine.size, mine.count { store.busy.containsKey(it.id) },
                                vcs["provider"].text.isNotEmpty() || vcs.path("branch", "current").text.isNotEmpty(),
                            )
                        }
                    }.awaitAll()
                }
            }.awaitAll()
        }
    }) { groups, reload ->
        val p = picked
        if (p != null) {
            ListScreen { ctx ->
                item { Heading(p.branch.ifEmpty { p.directory.substringAfterLast('/') }, sub = shortPath(p.directory), modifier = morph(ctx.spec)) }
                item { Item("New session here", icon = Ic.Plus, modifier = morph(ctx.spec)) {
                    // The new-conversation draft (kept like the others); its folder becomes this one only if it holds nothing yet.
                    val a = Drafts.forSession(null)
                    if (a.isEmpty()) { a.draft.directory = p.directory; a.draft.directoryChosen = true }
                    picked = null; nav.go("compose", a)
                } }
                item { Item("See the changes", sub = if (p.files == 0) "Nothing changed" else many(p.files, "file"), icon = Ic.Diff, modifier = morph(ctx.spec)) { nav.go("diff", DiffArgs(directory = p.directory)) } }
                item { Item("See the files", icon = Ic.Folder, modifier = morph(ctx.spec)) { nav.go("wbFiles", p.directory) } }
                item { Item("Workbench", icon = Ic.Windows, modifier = morph(ctx.spec)) { app.ui.directory = p.directory; nav.go("workbench") } }
                item { Item("Back", icon = Ic.Back, tint = T.c.muted, modifier = morph(ctx.spec)) { picked = null } }
            }
            return@Loaded
        }
        ListScreen { ctx ->
            item { Heading("Worktrees", sub = "${many(groups.sumOf { it.second.size }, "checkout")} · ${many(groups.size, "project")}", modifier = morph(ctx.spec)) }
            item {
                Row(morph(ctx.spec).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    for ((label, color) in listOf("Running" to T.c.accent, "Changed" to T.c.yellow, "Clean" to T.c.green, "No Git" to T.c.faint)) Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
                        Spacer(Modifier.width(3.dp))
                        Text(label, style = T.t.tiny, color = T.c.muted)
                    }
                }
            }
            for ((project, trees) in groups) {
                val sorted = trees.sortedBy { !it.root }
                item(key = "h" + project["id"].text) { Section(project["name"].text.ifEmpty { shortPath(project["canonical"].text) }, morph(ctx.spec)) }
                items(sorted.size, key = { project["id"].text + sorted[it].directory }) { i ->
                    val t = sorted[i]
                    val c = LocalContext.current
                    val node = when {
                        t.running > 0 -> T.c.accent
                        !t.git -> T.c.faint
                        t.files > 0 -> T.c.yellow
                        else -> T.c.green
                    }
                    val trunk = T.c.line
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(14.dp)).clickable { Haptics.tick(c); picked = t }.padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // The graph column: trunk on the left, a branch bending right to this checkout's node.
                        Canvas(Modifier.width(38.dp).height(42.dp)) {
                            val x0 = 12.dp.toPx()
                            val x1 = 28.dp.toPx()
                            val mid = size.height / 2
                            val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
                            if (t.root) {
                                if (i < sorted.lastIndex) drawLine(trunk, Offset(x0, mid), Offset(x0, size.height), 2.dp.toPx())
                                drawCircle(node, 5.5.dp.toPx(), Offset(x0, mid))
                                drawCircle(Color.Black, 2.dp.toPx(), Offset(x0, mid))
                            } else {
                                drawLine(trunk, Offset(x0, 0f), Offset(x0, if (i < sorted.lastIndex) size.height else mid - 8.dp.toPx()), 2.dp.toPx())
                                val path = Path().apply {
                                    moveTo(x0, mid - 10.dp.toPx())
                                    cubicTo(x0, mid, x0, mid, x1 - 6.dp.toPx(), mid)
                                }
                                drawPath(path, trunk, style = stroke)
                                drawCircle(node, 5.dp.toPx(), Offset(x1, mid))
                            }
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (t.git) Ic.Branch else Ic.Folder, null, Modifier.size(12.dp), tint = node)
                                Spacer(Modifier.width(4.dp))
                                Text(t.branch.ifEmpty { t.directory.substringAfterLast('/') }, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (t.git) ChangeBar(t.additions, t.deletions, t.files) else Text(shortPath(t.directory), style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (t.sessions > 0) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Ic.Chat, null, Modifier.size(10.dp), tint = if (t.running > 0) T.c.accent else T.c.faint)
                                    Text(" ${t.sessions}", style = T.t.tiny, color = if (t.running > 0) T.c.accent else T.c.faint)
                                }
                            }
                        }
                    }
                }
            }
            if (groups.isEmpty()) item { Text("No projects", style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(ctx.spec).padding(10.dp)) }
            item { Item("Refresh", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec), onClick = reload) }
        }
    }
}
