package io.ocwatch.app.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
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

    // Conversations only: the agents, reviewers and background commands of one are windows inside it (a request or
    // work in any of them marks the conversation), and sessions scripts run for themselves are not listed at all.
    val attention = store.sessions.filter { store.pendingIn(it.id) > 0 }
    val orphanRequests = (store.permissions + store.forms).map { it["sessionID"].text }.distinct()
        .filter { id -> store.rootOf(id).let { r -> store.sessions.none { it.id == r } } }
        .distinctBy { store.rootOf(it) }
    val running = store.sessions.filter { store.activeIn(it.id) && store.pendingIn(it.id) == 0 }
    // Newest first by when each last changed (the list keeps its own order when one is updated in place).
    val rest = store.sessions.filter { it !in attention && it !in running }.sortedByDescending { it.updated }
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
                RoundAction(Ic.Windows, size = 40.dp, description = "Workbench") { nav.go("workbench") }
                RoundAction(Ic.Plus, size = 50.dp, description = "New session", container = T.c.accent, tint = T.c.onAccent) { nav.go("compose", Drafts.forSession(null)) }
                RoundAction(Ic.Mesh, size = 40.dp, description = "More") { nav.go("hub") }
            }
        }
        // Waiting for the wearer first (shield, amber), then running (moving dots), then the rest by time: the row's
        // own mark says which, so no headings.
        items(attention.size, key = { "a" + attention[it].id }) { i -> SessionRow(attention[i], morph(ctx.spec)) }
        items(orphanRequests.size, key = { "o" + orphanRequests[it] }) { i ->
            val id = orphanRequests[i]
            Item(store.session(store.rootOf(id))?.title?.ifEmpty { null } ?: "Waiting for you", icon = Ic.Shield, tint = T.c.yellow, modifier = morph(ctx.spec)) { nav.go("session", id) }
        }
        items(running.size, key = { "r" + running[it].id }) { i -> SessionRow(running[i], morph(ctx.spec)) }
        // The three latest; the earlier ones only when the wearer scrolls down and opens them.
        val shown = if (earlier.value) rest else rest.take(RECENT)
        items(shown.size, key = { "s" + shown[it].id }) { i -> SessionRow(shown[i], morph(ctx.spec)) }
        if (!earlier.value && (rest.size > RECENT || store.sessionsCursor != null)) item {
            Item("Earlier", icon = Ic.Clock, tint = T.c.muted, modifier = morph(ctx.spec)) { earlier.value = true }
        }
        if (store.sessionsLoaded && store.sessions.isEmpty()) item {
            Icon(Ic.Chat, "No sessions yet", morph(ctx.spec).padding(16.dp).size(26.dp), tint = T.c.faint)
        }
        if (!store.sessionsLoaded && store.sessions.isEmpty() && store.conn != Conn.Offline) item { Dots(modifier = morph(ctx.spec).padding(12.dp)) }
        if (earlier.value && store.sessionsCursor != null) item {
            Item("Earlier", icon = Ic.Clock, tint = T.c.muted, modifier = morph(ctx.spec)) { store.act { store.moreSessions() } }
        }
        item { RoundAction(Ic.Search, morph(ctx.spec).padding(top = 2.dp), size = 36.dp, description = "Search sessions", container = T.c.surface, tint = T.c.muted) { nav.go("search") } }
    }
}

private const val RECENT = 3

/**
 * The connection as one dot: green, a quiet grey breathing while connecting, red offline. Connecting is what every
 * opening begins with and is no trouble, so it has no colour of trouble (2026-12-21, the user); a blink of the link is
 * not shown at all.
 */
