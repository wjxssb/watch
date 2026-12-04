package io.ocwatch.app.game

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import io.ocwatch.app.ui.morph
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.long
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.getValue
import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.os.Bundle
import android.os.CombinedVibration
import android.os.VibrationEffect
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import com.limelight.binding.audio.AndroidAudioRenderer
import com.limelight.binding.video.CrashListener
import com.limelight.binding.video.MediaCodecDecoderRenderer
import com.limelight.binding.video.PerfOverlayListener
import com.limelight.nvstream.NvConnection
import com.limelight.nvstream.NvConnectionListener
import com.limelight.nvstream.StreamConfiguration
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.jni.MoonBridge
import com.limelight.preferences.PreferenceConfiguration
import io.ocwatch.app.ui.Ic
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min

/**
 * A game on the PC, streamed by Sunshine: H.264/HEVC decoded by the watch's hardware decoder straight onto a surface,
 * Opus sound, and every paired controller, keyboard and mouse passed back. Nothing else runs meanwhile: the screen
 * stays on, Wi-Fi stays in low-latency mode, and the process uses the Wi-Fi network directly.
 */
class GameActivity : ComponentActivity(), NvConnectionListener, PerfOverlayListener, SurfaceHolder.Callback {
    private lateinit var conn: NvConnection
    private lateinit var decoder: MediaCodecDecoderRenderer
    private lateinit var pads: Pads
    private lateinit var surface: SurfaceView
    private var started = false
    private var stopped = false
    private val prefs = PreferenceConfiguration()

    private var status by mutableStateOf("Connecting…")
    /** The stream's numbers, about once a second (Moonlight's own measurement). */
    private class Perf(val fps: Float, val rx: Float, val drops: Float, val rtt: Int, val rttVar: Int, val host: Float, val decode: Float, val res: String)
    private var perf by mutableStateOf<Perf?>(null)
    /** Moonlight says the link is poor now (frames lost on the way): shown by the signal dots, never as words. */
    private var poor by mutableStateOf(false)
    /** The numbers shown at the top while the tools are out (unlocked); picked in ⋯. */
    private var shown by mutableStateOf(setOf("fps", "rtt", "drop"))
    /** ⋯ (the numbers, the view), the way out, and the starting screen over the stream. */
    private var menuOpen by mutableStateOf(false)
    /** When the PC last answered the loading screen's ask (uptime ms; 0: not yet). */
    @Volatile private var answeredAt = 0L
    private var starting by mutableStateOf(true)
    private var startNote by mutableStateOf("Connecting")
    private var connected = false
    private var slow by mutableStateOf(false)
    // What the PC's game record says went wrong with this launch (refused, or ended without starting): shown at once.
    private var pcSays by mutableStateOf("")
    // The PC record's step number read right before this launch (-1: not known, then the record is not judged).
    private val stateSeq get() = intent.getLongExtra(EXTRA_STATE_SEQ, -1L)
    private val stateEpoch get() = intent.getStringExtra(EXTRA_STATE_EPOCH) ?: ""
    private val isDesktop get() = intent.getBooleanExtra(EXTRA_DESKTOP, false)
    private val appName get() = intent.getStringExtra(EXTRA_APP_NAME) ?: ""

    private class Metric(val key: String, val label: String, val value: (Perf) -> String)
    /** In the order shown; fps, rtt and drop are on until the wearer changes them. */
    private val METRICS = listOf(
        Metric("fps", "FPS") { "%.0f FPS".format(it.fps) },
        Metric("rtt", "Lag") { "${it.rtt} ms" },
        Metric("drop", "Dropped") { "%.0f%%".format(it.drops) },
        Metric("decode", "Decode") { "Dec %.1f".format(it.decode) },
        Metric("host", "PC") { if (it.host < 0) "PC –" else "PC %.1f".format(it.host) },
        Metric("jitter", "Jitter") { "±${it.rttVar}" },
        Metric("rx", "In") { "In %.0f".format(it.rx) },
        Metric("res", "Picture") { it.res },
    )
    private var deviceListener: InputManager.InputDeviceListener? = null
    /** The whole desktop (zoom, pan, pointer on the watch) rather than a game (controller, picture fitted). */
    private var desktop: Desktop? = null
    private var ctrlHeld = false
    @Volatile private var imeUp = false          // the system keyboard is up now (window insets)
    @Volatile private var imeClosedAt = 0L       // when it last went down
    private var typing by mutableStateOf(false)  // the text field (and the system keyboard) is open over the stream
    private var zoomed by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        screen = java.lang.ref.WeakReference(this)
        // The screen owns the mark (set again when Android recreates it, e.g. after a font or language change).
        intent.getIntExtra(EXTRA_APP_ID, 0).takeIf { it != 0 }?.let { markPlaying(it, intent.getStringExtra(EXTRA_APP_NAME) ?: "") }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val client = GameClient(this)
        prefs.width = intent.getIntExtra(EXTRA_WIDTH, 640)
        prefs.height = intent.getIntExtra(EXTRA_HEIGHT, 360)
        prefs.fps = intent.getIntExtra(EXTRA_FPS, 60)
        prefs.bitrate = intent.getIntExtra(EXTRA_BITRATE, 3500)
        getSharedPreferences("ocw-game", Context.MODE_PRIVATE).getStringSet("statsShown", null)?.let { shown = it.toSet() }

