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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

/** A small mark and a number: "▢ 8". */
@Composable
private fun CountChip(icon: androidx.compose.ui.graphics.vector.ImageVector, n: Int, color: Color) {
    Row(Modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).padding(horizontal = 7.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(11.dp), tint = color)
        Spacer(Modifier.width(3.dp))
        Text("$n", style = T.t.tiny.copy(fontWeight = FontWeight.SemiBold), color = color, maxLines = 1)
    }
}

/** A checkout's state: its colour and its word. */
@Composable
internal fun treeState(t: Tree): Pair<Color, String> = when {
    t.running > 0 -> T.c.accent to "Running"
    !t.git -> T.c.faint to "No Git"
    t.files > 0 -> T.c.yellow to many(t.files, "file")
    else -> T.c.green to "Clean"
}

/** A folder's name as a project reads: its last part; a dated work package ("2026-12-04-session-e8a2af") loses its date and id. */
internal fun folderTitle(path: String): String {
    val last = path.trimEnd('/').substringAfterLast('/').ifEmpty { path }
    val m = Regex("^\\d{4}-\\d{2}-\\d{2}-(.+?)(-[0-9a-f]{6})?$").find(last) ?: return last
    return m.groupValues[1].replace('-', ' ')
}

/** Where a folder lives, readable: home as ~, dated work packages by their name, at most the last three parts. */
internal fun whereTitle(path: String): String {
    val home = Regex("^/home/[^/]+").find(path)?.value
    val rel = if (home != null && path.startsWith(home)) path.removePrefix(home) else path
    val parts = rel.trim('/').split('/').filter { it.isNotEmpty() }.map { folderTitle(it) }
    val head = if (home != null && path.startsWith(home)) "~" else ""
    return when {
        parts.isEmpty() -> head
        parts.size <= 3 -> (if (head.isEmpty()) "/" else "$head/") + parts.joinToString("/")
        else -> "…/" + parts.takeLast(3).joinToString("/")
    }
}

/**
 * A project as one card: its name and folder on top, then each checkout (the main one first, worktrees branching
 * off it), with a node in its state's colour, its branch, and its state in words; a tap opens what can be done there.
 */
