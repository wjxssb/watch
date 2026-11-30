package io.ocwatch.app.game

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import io.ocwatch.app.ui.morph
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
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

    private var status by mutableStateOf("连接中…")
    /** The stream's numbers, about once a second (Moonlight's own measurement). */
    private class Perf(val fps: Float, val rx: Float, val drops: Float, val rtt: Int, val rttVar: Int, val host: Float, val decode: Float, val res: String)
    private var perf by mutableStateOf<Perf?>(null)
    /** The numbers shown at the top while the tools are out (unlocked); picked in ⋯. */
    private var shown by mutableStateOf(setOf("fps", "rtt", "drop"))
    /** ⋯ (the numbers, the view), the way out, and the starting screen over the stream. */
    private var menuOpen by mutableStateOf(false)
    private var exitOpen by mutableStateOf(false)
    private var starting by mutableStateOf(true)
    private var startNote by mutableStateOf("正在连接")
    private var closing by mutableStateOf("")
    private var connected = false
    private val isDesktop get() = intent.getBooleanExtra(EXTRA_DESKTOP, false)
    private val appName get() = intent.getStringExtra(EXTRA_APP_NAME) ?: ""

    private class Metric(val key: String, val label: String, val value: (Perf) -> String)
    /** In the order shown; fps, rtt and drop are on until the wearer changes them. */
    private val METRICS = listOf(
        Metric("fps", "帧率") { "%.0f FPS".format(it.fps) },
        Metric("rtt", "延迟") { "${it.rtt} ms" },
        Metric("drop", "丢帧") { "%.0f%%".format(it.drops) },
        Metric("decode", "解码") { "解 %.1f".format(it.decode) },
        Metric("host", "电脑") { if (it.host < 0) "电脑 –" else "电脑 %.1f".format(it.host) },
        Metric("jitter", "抖动") { "±${it.rttVar}" },
        Metric("rx", "接收") { "收 %.0f".format(it.rx) },
        Metric("res", "画面") { it.res },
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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val client = GameClient(this)
        prefs.width = intent.getIntExtra(EXTRA_WIDTH, 640)
        prefs.height = intent.getIntExtra(EXTRA_HEIGHT, 360)
        prefs.fps = 60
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
            .enableLocalAudioPlayback(false)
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
            // The watch's own button: the way out (leave, or close the game), never straight out of a game.
            override fun handleOnBackPressed() {
                when { menuOpen -> menuOpen = false; exitOpen -> exitOpen = false; closing.isEmpty() -> exitOpen = true }
            }
        })
        GameNet.hold(this)
        GameNet.useRelay()
        // The stream sets the relay up itself (the list may have been left long ago, the node paused and resumed).
        val relayError = GameNet.relay(intent.getStringExtra(EXTRA_TARGET) ?: "", intent.getBooleanExtra(EXTRA_PLAIN, false))
        if (relayError.isNotEmpty()) { status = "连不上电脑（$relayError）"; stopped = true }
        lifecycleScope.launch { while (true) { pads.tick(); delay(100) } }
        // The starting screen stays until there is something to see: the desktop as soon as the stream runs; a game
        // once its own program is up on the PC (the stream first shows the desktop it starts from), at most 150 s.
        lifecycleScope.launch {
            val t0 = android.os.SystemClock.uptimeMillis()
            var first = true
            while (starting && android.os.SystemClock.uptimeMillis() - t0 < 150_000) {
                if (connected && isDesktop) { delay(400); break }
                if (!isDesktop) {
                    val up = runCatching { io.ocwatch.app.App.instance.store.api.get("/watch/game").obj?.get("game").text }.getOrDefault("").isNotEmpty()
                    if (up && connected) { delay(if (first) 600 else 3000); break }    // already running: a resume
                    if (connected) first = false
                }
                delay(1200)
            }
            starting = false
        }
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

            // Unlocked: the chosen numbers, one thin green line at the top (out of the picture's way).
            AnimatedVisibility(chrome.shown && shown.isNotEmpty() && !starting, Modifier.align(Alignment.TopCenter).padding(top = 16.dp), enter = fadeIn(), exit = fadeOut()) {
                StatsLine()
            }
            // Locked: only the lock, for a moment after a touch.
            AnimatedVisibility(!chrome.shown && chrome.peek && !starting, Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp),
                enter = fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.8f), exit = fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.8f)) {
                Box(Modifier.size(26.dp).clip(CircleShape).background(ACCENT).clickable(onClickLabel = "显示工具") { io.ocwatch.app.ui.Haptics.click(this@GameActivity); chrome.toggle() },
                    contentAlignment = Alignment.Center) { Icon(Ic.Lock, null, Modifier.size(13.dp), tint = ON_ACCENT) }
            }
            // Unlocked: one slim capsule at the bottom edge: lock · ⋯ · keyboard · back to the whole view · the way out.
            AnimatedVisibility(chrome.shown && !starting, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                Row(Modifier.padding(bottom = 8.dp).height(30.dp).clip(CircleShape).background(Color(0xF0151518)).padding(horizontal = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Tool(Ic.Unlock, "锁定") { chrome.toggle() }
                    Tool(Ic.More, "更多") { menuOpen = true }
                    Tool(Ic.Keyboard, "键盘") { typing = true }
                    if (zoomed) Tool(Ic.Shrink, "整个画面") { dk.reset() }
                    Tool(Ic.Power, "退出", tint = Color(0xFFE06C75)) { exitOpen = true }
                }
            }
            // Typing into the PC: a field on the stream itself (the system keyboard opens over it). Done sends the text.
            if (typing) TypeField(onDone = { t -> typing = false; if (t.isNotEmpty()) conn.sendUtf8Text(t); takeInput() })
            if (status.isNotEmpty() && !starting) Text(status, color = Color(0xFFE8E2DA), fontSize = 13.sp, textAlign = TextAlign.Center,
                modifier = Modifier.padding(30.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xCC151518)).padding(horizontal = 12.dp, vertical = 6.dp))
            androidx.compose.animation.AnimatedVisibility(starting || closing.isNotEmpty(), enter = fadeIn(), exit = fadeOut(tween(450))) { Starting() }
            if (menuOpen) Menu()
            if (exitOpen) ExitSheet()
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
    private fun StatsLine() {
        val p = perf
        val parts = METRICS.filter { it.key in shown }.map { m -> if (p == null) "–" else m.value(p) }
        Text(parts.joinToString("  "), maxLines = 1, style = androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = NV_GREEN,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            shadow = androidx.compose.ui.graphics.Shadow(Color.Black, blurRadius = 4f)))
    }

    /**
     * Until the game is really there (not the desktop it starts from): its poster, dimmed, a light running round the
     * rim, and one line saying where it is. Also while a game is being closed. A tap shows what is behind it.
     */
    @Composable
    private fun Starting() {
        val poster = io.ocwatch.app.ui.GameHub.posters[intent.getIntExtra(EXTRA_APP_ID, 0)]
        val turn = androidx.compose.animation.core.rememberInfiniteTransition(label = "start")
        val angle by turn.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(1600, easing = androidx.compose.animation.core.LinearEasing)), label = "a")
        val glow by turn.animateFloat(0.55f, 1f, androidx.compose.animation.core.infiniteRepeatable(tween(900), androidx.compose.animation.core.RepeatMode.Reverse), label = "g")
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(enabled = closing.isEmpty()) { starting = false }, contentAlignment = Alignment.Center) {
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
                Text(closing.ifEmpty { if (status.isNotEmpty() && status != "连接中…") status else startNote }, color = ACCENT.copy(alpha = glow), fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 36.dp))
            }
        }
    }

    /** ⋯: the numbers to show (the watch's own on/off rows, scrolling), and the whole view back. */
    @Composable
    private fun Menu() {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            io.ocwatch.app.ui.ListScreen { lc ->
                item { io.ocwatch.app.ui.Heading("性能", modifier = morph(lc.spec), sub = "解锁时显示在上方") }
                for (m in METRICS) item(key = m.key) {
                    val p = perf
                    io.ocwatch.app.ui.Toggle(m.label, m.key in shown, morph(lc.spec), sub = if (p != null) m.value(p) else null) { on ->
                        shown = if (on) shown + m.key else shown - m.key
                        getSharedPreferences("ocw-game", Context.MODE_PRIVATE).edit().putStringSet("statsShown", shown).apply()
                    }
                }
                if (zoomed) item { io.ocwatch.app.ui.Item("整个画面", icon = Ic.Shrink, modifier = morph(lc.spec)) { desktop?.reset(); menuOpen = false } }
            }
        }
    }

    /**
     * The way out, two ways that cannot be mistaken for each other: 离开 (a big plain button at the top, one tap: the
     * game goes on on the PC) and, far below, 关闭 (a red ring that must be held for a second: the game is ended on the PC
     * and its resources freed). A slip of the finger only ever leaves.
     */
    @Composable
    private fun ExitSheet() {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var held by androidx.compose.runtime.remember { mutableStateOf(false) }
        val progress by androidx.compose.animation.core.animateFloatAsState(if (held) 1f else 0f,
            if (held) tween(1000, easing = androidx.compose.animation.core.LinearEasing) else tween(200), label = "hold") { v -> if (v >= 1f && held) { held = false; closeAll() } }
        Box(Modifier.fillMaxSize().background(Color(0xEE0B0B0D)).clickable { exitOpen = false }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.clip(CircleShape).background(Color(0xFF2A2A30)).clickable(onClickLabel = "离开，游戏继续") { leave() }
                    .padding(horizontal = 22.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Back, null, Modifier.size(16.dp), tint = Color(0xFFEDE7E0))
                    Spacer(Modifier.size(8.dp))
                    Column {
                        Text("离开", color = Color(0xFFEDE7E0), fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                        Text(if (isDesktop) "桌面照常" else "游戏在电脑上继续", color = Color(0xFF9A948C), fontSize = 10.sp)
                    }
                }
                Spacer(Modifier.height(44.dp))
                Box(Modifier.size(58.dp).pointerInput(Unit) {
                    // The ring keeps its own touches (they never reach the sheet behind, which closes on a tap).
                    awaitEachGesture {
                        awaitFirstDown().consume(); held = true; io.ocwatch.app.ui.Haptics.tick(this@GameActivity)
                        waitForUpOrCancellation()?.consume(); held = false
                    }
                }, contentAlignment = Alignment.Center) {
                    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                        val sw = 3.dp.toPx(); val inset = sw / 2
                        val tl = androidx.compose.ui.geometry.Offset(inset, inset)
                        val sz = androidx.compose.ui.geometry.Size(size.width - sw, size.height - sw)
                        drawArc(Color(0x55E06C75), 0f, 360f, false, tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(sw))
                        drawArc(Color(0xFFE06C75), -90f, 360f * progress, false, tl, sz, style = androidx.compose.ui.graphics.drawscope.Stroke(sw, cap = androidx.compose.ui.graphics.StrokeCap.Round))
                    }
                    Icon(Ic.Power, "按住关闭", Modifier.size(22.dp), tint = Color(0xFFE06C75))
                }
                Spacer(Modifier.height(6.dp))
                Text(if (isDesktop) "按住 · 结束桌面" else "按住 · 关闭游戏", color = Color(0xFFE06C75).copy(alpha = 0.85f), fontSize = 11.sp)
            }
        }
    }

    /** 关闭: the stream ends, Sunshine's session is ended, and the game itself is closed on the PC (not only left). */
    private fun closeAll() {
        exitOpen = false
        closing = if (isDesktop) "正在结束…" else "正在关闭 $appName…"
        io.ocwatch.app.ui.Haptics.done(this)
        stopStream()
        lifecycleScope.launch {
            val app = io.ocwatch.app.App.instance
            runCatching { GameClient(this@GameActivity).quit(GameNet.LOOPBACK) }
            val ended = if (isDesktop) true else runCatching { app.store.api.post("/watch/game/stop") }.isSuccess
            app.store.toast(if (ended) (if (isDesktop) "桌面已结束" else "$appName 已关闭") else "没能关掉：在电脑上关闭 $appName")
            finish()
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
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(0xFFFAB283)).clickable(onClickLabel = "发送") { finish() }, contentAlignment = Alignment.Center) {
                    Icon(Ic.Check, "发送", Modifier.size(16.dp), tint = Color(0xFF2A1607))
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
    override fun surfaceDestroyed(holder: SurfaceHolder) { stopStream() }

    /**
     * The one way a stream ends (left, failed, cut off): every key and button let go of, the decoder told, and the
     * connection stopped — also one still starting, which then never reaches the native side (NvConnection.stop).
     */
    private fun stopStream() {
        if (stopped) return
        stopped = true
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
        if (playing?.first == intent.getIntExtra(EXTRA_APP_ID, 0)) playing = null
        stopStream()
        deviceListener?.let { getSystemService(InputManager::class.java).unregisterInputDeviceListener(it) }
        deviceListener = null
        GameNet.release()
        GameNet.dropRelay()
    }

    // ---- connection ------------------------------------------------------------------------------------------------
    override fun stageStarting(stage: String) { runOnUiThread { status = "连接中…" } }
    override fun stageComplete(stage: String) {}
    override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) {
        runOnUiThread { status = "连不上电脑（$stage）"; stopStream() }
    }
    override fun connectionStarted() {
        runOnUiThread {
            connected = true
            if (!isDesktop) startNote = "正在启动 $appName"
            status = ""
            desktop?.sync()
            surface.requestFocus()
            // A paired mouse is taken by the stream (released again when the activity goes).
            if (hasPairedMouse()) surface.requestPointerCapture()
        }
    }
    override fun connectionTerminated(errorCode: Int) {
        runOnUiThread {
            if (errorCode == MoonBridge.ML_ERROR_GRACEFUL_TERMINATION) leave()
            else { status = "串流中断（$errorCode）"; stopStream() }
        }
    }
    override fun connectionStatusUpdate(connectionStatus: Int) {
        runOnUiThread { status = if (connectionStatus == MoonBridge.CONN_STATUS_POOR) "网络不稳" else "" }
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
        const val EXTRA_BITRATE = "bitrate"; const val EXTRA_CERT = "cert"
        const val EXTRA_TARGET = "target"; const val EXTRA_PLAIN = "plain"; const val EXTRA_DESKTOP = "desktop"

        /** The stream on the watch right now (app id, name): one at a time, the dial has one screen. */
        @Volatile var playing: Pair<Int, String>? = null

        /** Starts [app], or brings back its stream when it is the one playing; another one playing: why not (to show). */
        fun start(ctx: Context, target: String, plain: Boolean, httpsPort: Int, app: NvApp, width: Int, height: Int, bitrate: Int, desktop: Boolean = false): String? {
            playing?.let { (id, name) ->
                if (id != app.appId) return "正在玩 $name：先退出它，再开 ${app.appName}"
                ctx.startActivity(Intent(ctx, GameActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                return null
            }
            val cert = GameClient(ctx).serverCert ?: return "还没和电脑配对"
            playing = app.appId to app.appName
            ctx.startActivity(Intent(ctx, GameActivity::class.java).putExtra(EXTRA_CERT, cert.encoded)
                .putExtra(EXTRA_TARGET, target).putExtra(EXTRA_PLAIN, plain).putExtra(EXTRA_DESKTOP, desktop).putExtra(EXTRA_HTTPS_PORT, httpsPort)
                .putExtra(EXTRA_APP_ID, app.appId).putExtra(EXTRA_APP_NAME, app.appName)
                .putExtra(EXTRA_WIDTH, width).putExtra(EXTRA_HEIGHT, height).putExtra(EXTRA_BITRATE, bitrate))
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
private val ACCENT = Color(0xFFFAB283)
private val ON_ACCENT = Color(0xFF2A1607)
