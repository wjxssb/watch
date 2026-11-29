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

    /** The Wi-Fi network, brought up and held (counted: the list screen and the stream each hold it). */
    suspend fun acquire(ctx: Context): Network? {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        synchronized(this) {
            holders++
            if (wifiLock == null) {
                // Wi-Fi power saving adds tens of milliseconds per packet: off while a game screen is open.
                val wm = ctx.applicationContext.getSystemService(WifiManager::class.java)
                wifiLock = runCatching {
                    wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ocw:game").apply { setReferenceCounted(false); acquire() }
                }.getOrNull()
            }
        }
        network?.let { return it }
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { cont ->
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(n: Network) {
                        network = n
                        if (cont.isActive) cont.resume(n)
                    }
                    override fun onLost(n: Network) { if (network == n) network = null }
                }
                synchronized(this@GameNet) {
                    callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
                    callback = cb
                }
                runCatching {
                    cm.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    fun release(ctx: Context) {
        synchronized(this) {
            if (--holders > 0) return
            holders = 0
            callback?.let { runCatching { ctx.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
            callback = null
            network = null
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
     * while the exchange waits for it), so nothing has to be typed anywhere.
     */
    suspend fun pair(host: String, enterPin: suspend (String) -> Unit): PairingManager.PairState = coroutineScope {
        val pin = PairingManager.generatePinString()
        val entering = async { runCatching { enterPin(pin) } }
        val state = withContext(Dispatchers.IO) {
            val http = http(host)
            val pm = PairingManager(http, crypto)
            val s = pm.pair(http.getServerInfo(true), pin)
            if (s == PairingManager.PairState.PAIRED) serverCert = pm.pairedCert
            s
        }
        entering.cancel()
        state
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
    }
}
