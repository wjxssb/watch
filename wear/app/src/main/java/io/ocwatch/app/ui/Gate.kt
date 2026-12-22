package io.ocwatch.app.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the PC says to this watch: asked over and over until it lets it in. */
private class LetIn {
    /** This PC lets this watch in. */
    var paired by mutableStateOf(false)
    /** The number the PC is showing for this watch, while the PC's owner is asked. */
    var code by mutableStateOf("")
    var rejected by mutableStateOf(false)
    /** What stood in the way the last time, in the store's words; empty when nothing did. */
    var trouble by mutableStateOf("")
    /** Counts the wearer's own "try again". */
    var asked by mutableStateOf(0)
}

/**
 * Everything between launching the app and having a paired, reachable PC. Joining the network and reaching the PC are one
 * wordless screen (Launch.kt); the pages here are the ones with something for the wearer to do: sign in, pick the PC,
 * compare a number.
 */
@Composable
fun Gate(app: App, content: @Composable () -> Unit) {
    val node by app.link.node.collectAsState()
    val ui = app.ui
    val place = ui.targetHost to ui.mode
    val pairing = remember(place) { LetIn() }
    var options by remember { mutableStateOf(false) }

    LaunchedEffect(app.store.unpaired) {
        if (app.store.unpaired) {
            pairing.paired = false
            pairing.asked++
            app.store.unpaired = false
        }
    }
    val facts = LaunchFacts(ui.mode == "tailscale", node.phase, pairing.paired)
    val hasPc = ui.targetHost.isNotEmpty()
    if (hasPc && facts.nodeUp && !pairing.paired) AskToEnter(app, pairing)

    // Let in before by this PC: the app is there at once, and connecting goes on behind it. Read once per PC, so that
    // being let in for the first time does not change what is on the dial halfway.
    val known = remember(place) { hasPc && app.prefs.knownHost == ui.targetHost }
    LaunchedEffect(pairing.paired) { if (pairing.paired) app.prefs.knownHost = ui.targetHost }

    // The wait is counted for each part on its own, again after the wearer asks to try again, and only while the app is
    // on screen: an idle watch stops its node, and a wait that went on in the pocket was long over at every return, so
    // each opening began with a warning about nothing (2026-12-21, the user).
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var late by remember(place, facts.nodeUp, pairing.asked) { mutableStateOf(false) }
    LaunchedEffect(place, facts.nodeUp, pairing.asked) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            try {
                delay(if (facts.nodeUp) LINK_PATIENCE_MS else JOIN_PATIENCE_MS)
                late = true
                kotlinx.coroutines.awaitCancellation()
            } finally { late = false }
        }
    }
    // A node that did not start is started again by itself; the wearer hears of it only if that does not help either.
    LaunchedEffect(facts.tailscale && node.phase == "error") {
        if (facts.tailscale && node.phase == "error") while (true) { delay(3000); app.link.retry() }
    }
    val onOptions = { options = true }
    // The pages with something for the wearer to do stand on the way in like the wordless one: the conversation under
    // them, if there is one, stays as it is.
    val page: (@Composable () -> Unit)? = when {
        options -> ({
            androidx.activity.compose.BackHandler { options = false }
            ConnectionOptions(app, onKeep = { options = false }, backRow = !swipeClosesMenus) { options = false }
        })
        facts.tailscale && node.phase == "needs_login" && node.authUrl.isNotEmpty() -> ({ SignIn(node.authUrl, onOptions) })
        facts.tailscale && node.phase == "needs_approval" -> ({
            LaunchScreen(LaunchStage.Joining, "Approve this watch", "in the Tailscale admin console", onOptions = onOptions, mark = Ic.Shield, words = true)
        })
        facts.nodeUp && !hasPc -> if (facts.tailscale) ({ HostPicker(app, node, onOptions) }) else ({ DirectHost(app, onOptions) })
        !pairing.paired && pairing.rejected -> ({
            LaunchScreen(
                LaunchStage.Problem, ui.targetName, "refused this watch", onOptions = onOptions, mark = Ic.Close,
                actions = listOf(
                    LaunchAction(Ic.Refresh, "Ask again") { pairing.rejected = false; pairing.asked++ },
                    LaunchAction(Ic.Computer, "Another PC") { app.forgetTarget() },
                ),
            )
        })
        !pairing.paired && facts.nodeUp && pairing.code.isNotEmpty() -> ({ CompareCode(app, pairing.code, onOptions) })
        else -> null
    }
    val now = stageOf(facts, late)
    LaunchOver(cover = page != null || covers(now, known), stage = now, key = place, content = content) { stage ->
        if (page != null) page() else {
            // While joining nothing is known about the PC, so the network is what is not answering.
            val network = facts.tailscale && !facts.nodeUp
            LaunchScreen(
                stage,
                title = if (network || !hasPc) "Tailscale" else ui.targetName,
                note = when {
                    stage != LaunchStage.Problem -> "Connecting"
                    network && node.phase == "error" -> "did not start"
                    network -> "is not answering"
                    pairing.trouble.contains("OpenCode") -> "is on, OpenCode is not"
                    else -> "is not answering"
                },
                actions = listOf(LaunchAction(Ic.Refresh, "Try again") { app.link.retry(); pairing.asked++ }),
                onOptions = onOptions,
            )
        }
    }
}

