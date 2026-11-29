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
 * The PC is reached straight over Wi-Fi on the local network — no Tailscale tunnel in between, for the lowest latency —
 * so the game screen holds the Wi-Fi network while it is open (the watch's default network is often the phone's
 * Bluetooth link).
 */
object GameNet {
    @Volatile var network: Network? = null
        private set
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var holders = 0
    private val waiting = ArrayList<(Network) -> Unit>()

    /**
     * Brings Wi-Fi up and holds it in low-latency mode, counted (the list screen and the stream each hold it once,
     * and each [release] once).
     */
    fun hold(ctx: Context) {
        synchronized(this) {
            if (holders++ > 0) return
            val app = ctx.applicationContext
            // Wi-Fi power saving adds tens of milliseconds per packet: off while a game screen is open.
            wifiLock = runCatching {
                app.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ocw:game")
                    .apply { setReferenceCounted(false); acquire() }
            }.getOrNull()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    val ready = synchronized(this@GameNet) { network = n; ArrayList(waiting).also { waiting.clear() } }
                    ready.forEach { it(n) }
                }
                override fun onLost(n: Network) { synchronized(this@GameNet) { if (network == n) network = null } }
            }
            callback = cb
            runCatching {
                app.getSystemService(ConnectivityManager::class.java)
                    .requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
            }.onFailure { callback = null }
        }
    }

    /** The held Wi-Fi network once it is up (null after 10 s without one, or when it was never held). */
    suspend fun await(): Network? = withTimeoutOrNull(10_000) {
        suspendCancellableCoroutine { cont ->
            val now = synchronized(this@GameNet) {
                network ?: run {
                    if (callback == null) return@run null
                    val w: (Network) -> Unit = { n -> if (cont.isActive) cont.resume(n) }
                    waiting += w
                    cont.invokeOnCancellation { synchronized(this@GameNet) { waiting.remove(w) } }
                    return@suspendCancellableCoroutine
                }
            }
            cont.resume(now)
        }
    }

    fun release(ctx: Context) {
        synchronized(this) {
            if (holders == 0 || --holders > 0) return
            callback?.let { runCatching { ctx.applicationContext.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
            callback = null
            network = null
            waiting.clear()
            runCatching { wifiLock?.release() }
            wifiLock = null
        }
    }
}

class GameClient(private val ctx: Context) {
    private val prefs = ctx.getSharedPreferences("ocw-game", Context.MODE_PRIVATE)
    // Made once (an RSA key and certificate, a second or two on the watch), then reused: Sunshine knows the watch by it.
    val crypto by lazy { AndroidCryptoProvider(ctx.applicationContext) }

    var host: String?
        get() = prefs.getString("host", null)
        set(v) { prefs.edit().putString("host", v).apply() }

    /** The PC's certificate, learned when pairing; every later connection must present exactly this one. */
    var serverCert: X509Certificate?
        get() = prefs.getString("cert", null)?.let { s ->
            runCatching { CertificateFactory.getInstance("X.509").generateCertificate(Base64.decode(s, Base64.DEFAULT).inputStream()) as X509Certificate }.getOrNull()
        }
        set(v) { prefs.edit().putString("cert", v?.let { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }).apply() }

    private fun useWifi() { NvHTTP.socketFactory = GameNet.network?.socketFactory }

    fun http(host: String, httpsPort: Int = 47984): NvHTTP {
        useWifi()
        return NvHTTP(ComputerDetails.AddressTuple(host, 47989), httpsPort, UNIQUE_ID, serverCert, crypto)
    }

    /** The first of the PC's addresses that answers over Wi-Fi (the last one that worked is tried first). */
    suspend fun findHost(candidates: List<String>): String? = withContext(Dispatchers.IO) {
        val order = (listOfNotNull(host) + candidates).distinct()
        coroutineScope {
            val tries = order.map { h -> async { if (runCatching { http(h).getServerInfo(false) }.isSuccess) h else null } }
            tries.firstNotNullOfOrNull { it.await() }
        }?.also { host = it }
    }

    suspend fun pairState(host: String): PairingManager.PairState = withContext(Dispatchers.IO) {
        if (serverCert == null) PairingManager.PairState.NOT_PAIRED
        else runCatching { http(host).pairState }.getOrDefault(PairingManager.PairState.NOT_PAIRED)
    }

    /**
     * Pairs with Sunshine: Moonlight's PIN exchange, with the PIN entered on the PC by the gateway ([enterPin], called
     * while the exchange waits for it), so nothing has to be typed anywhere. When the gateway cannot enter it (the
     * user's own Sunshine login), [manual] shows the PIN to type in Sunshine's web page; the wait is bounded (NvHTTP).
     */
    suspend fun pair(host: String, enterPin: suspend (String) -> Unit, manual: (String) -> Unit): PairingManager.PairState = pairing.withLock {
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

    suspend fun apps(host: String): List<NvApp> = withContext(Dispatchers.IO) { http(host).appList.toList() }

    suspend fun boxArt(host: String, app: NvApp): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            http(host).getBoxArt(app).use { input ->
                val o = BitmapFactory.Options().apply { inSampleSize = 2 }   // posters are 600x800: half is plenty here
                BitmapFactory.decodeStream(input, null, o)
            }
        }.getOrNull()
    }

    suspend fun quit(host: String) = withContext(Dispatchers.IO) { runCatching { http(host).quitApp() } }

    companion object {
        const val UNIQUE_ID = "0123456789ABCDEF"
        // One pairing at a time; a cancelled one holds the lock until its thread has finished (cancelled: promptly).
        private val pairing = kotlinx.coroutines.sync.Mutex()
    }
}