@Composable
private fun ProjectCard(project: JsonObject, trees: List<Tree>, modifier: Modifier, onPick: (Tree) -> Unit) {
    val c = LocalContext.current
    val canonical = project["canonical"].text
    val name = project["name"].text.ifEmpty { folderTitle(canonical) }
    val tint = projectColor(name)
    // Where it lives: its parent folder, readable ("~" alone says nothing and is left out).
    val where = whereTitle(canonical.trimEnd('/').substringBeforeLast('/')).takeIf { it != "~" && it.isNotEmpty() && it != "/home" }
    val single = trees.singleOrNull()?.takeIf { it.root }
    if (single != null) {
        // One checkout: the project is the checkout, one row (not its name twice).
        val (node, word) = treeState(single)
        val press = rememberPress()
        Row(
            modifier.fillMaxWidth().heightIn(min = 52.dp).pressScale(press).clip(RoundedCornerShape(26.dp)).background(T.c.surface)
                .semantics(mergeDescendants = true) { contentDescription = "$name, $word" }
                .pressClick(press) { Haptics.tick(c); onPick(single) }.padding(start = 9.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp)) {
                Box(Modifier.size(30.dp).clip(CircleShape).background(tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                    Text(name.firstOrNull()?.uppercase() ?: "·", style = T.t.small.copy(fontWeight = FontWeight.Bold), color = tint, maxLines = 1)
                }
                Box(Modifier.align(Alignment.BottomEnd).size(10.dp).clip(CircleShape).background(T.c.surface).padding(2.dp).clip(CircleShape).background(node))
            }
            Spacer(Modifier.width(9.dp))
            Column(Modifier.weight(1f)) {
                Text(single.branch.takeIf { single.git && it.isNotEmpty() && it != name }?.let { "$name · $it" } ?: name,
                    style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(word, style = T.t.tiny, color = node, maxLines = 1)
                    if (single.git && single.files > 0) {
                        Text("  +${compactNumber(single.additions)}", style = T.t.tiny, color = T.c.green, maxLines = 1)
                        Text(" −${compactNumber(single.deletions)}", style = T.t.tiny, color = T.c.red, maxLines = 1)
                    }
                    if (where != null) Text("  $where", style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
            if (single.sessions > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(4.dp))
                Icon(Ic.Chat, null, Modifier.size(11.dp), tint = if (single.running > 0) T.c.accent else T.c.faint)
                Spacer(Modifier.width(2.dp))
                Text("${single.sessions}", style = T.t.tiny, color = if (single.running > 0) T.c.accent else T.c.faint, maxLines = 1)
            }
        }
        return
    }
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface)) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 12.dp, top = 9.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(tint.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Text(name.firstOrNull()?.uppercase() ?: "·", style = T.t.small.copy(fontWeight = FontWeight.Bold), color = tint, maxLines = 1)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = T.t.small.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (where != null) Text(where, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        for ((i, t) in trees.withIndex()) {
            val (node, word) = treeState(t)
            val press = rememberPress(0.98f)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 40.dp).pressScale(press)
                    .semantics(mergeDescendants = true) { contentDescription = "${t.branch.ifEmpty { folderTitle(t.directory) }}, $word" }
                    .pressClick(press) { Haptics.tick(c); onPick(t) }.padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The graph: the main checkout's trunk down the card, each worktree branching off it to its node.
                val trunk = T.c.line
                Canvas(Modifier.width(36.dp).height(40.dp)) {
                    val x0 = 23.dp.toPx()
                    val mid = size.height / 2
                    val w = 1.6.dp.toPx()
                    val last = i == trees.lastIndex
                    if (t.root) {
                        if (!last) drawLine(trunk, Offset(x0, mid), Offset(x0, size.height), w)
                        drawCircle(node, 5.dp.toPx(), Offset(x0, mid))
                        drawCircle(Color(0xFF141417), 2.dp.toPx(), Offset(x0, mid))
                    } else {
                        val x1 = x0 + 8.dp.toPx()
                        drawLine(trunk, Offset(x0, 0f), Offset(x0, if (last) mid - 6.dp.toPx() else size.height), w)
                        val path = Path().apply { moveTo(x0, mid - 8.dp.toPx()); cubicTo(x0, mid, x0, mid, x1 - 4.dp.toPx(), mid) }
                        drawPath(path, trunk, style = Stroke(w, cap = StrokeCap.Round))
                        drawCircle(node, 4.dp.toPx(), Offset(x1, mid))
                    }
                }
                Spacer(Modifier.width(if (t.root) 4.dp else 10.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.branch.ifEmpty { folderTitle(t.directory) }, style = T.t.small.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(word, style = T.t.tiny, color = node, maxLines = 1)
                        if (t.git && t.files > 0) {
                            Text("  +${compactNumber(t.additions)}", style = T.t.tiny, color = T.c.green, maxLines = 1)
                            Text(" −${compactNumber(t.deletions)}", style = T.t.tiny, color = T.c.red, maxLines = 1)
                        }
                    }
                }
                if (t.sessions > 0) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Chat, null, Modifier.size(11.dp), tint = if (t.running > 0) T.c.accent else T.c.faint)
                    Spacer(Modifier.width(2.dp))
                    Text("${t.sessions}", style = T.t.tiny, color = if (t.running > 0) T.c.accent else T.c.faint, maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(5.dp))
    }
}

internal class Tree(val directory: String, val root: Boolean, val branch: String, val files: Int, val additions: Long, val deletions: Long, val sessions: Int, val running: Int, val git: Boolean)

/**
 * Worktrees as a branch graph: a trunk for the main checkout, a branch curving off for each worktree,
 * the node coloured by state (running, changed, clean) and the size of the change drawn as a bar.
 */
