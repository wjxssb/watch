package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.data.Conn
import io.ocwatch.app.data.SessionInfo
import io.ocwatch.app.net.get
import io.ocwatch.app.net.text

@Composable
fun Home() {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()

    val attention = store.sessions.filter { store.pendingFor(it.id) > 0 }
    val orphanRequests = (store.permissions + store.forms).map { it["sessionID"].text }.distinct().filter { id -> store.sessions.none { it.id == id } }
    val running = store.sessions.filter { store.busy.containsKey(it.id) && store.pendingFor(it.id) == 0 }
    // Newest first by when each last changed (the list keeps its own order when one is updated in place).
    val rest = store.sessions.filter { it.parentId.isEmpty() && it !in attention && it !in running }.sortedByDescending { it.updated }
    val earlier = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }

    ListScreen(
        overlay = { Bezel(attention = attention.isNotEmpty() || orphanRequests.isNotEmpty(), track = false) },
    ) { ctx ->
        item {
            // Only the connection, as one dot (the user, 2026-11-29: no name or mark beside it, no small words): green
            // online, a breathing amber while connecting, red offline. Which computer, and why offline, is one tap away.
            val context = LocalContext.current
            Box(
                morph(ctx.spec).size(28.dp).clip(CircleShape).clickable { Haptics.tick(context); nav.go("computer") },
                contentAlignment = Alignment.Center,
            ) { StatusDot(store.conn, size = 9.dp) }
        }
        item {
            // Three marks, no words: the computer's windows, a new session (the main action, larger), everything else.
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                RoundAction(Ic.Windows, size = 40.dp, description = "工作台") { nav.go("workbench") }
                RoundAction(Ic.Plus, size = 50.dp, description = "新会话", container = T.c.accent, tint = T.c.onAccent) { nav.go("compose", Drafts.forSession(null)) }
                RoundAction(Ic.Mesh, size = 40.dp, description = "更多") { nav.go("hub") }
            }
        }
        // Waiting for the wearer first (shield, amber), then running (moving dots), then the rest by time: the row's
        // own mark says which, so no headings.
        items(attention.size, key = { "a" + attention[it].id }) { i -> SessionRow(attention[i], morph(ctx.spec)) }
        items(orphanRequests.size, key = { "o" + orphanRequests[it] }) { i ->
            Item("待处理的请求", icon = Ic.Shield, tint = T.c.yellow, modifier = morph(ctx.spec)) { nav.go("session", orphanRequests[i]) }
        }
        items(running.size, key = { "r" + running[it].id }) { i -> SessionRow(running[i], morph(ctx.spec)) }
        // The three latest; the earlier ones only when the wearer scrolls down and opens them.
        val shown = if (earlier.value) rest else rest.take(RECENT)
        items(shown.size, key = { "s" + shown[it].id }) { i -> SessionRow(shown[i], morph(ctx.spec)) }
        if (!earlier.value && (rest.size > RECENT || store.sessionsCursor != null)) item {
            Item("更早的对话", icon = Ic.Clock, tint = T.c.muted, modifier = morph(ctx.spec)) { earlier.value = true }
        }
        if (store.sessionsLoaded && store.sessions.isEmpty()) item {
            Icon(Ic.Chat, "还没有会话", morph(ctx.spec).padding(16.dp).size(26.dp), tint = T.c.faint)
        }
        if (!store.sessionsLoaded && store.conn != Conn.Offline) item { Dots(modifier = morph(ctx.spec).padding(12.dp)) }
        if (earlier.value && store.sessionsCursor != null) item {
            Item("更早", icon = Ic.Clock, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act { store.moreSessions() } }
        }
        item { RoundAction(Ic.Search, morph(ctx.spec).padding(top = 2.dp), size = 36.dp, description = "搜索会话", container = T.c.surface, tint = T.c.muted) { nav.go("search") } }
    }
}

private const val RECENT = 3

/** The connection as one dot: green, amber breathing while connecting, red. */
@Composable
fun StatusDot(conn: Conn, size: androidx.compose.ui.unit.Dp = 7.dp) {
    val pulse = if (conn == Conn.Connecting) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "conn")
        t.animateFloat(0.3f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(650), androidx.compose.animation.core.RepeatMode.Reverse), label = "breath").value
    } else 1f
    Box(Modifier.size(size).graphicsLayer { alpha = pulse }.clip(CircleShape).background(when (conn) { Conn.Online -> T.c.green; Conn.Connecting -> T.c.yellow; else -> T.c.red }))
}

@Composable
fun SessionRow(s: SessionInfo, modifier: Modifier = Modifier) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val pending = store.pendingFor(s.id)
    val busy = store.busy.containsKey(s.id)
    Row(
        modifier.fillMaxWidth().heightIn(min = 46.dp).clip(RoundedCornerShape(22.dp)).background(T.c.surface).focusRing(RoundedCornerShape(22.dp))
            .clickable { Haptics.tick(ctx); nav.go("session", s.id) }.padding(start = 10.dp, end = 12.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
            when {
                pending > 0 -> Icon(Ic.Shield, null, Modifier.size(17.dp), tint = T.c.yellow)
                busy -> Dots(modifier = Modifier.size(20.dp, 6.dp))
                s.outcome == "failed" -> Box(Modifier.size(7.dp).clip(CircleShape).background(T.c.red))
                else -> Box(Modifier.size(7.dp).clip(CircleShape).background(T.c.line))
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(s.title.ifEmpty { "新会话" }, style = T.t.body.copy(fontWeight = FontWeight.Medium), color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val meta = listOf(
                if (pending > 0) "等你确认" else if (busy) "运行中" else relativeTime(s.updated),
                shortPath(s.directory).takeIf { it.trim() != "~" }.orEmpty(),
            ).filter { it.isNotEmpty() }.joinToString(" · ")
            Text(meta, style = T.t.tiny, color = if (pending > 0) T.c.yellow else T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
