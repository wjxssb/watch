package io.ocwatch.app.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.graphics.ImageBitmap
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
import io.ocwatch.app.App
import io.ocwatch.app.game.GameActivity
import io.ocwatch.app.game.GameClient
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Stream quality the watch asks Sunshine for (the PC keeps its own resolution and scales on its GPU). */
enum class GameQuality(val label: String, val width: Int, val height: Int, val kbps: Int, val fps: Int = 60) {
    Smooth("Smooth", 640, 360, 3500),
    Sharp("Sharp", 960, 540, 6000),
    // The user, 2026-11-30: GTA V and Forza at 1920x1080, to see the details (the desktop already streams at that size).
    // 8 Mbps (about 5.8 Mbps of HEVC video): at 15 Mbps (11 Mbps of video, five times 流畅's) the watch showed 网络不稳:
    // its Wi-Fi links at 72 Mbps and every packet is decrypted by the app's own Tailscale node on the watch's CPU.
    // 30 fps: the watch's hardware decoder does not keep 1920x1080 at 60 (it stalled 25-96 times a minute, 2026-11-30);
    // at 30 it has half the frames, the same detail, twice the bits per frame.
    Full("1080P", 1920, 1080, 8000, 30);

    companion object {
        /** The chosen quality; 1080P unless another was picked (a new key: everyone moved to 1080P once). */
        fun saved(ctx: Context): GameQuality =
            entries.getOrElse(ctx.getSharedPreferences("ocw-game", Context.MODE_PRIVATE).getInt(KEY, Full.ordinal)) { Full }
        fun save(ctx: Context, q: GameQuality) = ctx.getSharedPreferences("ocw-game", Context.MODE_PRIVATE).edit().putInt(KEY, q.ordinal).apply()
        private const val KEY = "quality2"
    }
}

/**
 * The PC's games, through Sunshine (GPL-3.0) and the app's Tailscale relay: loaded once and shared by the apps list
 * and its picker. Loading starts Sunshine when it is installed and stopped, sets the relay to the PC, and pairs the
 * watch (the gateway enters the PIN on the PC). No Sunshine on the PC: simply no games.
 */
object GameHub {
    /** The PC game record now (its step number, phase, game): read right before a launch. */
    class Baseline(val seq: Long, val phase: String, val app: String, val epoch: String)

    /** The PC game record now (GET /watch/game/state, tried twice), or null when it did not answer. */
    suspend fun stateNow(store: io.ocwatch.app.data.Store): Baseline? {
        repeat(2) {
            val st = runCatching { store.api.get("/watch/game/state").obj }.getOrNull()?.get("state") as? kotlinx.serialization.json.JsonObject
            if (st != null) return Baseline(st["seq"].long, if (st["known"]?.toString() == "false") "" else st["phase"].text, st["app"].text, st["epoch"].text)
        }
        return null
    }

    var games by mutableStateOf<List<NvApp>>(emptyList())
    val posters = mutableStateMapOf<Int, Bitmap?>()
    /** What is going on or what went wrong; "" when the games are there (or there are none to have). */
    var state by mutableStateOf("")
    var busy by mutableStateOf(false)
    /** A PIN to type in Sunshine's web page (only when the gateway cannot enter it there). */
    var pin by mutableStateOf("")
    var gpu by mutableStateOf("")
    /** The PC still owes the cards back to the local models (after a game the watch started): shown as under way. */
    var handback by mutableStateOf(false)
    /** Games asked for while a switch was under way: the PC switches to them once it is done. */
    var wantGames by mutableStateOf(false)
    /** The PC is switching the cards right now (its gateway's switch running); a request only waiting is not this. */
    var pcSwitching by mutableStateOf(false)
    /** Apps that take the NVIDIA cards; null when the PC could not say (then every game asks first). */
    var gpuApps by mutableStateOf<Set<String>?>(null)
    var httpsPort = 47984
    private val lock = Mutex()