        val gl = glRenderer(this)
        com.limelight.binding.video.MediaCodecHelper.initialize(this, gl)
        decoder = MediaCodecDecoderRenderer(this, prefs, CrashListener { }, 0, false, false, gl, this)
        val formats = MoonBridge.VIDEO_FORMAT_H264 or (if (decoder.isHevcSupported) MoonBridge.VIDEO_FORMAT_H265 else 0)
        val padCount = if (intent.getBooleanExtra(EXTRA_DESKTOP, false)) 0 else InputManager::class.java.let { getSystemService(it) }.inputDeviceIds.count { id ->
            android.view.InputDevice.getDevice(id)?.let { d -> !d.isVirtual && d.sources and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD } == true
        }
        val config = StreamConfiguration.Builder()
            .setResolution(prefs.width, prefs.height)
            .setLaunchRefreshRate(prefs.fps)
            .setRefreshRate(prefs.fps)
            .setApp(NvApp(intent.getStringExtra(EXTRA_APP_NAME) ?: "", intent.getIntExtra(EXTRA_APP_ID, 0), false))
            .setBitrate(prefs.bitrate)
            .setEnableSops(true)                    // the game is told the stream's size (no change on the PC)
            // The PC keeps its own sound: Sunshine records only the stream sink (a game's sound, or the desktop's copied).
            .enableLocalAudioPlayback(true)
            // Under Tailscale's 1280-byte MTU (the stream goes through the tailnet), so no packet is ever fragmented.
            .setMaxPacketSize(1024)
            .setRemoteConfiguration(StreamConfiguration.STREAM_CFG_LOCAL)
            .setSupportedVideoFormats(formats)
            .setAttachedGamepadMaskByCount(padCount.coerceAtLeast(1))
            .setClientRefreshRateX100((display?.refreshRate ?: 60f).times(100).toInt())
            .setAudioConfiguration(MoonBridge.AUDIO_CONFIGURATION_STEREO)
            .setColorSpace(decoder.preferredColorSpace)
            .setColorRange(decoder.preferredColorRange)
            .build()
        // The PC's certificate comes with the launch (this process may hold an older copy of the shared settings).
        val cert = intent.getByteArrayExtra(EXTRA_CERT)?.let { runCatching {
            java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(it.inputStream()) as java.security.cert.X509Certificate
        }.getOrNull() } ?: return finish()
        conn = NvConnection(applicationContext, ComputerDetails.AddressTuple(GameNet.LOOPBACK, 47989), intent.getIntExtra(EXTRA_HTTPS_PORT, 47984),
            GameClient.UNIQUE_ID, config, client.crypto, cert)
        pads = Pads(conn) { runOnUiThread { leave() } }.also { it.controllers = !intent.getBooleanExtra(EXTRA_DESKTOP, false) }
        // Games and the desktop alike: one finger is the PC's mouse, two fingers and the bezel zoom into any part and
        // move it (fine work in a corner of a game), as in the app windows.
        desktop = Desktop(conn, prefs.width, prefs.height).also { d ->
            d.onChange = { d.applyTo(surface); zoomed = d.zoom > 1.01f }
        }
        deviceListener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) {}
            override fun onInputDeviceChanged(id: Int) {}
            override fun onInputDeviceRemoved(id: Int) { if (!stopped) pads.deviceRemoved(id) }
        }.also { getSystemService(InputManager::class.java).registerInputDeviceListener(it, null) }

        surface = SurfaceView(this).apply {
            holder.addCallback(this@GameActivity)
            // A mouse paired with the watch is held by the stream (relative moves, like a game expects).
            setOnCapturedPointerListener { _, e -> desktop?.mouse(e, ctrlHeld) ?: pads.captured(e) }
            isFocusable = true
            isFocusableInTouchMode = true
        }
        setContent { Screen() }
        window.decorView.setOnApplyWindowInsetsListener { v, insets ->
            val up = insets.isVisible(android.view.WindowInsets.Type.ime())
            if (imeUp && !up) imeClosedAt = android.os.SystemClock.uptimeMillis()
            imeUp = up
            v.onApplyWindowInsets(insets)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // The watch's own button leaves the picture; the game goes on (closing it is 工作台's: swipe, confirm twice).
            override fun handleOnBackPressed() {
                if (menuOpen) menuOpen = false else leave()
            }
        })
        GameNet.hold(this); heldWifi = true
        lifecycleScope.launch { while (!stopped) { delay(5_000); if (!stopped && heldWifi) GameNet.keepLock(this@GameActivity) } }
        GameNet.useRelay(); heldRelay = true
        // The stream sets the relay up itself (the list may have been left long ago, the node paused and resumed).
        val relayError = GameNet.relay(intent.getStringExtra(EXTRA_TARGET) ?: "", intent.getBooleanExtra(EXTRA_PLAIN, false))
        if (relayError.isNotEmpty()) { status = "No way through to the PC ($relayError)"; stopStream() }      // (gives the Wi-Fi lock back too)
        lifecycleScope.launch { while (true) { pads.tick(); delay(100) } }
        // The starting screen stays until there is something to see: the desktop as soon as the stream runs; a game
        // once its own program is up on the PC (the stream first shows the desktop it starts from), at most 150 s.
        // As a console does: the loading screen stays until the game itself is on the screen (its own window up and
        // filling the PC's monitor: past Rockstar's or Nexus's launcher), never the desktop in between; at most 4 min.
        // Taking long (4 min, on its own clock: a slow request never delays it): still covered, the wearer may look or leave.
        lifecycleScope.launch { delay(240_000); if (starting) slow = true }
        // While the game is on the screen: the PC's record every 5 s. Once it says this game ended (closed on the PC,
        // crashed, quit from 工作台), the screen says so, with 离开, never a stale picture as if it were still played.
        // Judged by what the record says now: once this game has been seen running there, its end (or another game
        // running instead) is reported; "看画面" clears the message and waits to see it running again.
        // The record read right before: this game already running there (reconnecting to it) counts as seen.
        seenRunning = intent.getBooleanExtra(EXTRA_STATE_RUNNING, false)
        // Also while the loading screen shows (a reconnected game may close then); a reason it already says stays.
        // Also after the stream ended (the result screen): there it only tells whether the PC still answers, so a
        // result shown is marked as the last one known when it does not.
        if (!isDesktop) lifecycleScope.launch {
            while (!isFinishing) {
                delay(5_000)
                val now = pcNow()
                // Three reads in a row without the record's answer: the game's state on the PC is said to be unknown.
                if (now == null) { pcMissed++; if (pcMissed >= 3) pcUnsure = true; continue }
                pcMissed = 0; pcUnsure = false
                // Following a launch whose message was taken back: uncovered once the game runs.
                if (following && starting && pcSays.isEmpty() && now.app == appName && now.phase == "running") { following = false; starting = false; seenRunning = true; continue }
                // A message is shown, and the PC has moved on since (this game preparing or running again: a launch that
                // stalled and then started, a game started again): the message goes and the screen follows the PC.
                val newer = now.epoch != saidEpoch || now.seq > saidSeq
                // The stream is gone (the result screen): a result shown follows each newer step of the record, said as
                // it is now (重连 goes back to a game running again).
                if (stopped && pcSays.isNotEmpty()) {
                    val mine = now.app == appName
                    val nowSays = when {
                        mine && now.phase == "running" -> "$appName is running on the PC again"
                        mine && now.phase == "preparing" -> "The launcher is getting $appName ready"
                        mine && now.phase == "launching" -> "$appName is starting on the PC"
                        mine && now.phase == "quitting" -> "$appName is closing"
                        mine && now.phase == "ended" -> "$appName was closed on the PC"
                        mine && now.phase in listOf("quit_failed", "refused") -> now.why.ifEmpty { "$appName: not finished on the PC" }
                        !mine && now.phase in listOf("running", "preparing", "launching") -> "What is open on the PC is ${now.app}"
                        else -> null
                    }
                    if (newer && nowSays != null && nowSays != pcSays) say(nowSays)
                    continue
                }
                if (pcSays.isNotEmpty()) {
                    if (now.app == appName && now.phase in listOf("preparing", "running") && newer) {
                        seenRunning = true
                        pcSays = ""
                        if (now.phase == "running") starting = false else { startNote = "The launcher is getting $appName ready"; starting = true; following = true }
                    }
                    continue
                }
                val (phase, app) = now.phase to now.app
                // A failed quit whose cause is only the stuck Nexus launcher: the game itself is gone; that is said.
                val launcherOnly = app == appName && phase == "quit_failed" && now.cause == "launcher" && now.gone
                if (app == appName && !launcherOnly && phase in listOf("running", "preparing", "quitting", "quit_failed")) { seenRunning = true; continue }
                val over = launcherOnly || (app == appName && phase == "ended") || (app != appName && phase in listOf("running", "preparing"))
                // (Looked at again after the answer: a reason said meanwhile, or a stop, wins.)
                if (seenRunning && over && pcSays.isEmpty()) {
                    seenRunning = false
                    say(if (launcherOnly) now.why.ifEmpty { "$appName was closed on the PC" } else "$appName was closed on the PC")
                    starting = true
                }
            }
        }
        // The PC not answering at all is "cannot be told", like shown null: 20 s after the stream runs (or after its
        // last answer) with none, the picture is shown rather than a loading screen that never ends (2026-11-29: a check
        // that failed every time kept GTA covered for four minutes while it was on the screen). On its own clock: no
        // request, answered or hanging, can hold it off.
        lifecycleScope.launch {
            while (starting && !(connected && !isDesktop)) { if (stopped) return@launch; delay(200) }
            val since = android.os.SystemClock.uptimeMillis()
            while (starting) {
                delay(500)
                if (stopped) return@launch
                if (pcSays.isNotEmpty()) return@launch      // the PC said why it is not coming: that stays shown
                val last = maxOf(since, answeredAt)
                if (android.os.SystemClock.uptimeMillis() - last >= 20_000) {
                    // Before showing the picture: the PC's record once more (a refusal is said, never uncovered).
                    if (!isDesktop) pcVerdict()?.let { say(it); return@launch }
                    // Looked again after that (it took a while): another answer, a reason or a stop meanwhile wins.
                    if (stopped || !starting || pcSays.isNotEmpty()) return@launch
                    if (android.os.SystemClock.uptimeMillis() - maxOf(since, answeredAt) < 20_000) continue
                    starting = false; return@launch
                }
            }
        }
        lifecycleScope.launch {
            // Each ask bounded (5 s): a gateway that hangs counts as not answering, so the 20 s rule below holds.
            val shownNow = suspend {
                kotlinx.coroutines.withTimeoutOrNull(5_000) {
                    runCatching { io.ocwatch.app.App.instance.store.api.get("/watch/game?app=" + java.net.URLEncoder.encode(appName, "UTF-8")).obj }.getOrNull()
                }
            }
            while (starting) {
                // Failed (the stream ended while starting): one last look at the PC's record first, so its reason (a
                // refusal closes the stream within seconds) is what the loading screen says, not a bare error.
                if (stopped) { if (!isDesktop) pcVerdict()?.let { say(it) }; return@launch }
                if (connected && isDesktop) { delay(400); if (stopped) { if (!isDesktop) pcVerdict()?.let { say(it) }; return@launch }; break }
                // The PC's record, asked on every pass from the start (also before the stream connects).
                if (!isDesktop) pcVerdict()?.let { say(it); return@launch }
                if (!isDesktop && connected) {
                    val g = shownNow()
                    if (g != null) {
                        answeredAt = android.os.SystemClock.uptimeMillis()
                        // The PC's record: this game refused, or ended without starting, since this launch: said now,
                        // with 离开 (no waiting minutes for a game that is not coming).

                        val shown = g["shown"]
                        if (shown is kotlinx.serialization.json.JsonNull) { delay(400); if (stopped) { if (!isDesktop) pcVerdict()?.let { say(it) }; return@launch }; break }      // cannot be told: as soon as it runs
                        if (shown.bool) {
                            // The first frame's allowance, then asked again: a splash that closed meanwhile keeps it covered.
                            delay(800); if (stopped) { if (!isDesktop) pcVerdict()?.let { say(it) }; return@launch }
                            if (shownNow()?.get("shown")?.bool == true) { if (stopped) { if (!isDesktop) pcVerdict()?.let { say(it) }; return@launch }; seenRunning = true; break }
                            continue
                        }
                        startNote = if (g["game"].text.isNotEmpty()) "Loading $appName" else "Starting $appName"
                    }
                }
                delay(1200)
            }
            // Uncovered only with no reason from the PC, asked once more right now (a refusal read meanwhile wins).
            if (!stopped && pcSays.isEmpty()) {
                val said = if (!isDesktop) pcVerdict() else null
                if (said != null) say(said) else if (!stopped && pcSays.isEmpty()) starting = false
            }                                            // a failure keeps the loading screen, with what went wrong and 离开
        }
    }

        // What the PC's record says about this launch: a refusal, or an end after its own launching step; null: nothing.
    /** This game seen running in the PC's record since the stream (or the last 看画面) began. */
    @Volatile private var seenRunning = false
    private var heldWifi = false          // this screen took the Wi-Fi lock / a relay hold (released in onDestroy)
    private var heldRelay = false            // (set in onCreate from the record read before the launch)

    /** The PC record now: phase, game, why, cause. */
    private class PcNow(val phase: String, val app: String, val why: String, val cause: String, val gone: Boolean, val seq: Long, val epoch: String)

    // The record step and epoch last read (by pcNow or pcVerdict), and those at which the shown message was said.
    @Volatile private var recSeq = -1L
    @Volatile private var recEpoch = ""
    private var saidSeq = -1L
    private var saidEpoch = ""

    /** Says [msg] on the screen, noting the record step it was said at (a later step may take it back). */
    private fun say(msg: String) { pcSays = msg; saidSeq = recSeq; saidEpoch = recEpoch }

    @Volatile private var pcMissed = 0                  // record reads in a row without an answer (the stream's watcher)
    private var pcUnsure by mutableStateOf(false)       // the game's state on the PC cannot be told now (said on screen)
    @Volatile private var following = false            // a launch's message was taken back: uncovered once it runs

    /** The PC record's current state, or null when it did not answer or could not tell what runs. */
    private suspend fun pcNow(): PcNow? {
        val rec = kotlinx.coroutines.withTimeoutOrNull(5_000) {
            runCatching { io.ocwatch.app.App.instance.store.api.get("/watch/game/state").obj }.getOrNull()
        }?.get("state") as? kotlinx.serialization.json.JsonObject ?: return null
        if (rec["known"]?.toString() == "false") return null
        // gone: the PC looked just now and nothing of its game (program or launcher preparing it) runs.
        recSeq = rec["seq"].long; recEpoch = rec["epoch"].text
        return PcNow(rec["phase"].text, rec["app"].text, rec["why"].text, rec["cause"].text, rec["present"]?.toString() == "false", recSeq, recEpoch)
    }

    private suspend fun pcVerdict(): String? {
        // Its history after the step read right before this launch: a refusal or an end of this game.
        // Asked on its own (the record answers within 4 s, whatever the slower checks do).
        val rec = kotlinx.coroutines.withTimeoutOrNull(5_000) {
            runCatching { io.ocwatch.app.App.instance.store.api.get("/watch/game/state").obj }.getOrNull()
        }?.get("state") as? kotlinx.serialization.json.JsonObject
        if (rec != null) { recSeq = rec["seq"].long; recEpoch = rec["epoch"].text }
        // The step read before the launch counts only within the same record (a PC restarted since: all of it is new).
        val base = if (rec != null && stateEpoch.isNotEmpty() && rec["epoch"].text != stateEpoch) 0L else stateSeq
        val hist = rec?.get("history") as? kotlinx.serialization.json.JsonArray
        val evs = hist?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }.orEmpty().filter { it["seq"].long > base && it["app"].text == appName }
        // A refusal answers a launch; an end is this attempt's only after its own launching step (the
        // previous run of the same game ending meanwhile is not this launch failing).
        val bad = if (base < 0) null else evs.lastOrNull { e ->
            e["phase"].text == "refused" ||
                (e["phase"].text == "ended" && evs.any { it["phase"].text == "launching" && it["seq"].long < e["seq"].long })
        }
        // Only while this game has not come up since (a later running step means it did).
        val upSince = hist?.mapNotNull { it as? kotlinx.serialization.json.JsonObject }?.any {
            it["seq"].long > (bad?.get("seq")?.long ?: Long.MAX_VALUE) && it["app"].text == appName && it["phase"].text == "running"
        } == true
        return if (bad != null && !upSince) bad["why"].text.ifEmpty { "It did not start" } else null
    }

    @Composable
    private fun Screen() {
        val dk = desktop ?: return
        // The lock (童锁), as in the app windows, here at the bottom (the numbers take the top): locked, the dial is all
        // picture and every touch is the PC's; a touch brings the lock up for a moment. Unlocked: the numbers at the
        // top and the tools at the bottom.
        val chrome = io.ocwatch.app.ui.rememberChrome("game", shown = false)
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            val d = resources.displayMetrics.widthPixels.toFloat()
            val aspect = prefs.width.toFloat() / prefs.height
            val w = d
            val h = w / aspect
            val density = resources.displayMetrics.density
            AndroidView({ FrameLayout(it).apply { addView(surface) } }, Modifier.size((w / density).dp, (h / density).dp))
            dk.baseW = w; dk.baseH = h; dk.cx = d / 2f; dk.cy = resources.displayMetrics.heightPixels / 2f
            // The whole screen takes the touches (also outside the picture): the PC's mouse, two fingers zoom and move.
            AndroidView({ c -> View(c).apply { setOnTouchListener { v, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) chrome.poke(); dk.touch(v, e) } } }, Modifier.fillMaxSize())

            // A keyboard or a mouse with the watch: the pointer's place, one small ring of the same size at any zoom
            // (the PC's own arrow shrinks with the picture). Locked or not: it is the pointer, not a tool.
            val deskInput by io.ocwatch.app.ui.rememberDeskInput()
            if (deskInput && !starting) io.ocwatch.app.ui.PointerRing({ dk.moves.intValue; dk.pointerOnScreen() }, { dk.moves.intValue; dk.held })
            // Unlocked: the chosen numbers, one thin green line at the top (out of the picture's way), and under it what
            // the PC or the stream has to say, small. Locked: none of it, the picture is all picture.
            // The signal dots lead, at the very top (narrow there, but they are small; the bottom capsule is full).
            AnimatedVisibility(chrome.shown && !starting, Modifier.align(Alignment.TopCenter).padding(top = 9.dp), enter = fadeIn(), exit = fadeOut()) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.clip(CircleShape).background(Color(0xB3151518)).padding(horizontal = 6.dp, vertical = 3.dp)) {
                        io.ocwatch.app.ui.SignalDots(io.ocwatch.app.ui.rememberSteadyLevel(linkLevel(perf, poor)))
                    }
                    if (shown.isNotEmpty()) StatsLine(Modifier.padding(top = 2.dp))
                    val note = when {
                        status.isNotEmpty() -> status
                        pcUnsure -> "PC not answering · game state unknown"
                        else -> ""
                    }
                    if (note.isNotEmpty()) Text(note, color = Color(0xFFE8E2DA), fontSize = 10.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp, start = 44.dp, end = 44.dp).clip(CircleShape).background(Color(0xD9151518)).padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
            // Locked: only the lock, for a moment after a touch.
            // (The lock and the tool capsule share the bottom: the one coming waits for the one going, never both at once.)
            AnimatedVisibility(!chrome.shown && chrome.peek && !starting, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                enter = fadeIn(tween(180, delayMillis = SWAP_MS)) + androidx.compose.animation.scaleIn(tween(180, delayMillis = SWAP_MS), initialScale = 0.8f),
                exit = fadeOut(tween(SWAP_MS)) + androidx.compose.animation.scaleOut(tween(SWAP_MS), targetScale = 0.8f)) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(ACCENT).clickable(onClickLabel = "Show tools") { io.ocwatch.app.ui.Haptics.click(this@GameActivity); chrome.toggle() },
                    contentAlignment = Alignment.Center) { Icon(Ic.Lock, null, Modifier.size(13.dp), tint = ON_ACCENT) }
            }
            // Unlocked: one slim capsule at the bottom edge: lock · ⋯ · keyboard · back to the whole view · the way out.
            AnimatedVisibility(chrome.shown && !starting, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(180, delayMillis = SWAP_MS)), exit = fadeOut(tween(SWAP_MS))) {
                Row(Modifier.padding(bottom = 8.dp).height(30.dp).clip(CircleShape).background(Color(0xF0151518)).padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Tool(Ic.Unlock, "Lock") { chrome.toggle() }
                    Tool(Ic.More, "More") { menuOpen = true }
                    Tool(Ic.Keyboard, "Keyboard") { typing = true }
                    if (zoomed) Tool(Ic.Shrink, "Whole picture") { dk.reset() }
                    Tool(Ic.Back, "Leave") { leave() }
                }
            }
            // Typing into the PC: a field on the stream itself (the system keyboard opens over it). Done sends the text.
            if (typing) TypeField(onDone = { t -> typing = false; if (t.isNotEmpty()) conn.sendUtf8Text(t); takeInput() })
            androidx.compose.animation.AnimatedVisibility(starting, enter = fadeIn(), exit = fadeOut(tween(450))) { Starting() }
            if (menuOpen) Menu()
        }
    }

    /**
     * The stream's link as signal dots (see Signal.kt), from Moonlight's own numbers about once a second: frames lost
     * on the way and the round trip. Moonlight calling the link poor is the lowest level at once. Not the frame rate:
     * a still desktop sends few frames on a perfect link.
     */
    private fun linkLevel(p: Perf?, poor: Boolean): Int {
        if (poor) return 1
        if (p == null) return 0
        return when {
            p.drops >= 10f || p.rtt >= 150 -> 1
            p.drops >= 4f || p.rtt >= 80 -> 2
            p.drops >= 1f || p.rtt >= 40 || p.rttVar >= 25 -> 3
            else -> 4
        }
    }

    @Composable
    private fun Tool(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = Color(0xFFEDE7E0), onClick: () -> Unit) {
        Box(Modifier.size(26.dp).clip(CircleShape).clickable(onClickLabel = label) { io.ocwatch.app.ui.Haptics.tick(this@GameActivity); onClick() }, contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(14.dp), tint = tint)
        }
    }

    /** The chosen numbers in one line, as a game overlay shows them: green, small, nothing else. */
    @Composable
    private fun StatsLine(modifier: Modifier = Modifier) {
        val p = perf
        val parts = METRICS.filter { it.key in shown }.map { m -> if (p == null) "–" else m.value(p) }
        Text(parts.joinToString("  "), maxLines = 1, style = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = NV_GREEN,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 4f)), modifier = modifier)
    }

    /**
     * Until the game is really there (not the desktop it starts from): its poster, dimmed, a light running round the
     * rim, and one line saying where it is (连接 → 启动 → 加载). Touches do not go through to the stream.
     */
    @Composable
    private fun Starting() {
        val poster = io.ocwatch.app.ui.GameHub.posters[intent.getIntExtra(EXTRA_APP_ID, 0)]
        val turn = androidx.compose.animation.core.rememberInfiniteTransition(label = "start")
        val angle by turn.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(1600, easing = androidx.compose.animation.core.LinearEasing)), label = "a")
        val glow by turn.animateFloat(0.55f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(900), androidx.compose.animation.core.RepeatMode.Reverse), label = "g")
        // Not a way through: like a console, it is lifted by the game coming up (Back still leaves).
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }, contentAlignment = Alignment.Center) {
            if (poster != null) androidx.compose.foundation.Image(poster.asImageBitmap(), null,
                Modifier.fillMaxSize().blur(18.dp).graphicsLayer { alpha = 0.35f }, contentScale = androidx.compose.ui.layout.ContentScale.Crop)
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val sw = 3.dp.toPx(); val inset = sw / 2 + 2.dp.toPx()
                val tl = androidx.compose.ui.geometry.Offset(inset, inset)
                val sz = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
                drawArc(Color(0x22FFFFFF), 0f, 360f, false, tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                rotate(angle) {
                    drawArc(androidx.compose.ui.graphics.Brush.sweepGradient(0f to Color.Transparent, 0.22f to ACCENT.copy(alpha = 0f), 0.30f to ACCENT, 0.3001f to Color.Transparent, 1f to Color.Transparent),
                        0f, 110f, false, tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (poster != null) androidx.compose.foundation.Image(poster.asImageBitmap(), null,
                    Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                else Icon(if (isDesktop) Ic.Windows else Ic.Gamepad, null, Modifier.size(34.dp), tint = ACCENT)
                Spacer(Modifier.height(10.dp))
                Text(appName, color = Color(0xFFEDE7E0), fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1)
                Spacer(Modifier.height(3.dp))
                val trouble = stopped || slow || pcSays.isNotEmpty()
                Text(if (pcSays.isNotEmpty()) pcSays else if (status.isNotEmpty() && status != "Connecting…") status else if (slow) "Not loaded yet" else startNote, color = ACCENT.copy(alpha = glow), fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 36.dp))
                // The PC has not answered for a while: what is said above is the last thing known, never asserted as now.
                if (pcUnsure) {
                    Spacer(Modifier.height(4.dp))
                    Text(if (pcSays.isNotEmpty()) "No answer from the PC · this is the last result" else "No answer from the PC · the game's state is unknown", color = Color(0xFFB8B0A8), fontSize = 11.sp,
                        textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.padding(horizontal = 36.dp))
                }
                if (trouble) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp)) {
                        if (!stopped) Text("Watch", color = Color(0xFFEDE7E0), fontSize = 13.sp, modifier = Modifier.clip(CircleShape).background(Color(0xFF2A2A30))
                            .clickable { pcSays = ""; seenRunning = false; starting = false }.padding(horizontal = 16.dp, vertical = 8.dp))
                        // The stream is gone (cut off, or the PC ended it): a fresh connection to the same game, this screen built anew.
                        if (stopped && !isFinishing) Text("Reconnect", color = Color(0xFFEDE7E0), fontSize = 13.sp, modifier = Modifier.clip(CircleShape).background(Color(0xFF2A2A30))
                            .clickable { recreate() }.padding(horizontal = 16.dp, vertical = 8.dp))
                        Text("Leave", color = Color(0xFFEDE7E0), fontSize = 13.sp, modifier = Modifier.clip(CircleShape).background(Color(0xFF2A2A30))
                            .clickable { leave() }.padding(horizontal = 16.dp, vertical = 8.dp))
                    }
                }
            }
        }
    }

    /** ⋯: the numbers to show (the watch's own on/off rows, scrolling), and the whole view back. */
    @Composable
    private fun Menu() {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            io.ocwatch.app.ui.ListScreen { lc ->
                item { io.ocwatch.app.ui.Heading("Performance", modifier = morph(lc.spec), sub = "Shown above when unlocked") }
                for (m in METRICS) item(key = m.key) {
                    val p = perf
                    io.ocwatch.app.ui.Toggle(m.label, m.key in shown, morph(lc.spec), sub = if (p != null) m.value(p) else null) { on ->
                        shown = if (on) shown + m.key else shown - m.key
                        getSharedPreferences("ocw-game", Context.MODE_PRIVATE).edit().putStringSet("statsShown", shown).apply()
                    }
                }
                if (zoomed) item { io.ocwatch.app.ui.Item("Whole picture", icon = Ic.Shrink, modifier = morph(lc.spec)) { desktop?.reset(); menuOpen = false } }
            }
        }
    }

    @Composable
    private fun TypeField(onDone: (String) -> Unit) {
        var text by androidx.compose.runtime.remember { mutableStateOf("") }
        val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        // The watch keyboard says "done" (often as a back press) and commits its last text a moment later: the text
        // is taken after that moment, never at the signal itself. Back with nothing typed closes without sending.
        fun finish() = scope.launch { delay(150); onDone(text) }
        Box(Modifier.fillMaxSize().background(Color(0xAA000000)), contentAlignment = Alignment.Center) {
            Row(Modifier.padding(horizontal = 26.dp).clip(CircleShape).background(Color(0xFF2A2A30)).padding(start = 14.dp, end = 5.dp, top = 5.dp, bottom = 5.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Keyboard, null, Modifier.size(16.dp), tint = Color(0xFFB8B0A6))
                Spacer(Modifier.size(8.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = text, onValueChange = { text = it }, singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 14.sp),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(Color(0xFFFAB283)),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { finish() }, onDone = { finish() }),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                Spacer(Modifier.size(6.dp))
                // The explicit way: ✓ sends what is in the field.
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(0xFFFAB283)).clickable(onClickLabel = "Send") { finish() }, contentAlignment = Alignment.Center) {
                    Icon(Ic.Check, "Send", Modifier.size(16.dp), tint = Color(0xFF2A1607))
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
        // On a watch the keyboard's ✓ (and closing it) arrives as Back. Back while the keyboard is up, or within 600 ms
        // of it closing, means "done" (read after its late commit); Back with no keyboard up means "cancel".
        androidx.activity.compose.BackHandler {
            if (imeUp || android.os.SystemClock.uptimeMillis() - imeClosedAt < 600) finish() else onDone("")
        }
    }


    /** 离开: the stream ends here; the game (or the desktop) goes on on the PC. */
    private fun leave() {
        stopStream()
        finish()
    }

    // ---- input: everything from a paired device goes to the PC; the watch's own buttons and touch stay here --------
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Ctrl is the PC's too (Ctrl+C), and also turns the mouse into the view's zoom and pan on the desktop.
        if (event.keyCode == KeyEvent.KEYCODE_CTRL_LEFT || event.keyCode == KeyEvent.KEYCODE_CTRL_RIGHT) ctrlHeld = event.action == KeyEvent.ACTION_DOWN
        return (started && pads.key(event)) || super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val dk = desktop
        if (started && dk != null) {
            // The bezel or crown zooms the desktop around the pointer.
            if (ev.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER) && ev.actionMasked == MotionEvent.ACTION_SCROLL) {
                val r = -ev.getAxisValue(MotionEvent.AXIS_SCROLL)
                if (r != 0f) dk.zoomAtPointer(if (r > 0) 1.15f else 1 / 1.15f)
                return true
            }
            // A mouse the stream does not hold (capture refused): its wheel, and its pointer where it hovers.
            if (ev.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
                if (ev.actionMasked == MotionEvent.ACTION_SCROLL) return dk.mouse(ev, ctrlHeld)
                if (ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE) { dk.pointTo(ev.x, ev.y); return true }
            }
        }
        return (started && pads.motion(ev)) || super.dispatchGenericMotionEvent(ev)
    }

    // ---- surface ---------------------------------------------------------------------------------------------------
    override fun surfaceCreated(holder: SurfaceHolder) {}
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (started || stopped || isFinishing) return
        started = true
        decoder.setRenderTarget(holder)
        conn.start(AndroidAudioRenderer(this, false), decoder, this)
    }
    // The picture's surface gone: the stream ends and so does this screen (never left half-alive, marked playing, unable
    // to stream again); the game goes on on the PC, as when leaving.
    override fun surfaceDestroyed(holder: SurfaceHolder) { stopStream(); if (!isFinishing && !isChangingConfigurations) finish() }

    /**
     * The one way a stream ends (left, failed, cut off): every key and button let go of, the decoder told, and the
     * connection stopped — also one still starting, which then never reaches the native side (NvConnection.stop).
     */
    private fun stopStream() {
        if (stopped) return
        stopped = true
        if (heldWifi) { heldWifi = false; GameNet.release() }      // no stream: the low-latency Wi-Fi goes back now
        if (started) {
            runCatching { pads.releaseAll() }
            runCatching { desktop?.releaseAll() }
            decoder.prepareForStop()
            conn.cancel()      // at once: nothing more goes to the PC
            Thread { runCatching { conn.stop() } }.start()   // the native teardown may block: off the main thread
        }
    }

    override fun onStop() {
        super.onStop()
        // Out of sight (another app, the watch face): the stream ends rather than running for nobody.
        if (!isChangingConfigurations) leave()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Cleared only when this screen really goes (not when Android recreates it).
        if (!isChangingConfigurations && playing?.first == intent.getIntExtra(EXTRA_APP_ID, 0)) playing = null
        if (screen?.get() === this) screen = null
        stopStream()
        deviceListener?.let { getSystemService(InputManager::class.java).unregisterInputDeviceListener(it) }
        deviceListener = null
        // Only what this screen took (one that closed early, before taking them, must not release another's).
        if (heldWifi) GameNet.release()
        if (heldRelay) GameNet.dropRelay()
    }

    // ---- connection ------------------------------------------------------------------------------------------------
    override fun stageStarting(stage: String) { runOnUiThread { status = "Connecting…" } }
    override fun stageComplete(stage: String) {}
    override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) {
        runOnUiThread { status = "No way through to the PC ($stage)"; stopStream() }
    }
    override fun connectionStarted() {
        runOnUiThread {
            connected = true
            if (!isDesktop) startNote = "Starting $appName"
            status = ""
            desktop?.sync()
            surface.requestFocus()
            // A paired mouse is taken by the stream (released again when the activity goes).
            if (hasPairedMouse()) surface.requestPointerCapture()
        }
    }
    override fun connectionTerminated(errorCode: Int) {
        runOnUiThread {
            // Ended by the PC while a game is still starting (a refused launch closes its session): the loading screen
            // stays and says why, from the PC's record (the loading coroutine's last look). Otherwise: gone, as before.
            if (errorCode == MoonBridge.ML_ERROR_GRACEFUL_TERMINATION && starting && !isDesktop) { status = "The PC ended the stream"; stopStream() }
            else if (errorCode == MoonBridge.ML_ERROR_GRACEFUL_TERMINATION) leave()
            // Cut off (the network, the PC): the overlay says so, with 重连 (a fresh connection) and 离开; never a frozen picture.
            else { status = "Stream broke ($errorCode)"; stopStream(); starting = true }
        }
    }
    override fun connectionStatusUpdate(connectionStatus: Int) {
        // Never words over the picture (2026-12-04, the user: a big "network" box in the middle hid the game): the
        // signal dots in the unlocked tools say it.
        runOnUiThread { poor = connectionStatus == MoonBridge.CONN_STATUS_POOR }
    }
    override fun displayMessage(message: String) { runOnUiThread { status = message } }
    override fun displayTransientMessage(message: String) {}
    override fun rumble(controllerNumber: Short, lowFreqMotor: Short, highFreqMotor: Short) {
        // On the controller itself when it can, never on the wrist.
        val strength = maxOf(lowFreqMotor.toInt() and 0xFFFF, highFreqMotor.toInt() and 0xFFFF) shr 8
        val im = getSystemService(InputManager::class.java)
        for (id in im.inputDeviceIds) {
            val dev = android.view.InputDevice.getDevice(id) ?: continue
            if (dev.isVirtual || dev.sources and android.view.InputDevice.SOURCE_GAMEPAD != android.view.InputDevice.SOURCE_GAMEPAD) continue
            val vm = dev.vibratorManager
            if (vm.vibratorIds.isEmpty()) continue
            if (strength == 0) vm.cancel() else vm.vibrate(CombinedVibration.createParallel(VibrationEffect.createOneShot(60_000, strength.coerceIn(1, 255))))
        }
    }
    override fun rumbleTriggers(controllerNumber: Short, leftTrigger: Short, rightTrigger: Short) {}
    override fun setHdrMode(enabled: Boolean, hdrMetadata: ByteArray?) {}
    override fun setMotionEventState(controllerNumber: Short, motionType: Byte, reportRateHz: Short) {}
    override fun setControllerLED(controllerNumber: Short, r: Byte, g: Byte, b: Byte) {}
    override fun onPerfUpdate(text: String) {
        if (io.ocwatch.app.BuildConfig.DEBUG) android.util.Log.i("ocw-perf", text.replace('\n', '|'))
    }

    override fun onPerfNumbers(renderedFps: Float, receivedFps: Float, dropsPercent: Float, rttMs: Int, rttVarianceMs: Int, hostMs: Float, decodeMs: Float, resolution: String, decoder: String) {
        val p = Perf(renderedFps, receivedFps, dropsPercent, rttMs, rttVarianceMs, hostMs, decodeMs, resolution)
        runOnUiThread { perf = p }
    }

    /** The stream's surface takes the keys again, and a paired mouse (after the text field had them). */
    private fun takeInput() {
        surface.post {
            surface.requestFocus()
            if (hasPairedMouse() && !surface.hasPointerCapture()) surface.requestPointerCapture()
        }
    }

    // The mouse left the stream (the text field, another window): what it held is let go of on the PC.
    override fun onPointerCaptureChanged(hasCapture: Boolean) {
        super.onPointerCaptureChanged(hasCapture)
        if (!hasCapture && started && !stopped) { runCatching { desktop?.releaseAll() }; runCatching { pads.releaseMouse() } }
    }

    private fun hasPairedMouse(): Boolean = getSystemService(InputManager::class.java).inputDeviceIds.any { id ->
        android.view.InputDevice.getDevice(id)?.let { !it.isVirtual && it.supportsSource(android.view.InputDevice.SOURCE_MOUSE) } == true
    }

    companion object {
        const val EXTRA_HTTPS_PORT = "httpsPort"; const val EXTRA_APP_ID = "appId"
        const val EXTRA_APP_NAME = "appName"; const val EXTRA_WIDTH = "width"; const val EXTRA_HEIGHT = "height"
        const val EXTRA_BITRATE = "bitrate"; const val EXTRA_CERT = "cert"; const val EXTRA_FPS = "fps"; const val EXTRA_STATE_SEQ = "stateSeq"; const val EXTRA_STATE_RUNNING = "stateRunning"; const val EXTRA_STATE_EPOCH = "stateEpoch"
        const val EXTRA_TARGET = "target"; const val EXTRA_PLAIN = "plain"; const val EXTRA_DESKTOP = "desktop"

        /** The stream on the watch right now (app id, name): one at a time, the dial has one screen. Read it through
         *  [playingNow], which drops a stale mark. */
        @Volatile private var playing: Pair<Int, String>? = null
        /** The game screen that is that stream (null: none alive): a mark whose screen is gone is stale, never trusted. */
        @Volatile private var screen: java.lang.ref.WeakReference<GameActivity>? = null
        @Volatile private var markedAt = 0L        // when the mark was set (its screen is still being created for a moment)

        /** Starts [app], or brings back its stream when it is the one playing; another one playing: why not (to show). */
        private fun markPlaying(id: Int, name: String) { playing = id to name; markedAt = android.os.SystemClock.uptimeMillis() }

        private fun screenAlive() = screen?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

        /** The game playing on the watch (id, name), or null; a mark left without its screen (it never opened, or it
         *  went without clearing it), older than the 5 s a screen takes to appear, is dropped here. The one reader. */
        fun playingNow(): Pair<Int, String>? {
            if (playing != null && !screenAlive() && android.os.SystemClock.uptimeMillis() - markedAt > 5_000) playing = null
            return playing
        }

        fun start(ctx: Context, target: String, plain: Boolean, httpsPort: Int, app: NvApp, width: Int, height: Int, bitrate: Int, desktop: Boolean = false, fps: Int = 60, base: io.ocwatch.app.ui.GameHub.Baseline? = null): String? {
            playingNow()?.let { (id, name) ->
                if (id != app.appId) return "$name is being played: leave it first, then open ${app.appName}"
                // Brought to the front only when its screen exists (one still appearing: it comes by itself).
                if (screenAlive()) runCatching {
                    ctx.startActivity(Intent(ctx, GameActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        (if (ctx is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK)))
                }
                return null
            }
            val cert = GameClient(ctx).serverCert ?: return "Not paired with the PC yet"
            // From 工作台 the context is the application, not an activity: Android then wants a task of its own.
            val newTask = if (ctx is android.app.Activity) 0 else Intent.FLAG_ACTIVITY_NEW_TASK
            // Marked playing only once the screen is asked for without error (a failed start never leaves a mark).
            val started = runCatching { ctx.startActivity(Intent(ctx, GameActivity::class.java).addFlags(newTask).putExtra(EXTRA_CERT, cert.encoded)
                .putExtra(EXTRA_TARGET, target).putExtra(EXTRA_PLAIN, plain).putExtra(EXTRA_DESKTOP, desktop).putExtra(EXTRA_HTTPS_PORT, httpsPort)
                .putExtra(EXTRA_APP_ID, app.appId).putExtra(EXTRA_APP_NAME, app.appName)
                .putExtra(EXTRA_WIDTH, width).putExtra(EXTRA_HEIGHT, height).putExtra(EXTRA_BITRATE, bitrate).putExtra(EXTRA_FPS, fps).putExtra(EXTRA_STATE_SEQ, base?.seq ?: -1L).putExtra(EXTRA_STATE_EPOCH, base?.epoch ?: "")
                .putExtra(EXTRA_STATE_RUNNING, base != null && base.app == app.appName && base.phase in listOf("running", "preparing", "quitting", "quit_failed"))) }
            started.exceptionOrNull()?.let { return "Cannot open the game picture (${it.message ?: it::class.java.simpleName})" }
            markPlaying(app.appId, app.appName)
            return null
        }
    }
}

