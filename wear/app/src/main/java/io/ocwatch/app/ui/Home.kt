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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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

/**
 * One conversation, readable at a glance (the user, 2026-11-30: the list was dense small words, thin, nothing said
 * what each was about). Three things only:
 *  - a big round mark: what it is about, as an icon from its title (a controller, a wrench, a globe …), else the
 *    project's first letter; its colour is the project's, so one project's conversations look alike;
 *  - the title, larger and bold, up to two lines; no folder path;
 *  - one short mark on the right: waiting for you (shield), running (dots), failed (red dot), else how long ago.
 */
@Composable
fun SessionRow(s: SessionInfo, modifier: Modifier = Modifier) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val pending = store.pendingFor(s.id)
    val busy = store.busy.containsKey(s.id)
    val title = s.title.trim().ifEmpty { "新会话" }
    val project = projectName(s.directory)
    val tint = projectColor(project)
    val topic = topicIcon(title)
    val ago = shortAgo(s.updated)
    val said = listOf(title, if (pending > 0) "等你确认" else if (busy) "运行中" else if (s.outcome == "failed") "失败" else relativeTime(s.updated), project)
        .filter { it.isNotEmpty() }.joinToString("，")
    Row(
        modifier.fillMaxWidth().heightIn(min = 58.dp).clip(RoundedCornerShape(28.dp)).background(T.c.surface).focusRing(RoundedCornerShape(28.dp))
            .semantics(mergeDescendants = true) { contentDescription = said }
            .clickable { Haptics.tick(ctx); nav.go("session", s.id) }.padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(tint.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
            if (topic != null) Icon(topic, null, Modifier.size(20.dp), tint = tint)
            else Text(project.firstOrNull()?.uppercase() ?: "·", style = T.t.body.copy(fontWeight = FontWeight.Bold), color = tint, maxLines = 1)
        }
        Spacer(Modifier.width(10.dp))
        Text(title, style = T.t.body.copy(fontWeight = FontWeight.SemiBold), color = T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(6.dp))
        Box(Modifier.heightIn(min = 16.dp), contentAlignment = Alignment.Center) {
            when {
                pending > 0 -> Icon(Ic.Shield, null, Modifier.size(16.dp), tint = T.c.yellow)
                busy -> Dots(modifier = Modifier.size(20.dp, 6.dp))
                s.outcome == "failed" -> Box(Modifier.size(8.dp).clip(CircleShape).background(T.c.red))
                else -> Text(ago, style = T.t.tiny, color = T.c.faint, maxLines = 1)
            }
        }
    }
}

/** The project a conversation belongs to: its folder's name ("" for the home folder itself). */
internal fun projectName(dir: String): String {
    val p = dir.trimEnd('/').replace(Regex("^/home/[^/]+"), "")
    if (p.isEmpty()) return ""
    // Work packages and worktrees are named after what they are for; the project is the folder above them.
    val parts = p.split('/').filter { it.isNotEmpty() }
    val i = parts.indexOfFirst { it == "work" || it == "opencode-watch-wt" || it.endsWith("-wt") }
    return (if (i > 0) parts[i - 1] else parts.firstOrNull() ?: "").ifEmpty { parts.lastOrNull() ?: "" }
}

/** A steady colour per project (the same project always the same). */
@Composable
internal fun projectColor(project: String): androidx.compose.ui.graphics.Color {
    val c = T.c
    val hues = listOf(c.blue, c.purple, c.green, c.yellow, c.cyan, c.red, c.accent)
    if (project.isEmpty()) return c.muted
    return hues[(project.hashCode() and 0x7fffffff) % hues.size]
}

/** What a conversation is about, as an icon, from words in its title (Chinese or English); null when nothing fits. */
internal fun topicIcon(title: String): androidx.compose.ui.graphics.vector.ImageVector? {
    val t = title.lowercase()
    return TOPICS.firstOrNull { it.first.containsMatchIn(t) }?.second
}

private val TOPICS: List<Pair<Regex, androidx.compose.ui.graphics.vector.ImageVector>> = listOf(
    Regex("手柄|游戏|gta|game|steam|controller|gamepad|xbox|sunshine|moonlight") to Ic.Gamepad,
    Regex("手表|watch|wear") to Ic.Clock,
    Regex("bug|修复|报错|错误|fix|crash|崩溃|卡住|卡死") to Ic.Wrench,
    Regex("review|审查|审核|codex") to Ic.Eye,
    Regex("视频|video|播放|音频|audio|声音") to Ic.Play,
    Regex("图片|图像|image|截图|screenshot|视觉|vision|blender|gimp|渲染|render") to Ic.Image,
    Regex("网页|浏览器|browser|chrome|web|网站|下载") to Ic.Globe,
    Regex("记忆|memory|hindsight") to Ic.Book,
    Regex("\\bui\\b|界面|设计|design|侧栏|panel|布局|样式") to Ic.Sliders,
    Regex("git|github|pr\\b|merge|分支|branch|snapshot|快照") to Ic.Branch,
    Regex("测试|\\btests?\\b|qualif") to Ic.Check,
    Regex("模型|model|gpu|显卡|vllm|qwen|glm|bonsai") to Ic.Model,
    Regex("终端|terminal|shell|ssh|命令") to Ic.Terminal,
    Regex("文件|file|pdf|word|ppt|文档|doc|报告|report") to Ic.File,
    Regex("考试|作业|课程|homework|exam|cs\\d|ece|math|m116") to Ic.Book,
    Regex("安全|security|权限|sandbox|沙箱") to Ic.Shield,
    Regex("上线|部署|deploy|release|发布|go.?live") to Ic.Bolt,
    Regex("数据|chart|图表|统计|性能|perf") to Ic.Chart,
)

/** How long ago, in two or three characters: 刚刚, 5分, 3时, 昨天, 4天, 11/27. */
internal fun shortAgo(ms: Long, now: Long = System.currentTimeMillis()): String {
    if (ms <= 0) return ""
    val s = (now - ms) / 1000
    val days = java.util.concurrent.TimeUnit.MILLISECONDS.toDays(startOfDay(now) - startOfDay(ms))
    return when {
        s < 60 -> "刚刚"
        s < 3600 -> "${s / 60}分"
        days == 0L -> "${s / 3600}时"
        days == 1L -> "昨天"
        days < 7 -> "${days}天"
        else -> java.text.SimpleDateFormat("M/d", java.util.Locale.CHINA).format(java.util.Date(ms))
    }
}

private fun startOfDay(ms: Long): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = ms; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis
