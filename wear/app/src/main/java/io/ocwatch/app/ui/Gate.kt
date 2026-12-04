package io.ocwatch.app.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import io.ocwatch.app.App
import io.ocwatch.app.net.NodeState
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Everything between launching the app and having a paired, reachable PC:
 * Tailscale login, choosing the machine, one-time pairing.
 */
@Composable
fun Gate(app: App, content: @Composable () -> Unit) {
    val node by app.link.node.collectAsState()
    val ui = app.ui
    var paired by remember(ui.targetHost, ui.mode) { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }

    LaunchedEffect(app.store.unpaired) {
        if (app.store.unpaired) {
            paired = false
            app.store.unpaired = false
        }
    }

    when {
        options -> ConnectionOptions(app) { options = false }
        ui.mode == "tailscale" && node.phase != "running" -> TailscaleScreen(app, node) { options = true }
        ui.targetHost.isEmpty() -> if (ui.mode == "tailscale") HostPicker(app, node) { options = true } else DirectHost(app) { options = true }
        !paired -> PairScreen(app, onPaired = { paired = true }, onOptions = { options = true })
        else -> content()
    }
}

@Composable
private fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching {
            QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 2, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L))
        }.getOrNull()
    }
    Canvas(modifier.clip(RoundedCornerShape(10.dp)).background(Color.White)) {
        val m = matrix ?: return@Canvas
        val cell = size.width / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) {
            if (m.get(x, y)) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

@Composable
private fun TailscaleScreen(app: App, node: NodeState, onOptions: () -> Unit) {
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        when {
            node.phase == "needs_login" && node.authUrl.isNotEmpty() -> {
                Bezel(busy = true, track = false)
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Spacer(Modifier.height(10.dp))
                    Text("手机扫码登录 Tailscale", style = T.t.tiny, color = T.c.muted)
                    Spacer(Modifier.height(4.dp))
                    QrCode(node.authUrl, Modifier.size(118.dp))
                    Spacer(Modifier.height(3.dp))
                    Text("其他方式", style = T.t.tiny, color = T.c.faint, modifier = Modifier.clickable { onOptions() }.padding(horizontal = 14.dp, vertical = 3.dp))
                }
            }
            node.phase == "needs_approval" -> Centered(Ic.Shield, "等待批准", "这块手表已登录，需要在 Tailscale 管理后台批准这台设备", busy = true)
            node.phase == "error" -> Centered(Ic.Warn, "Tailscale 启动失败", node.error.take(120), action = "其他方式", onAction = onOptions)
            node.phase == "needs_login" -> {
                Bezel(busy = true, track = false)
                Centered(Ic.Mesh, "准备登录", "正在向 Tailscale 申请登录链接", busy = true)
            }
            else -> {
                Bezel(busy = true, track = false)
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Ic.Prompt, null, Modifier.size(44.dp), tint = T.c.accent)
                    Spacer(Modifier.height(4.dp))
                    Text("OpenCode", style = T.t.title, color = T.c.text)
                    Spacer(Modifier.height(2.dp))
                    Text("正在接入 Tailscale", style = T.t.tiny, color = T.c.muted)
                    Spacer(Modifier.height(10.dp))
                    Text("其他方式", style = T.t.tiny, color = T.c.faint, modifier = Modifier.clickable { onOptions() }.padding(6.dp))
                }
            }
        }
    }
}

@Composable
private fun HostPicker(app: App, node: NodeState, onOptions: () -> Unit) {
    val probes = remember { mutableStateMapOf<String, Boolean?>() }
    LaunchedEffect(node.peers) {
        for (p in node.peers.filter { it.online && it.ip !in probes }) {
            probes[p.ip] = null
            launch { probes[p.ip] = runCatching { app.link.probe(p.ip) }.getOrDefault(false) }
        }
    }
    // One machine answered and nothing is still being checked: no need to ask.
    LaunchedEffect(probes.toMap()) {
        val online = node.peers.filter { it.online }
        if (online.isNotEmpty() && online.all { probes[it.ip] != null }) {
            val hits = online.filter { probes[it.ip] == true }
            if (hits.size == 1) app.setTarget(hits[0].ip, hits[0].name)
        }
    }
    ListScreen { ctx ->
        item { Heading("选择电脑", sub = node.tailnet.ifEmpty { node.user }, modifier = morph(ctx.spec)) }
        if (node.peers.isEmpty()) item { Text("正在读取 tailnet 里的设备…", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(12.dp)) }
        items(node.peers.size) { i ->
            val p = node.peers[i]
            val state = probes[p.ip]
            Item(
                title = p.name,
                sub = when {
                    !p.online -> "离线"
                    state == null -> "检查中…"
                    state -> "OpenCode 网关已就绪"
                    else -> "没有运行手表网关"
                },
                icon = Ic.Computer,
                tint = if (state == true) T.c.green else if (p.online) T.c.muted else T.c.faint,
                enabled = p.online && state == true,
                trailingIcon = if (state == true) Ic.Forward else null,
                modifier = morph(ctx.spec),
            ) { app.setTarget(p.ip, p.name) }
        }
        item { Item("其他方式", icon = Ic.Sliders, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onOptions) }
    }
}