/**
 * The GPU's name (GL_RENDERER), which Moonlight's decoder setup uses for device quirks; read once through a tiny
 * off-screen EGL context and kept.
 */
private fun glRenderer(ctx: Context): String {
    val prefs = ctx.getSharedPreferences("ocw-game", Context.MODE_PRIVATE)
    prefs.getString("gl", null)?.let { return it }
    val name = runCatching {
        val d = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
        val v = IntArray(2)
        android.opengl.EGL14.eglInitialize(d, v, 0, v, 1)
        val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1); val n = IntArray(1)
        android.opengl.EGL14.eglChooseConfig(d, intArrayOf(android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
            android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT, android.opengl.EGL14.EGL_NONE), 0, cfgs, 0, 1, n, 0)
        val c = android.opengl.EGL14.eglCreateContext(d, cfgs[0], android.opengl.EGL14.EGL_NO_CONTEXT, intArrayOf(android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE), 0)
        val sfc = android.opengl.EGL14.eglCreatePbufferSurface(d, cfgs[0], intArrayOf(android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE), 0)
        android.opengl.EGL14.eglMakeCurrent(d, sfc, sfc, c)
        val r = android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER) ?: ""
        android.opengl.EGL14.eglMakeCurrent(d, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT)
        android.opengl.EGL14.eglDestroySurface(d, sfc); android.opengl.EGL14.eglDestroyContext(d, c); android.opengl.EGL14.eglTerminate(d)
        r
    }.getOrDefault("")
    if (name.isNotEmpty()) prefs.edit().putString("gl", name).apply()
    return name
}

private val NV_GREEN = Color(0xFF76B900)
/** How long the lock or the tool capsule takes to go before the other comes in their shared place. */
private const val SWAP_MS = 140
private val ACCENT = Color(0xFFFAB283)
private val ON_ACCENT = Color(0xFF2A1607)