@Composable
fun WorktreesScreen() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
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
                                status.sumOf { it["additions"].long }, status.sumOf { it["deletions"].long }, mine.size, mine.count { store.activeIn(it.id) },
                                vcs["provider"].text.isNotEmpty() || vcs.path("branch", "current").text.isNotEmpty(),
                            )
                        }
                    }.awaitAll()
                }
            }.awaitAll()
        }
    }) { groups, reload ->

        // One card per project (the user, 2026-12-04: a legend of four words squeezed the last one off the dial, and
        // folder fragments as headings looked broken). Each checkout says its own state in words and colour, so no
        // legend is needed: running, changed (with its size), clean, or not under Git.
        ListScreen { ctx ->
            item {
                val running = groups.sumOf { g -> g.second.count { it.running > 0 } }
                val changed = groups.sumOf { g -> g.second.count { it.git && it.files > 0 } }
                Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Worktrees", style = T.t.title, color = T.c.text)
                    Spacer(Modifier.height(3.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        CountChip(Ic.Folder, groups.size, T.c.muted)
                        if (running > 0) CountChip(Ic.Bolt, running, T.c.accent)
                        if (changed > 0) CountChip(Ic.Diff, changed, T.c.yellow)
                    }
                }
            }
            for ((project, trees) in groups) {
                val sorted = trees.sortedBy { !it.root }
                item(key = "p" + project["id"].text) {
                    ProjectCard(project, sorted, morph(ctx.spec)) { nav.go("worktree", it) }
                }
            }
            if (groups.isEmpty()) item { Text("No projects", style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = morph(ctx.spec).padding(10.dp)) }
            item { Item("Refresh", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec), onClick = reload) }
        }
    }
}

/** One checkout: its state, and what can be done there (its own page, so swiping back returns to the list). */
@Composable
internal fun WorktreeScreen(p: Tree) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val (node, word) = treeState(p)
    ListScreen { ctx ->
        item {
            Column(morph(ctx.spec).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (p.git) Ic.Branch else Ic.Folder, null, Modifier.size(18.dp), tint = node)
                Spacer(Modifier.height(3.dp))
                Text(p.branch.ifEmpty { folderTitle(p.directory) }, style = T.t.title, color = T.c.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 16.dp))
                whereTitle(p.directory).takeIf { it != "~" }?.let { Text(it, style = T.t.tiny, color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 22.dp)) }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.clip(CircleShape).background(node.copy(alpha = 0.13f)).padding(horizontal = 9.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(word, style = T.t.tiny.copy(fontWeight = FontWeight.Medium), color = node, maxLines = 1)
                    if (p.git && p.files > 0) {
                        Text("  +${compactNumber(p.additions)}", style = T.t.tiny, color = T.c.green, maxLines = 1)
                        Text(" −${compactNumber(p.deletions)}", style = T.t.tiny, color = T.c.red, maxLines = 1)
                    }
                }
            }
        }
        item { Item("New session here", icon = Ic.Plus, modifier = morph(ctx.spec)) {
            // The new-conversation draft (kept like the others); its folder becomes this one only if it holds nothing yet.
            val a = Drafts.forSession(null)
            if (a.isEmpty()) { a.draft.directory = p.directory; a.draft.directoryChosen = true }
            nav.go("compose", a)
        } }
        if (p.git) item { Item("See the changes", sub = if (p.files == 0) "Nothing changed" else many(p.files, "file"), icon = Ic.Diff, modifier = morph(ctx.spec)) { nav.go("diff", DiffArgs(directory = p.directory)) } }
        item { Item("See the files", icon = Ic.Folder, modifier = morph(ctx.spec)) { nav.go("wbFiles", p.directory) } }
        item { Item("Workbench", icon = Ic.Windows, modifier = morph(ctx.spec)) { app.ui.directory = p.directory; nav.go("workbench") } }
    }
}