@Composable
private fun DirectHost(app: App, onOptions: () -> Unit) {
    val input = rememberTextInput { text ->
        val host = text.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        if (host.isNotEmpty()) app.setTarget(host, host)
    }
    ListScreen { ctx ->
        item { Heading("直连电脑", sub = "同一网络", modifier = morph(ctx.spec)) }
        if (Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk", true) || Build.HARDWARE.contains("ranchu")) {
            item { Item("模拟器宿主机", sub = "10.0.2.2", icon = Ic.Computer, modifier = morph(ctx.spec)) { app.setTarget("10.0.2.2", "宿主机") } }
        }
        item { Item("输入地址", sub = "电脑的 IP 或主机名", icon = Ic.Keyboard, modifier = morph(ctx.spec)) { input("电脑地址", app.ui.targetHost.ifEmpty { null }) } }
        item { Item("其他方式", icon = Ic.Sliders, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onOptions) }
    }
}

@Composable
private fun PairScreen(app: App, onPaired: () -> Unit, onOptions: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var rejected by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    val link = app.link
    val ctx = LocalContext.current
    LaunchedEffect(retry) {
        var askAgain = retry > 0
        while (true) {
            if (link.baseUrl() == null) {
                delay(500)
                continue
            }
            try {
                val r = app.api.post(
                    "/watch/pair",
                    jsonOf("deviceId" to app.prefs.deviceId, "secretHash" to app.prefs.secretHash, "name" to "Galaxy Watch", "model" to Build.MODEL, "retry" to if (askAgain) true else null),
                )
                askAgain = false
                error = ""
                when (r["state"].text) {
                    "approved" -> {
                        Haptics.done(ctx)
                        onPaired()
                        return@LaunchedEffect
                    }
                    "rejected" -> {
                        if (!rejected) Haptics.fail(ctx)
                        rejected = true
                        code = ""
                        return@LaunchedEffect
                    }
                    else -> {
                        rejected = false
                        code = if (r["expiresIn"].long > 0) r["code"].text else ""
                    }
                }
            } catch (e: Exception) {
                error = app.store.describe(e)
            }
            delay(1500)
        }
    }
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Bezel(busy = !rejected, attention = false, track = false)
        Column(Modifier.fillMaxSize().padding(horizontal = 22.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            when {
                rejected -> {
                    Icon(Ic.Close, null, Modifier.size(24.dp), tint = T.c.red)
                    Spacer(Modifier.height(5.dp))
                    Text("电脑上拒绝了这次连接", style = T.t.small, color = T.c.text, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(9.dp))
                    PillButton("重新请求", icon = Ic.Refresh) { rejected = false; retry++ }
                    Spacer(Modifier.height(3.dp))
                    Text("换一台电脑", style = T.t.tiny, color = T.c.faint, modifier = Modifier.clickable { app.forgetTarget() }.padding(6.dp))
                }
                code.isEmpty() -> {
                    Icon(Ic.Link, null, Modifier.size(24.dp), tint = T.c.accent)
                    Spacer(Modifier.height(6.dp))
                    Text(if (error.isEmpty()) "正在连接 ${app.ui.targetName}" else error, style = T.t.small, color = if (error.isEmpty()) T.c.muted else T.c.red, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    if (error.isEmpty()) Dots() else Text("换一台电脑", style = T.t.tiny, color = T.c.faint, modifier = Modifier.clickable { app.forgetTarget() }.padding(6.dp))
                }
                else -> {
                    Icon(Ic.Computer, null, Modifier.size(20.dp), tint = T.c.accent)
                    Spacer(Modifier.height(2.dp))
                    Text("电脑上已弹出确认窗口", style = T.t.tiny, color = T.c.muted)
                    Text(code.chunked(3).joinToString(" "), style = T.t.display.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), color = T.c.accent)
                    Text("数字一致就点“批准”", style = T.t.small, color = T.c.text, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(5.dp))
                    Text(app.ui.targetName, style = T.t.tiny, color = T.c.faint, maxLines = 1, modifier = Modifier.clickable { onOptions() }.padding(4.dp))
                }
            }
        }
    }
}

@Composable
private fun ConnectionOptions(app: App, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val node by app.link.node.collectAsState()
    ListScreen { ctx ->
        item { Heading("连接方式", modifier = morph(ctx.spec)) }
        item {
            Item("Tailscale", sub = if (node.phase == "running") "已登录 ${node.user}" else "随时随地远程连接", icon = Ic.Mesh, selected = app.ui.mode == "tailscale", modifier = morph(ctx.spec)) {
                app.switchMode("tailscale"); onClose()
            }
        }
        item {
            Item("直连", sub = "同一网络", icon = Ic.Link, selected = app.ui.mode == "direct", modifier = morph(ctx.spec)) {
                app.switchMode("direct"); onClose()
            }
        }
        if (app.ui.targetHost.isNotEmpty()) item {
            Item("换一台电脑", sub = app.ui.targetName, icon = Ic.Computer, tint = T.c.muted, modifier = morph(ctx.spec)) { app.forgetTarget(); onClose() }
        }
        if (app.ui.mode == "tailscale" && node.phase == "running") item {
            Item("退出 Tailscale 登录", icon = Ic.Power, tint = T.c.red, modifier = morph(ctx.spec)) { scope.launch { app.link.logout() }; onClose() }
        }
        if (app.ui.mode == "tailscale" && node.phase == "needs_login") item {
            Item("重新获取登录码", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { app.link.login(); onClose() }
        }
        item { Item("返回", icon = Ic.Back, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onClose) }
    }
}
