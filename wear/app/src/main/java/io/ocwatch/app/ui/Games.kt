package io.ocwatch.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.PairingManager
import io.ocwatch.app.game.GameActivity
import io.ocwatch.app.game.GameClient
import io.ocwatch.app.game.GameNet
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Stream quality: what the watch asks Sunshine for (the PC keeps its own resolution and scales on its GPU). */
private enum class Quality(val label: String, val width: Int, val height: Int, val kbps: Int) {
    Smooth("流畅", 640, 360, 3500),
    Sharp("清晰", 960, 540, 6000),
}

/**
 * Games on the PC through Sunshine. Opening it: Sunshine is started if it is installed and not running, the PC is
 * found on the Wi-Fi network, the watch pairs itself (the gateway enters the PIN on the PC), and Sunshine's apps are
 * listed as posters. Apps that need the NVIDIA cards (they run gpu-mode game) ask for a second tap while the local
 * models hold them.
 */
@Composable
fun GamesScreen() {
    val app = LocalApp.current
    val store = app.store
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = remember { GameClient(ctx.applicationContext) }
    val prefs = remember { ctx.getSharedPreferences("ocw-game", android.content.Context.MODE_PRIVATE) }
    var quality by remember { mutableStateOf(Quality.entries.getOrElse(prefs.getInt("quality", 0)) { Quality.Smooth }) }
    var state by remember { mutableStateOf("") }          // "" = ready; else what is going on or what went wrong
    var busy by remember { mutableStateOf(true) }
    var host by remember { mutableStateOf<String?>(null) }
    var httpsPort by remember { mutableStateOf(47984) }
    var apps by remember { mutableStateOf<List<NvApp>>(emptyList()) }
    var gpu by remember { mutableStateOf("") }
    // Apps that take the NVIDIA cards; null when the PC could not say: then every app asks first.
    var gpuApps by remember { mutableStateOf<Set<String>?>(null) }
    var armed by remember { mutableStateOf<Int?>(null) }
    var armedModel by remember { mutableStateOf(false) }
    val posters = remember { mutableStateMapOf<Int, Bitmap?>() }
    var attempt by remember { mutableStateOf(0) }

    // One hold on Wi-Fi for the whole screen, however often it retries.
    DisposableEffect(Unit) { GameNet.hold(ctx); onDispose { GameNet.release(ctx) } }
    LaunchedEffect(attempt) {
        busy = true; state = "连接中…"
        try {
            var s = store.api.get("/watch/game").obj
            if (s["sunshine"].text == "missing") { state = "电脑上还没装 Sunshine"; busy = false; return@LaunchedEffect }
            if (s["sunshine"].text != "running") {
                state = "正在启动 Sunshine…"
                store.api.post("/watch/game/start")
                delay(2500)
                s = store.api.get("/watch/game").obj
            }
            gpu = s["gpu"].text
            gpuApps = (s["gpuApps"] as? kotlinx.serialization.json.JsonArray)?.map { it.text }?.toSet()
            httpsPort = s["httpsPort"].long.toInt().takeIf { it > 0 } ?: 47984
            if (GameNet.await() == null) { state = "没有 Wi-Fi：手表要和电脑在同一个网络"; busy = false; return@LaunchedEffect }
            val h = client.findHost(s["hosts"].arr.map { it.text })
            if (h == null) { state = "手表在这个 Wi-Fi 上找不到电脑"; busy = false; return@LaunchedEffect }
            host = h
            if (client.pairState(h) != PairingManager.PairState.PAIRED) {
                state = "配对中…"
                val r = client.pair(h, enterPin = { pin ->
                    store.api.post("/watch/game/pin", buildJsonObject { put("pin", JsonPrimitive(pin)); put("name", JsonPrimitive("OpenCode Watch")) })
                }, manual = { pin -> state = "在电脑的 Sunshine 网页输入 PIN  $pin" })
                if (r != PairingManager.PairState.PAIRED) { state = "配对没有成功"; busy = false; return@LaunchedEffect }
            }
            apps = client.apps(h)
            state = ""
            for (a in apps) launch { posters[a.appId] = client.boxArt(h, a) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state = store.describe(e)
        }
        busy = false
    }
    // The GPU mode changes behind the screen (a game quits, the models come back): followed while it is open.
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            runCatching { gpu = store.api.get("/watch/game").obj["gpu"].text }
        }
    }

    if (host == null || apps.isEmpty()) {
        Centered(Ic.Gamepad, "游戏", sub = state.ifEmpty { null }, busy = busy, action = if (!busy) "重试" else null) { attempt++ }
        return
    }
    val h = host!!
    ListScreen { ctx2 ->
        item {
            Row(morph(ctx2.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Gamepad, null, Modifier.size(18.dp), tint = T.c.accent)
                Text(" 游戏", style = T.t.title, color = T.c.text)
            }
        }
        // Two posters to a row: the picture says which game it is.
        val rows = apps.chunked(2)
        items(rows.size) { r ->
            Row(morph(ctx2.spec).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                for (a in rows[r]) {
                    Poster(a, posters[a.appId], armed = armed == a.appId) {
                        val takesGpu = gpuApps?.contains(a.appName) ?: true
                        // An app that takes the NVIDIA cards starts without asking only when the PC says, right now,
                        // that they are already given to games; otherwise (models, switching, unknown) a second tap,
                        // which tells the PC (the launch script there refuses without it: nothing stops unasked).
                        if (takesGpu && armed != a.appId) {
                            scope.launch {
                                val now = runCatching { store.api.get("/watch/game").obj["gpu"].text }.getOrDefault("")
                                gpu = now.ifEmpty { gpu }
                                if (now == "game") GameActivity.start(ctx, h, httpsPort, a, quality.width, quality.height, quality.kbps)
                                else armed = a.appId
                            }
                            return@Poster
                        }
                        armed = null
                        if (!takesGpu) { GameActivity.start(ctx, h, httpsPort, a, quality.width, quality.height, quality.kbps); return@Poster }
                        store.act("游戏模式") {
                            store.api.post("/watch/game/allow")
                            GameActivity.start(ctx, h, httpsPort, a, quality.width, quality.height, quality.kbps)
                        }
                    }
                }
            }
        }
        if (armed != null) item {
            Text("再点一次：切到游戏模式，本地模型会停", style = T.t.tiny, color = T.c.yellow, textAlign = TextAlign.Center, modifier = morph(ctx2.spec).padding(horizontal = 18.dp))
        }
        item {
            Row(morph(ctx2.spec).fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center) {
                for (q in Quality.entries) {
                    val on = q == quality
                    Box(Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(14.dp)).background(if (on) T.c.accent else T.c.surface)
                        .clickable { quality = q; prefs.edit().putInt("quality", q.ordinal).apply() }.padding(horizontal = 14.dp, vertical = 6.dp)) {
                        Text(q.label, style = T.t.small, color = if (on) T.c.onAccent else T.c.muted)
                    }
                }
            }
        }
        // Back to the local models (Steam and its game close): only while the cards are given to games.
        if (gpu == "game") item {
            Item(if (armedModel) "再点一次：关掉 Steam，恢复模型" else "恢复本地模型", icon = Ic.Model, tint = if (armedModel) T.c.yellow else T.c.muted, modifier = morph(ctx2.spec)) {
                if (!armedModel) { armedModel = true; return@Item }
                armedModel = false
                store.act("恢复模型") { store.api.post("/watch/game/mode", buildJsonObject { put("mode", JsonPrimitive("model")) }); store.toast("正在恢复模型") }
            }
        }
    }
}

@Composable
private fun Poster(app: NvApp, art: Bitmap?, armed: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.width(74.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(74.dp, 98.dp).clip(RoundedCornerShape(14.dp)).background(T.c.surface)
                .then(if (armed) Modifier.border(2.dp, T.c.yellow, RoundedCornerShape(14.dp)) else Modifier)
                .focusRing(RoundedCornerShape(14.dp))
                .clickable(onClickLabel = app.appName) { Haptics.tick(ctx); onClick() },
            contentAlignment = Alignment.Center,
        ) {
            if (art != null) Image(art.asImageBitmap(), app.appName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Ic.Gamepad, null, Modifier.size(26.dp), tint = T.c.muted)
        }
        Text(app.appName, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
    }
}