    suspend fun load(app: App) = lock.withLock {
        val store = app.store
        busy = true; pin = ""
        try {
            var s = store.api.get("/watch/game").obj
            if (s["sunshine"].text == "missing") { games = emptyList(); state = ""; return@withLock }
            if (s["sunshine"].text != "running") {
                state = "Starting Sunshine…"
                store.api.post("/watch/game/start")
                kotlinx.coroutines.delay(2500)
                s = store.api.get("/watch/game").obj
            }
            gpu = s["gpu"].text
            handback = (s["state"] as? JsonObject)?.get("handback")?.text == "pending"
            wantGames = (s["state"] as? JsonObject)?.get("handback")?.text == "games"
            pcSwitching = s["switching"].bool
            gpuApps = (s["gpuApps"] as? JsonArray)?.map { it.text }?.toSet()
            httpsPort = s["httpsPort"].long.toInt().takeIf { it > 0 } ?: 47984
            val client = GameClient(app)
            // Sunshine is on the PC the watch already talks to: the same address, through the tailnet relay.
            client.connect(app.ui.targetHost, plain = app.ui.mode == "direct")?.let { state = it; return@withLock }
            if (client.pairState() != PairingManager.PairState.PAIRED) {
                state = "Pairing…"
                // A half-way attempt left in Sunshine would refuse this one: cleared first (the gateway cannot when
                // Sunshine's login is the user's own, then the PC's Sunshine page has to cancel it).
                val cleared = runCatching { store.api.delete("/watch/game/pin") }.isSuccess
                // A failed pairing (refused, or an error on the way) says how to recover when the old request could
                // not be cleared; leaving (cancellation) is not a failure.
                val r = try {
                    client.pair(enterPin = { pin ->
                        store.api.post("/watch/game/pin", buildJsonObject { put("pin", JsonPrimitive(pin)); put("name", JsonPrimitive("OpenCode Watch")) })
                    }, manual = { p -> pin = p })
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (r != PairingManager.PairState.PAIRED) {
                    state = if (cleared) "Pairing did not work" else "Pairing did not work: cancel the old request on the PC's Sunshine page"
                    return@withLock
                }
            }
            games = client.apps()
            state = ""
            for (g in games) if (!posters.containsKey(g.appId)) posters[g.appId] = client.boxArt(g)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            state = store.describe(e)
        } finally {
            busy = false; pin = ""
        }
    }

    /** The GPU's state read afresh within 3 s, as one key ("gpu|handback|switching"); null when the PC did not answer in
     *  time or said something not known (a tap then sends nothing). */
    suspend fun gpuSnap(app: App): String? {
        val s = kotlinx.coroutines.withTimeoutOrNull(3000) { runCatching { app.store.api.get("/watch/game").obj }.getOrNull() } ?: return null
        val g = s["gpu"].text
        if (g !in listOf("model", "game", "switching")) return null
        // The record itself must have answered (a gateway that could not read it says null): else nothing is known.
        val st = (s["state"] as? JsonObject)?.takeIf { it["phase"].text.isNotEmpty() } ?: return null
        val hb = st["handback"].text
        gpu = g; handback = hb == "pending"; wantGames = hb == "games"; pcSwitching = s["switching"].bool
        return "$g|$hb|$pcSwitching"
    }

    suspend fun gpuNow(app: App): String = runCatching { app.store.api.get("/watch/game").obj }.getOrNull()?.let { s ->
        handback = (s["state"] as? JsonObject)?.get("handback")?.text == "pending"
        wantGames = (s["state"] as? JsonObject)?.get("handback")?.text == "games"
        pcSwitching = s["switching"].bool
        s["gpu"].text.also { if (it.isNotEmpty()) gpu = it }
    } ?: ""
}

/**
 * Which apps the wearer keeps in the list. Games are kept unless removed (a game that shows up later is in the list
 * from the start); desktop programs only when chosen, with a few useful ones chosen until the wearer changes anything.
 */
class AppPins(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("ocw-apps", Context.MODE_PRIVATE)
    var chosen by mutableStateOf(prefs.getStringSet("pinned", null)?.toSet())
        private set
    var hiddenGames by mutableStateOf(prefs.getStringSet("hiddenGames", emptySet())!!.toSet())
        private set

    fun pinned(key: String, name: String): Boolean =
        if (key.startsWith("game:")) key !in hiddenGames
        else chosen?.contains(key) ?: (DEFAULTS.containsMatchIn(name) || DEFAULTS.containsMatchIn(key))

    fun set(key: String, name: String, on: Boolean, all: List<Pair<String, String>>) {
        if (key.startsWith("game:")) {
            // Games are their own list; the programs' choice (or their defaults) is left as it is.
            hiddenGames = if (on) hiddenGames - key else hiddenGames + key
            prefs.edit().putStringSet("hiddenGames", hiddenGames).apply()
            return
        }
        // The first change of a program turns the default programs (in the list the wearer sees) into an explicit choice.
        val now = (chosen ?: all.filter { (k, n) -> !k.startsWith("game:") && pinned(k, n) }.map { it.first }.toSet()).toMutableSet()
        if (on) now += key else now -= key
        chosen = now
        prefs.edit().putStringSet("pinned", now).apply()
    }

    companion object {
        private val DEFAULTS = Regex("微信|wechat|chrome|claude|qq ?音乐|qqmusic", RegexOption.IGNORE_CASE)
    }
}

private fun gameKey(g: NvApp) = "game:" + g.appName
private fun appKey(a: JsonObject) = "app:" + a["id"].text

/** The desktop programs Sunshine already streams (Steam): listed once, as the game. */
private fun shadowed(a: JsonObject, games: List<NvApp>) = games.any { it.appName.equals(a["name"].text, true) }

/**
 * The workbench's apps: only the ones the wearer keeps (games first, as posters), a + at the end to choose. A game
 * opens straight into play; a desktop program opens in a window of its own (or its mirror when it already runs).
 */
@Composable
fun AppsScreen(sessionId: String) {
    val app = LocalApp.current
    val store = app.store
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val pins = remember { AppPins(ctx) }
    val quality = remember { GameQuality.saved(ctx) }
    var armed by remember { mutableStateOf<Int?>(null) }
    var launching by remember { mutableStateOf<Job?>(null) }
    // The NVIDIA cards: given to the local models or to games, switched here either way (a first tap says what will
    // happen, a second one does it). After a switch the chip follows the PC until it has finished.
    var gpuArmed by remember { mutableStateOf(false) }
    var armedTo by remember { mutableStateOf("") }            // what the first tap said the second would do
    var armedText by remember { mutableStateOf("") }          // …in the words it showed
    var armedKey by remember { mutableStateOf("") }           // …on the PC state it read
    var tapGen by remember { mutableStateOf(0) }
    var armedUntil by remember { mutableStateOf(0L) }              // each tap's number: a late answer to an older one is dropped
    var gpuLoops by remember { mutableStateOf(0) }           // switches asked here and still being followed
    var goingTo by remember { mutableStateOf("") }            // where the switch under way is going ("" not known)
    // What a switch now would do: with a hand-back owed, stay with games; otherwise the other side of where the cards are.
    // During a switch a tap only says where it is going (the user, 2026-11-30: a tap while the switch back to the models
    // looked slow queued games, and the PC would have gone back to games right after).
    // Busy only while the PC is actually switching (a request that only waits, refused for now or queued, can be called
    // off with two taps instead).
    fun gpuBusy() = GameHub.pcSwitching || GameHub.gpu == "switching"
    // Where the switch running now goes, when known (asked here and started, not queued; or a hand-back with nothing
    // queued after it); otherwise only that it is switching.
    fun gpuGoing(): String = when {
        goingTo == "game" -> "Giving the graphics card to the game, a moment"
        goingTo == "model" -> "Going back to the local model, a moment"
        else -> "The graphics card is changing hands, a moment"
    }
    // The words for what a second tap would do now.
    fun gpuSays(to: String): String = when {
        GameHub.handback && GameHub.gpu == "game" -> " Tap again · stay in the game (no local model)"
        GameHub.wantGames && GameHub.gpu == "model" -> " Tap again · stay on the local model (not the game)"
        to == "model" -> " Tap again · back to the local model (Steam and Nexus close)"
        else -> " Tap again · card to the game (the local model stops)"
    }
    fun gpuTarget(): String = when {
        GameHub.wantGames && GameHub.gpu == "model" -> "model"       // games waiting: call it off, stay with the models
        GameHub.handback && GameHub.gpu == "game" -> "game"
        GameHub.gpu == "game" -> "model"
        else -> "game"
    }
    // A hand-back the PC owes (after a game): followed while this screen is up, so the chip shows when it has landed.
    LaunchedEffect(GameHub.handback, GameHub.wantGames, GameHub.pcSwitching, GameHub.gpu) {
        while (GameHub.handback || GameHub.wantGames || GameHub.pcSwitching || GameHub.gpu == "switching") { kotlinx.coroutines.delay(5000); GameHub.gpuNow(app) }
    }
    // A first tap waits 4 s for the second, then lapses (never a switch from a tap long ago).
    LaunchedEffect(gpuArmed) { if (gpuArmed) { kotlinx.coroutines.delay((armedUntil - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0)); gpuArmed = false } }
    fun switchGpu() {
        // Every tap has its number (an answer to an older one is dropped) and its time (a confirmation lapses 4 s after
        // the tap that showed it); everything is judged on a snapshot read afresh for this tap.
        val gen = ++tapGen
        val at = android.os.SystemClock.uptimeMillis()
        val second = gpuArmed && at < armedUntil
        gpuArmed = false
        scope.launch {
            val key = GameHub.gpuSnap(app)
            if (gen != tapGen) return@launch
            if (key == null) { store.toast("The PC did not say where the card is; try again shortly"); return@launch }
            if (gpuBusy()) { store.toast(gpuGoing()); return@launch }
            if (!second) {
                // The first tap: what the second would do is shown and held, with the snapshot it was read on.
                armedTo = gpuTarget(); armedText = gpuSays(armedTo); armedKey = key; armedUntil = at + 4000
                gpuArmed = android.os.SystemClock.uptimeMillis() < armedUntil; armed = null
                return@launch
            }
            // The second tap: only on the very snapshot the first was shown on.
            if (key != armedKey) { store.toast("The card just changed hands: look again"); return@launch }
            val to = armedTo
            val owed = GameHub.handback && GameHub.gpu == "game"
            gpuLoops++
            try {
                val r = app.store.api.post("/watch/game/mode", buildJsonObject { put("mode", JsonPrimitive(to)) }).obj
                if (!r["queued"].bool) goingTo = to
                store.toast(when {
                    r["queued"].bool -> r["message"].text.takeIf { it.isNotEmpty() }?.let { "$it: back to the local model afterwards" }
                        ?: if (to == "model") "Back to the local model once it is done" else "The card stays with the game once it is done"
                    to == "model" -> "Going back to the local model (1–3 minutes)"
                    owed -> "The card stays with the game"
                    else -> "Giving the card to the game"
                })
                // Followed until the PC says it is done (5 minutes at most: then the chip shows what the PC says).
                var reached = false
                for (i in 0 until 150) {
                    kotlinx.coroutines.delay(2000)
                    if (GameHub.gpuNow(app) == to) { reached = true; break }
                }
                // Not there after 3 minutes: said, never left looking as if it were still on its way.
                if (reached && to == "game") GameHub.handback = false
                if (!reached) store.toast(if (to == "model") "Not back on the local model: Steam or Nexus may still be open" else "The card is not with the game yet")
            } catch (e: io.ocwatch.app.net.ApiException) {
                store.toast(e.message ?: "It cannot change hands now")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                store.toast(store.describe(e))
            } finally {
                gpuLoops--
                if (gpuLoops == 0) goingTo = ""
            }
        }
    }
    // The relay to the PC lives while this list is open (and while a stream it started runs).
    androidx.compose.runtime.DisposableEffect(Unit) { io.ocwatch.app.game.GameNet.useRelay(); onDispose { io.ocwatch.app.game.GameNet.dropRelay() } }
    LaunchedEffect(Unit) { GameHub.load(app) }

    Loaded("apps", "Apps", load = { desktopApps(app) }) { all, _ ->
        val games = GameHub.games.filter { pins.pinned(gameKey(it), it.appName) }
        val apps = all.filter { (a, _, _) -> !shadowed(a, GameHub.games) && pins.pinned(appKey(a), a["name"].text) }
            .sortedWith(compareBy({ !it.third }, { it.first["name"].text.lowercase() }))

        // The PC record's step number just before this launch: the loading screen judges only what comes after it.
        var base: GameHub.Baseline? = null
        fun startGame(g: NvApp) = GameActivity.start(ctx, app.ui.targetHost, app.ui.mode == "direct", GameHub.httpsPort, g, quality.width, quality.height, quality.kbps, fps = quality.fps, base = base)?.let { store.toast(it) }
        // The PC's desktop (an app that takes no NVIDIA card): sharp enough to read when zoomed in on the watch.
        fun startDesktop(g: NvApp) = GameActivity.start(ctx, app.ui.targetHost, app.ui.mode == "direct", GameHub.httpsPort, g, 1920, 1080, 10000, desktop = true)?.let { store.toast(it) }
        fun tapGame(g: NvApp) {
            if (launching?.isActive == true) return
            // One game at a time: one playing on the watch comes back to the front; another one is refused.
            GameActivity.playingNow()?.let { (id, name) -> if (id != g.appId) { store.toast("$name is being played: leave it first, then open ${g.appName}"); return } }
            val takesGpu = GameHub.gpuApps?.contains(g.appName) ?: true
            launching = scope.launch {
                // What the PC's Sunshine runs right now. A different game still open there (left from an earlier
                // stream): starting anything else, the desktop too, would end only its launcher, and the next game
                // would run beside it. No answer: nothing starts. The PC's launch script refuses a second game too.
                // The relay to the PC up right now (idempotent): the list's own setup may still be on its way, or a game
                // screen that closed took the last hold on it (a tap then found nothing listening: "Sunshine 没有回答").
                val relayErr = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { io.ocwatch.app.game.GameNet.relay(app.ui.targetHost, app.ui.mode == "direct") }
                if (relayErr.isNotEmpty()) { store.toast("No way through to the PC ($relayErr)"); armed = null; return@launch }
                val running = GameClient(app).runningApp()
                if (running == null) { store.toast("Sunshine on the PC did not answer; try again shortly"); armed = null; return@launch }
                val other = GameHub.games.firstOrNull { it.appId == running }
                // Sunshine may still hold the session of a game that is gone (closed on the PC): that one gives way.
                // Only a game really running there, or still starting, holds the PC.
                val pc = runCatching { store.api.get("/watch/game").obj }.getOrNull()
                // Up, launched from the watch, or still being prepared by its launcher (that one counts as running too).
                // Not known whether a launcher prepares one: taken as up (nothing else starts on a guess).
                val gameUp = pc == null || pc["game"].text.isNotEmpty() || pc["launching"].text.isNotEmpty() ||
                    pc["preparing"].text.isNotEmpty() || pc["prepBusy"].bool || !pc["prepKnown"].bool
                if (running != 0 && running != g.appId && gameUp && (other == null || (GameHub.gpuApps?.contains(other.appName) ?: true))) {
                    store.toast("Still open on the PC: ${other?.appName ?: "a game"}. Tap it to carry on, or close it on the PC and open ${g.appName}")
                    armed = null
                    return@launch
                }
                // A session Sunshine still holds with no game running or starting on the PC (the game was closed, a stream
                // was left): ended first, so this tap starts the game afresh. Kept, it would only be resumed: nothing starts
                // on the PC and the watch waits (2026-11-29: GTA quit at 21:51, the next tap at 22:04 resumed its empty
                // session). The desktop's own session is resumed as it is.
                // Only on a scan that worked ("gameKnown"): a failed one is not proof that the game is gone.
                // and only when no launch began in the last 150 s and the launch state could be read.
                // ... and no launcher preparing one, found out by a scan that worked (prepKnown).
                val gone = pc != null && !gameUp && pc["gameKnown"].bool && pc["claimKnown"].bool && !pc["launchRecent"].bool && pc["prepKnown"].bool
                if (running != 0 && gone && !(running == g.appId && !takesGpu)) {
                    val ended = GameClient(app).quit(io.ocwatch.app.game.GameNet.LOOPBACK)
                    if (ended.isFailure || GameClient(app).runningApp() != 0) {
                        store.toast("The old session on the PC would not end; try again shortly"); armed = null; return@launch
                    }
                }
                if (!takesGpu) { armed = null; startDesktop(g); return@launch }
                // A game: the record's step number right before its launch, from the record's own quick answer (twice at
                // most); without it the loading screen could not tell this launch's refusal, so nothing starts.
                base = GameHub.stateNow(store) ?: run { store.toast("No answer from the PC; try again shortly"); armed = null; return@launch }
                // A game that takes the NVIDIA cards starts without asking only when the PC says, right now, that they
                // are already given to games; otherwise a second tap, which tells the PC (its launch script refuses
                // without it: the local models never stop unasked). Tied to this screen: leaving cancels it.
                // A PC without gpu-mode ("none") has no cards to hand over: its games start at once.
                if (armed == g.appId) {
                    armed = null
                    store.api.post("/watch/game/allow", buildJsonObject { put("app", JsonPrimitive(g.appName)) })
                    startGame(g)
                } else if (GameHub.gpuNow(app).let { it == "game" || it == "none" }) startGame(g) else { armed = g.appId; gpuArmed = false }
            }
        }

        ListScreen { lc ->
            item(key = "title") { Heading("Apps", modifier = morph(lc.spec)) }
            // The games' state as one small mark, not a sentence: moving dots while connecting or pairing, the PIN
            // when it has to be typed on the PC, a warning to tap (says why, and tries again) when it failed.
            // Always the same slot (empty when there is nothing to say): the list's anchor never jumps as it comes and goes.
            item(key = "games-state") {
                val show = GameHub.busy || GameHub.state.isNotEmpty() || GameHub.pin.isNotEmpty()
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    // 手柄 · 键盘 · 鼠标: pair a controller (games) or a keyboard and mouse (the desktop, every app).
                    Box(Modifier.size(30.dp).clip(CircleShape).background(T.c.surface).focusRing(CircleShape).combinedClickable(onClick = { nav.go("devices", null) }), contentAlignment = Alignment.Center) {
                        Icon(Ic.Bluetooth, "Controller, keyboard, mouse", Modifier.size(16.dp), tint = T.c.accent)
                    }
                    // Where the NVIDIA cards are now: the local model (its mark) or games (a gamepad); moving dots while
                    // they change hands. Tap twice to switch.
                    if (GameHub.gpu in listOf("model", "game", "switching")) {
                        val forGames = GameHub.gpu == "game"
                        Box(Modifier.size(30.dp).clip(CircleShape).background(if (gpuArmed) T.c.yellow.copy(alpha = 0.25f) else T.c.surface).focusRing(CircleShape)
                            .combinedClickable(onClick = {
                    switchGpu()
                }), contentAlignment = Alignment.Center) {
                            val owed = GameHub.handback && GameHub.gpu == "game"
                            if (gpuBusy()) Dots(modifier = Modifier.size(18.dp, 5.dp))
                            // Owed: the models' mark in yellow (on its way back); two taps keep the cards with games instead.
                            else if (owed) Icon(Ic.Model, "Going back to the local model: tap twice to stay in the game", Modifier.size(16.dp), tint = T.c.yellow)
                            // Games waiting (asked during a switch): a gamepad in yellow; two taps stay with the models.
                            else if (GameHub.wantGames && GameHub.gpu == "model") Icon(Ic.Gamepad, "Giving the card to the game: tap twice to stay on the local model", Modifier.size(16.dp), tint = T.c.yellow)
                            else Icon(if (forGames) Ic.Gamepad else Ic.Model, if (forGames) "The card is with the game: tap twice to take it back" else "The card is with the local model: tap twice to give it to the game",
                                Modifier.size(16.dp), tint = if (forGames) T.c.purple else T.c.green)
                        }
                    }
                    if (show) {
                    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(T.c.surface).focusRing(RoundedCornerShape(14.dp))
                        .combinedClickable(onClick = {
                            if (!GameHub.busy) { if (GameHub.state.isNotEmpty()) store.toast(GameHub.state); scope.launch { GameHub.load(app) } }
                        }).padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Ic.Gamepad, "Games", Modifier.size(15.dp), tint = T.c.accent)
                        Spacer(Modifier.width(6.dp))
                        when {
                            GameHub.pin.isNotEmpty() -> Text("PIN " + GameHub.pin, style = T.t.small, color = T.c.text)
                            GameHub.busy -> Dots(modifier = Modifier.size(22.dp, 6.dp))
                            else -> Icon(Ic.Warn, GameHub.state, Modifier.size(14.dp), tint = T.c.yellow)
                        }
                    }
                    }
                }
            }
            // Three to a row: icons and posters carry the meaning, names are secondary. The last tile chooses.
            val tiles: List<@Composable () -> Unit> = games.map { g ->
                @Composable {
                    AppTile(name = g.appName, poster = GameHub.posters[g.appId], icon = null, badge = Ic.Gamepad, running = false, armed = armed == g.appId,
                        onLongClick = { pins.set(gameKey(g), g.appName, false, allKeys(all)); store.toast("Removed; + puts it back") }) { tapGame(g) }
                }
            } + apps.map { (a, icon, running) ->
                @Composable {
                    AppTile(name = a["name"].text, poster = null, icon = icon, badge = null, running = running, armed = false,
                        onLongClick = { pins.set(appKey(a), a["name"].text, false, allKeys(all)); store.toast("Removed; + puts it back") }) { openDesktopApp(app, nav, a, sessionId) }
                }
            } + listOf(@Composable {
                AppTile(name = "", poster = null, icon = null, badge = null, running = false, armed = false, plus = true, onLongClick = null) { nav.go("appsEdit", sessionId) }
            })
            val rows = tiles.chunked(3)
            items(rows.size) { r ->
                Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    for (t in rows[r]) t()
                    repeat(3 - rows[r].size) { Spacer(Modifier.width(58.dp)) }
                }
            }
            if (gpuArmed) item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    val to = armedTo
                    Icon(if (to == "model") Ic.Model else Ic.Gamepad, null, Modifier.size(13.dp), tint = T.c.yellow)
                    Text(armedText, style = T.t.tiny, color = T.c.yellow)      // the words shown at the first tap, held
                }
            }
            if (armed != null) item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Model, null, Modifier.size(13.dp), tint = T.c.yellow)
                    Text(" Tap again · the local model stops", style = T.t.tiny, color = T.c.yellow)
                }
            }
        }
    }
}

