package io.ocwatch.app.game

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.net.ConnectivityManager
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
    private var stats by mutableStateOf("")
    private var showStats by mutableStateOf(false)
    private var controls by mutableStateOf(false)
    private var fill by mutableStateOf(true)
    private var backArmed by mutableStateOf(false)
    private var deviceListener: InputManager.InputDeviceListener? = null
    private var boundBefore: android.net.Network? = null
    private var bound = false
    private var holder: SurfaceHolder? = null    // the surface, once it has a size
    private var netReady = false                // the process uses Wi-Fi

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val host = intent.getStringExtra(EXTRA_HOST) ?: return finish()
        val client = GameClient(this)
        prefs.width = intent.getIntExtra(EXTRA_WIDTH, 640)
        prefs.height = intent.getIntExtra(EXTRA_HEIGHT, 360)
        prefs.fps = 60
        prefs.bitrate = intent.getIntExtra(EXTRA_BITRATE, 3500)
        fill = getSharedPreferences("ocw-game", Context.MODE_PRIVATE).getBoolean("fill", true)

        decoder = MediaCodecDecoderRenderer(this, prefs, CrashListener { }, 0, false, false, "", this)
        val formats = MoonBridge.VIDEO_FORMAT_H264 or (if (decoder.isHevcSupported) MoonBridge.VIDEO_FORMAT_H265 else 0)
        val padCount = InputManager::class.java.let { getSystemService(it) }.inputDeviceIds.count { id ->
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
            .setMaxPacketSize(1392)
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
        conn = NvConnection(applicationContext, ComputerDetails.AddressTuple(host, 47989), intent.getIntExtra(EXTRA_HTTPS_PORT, 47984),
            GameClient.UNIQUE_ID, config, client.crypto, cert)
        pads = Pads(conn) { runOnUiThread { leave() } }
        deviceListener = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) {}
            override fun onInputDeviceChanged(id: Int) {}
            override fun onInputDeviceRemoved(id: Int) { if (!stopped) pads.deviceRemoved(id) }
        }.also { getSystemService(InputManager::class.java).registerInputDeviceListener(it, null) }

        surface = SurfaceView(this).apply {
            holder.addCallback(this@GameActivity)
            // A mouse paired with the watch is held by the stream (relative moves, like a game expects).
            setOnCapturedPointerListener { _, e -> pads.captured(e) }
            isFocusable = true
            isFocusableInTouchMode = true
        }
        setContent { Screen() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            // The watch's own button: twice to leave (once only shows the way out), so a stray press never ends a game.
            override fun handleOnBackPressed() {
                if (backArmed) leave() else { backArmed = true; controls = true }
            }
        })
        GameNet.hold(this)
        lifecycleScope.launch {
            // Wi-Fi for the native sockets too. This activity runs in a process of its own (":game"), so binding the
            // process touches nothing else of the app (its gateway and Tailscale connections live in the main one).
            val net = GameNet.await()
            if (net != null) {
                val cm = getSystemService(ConnectivityManager::class.java)
                boundBefore = cm.boundNetworkForProcess
                bound = cm.bindProcessToNetwork(net)
            }
            // Nothing goes to the PC before every socket of this process is on Wi-Fi.
            if (bound) { netReady = true; startIfReady() } else status = "没有 Wi-Fi：手表要和电脑在同一个网络"
            while (true) { pads.tick(); delay(100) }
        }
    }

    @Composable
    private fun Screen() {
        Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
            detectTapGestures(onTap = { controls = !controls; backArmed = false }, onLongPress = { showStats = !showStats })
        }, contentAlignment = Alignment.Center) {
            val d = resources.displayMetrics.widthPixels.toFloat()
            val aspect = prefs.width.toFloat() / prefs.height
            // Fill: the picture as wide as the dial (its corners fall outside the round screen); fit: all of it
            // inside the circle (its diagonal = the dial's diameter).
            val w = if (fill) d else d * cos(atan2(1f, aspect))
            val h = w / aspect
            val density = resources.displayMetrics.density
            AndroidView({ FrameLayout(it).apply { addView(surface) } },
                Modifier.size((w / density).dp, (h / density).dp))
            if (status.isNotEmpty()) Text(status, color = Color(0xFFE8E2DA), fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(30.dp))
            if (showStats && stats.isNotEmpty()) Text(stats, color = Color(0xCCFFFFFF), fontSize = 9.sp, textAlign = TextAlign.Center,
                lineHeight = 11.sp, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 26.dp).background(Color(0x99000000)).padding(4.dp))
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut()) {
                LaunchedEffect(controls, backArmed) { delay(if (backArmed) 2500 else 3500); controls = false; backArmed = false }
                Column(Modifier.fillMaxSize().background(Color(0x66000000)), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Round(if (fill) Ic.Shrink else Ic.Expand, "画面") { fill = !fill; getSharedPreferences("ocw-game", Context.MODE_PRIVATE).edit().putBoolean("fill", fill).apply() }
                        Round(Ic.Close, "退出", Color(0xFF4A1F24), Color(0xFFE06C75)) { leave() }
                        Round(Ic.Gauge, "统计") { showStats = !showStats }
                    }
                    if (backArmed) { Spacer(Modifier.height(8.dp)); Text("再按一次返回键退出", color = Color(0xFFB8B0A6), fontSize = 11.sp) }
                }
            }
        }
    }

    @Composable
    private fun Round(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, bg: Color = Color(0xCC2A2A30), tint: Color = Color.White, onClick: () -> Unit) {
        Box(Modifier.size(46.dp).clip(CircleShape).background(bg).clickable(onClickLabel = label) { onClick() }, contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(22.dp), tint = tint)
        }
    }

    private fun leave() {
        stopStream()
        finish()
    }

    // ---- input: everything from a paired device goes to the PC; the watch's own buttons and touch stay here --------
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = (started && pads.key(event)) || super.dispatchKeyEvent(event)
    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean = (started && pads.motion(ev)) || super.dispatchGenericMotionEvent(ev)

    // ---- surface ---------------------------------------------------------------------------------------------------
    override fun surfaceCreated(holder: SurfaceHolder) {}
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.holder = holder
        startIfReady()
    }

    /** The stream starts once both are there: a surface to show it on, and the process on Wi-Fi. */
    private fun startIfReady() {
        val h = holder ?: return
        if (!netReady || started || stopped || isFinishing) return
        started = true
        decoder.setRenderTarget(h)
        conn.start(AndroidAudioRenderer(this, false), decoder, this)
    }
    override fun surfaceDestroyed(holder: SurfaceHolder) { this.holder = null; stopStream() }

    /**
     * The one way a stream ends (left, failed, cut off): every key and button let go of, the decoder told, and the
     * connection stopped — also one still starting, which then never reaches the native side (NvConnection.stop).
     */
    private fun stopStream() {
        if (stopped) return
        stopped = true
        if (started) {
            runCatching { pads.releaseAll() }
            decoder.prepareForStop()
            Thread { runCatching { conn.stop() } }.start()
        }
    }

    override fun onStop() {
        super.onStop()
        // Out of sight (another app, the watch face): the stream ends rather than running for nobody.
        if (!isChangingConfigurations) leave()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopStream()
        deviceListener?.let { getSystemService(InputManager::class.java).unregisterInputDeviceListener(it) }
        deviceListener = null
        if (bound) getSystemService(ConnectivityManager::class.java).bindProcessToNetwork(boundBefore)
        GameNet.release(this)
    }

    // ---- connection ------------------------------------------------------------------------------------------------
    override fun stageStarting(stage: String) { runOnUiThread { status = "连接中…" } }
    override fun stageComplete(stage: String) {}
    override fun stageFailed(stage: String, portFlags: Int, errorCode: Int) {
        runOnUiThread { status = "连不上电脑（$stage）"; stopStream() }
    }
    override fun connectionStarted() {
        runOnUiThread {
            status = ""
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
    override fun onPerfUpdate(text: String) { runOnUiThread { stats = text } }

    private fun hasPairedMouse(): Boolean = getSystemService(InputManager::class.java).inputDeviceIds.any { id ->
        android.view.InputDevice.getDevice(id)?.let { !it.isVirtual && it.supportsSource(android.view.InputDevice.SOURCE_MOUSE) } == true
    }

    companion object {
        const val EXTRA_HOST = "host"; const val EXTRA_HTTPS_PORT = "httpsPort"; const val EXTRA_APP_ID = "appId"
        const val EXTRA_APP_NAME = "appName"; const val EXTRA_WIDTH = "width"; const val EXTRA_HEIGHT = "height"
        const val EXTRA_BITRATE = "bitrate"; const val EXTRA_CERT = "cert"

        fun start(ctx: Context, host: String, httpsPort: Int, app: NvApp, width: Int, height: Int, bitrate: Int) {
            val cert = GameClient(ctx).serverCert ?: return
            ctx.startActivity(Intent(ctx, GameActivity::class.java).putExtra(EXTRA_CERT, cert.encoded)
                .putExtra(EXTRA_HOST, host).putExtra(EXTRA_HTTPS_PORT, httpsPort)
                .putExtra(EXTRA_APP_ID, app.appId).putExtra(EXTRA_APP_NAME, app.appName)
                .putExtra(EXTRA_WIDTH, width).putExtra(EXTRA_HEIGHT, height).putExtra(EXTRA_BITRATE, bitrate))
        }
    }
}
