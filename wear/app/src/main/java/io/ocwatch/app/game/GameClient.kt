package io.ocwatch.app.game

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.util.Base64
import com.limelight.binding.crypto.AndroidCryptoProvider
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlin.coroutines.resume

/**
 * The watch as a Moonlight client of Sunshine on the PC (moonlight-android's Java side does the protocol, GPL-3.0).
 * Everything goes to 127.0.0.1 on Sunshine's own ports, and the app's Tailscale node relays each port to the PC
 * (tsnode Forward): at home Tailscale goes straight over the local network, away from home it works wherever the
 * watch is. Moonlight's packets are kept under Tailscale's MTU (GameActivity).
 */
object GameNet {
    private var wifiLock: WifiManager.WifiLock? = null
    private var holders = 0

    /** Wi-Fi in low-latency mode (no power-save delays per packet) while a stream runs; counted. */
    fun hold(ctx: Context) {
        synchronized(this) {
            holders++
            if (wifiLock != null) return          // held already (a lock that failed before is tried again here)
            wifiLock = runCatching {
                ctx.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ocw:game")
                    .apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
        }
    }

    /** While a stream holds it: the lock taken if it is not (a failed acquire is tried again during play). */
    fun keepLock(ctx: Context) {
        synchronized(this) {
            if (holders == 0 || wifiLock != null) return
            wifiLock = runCatching {
                ctx.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ocw:game")
                    .apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
        }
    }

    fun release() {
        synchronized(this) {
            if (holders == 0 || --holders > 0) return
            runCatching { wifiLock?.release() }
            wifiLock = null
        }
    }

    const val LOOPBACK = "127.0.0.1"
    private const val TCP_PORTS = "47984,47989,48010"
    private const val UDP_PORTS = "47998,47999,48000,48010"

    private var relayUsers = 0

    /**
     * Relays Sunshine's ports on 127.0.0.1 to the PC at [target] (its address as the watch reaches the gateway), over
     * the tailnet — or the plain network when [plain] (direct mode, the emulator). "" or why not.
     */
    fun relay(target: String, plain: Boolean): String = synchronized(this) {
        if (relayUsers == 0) return "relay not in use"
        runCatching { tsnode.Tsnode.forward(target, TCP_PORTS, UDP_PORTS, plain) }.getOrElse { it.message ?: "relay" }
    }

    /** The relay is kept while something uses it (the apps list, a stream) and stopped when the last one goes. */
    fun useRelay() = synchronized(this) { relayUsers++ }

    fun dropRelay() = synchronized(this) {
        if (relayUsers == 0) return
        if (--relayUsers == 0) runCatching { tsnode.Tsnode.stopForward() }
    }
}

class GameClient(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("ocw-game", Context.MODE_PRIVATE)
    // Made once (an RSA key and certificate, a second or two on the watch), then reused: Sunshine knows the watch by it.
    val crypto by lazy { AndroidCryptoProvider(ctx.applicationContext) }

    /** The PC's certificate, learned when pairing; every later connection must present exactly this one. */
    var serverCert: X509Certificate?
        get() = prefs.getString("cert", null)?.let { s ->
            runCatching { CertificateFactory.getInstance("X.509").generateCertificate(Base64.decode(s, Base64.DEFAULT).inputStream()) as X509Certificate }.getOrNull()
        }
        set(v) { prefs.edit().putString("cert", v?.let { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }).apply() }

    fun http(host: String = GameNet.LOOPBACK, httpsPort: Int = 47984): NvHTTP =
        NvHTTP(ComputerDetails.AddressTuple(host, 47989), httpsPort, UNIQUE_ID, serverCert, crypto)

    /** Sets the relay to the PC at [target] and checks Sunshine answers through it. */
    suspend fun connect(target: String, plain: Boolean): String? = withContext(Dispatchers.IO) {
        GameNet.relay(target, plain).takeIf { it.isNotEmpty() }?.let { return@withContext "No relay: $it" }
        val tried = runCatching { http().getServerInfo(true) }
        tried.exceptionOrNull()?.let { e ->
            android.util.Log.w("ocw-game", "serverinfo", e)
            "Sunshine on the PC is not answering (" + generateSequence(e) { it.cause }.take(3).joinToString(" ← ") { (it::class.java.simpleName + ": " + (it.message ?: "")).take(90) } + ")"
        }
    }

    suspend fun pairState(host: String = GameNet.LOOPBACK): PairingManager.PairState = withContext(Dispatchers.IO) {
        if (serverCert == null) PairingManager.PairState.NOT_PAIRED
        else runCatching { http(host).pairState }.getOrDefault(PairingManager.PairState.NOT_PAIRED)
    }

    /**
     * Pairs with Sunshine: Moonlight's PIN exchange, with the PIN entered on the PC by the gateway ([enterPin], called
     * while the exchange waits for it), so nothing has to be typed anywhere. When the gateway cannot enter it (the
     * user's own Sunshine login), [manual] shows the PIN to type in Sunshine's web page; the wait is bounded (NvHTTP).
     */
    suspend fun pair(host: String = GameNet.LOOPBACK, enterPin: suspend (String) -> Unit, manual: (String) -> Unit): PairingManager.PairState = pairing.withLock {
        coroutineScope {
            val pin = PairingManager.generatePinString()
            val entering = async { runCatching { enterPin(pin) }.onFailure { if (it !is kotlinx.coroutines.CancellationException) manual(pin) } }
            val http = http(host)
            // The exchange blocks in OkHttp: it runs on a thread of its own, and leaving (cancellation) aborts its
            // request at once; the lock is given up only once that thread has really ended.
            var thread: Thread? = null
            val state = try {
                suspendCancellableCoroutine<PairingManager.PairState> { cont ->
                    val t = Thread {
                        try {
                            val pm = PairingManager(http, crypto)
                            val s = pm.pair(http.getServerInfo(true), pin)
                            if (s == PairingManager.PairState.PAIRED) serverCert = pm.pairedCert
                            cont.resumeWith(Result.success(s))
                        } catch (e: Exception) {
                            cont.resumeWith(Result.failure(e))
                        }
                    }
                    thread = t
                    cont.invokeOnCancellation { http.cancel() }
                    t.start()
                }
            } finally {
                entering.cancel()
                thread?.let { t -> withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { t.join() } }
            }
            state
        }
    }

    suspend fun apps(host: String = GameNet.LOOPBACK): List<NvApp> = withContext(Dispatchers.IO) { http(host).appList.toList() }

    suspend fun boxArt(app: NvApp, host: String = GameNet.LOOPBACK): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            http(host).getBoxArt(app).use { input ->
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }   // posters are 600x800: half is plenty here
                BitmapFactory.decodeStream(input, null, o)
            }
        }.getOrNull()
    }

    /** The app Sunshine is running on the PC now (0: none), whoever started it. */
    suspend fun runningApp(): Int? = withContext(Dispatchers.IO) { runCatching { val h = http(); h.getCurrentGame(h.getServerInfo(true)) }.getOrNull() }

    suspend fun quit(host: String) = withContext(Dispatchers.IO) { runCatching { http(host).quitApp() } }

    companion object {
        const val UNIQUE_ID = "0123456789ABCDEF"
        // One pairing at a time; a cancelled one holds the lock until its thread has finished (cancelled: promptly).
        private val pairing = kotlinx.coroutines.sync.Mutex()
    }
}