private fun allKeys(all: List<Triple<JsonObject, ImageBitmap?, Boolean>>): List<Pair<String, String>> =
    GameHub.games.map { gameKey(it) to it.appName } + all.map { appKey(it.first) to it.first["name"].text }

internal suspend fun desktopApps(app: App) =
    app.store.api.rpc(WB, "applications", jsonOf()).arr.mapNotNull { it.obj }
        .map { a -> Triple(a, decodeIcon(a["icon"].obj), a["running"].bool) }

/** Choosing the apps the list keeps: every game and every desktop program, a tap to keep or drop it. */
@Composable
fun AppsEditScreen(sessionId: String) {
    val app = LocalApp.current
    val ctx = LocalContext.current
    val pins = remember { AppPins(ctx) }
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val search = rememberTextInput { filter = it }      // opened with the words already searched for (below)
    var quality by remember { mutableStateOf(GameQuality.saved(ctx).ordinal) }
    Loaded("appsEdit", "Pick an app", load = { desktopApps(app) }) { all, _ ->
        val keys = allKeys(all)
        fun match(name: String) = filter.isEmpty() || name.contains(filter, true)
        val games = GameHub.games.filter { match(it.appName) }
        val apps = all.filter { (a, _, _) -> !shadowed(a, GameHub.games) && (match(a["name"].text) || a["words"].text.contains(filter, true)) }
            .sortedWith(compareBy({ !pins.pinned(appKey(it.first), it.first["name"].text) }, { it.first["name"].text.lowercase() }))
        ListScreen { lc ->
            item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Text(filter.ifEmpty { "Pick an app" }, style = T.t.title, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 8.dp))
                    RoundAction(if (filter.isEmpty()) Ic.Search else Ic.Close, size = 30.dp, description = if (filter.isEmpty()) "Search" else "Clear the filter") { if (filter.isEmpty()) search("App name", null) else filter = "" }
                }
            }
            items(games.size) { i ->
                val g = games[i]
                PickRow(g.appName, GameHub.posters[g.appId]?.asImageBitmap(), Ic.Gamepad, pins.pinned(gameKey(g), g.appName), morph(lc.spec)) { on -> pins.set(gameKey(g), g.appName, on, keys) }
            }
            items(apps.size) { i ->
                val (a, icon, _) = apps[i]
                PickRow(a["name"].text, icon, null, pins.pinned(appKey(a), a["name"].text), morph(lc.spec)) { on -> pins.set(appKey(a), a["name"].text, on, keys) }
            }
            // How games are streamed: smooth (lower latency, less data), sharp, or 1080P (the default: every detail).
            if (GameHub.games.isNotEmpty()) item {
                Row(morph(lc.spec).fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Gamepad, "Picture", Modifier.size(16.dp), tint = T.c.muted)
                    for (q in GameQuality.entries) {
                        val on = q.ordinal == quality
                        Box(Modifier.padding(horizontal = 4.dp).clip(RoundedCornerShape(14.dp)).background(if (on) T.c.accent else T.c.surface)
                            .focusRing(RoundedCornerShape(14.dp))
                            .combinedClickable(onClick = { quality = q.ordinal; GameQuality.save(ctx, q) })
                            .padding(horizontal = 9.dp, vertical = 6.dp)) {
                            Text(q.label, style = T.t.small, color = if (on) T.c.onAccent else T.c.muted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PickRow(name: String, icon: ImageBitmap?, fallback: androidx.compose.ui.graphics.vector.ImageVector?, on: Boolean, modifier: Modifier, toggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier.fillMaxWidth().heightIn(min = 44.dp).clip(shape).background(T.c.surface).focusRing(shape)
            .combinedClickable(onClick = { Haptics.tick(ctx); toggle(!on) }).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(T.c.surfaceHi), contentAlignment = Alignment.Center) {
            if (icon != null) Image(icon, null, Modifier.size(30.dp), contentScale = ContentScale.Crop)
            else if (fallback != null) Icon(fallback, null, Modifier.size(18.dp), tint = T.c.muted)
            else Text(name.take(1), style = T.t.body, color = T.c.accent)
        }
        Text(name, style = T.t.body, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 9.dp))
        Box(Modifier.size(22.dp).clip(CircleShape).background(if (on) T.c.accent else T.c.surfaceHi), contentAlignment = Alignment.Center) {
            if (on) Icon(Ic.Check, "Added", Modifier.size(14.dp), tint = T.c.onAccent)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppTile(
    name: String, poster: Bitmap?, icon: ImageBitmap?, badge: androidx.compose.ui.graphics.vector.ImageVector?, running: Boolean,
    armed: Boolean, plus: Boolean = false, onLongClick: (() -> Unit)?, onClick: () -> Unit,
) {
    val c = LocalContext.current
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.width(58.dp).clip(shape).focusRing(shape)
            .combinedClickable(onClick = { Haptics.tick(c); onClick() }, onLongClick = onLongClick?.let { { Haptics.click(c); it() } })
            .padding(vertical = 3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            val tileShape = RoundedCornerShape(10.dp)
            when {
                plus -> Box(Modifier.size(38.dp).clip(CircleShape).background(T.c.surfaceHi), contentAlignment = Alignment.Center) { Icon(Ic.Plus, null, Modifier.size(20.dp), tint = T.c.muted) }
                poster != null -> Image(poster.asImageBitmap(), null, Modifier.size(38.dp).clip(tileShape)
                    .then(if (armed) Modifier.border(2.dp, T.c.yellow, tileShape) else Modifier), contentScale = ContentScale.Crop)
                icon != null -> Image(icon, null, Modifier.size(38.dp))
                badge != null -> Box(Modifier.size(38.dp).clip(tileShape).background(T.c.surfaceHi)
                    .then(if (armed) Modifier.border(2.dp, T.c.yellow, tileShape) else Modifier), contentAlignment = Alignment.Center) { Icon(badge, null, Modifier.size(20.dp), tint = T.c.accent) }
                else -> Box(Modifier.size(38.dp).clip(tileShape).background(T.c.surfaceHi), contentAlignment = Alignment.Center) { Text(name.take(1), style = T.t.title, color = T.c.accent) }
            }
            if (badge != null && poster != null) Box(Modifier.align(Alignment.BottomEnd).size(15.dp).clip(CircleShape).background(T.c.bg), contentAlignment = Alignment.Center) {
                Icon(badge, null, Modifier.size(11.dp), tint = T.c.accent)
            }
            if (running) Box(Modifier.align(Alignment.BottomEnd).size(9.dp).clip(CircleShape).background(T.c.bg).padding(1.5.dp).clip(CircleShape).background(T.c.green))
        }
        if (name.isNotEmpty()) Text(name, style = T.t.tiny, color = T.c.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}