/** Asks the PC to let this watch in until it does or refuses. The PC shows a number to compare the first time. */
@Composable
private fun AskToEnter(app: App, p: LetIn) {
    val ctx = LocalContext.current
    LaunchedEffect(p, p.asked) {
        var again = p.asked > 0
        var failures = 0
        while (true) {
            if (app.link.baseUrl() == null) {
                delay(300)
                continue
            }
            try {
                val r = app.api.post(
                    "/watch/pair",
                    jsonOf("deviceId" to app.prefs.deviceId, "secretHash" to app.prefs.secretHash, "name" to "Galaxy Watch", "model" to Build.MODEL, "retry" to if (again) true else null),
                )
                again = false
                failures = 0
                p.trouble = ""
                when (r["state"].text) {
                    "approved" -> {
                        // Let in by hand just now: said clearly.
                        val justNow = p.code.isNotEmpty()
                        if (justNow) Haptics.done(ctx)
                        p.code = ""
                        p.paired = true
                        app.store.connectNow(anew = justNow)
                        return@LaunchedEffect
                    }
                    "rejected" -> {
                        Haptics.fail(ctx)
                        p.code = ""
                        p.rejected = true
                        return@LaunchedEffect
                    }
                    else -> p.code = if (r["expiresIn"].long > 0) r["code"].text else ""
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                p.trouble = app.store.describe(e)
                failures++
            }
            // A PC that stays away is asked less often: this can go on for as long as the dial is lit.
            delay(if (failures > 6) 4000 else 1500)
        }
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

/** The one page of the way in that has to be read with another device: the code to sign in with. */
@Composable
private fun SignIn(url: String, onOptions: () -> Unit) {
    NoClock()
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            QrCode(url, Modifier.size(116.dp))
            Spacer(Modifier.height(6.dp))
            Text("Scan to sign in", style = T.t.tiny.copy(fontWeight = FontWeight.Normal, letterSpacing = 0.6.sp), color = T.c.muted)
        }
        QuietOption(Ic.Sliders, "Other ways to connect", onClick = onOptions)
    }
}

/** The PC is asking its owner: the same number must be on both. */
@Composable
private fun CompareCode(app: App, code: String, onOptions: () -> Unit) {
    NoClock()
    Box(Modifier.fillMaxSize().background(T.c.bg)) {
        Column(Modifier.align(Alignment.Center).padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Ic.Computer, null, Modifier.size(22.dp), tint = T.c.accent)
            Spacer(Modifier.height(4.dp))
            Text(code.chunked(3).joinToString(" "), style = T.t.display.copy(fontWeight = FontWeight.Normal, letterSpacing = 2.sp), color = T.c.text, maxLines = 1)
            Spacer(Modifier.height(3.dp))
            Text("Same number? Approve on the PC", style = T.t.tiny.copy(fontWeight = FontWeight.Normal, letterSpacing = 0.3.sp), color = T.c.muted, textAlign = TextAlign.Center)
            Text(app.ui.targetName, style = T.t.tiny.copy(letterSpacing = 0.6.sp), color = T.c.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        QuietOption(Ic.Sliders, "Other ways to connect", onClick = onOptions)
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
        item { Heading("Pick a PC", sub = node.tailnet.ifEmpty { node.user }, modifier = morph(ctx.spec)) }
        if (node.peers.isEmpty()) item { Text("Reading the devices on the tailnet…", style = T.t.small, color = T.c.muted, modifier = morph(ctx.spec).padding(12.dp)) }
        items(node.peers.size) { i ->
            val p = node.peers[i]
            val state = probes[p.ip]
            Item(
                title = p.name,
                sub = when {
                    !p.online -> "Offline"
                    state == null -> "Checking…"
                    state -> "The OpenCode gateway is ready"
                    else -> "No watch gateway running"
                },
                icon = Ic.Computer,
                tint = if (state == true) T.c.green else if (p.online) T.c.muted else T.c.faint,
                enabled = p.online && state == true,
                trailingIcon = if (state == true) Ic.Forward else null,
                modifier = morph(ctx.spec),
            ) { app.setTarget(p.ip, p.name) }
        }
        item { Item("Other ways", icon = Ic.Sliders, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onOptions) }
    }
}

@Composable
private fun DirectHost(app: App, onOptions: () -> Unit) {
    val input = rememberTextInput { text ->
        val host = text.trim().removePrefix("http://").substringBefore('/').substringBefore(':')
        if (host.isNotEmpty()) app.setTarget(host, host)
    }
    ListScreen { ctx ->
        item { Heading("Straight to the PC", sub = "Same network", modifier = morph(ctx.spec)) }
        if (Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk", true) || Build.HARDWARE.contains("ranchu")) {
            item { Item("Emulator host", sub = "10.0.2.2", icon = Ic.Computer, modifier = morph(ctx.spec)) { app.setTarget("10.0.2.2", "Host") } }
        }
        item { Item("Type an address", sub = "The PC's IP or host name", icon = Ic.Keyboard, modifier = morph(ctx.spec)) { input("PC address", app.ui.targetHost.ifEmpty { null }) } }
        item { Item("Other ways", icon = Ic.Sliders, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onOptions) }
    }
}

/**
 * How the watch reaches the PC, and which PC: the page behind "How to connect" on the way in, and behind Settings.
 * With a PC in use, changing any of it takes that PC away (it has to be found, and maybe approved, again): asked twice.
 * [onKeep]: nothing changed (the way already in use tapped, or back); [onDone]: something did.
 */
@Composable
internal fun ConnectionOptions(app: App, onKeep: () -> Unit, backRow: Boolean = false, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val node by app.link.node.collectAsState()
    val ui = app.ui
    val inUse = ui.targetHost.isNotEmpty()
    ListScreen { ctx ->
        item { Heading("How to connect", sub = ui.targetName.ifEmpty { null }, modifier = morph(ctx.spec)) }
        for ((mode, name, words) in listOf(
            Triple("tailscale", "Tailscale", if (node.phase == "running" && node.user.isNotEmpty()) "Signed in as ${node.user}" else "From anywhere"),
            Triple("direct", "Same network", if (ui.mode == "direct" && inUse) ui.targetHost else "Straight to the PC's address"),
        )) item(key = mode) {
            val icon = if (mode == "tailscale") Ic.Mesh else Ic.Link
            if (ui.mode == mode) Item(name, sub = words, icon = icon, selected = true, trailingIcon = Ic.Check, modifier = morph(ctx.spec), onClick = onKeep)
            else if (inUse) ConfirmItem(name, "Tap again to switch", sub = words, icon = icon, tint = T.c.muted, modifier = morph(ctx.spec)) { app.switchMode(mode); onDone() }
            else Item(name, sub = words, icon = icon, tint = T.c.muted, modifier = morph(ctx.spec)) { app.switchMode(mode); onDone() }
        }
        if (inUse) item(key = "pc") {
            ConfirmItem("Another PC", "Tap again to leave ${ui.targetName.ifEmpty { "this one" }}", sub = "Look for one again", icon = Ic.Computer, tint = T.c.muted, modifier = morph(ctx.spec)) { app.forgetTarget(); onDone() }
        }
        if (ui.mode == "tailscale" && node.phase == "running") item(key = "out") {
            ConfirmItem("Sign out of Tailscale", "Tap again to sign out", icon = Ic.Power, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) {
                scope.launch { app.link.logout() }; app.forgetTarget(); onDone()
            }
        }
        if (ui.mode == "tailscale" && node.phase == "needs_login") item(key = "code") {
            Item("Get a new code", icon = Ic.Refresh, tint = T.c.muted, modifier = morph(ctx.spec)) { app.link.login(); onDone() }
        }
        if (backRow) item(key = "back") { Item("Back", icon = Ic.Back, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onKeep) }
    }
}