@Composable
fun StatusDot(now: Conn, size: androidx.compose.ui.unit.Dp = 7.dp) {
    var conn by remember { mutableStateOf(now) }
    LaunchedEffect(now) {
        if (now == Conn.Connecting && conn == Conn.Online) delay(1200)
        conn = now
    }
    val pulse = if (conn == Conn.Connecting) {
        val t = androidx.compose.animation.core.rememberInfiniteTransition(label = "conn")
        t.animateFloat(0.3f, 1f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(650), androidx.compose.animation.core.RepeatMode.Reverse), label = "breath").value
    } else 1f
    Box(Modifier.size(size).graphicsLayer { alpha = pulse }.clip(CircleShape).background(when (conn) { Conn.Online -> T.c.green; Conn.Connecting -> T.c.muted; else -> T.c.red }))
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
    val pending = store.pendingIn(s.id)
    val busy = store.activeIn(s.id)
    // Helpers at work inside it: agents (their mark) or, when only commands run in the background, a terminal.
    val agentsWorking = store.busy.keys.any { it != s.id && store.rootOf(it) == s.id }
    val jobsWorking = !agentsWorking && store.workersIn(s.id) > 0
    val title = s.title.trim().ifEmpty { "New session" }
    val project = projectName(s.directory)
    val tint = projectColor(project)
    val topic = topicIcon(title)
    val ago = shortAgo(s.updated)
    // Heard as seen: a time ahead of this watch's clock is said as its date, like the row shows it.
    val spokenTime = if (s.updated - System.currentTimeMillis() > 120_000) ago else relativeTime(s.updated)
    val helpers = if (agentsWorking) "agents working" else if (jobsWorking) "running in the background" else ""
    val said = listOf(title, if (pending > 0) "Waiting on you" else if (busy) "Running" else if (s.outcome == "failed") "Failed" else spokenTime, helpers, project)
        .filter { it.isNotEmpty() }.joinToString(", ")
    Row(
        modifier.fillMaxWidth().heightIn(min = 58.dp).clip(RoundedCornerShape(28.dp)).background(T.c.surface).focusRing(RoundedCornerShape(28.dp))
            .semantics(mergeDescendants = true) { contentDescription = said }
            .clickable { Haptics.tick(ctx); nav.go("session", s.id) }.padding(start = 8.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp)) {
            Box(Modifier.size(38.dp).clip(CircleShape).background(tint.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                if (topic != null) Icon(topic, null, Modifier.size(20.dp), tint = tint)
                // No project (a conversation in the home folder) and no topic: a speech mark, never a lone dot.
                else if (project.isEmpty()) Icon(Ic.Chat, null, Modifier.size(18.dp), tint = tint)
                else Text(project.first().uppercase(), style = T.t.body.copy(fontWeight = FontWeight.Bold), color = tint, maxLines = 1)
            }
            // Its helpers at work, as one small mark on the conversation's own: never rows of their own.
            androidx.compose.animation.AnimatedVisibility(
                agentsWorking || jobsWorking, Modifier.align(Alignment.BottomEnd),
                enter = androidx.compose.animation.scaleIn(), exit = androidx.compose.animation.scaleOut(),
            ) {
                val c = if (agentsWorking) T.c.purple else T.c.green
                Box(Modifier.size(16.dp).clip(CircleShape).background(T.c.surface).padding(1.5.dp).clip(CircleShape).background(c.copy(alpha = 0.3f)), contentAlignment = Alignment.Center) {
                    Icon(if (agentsWorking) Ic.Agent else Ic.Terminal, null, Modifier.size(9.dp), tint = c)
                }
            }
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

/**
 * The project a conversation belongs to, from its folder: the first folder under home, past plain containers (src,
 * projects, Documents …), with a worktree root's "-wt" taken off (~/opencode-watch-wt/x is opencode-watch); work
 * packages inside a project (~/opencode/work/…) stay that project's. "" for the home folder itself.
 */
internal fun projectName(dir: String): String {
    val parts = dir.trimEnd('/').replace(Regex("^/home/[^/]+"), "").split('/').filter { it.isNotEmpty() }
    val name = parts.firstOrNull { it.lowercase() !in CONTAINERS } ?: parts.lastOrNull() ?: return ""
    return name.removeSuffix("-wt")
}

private val CONTAINERS = setOf("src", "projects", "project", "code", "repos", "git", "documents", "desktop", "文档", "桌面", "dev", "work")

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
    topic("手柄|游戏", "gta game steam controller gamepad xbox sunshine moonlight") to Ic.Gamepad,
    topic("手表", "watch wear") to Ic.Clock,
    topic("修复|报错|错误|崩溃|卡住|卡死|卡顿|排查|无响应", "bug fix crash troubleshoot") to Ic.Wrench,
    topic("审查|审核", "review codex") to Ic.Eye,
    topic("视频|播放|音频|声音", "video audio") to Ic.Play,
    topic("图片|图像|截图|视觉|渲染|相机|摄像头|照片|插画|动画|壁纸", "image screenshot vision blender gimp render camera svg") to Ic.Image,
    topic("网页|浏览器|网站|下载", "browser chrome web") to Ic.Globe,
    topic("记忆", "memory hindsight") to Ic.Book,
    topic("界面|设计|侧栏|布局|样式", "ui design panel") to Ic.Sliders,
    topic("分支|快照", "git github pr(?![A-Za-z0-9]) pull.request merge branch snapshot") to Ic.Branch,
    topic("测试", "test qualif") to Ic.Check,
    topic("模型|显卡", "model gpu vllm qwen glm bonsai") to Ic.Model,
    topic("终端|命令", "terminal shell ssh") to Ic.Terminal,
    topic("文件|文档|报告", "file pdf word ppt docs?(?![A-Za-z0-9]) report") to Ic.File,
    topic("考试|作业|课程|复习|讲解|套题|学习", "homework exam cs.?\\d ece math m116 lecture") to Ic.Book,
    topic("安全|权限|沙箱", "security sandbox") to Ic.Shield,
    topic("上线|部署|发布", "deploy release go.?live") to Ic.Bolt,
    topic("数据|图表|统计|性能", "chart perf") to Ic.Chart,
    topic("求职|简历|面试|投递", "resume interview") to Ic.Form,
    topic("翻译|英语|发音", "translat") to Ic.Text,
    topic("更新|升级|安装|驱动", "update upgrade install driver") to Ic.Refresh,
    topic("调研|研究|推荐|选型|对比", "research compare") to Ic.Search,
    topic("电脑|桌面|微信|系统", "desktop computer linux") to Ic.Computer,
    topic("进度|状态|验收", "status progress") to Ic.Gauge,
)

/**
 * Chinese words anywhere; English ones only where a word starts: after anything but a Latin letter or digit, so
 * "fixes" and "处理Git问题" match while "prefix" and "digital" do not.
 */
private fun topic(zh: String, en: String): Regex =
    Regex(zh + "|" + en.split(' ').filter { it.isNotEmpty() }.joinToString("|") { "(?<![A-Za-z0-9])$it" })

/** How long ago, in two or three characters: now, 5m, 3h, 1d, 4d, 11/27 (also for a time in the future). */
internal fun shortAgo(ms: Long, now: Long = System.currentTimeMillis()): String {
    if (ms <= 0) return ""
    val s = (now - ms) / 1000
    val zone = java.time.ZoneId.systemDefault()
    val then = java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val days = java.time.temporal.ChronoUnit.DAYS.between(then, today)       // calendar days, not 24-hour spans
    return when {
        s < -120 -> "${then.monthValue}/${then.dayOfMonth}"                    // ahead of this watch's clock: its date
        s < 60 -> "now"
        s < 3600 -> "${s / 60}m"
        days == 0L -> "${s / 3600}h"
        days < 7 -> "${days}d"
        else -> "${then.monthValue}/${then.dayOfMonth}"
    }
}
