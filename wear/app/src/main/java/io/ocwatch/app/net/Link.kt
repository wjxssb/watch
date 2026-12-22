package io.ocwatch.app.net

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.NetworkInterface
import java.security.MessageDigest
import java.security.SecureRandom

const val GATEWAY_PORT = 29380

/** How long joining the network may take before anyone is told: until then the watch is connecting, not offline. */
const val COMING_UP_MS = 20_000L

/** Settings that survive restarts. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("ocw", Context.MODE_PRIVATE)

    val deviceId: String
        get() = sp.getString("deviceId", null) ?: randomToken(9).also { sp.edit().putString("deviceId", it).apply() }
    val secret: String
        get() = sp.getString("secret", null) ?: randomToken(32).also { sp.edit().putString("secret", it).apply() }
    val secretHash: String
        get() = MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()).joinToString("") { "%02x".format(it) }

    /** "tailscale" (default) or "direct" (same network / emulator). */
    var mode: String
        get() = sp.getString("mode", "tailscale")!!
        set(v) = sp.edit().putString("mode", v).apply()
    var targetHost: String
        get() = sp.getString("targetHost", "")!!
        set(v) = sp.edit().putString("targetHost", v).apply()
    /** The PC that has let this watch in before: opened with it, the app is simply there (ui/Gate.kt). Set by hand from 1.6.17 on; before that, having a PC at all meant it. */
    var knownHost: String
        get() = sp.getString("knownHost", null) ?: targetHost
        set(v) = sp.edit().putString("knownHost", v).apply()
    /** The newest conversations as last read (a JSON list), so the first page has them before the PC answers. */
    var recent: String
        get() = sp.getString("recent", "")!!
        set(v) = sp.edit().putString("recent", v).apply()
    var targetName: String
        get() = sp.getString("targetName", "")!!
        set(v) = sp.edit().putString("targetName", v).apply()
    var targetPort: Int
        get() = sp.getInt("targetPort", GATEWAY_PORT)
        set(v) = sp.edit().putInt("targetPort", v).apply()

    var textScale: Float
        get() = sp.getFloat("textScale", 1f)
        set(v) = sp.edit().putFloat("textScale", v).apply()
    var haptics: Boolean
        get() = sp.getBoolean("haptics", true)
        set(v) = sp.edit().putBoolean("haptics", v).apply()
    var keepAwake: Boolean
        get() = sp.getBoolean("keepAwake", true)
        set(v) = sp.edit().putBoolean("keepAwake", v).apply()
    var showThinking: Boolean
        get() = sp.getBoolean("showThinking", false)
        set(v) = sp.edit().putBoolean("showThinking", v).apply()
    var accent: Int
        get() = sp.getInt("accent", 0)
        set(v) = sp.edit().putInt("accent", v).apply()
    /** When the app ended itself and left its service to be brought back by Android; 0 once that came. */
    var awaited: Long
        get() = sp.getLong("awaited", 0)
        @android.annotation.SuppressLint("ApplySharedPref")      // the process ends right after
        set(v) { sp.edit().putLong("awaited", v).commit() }
    /** How many times in a row it did not come back, in this version of the app. */
    var notBack: Int
        get() = sp.getInt("notBack${io.ocwatch.app.BuildConfig.VERSION_CODE}", 0)
        set(v) { if (v != notBack) sp.edit().putInt("notBack${io.ocwatch.app.BuildConfig.VERSION_CODE}", v).apply() }
    var directory: String
        get() = sp.getString("directory", "")!!
        set(v) = sp.edit().putString("directory", v).apply()
    var termCols: Int
        get() = sp.getInt("termCols", 0)
        set(v) = sp.edit().putInt("termCols", v).apply()

    /** Live windows: whether dragging is locked to the program (the watch view itself does not move). */
    /** A live window's sound plays on the watch (the PC's agent screen is silent itself). */
    var cardSound: Boolean
        get() = sp.getBoolean("cardSound", true)
        set(v) = sp.edit().putBoolean("cardSound", v).apply()

    var cardLock: Boolean
        get() = sp.getBoolean("cardLock", true) // locked by default: the window fills the dial, tools behind the lock
        set(v) = sp.edit().putBoolean("cardLock", v).apply()

    /** Windows the wearer removed from the watch while leaving the program running on the PC. */
    var hiddenCards: Set<String>
        get() = sp.getStringSet("hiddenCards", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("hiddenCards", v.toList().takeLast(40).toSet()).apply()

    fun forgetTarget() {
        sp.edit().remove("targetHost").remove("targetName").remove("recent").putString("knownHost", "").apply()
    }

    private fun randomToken(bytes: Int): String {
        val b = ByteArray(bytes)
        SecureRandom().nextBytes(b)
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}

data class Peer(val name: String, val dnsName: String, val ip: String, val os: String, val online: Boolean)

data class NodeState(
    val phase: String = "stopped",
    val authUrl: String = "",
    val error: String = "",
    val name: String = "",
    val ip: String = "",
    val tailnet: String = "",
    val user: String = "",
    val relay: String = "",
    val peers: List<Peer> = emptyList(),
)

/**
 * The path from the watch to the PC.
 *
 * Tailscale mode: an embedded userspace Tailscale node (no VPN permission, which
 * Wear OS does not offer) plus a loopback proxy that forwards to the PC gateway.
 * Direct mode: plain HTTP to a gateway on the same network; used by the emulator.
 */
class Link(private val context: Context, val prefs: Prefs) : tsnode.Host {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val json = Json { ignoreUnknownKeys = true }

    private val _node = MutableStateFlow(NodeState())
    val node: StateFlow<NodeState> = _node

    @Volatile private var defaultNetwork: Network? = null
    @Volatile private var wifiNetwork: Network? = null
    @Volatile private var defaultIsDirect = true
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private var started = false

    /** Base URL for API calls, or null when the link is not ready. */
    fun baseUrl(): String? {
        if (prefs.targetHost.isEmpty()) return null
        if (paused) return null
        if (prefs.mode == "direct") return "http://${prefs.targetHost}:${prefs.targetPort}"
        // Asked in this order: the first word to the library loads it, twenty megabytes of it, and not on this thread.
        if (_node.value.phase != "running") return null
        val port = tsnode.Tsnode.proxyPort()
        if (port <= 0L) return null
        return "http://127.0.0.1:$port"
    }

    /**
     * The way to the PC, waited for while it is being made: right after the app opens the node is still joining, and
     * what the wearer does meanwhile happens a moment later instead of failing. Null when it does not come up in time,
     * or is not being made at all.
     */
    suspend fun baseUrlSoon(): String? {
        var until = android.os.SystemClock.elapsedRealtime() + COMING_UP_MS
        while (true) {
            val seen = _node.value
            // Let go while nobody is looking ([pause]): what is asked for then waits for the link to be back.
            if (paused) { kotlinx.coroutines.delay(250); until = android.os.SystemClock.elapsedRealtime() + COMING_UP_MS; continue }
            baseUrl()?.let { return it }
            if (prefs.targetHost.isEmpty() || seen.phase == "needs_login" || android.os.SystemClock.elapsedRealtime() > until) return null
            // Until the node says something new; and looked at anyway now and then, for what it does not say.
            kotlinx.coroutines.withTimeoutOrNull(100) { _node.first { it !== seen } }
        }
    }

    fun applyTarget() {
        if (prefs.mode == "tailscale" && prefs.targetHost.isNotEmpty()) {
            tsnode.Tsnode.setTarget("${prefs.targetHost}:${prefs.targetPort}")
        }
    }

    @Volatile private var paused = false

    /** Node start and stop run one after another in the order asked, so a quick away-and-back cannot leave it stopped. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val nodeQueue = kotlinx.coroutines.Dispatchers.IO.limitedParallelism(1)

    /**
     * The app is away and idle: stop the Tailscale node (its login stays on disk) and give back the Wi-Fi it
     * asked for, so nothing keeps the radio awake. [resume] brings both back.
     */
    fun pause(): kotlinx.coroutines.Job? {
        if (paused) return stopping
        paused = true
        releaseWifi()
        // Whatever the mode now, a node still running from before stops too.
        stopping = if (loaded) scope.launch(nodeQueue) { runCatching { tsnode.Tsnode.stop() } } else null
        return stopping
    }
    private var stopping: kotlinx.coroutines.Job? = null

    /** Let go of, because nothing went on ([pause]); and not asked for again since. */
    val resting: Boolean get() = paused

    fun resume() {
        if (loaded) scope.launch { runCatching { tsnode.Tsnode.wake() } }
        if (!paused) return
        paused = false
        if (!defaultIsDirect) requestWifi()
        if (started) startNode()
    }

    /** Not looked at for a while: the parts of the library and the system that were only read in are given back. Not on the main thread. */
    fun rest() {
        if (loaded) runCatching { tsnode.Tsnode.rest() }
    }

    /** The Tailscale library is in memory: only from the first start of the node on, never for a PC reached directly. */
    @Volatile private var loaded = false

    /** The wearer asked to try again: a node that did not start is started again, one that is up looks at the network anew. */
    fun retry() {
        if (prefs.mode != "tailscale" || paused) return
        when (_node.value.phase) {
            "error", "stopped" -> startNode()
            "running" -> Unit
            else -> scope.launch(nodeQueue) { runCatching { tsnode.Tsnode.networkChanged(defaultNetwork?.let { cm.getLinkProperties(it)?.interfaceName } ?: "") } }
        }
    }

    private fun releaseWifi() {
        val cb = wifiCallback ?: return
        wifiCallback = null
        wifiNetwork = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    fun start() {
        if (started) return
        started = true
        watchNetworks()
        startNode()
    }

    /**
     * A crash inside the Tailscale library (Go) ends the app with nothing but "Fatal signal 6" in the system log: what
     * went wrong was written to a stderr Android throws away. From now on it is written to crash.txt in the app's
     * external files (readable with adb even on a release build), and the report the last run left is put in the log
     * here, under the tag ocw-crash, so the next look at the watch finds it.
     */
    private fun captureCrashes() {
        runCatching {
            val dir = context.getExternalFilesDir("crash") ?: File(context.filesDir, "crash")
            val last = tsnode.Tsnode.captureCrashes(dir.absolutePath)
            if (last.isNotBlank()) {
                Log.e("ocw-crash", "the last run of the Tailscale library left a report (${dir.absolutePath}/crash-previous.txt):")
                // One log line holds about 4 KB: the report goes in pieces, in order.
                last.chunked(3000).forEach { Log.e("ocw-crash", it) }
            }
        }.onFailure { Log.w("ocw", "crash capture not set up", it) }
    }

    private fun startNode() {
        if (prefs.mode != "tailscale") return
        scope.launch(nodeQueue) {
            try {
                if (!loaded) { loaded = true; captureCrashes() }
                val dir = File(context.filesDir, "tailscale").absolutePath
                val host = "watch-" + Build.MODEL.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                tsnode.Tsnode.start(dir, host, Build.MODEL, Build.VERSION.RELEASE, this@Link)
                applyTarget()
            } catch (e: Throwable) {
                Log.e("ocw", "tailscale start failed", e)
                _node.value = NodeState(phase = "error", error = e.message ?: e.toString())
            }
        }
    }

    fun switchMode(mode: String) {
        if (prefs.mode == mode) return
        // Leaving Tailscale: the node must not keep running unseen.
        if (prefs.mode == "tailscale") scope.launch(nodeQueue) { runCatching { tsnode.Tsnode.stop() } }
        prefs.mode = mode
        prefs.forgetTarget()
        if (mode == "tailscale") {
            started = false
            start()
        }
    }

    fun login() = scope.launch { tsnode.Tsnode.login() }

    fun logout() = scope.launch {
        tsnode.Tsnode.logout()
        prefs.forgetTarget()
    }

    /** Asks every online peer whether it runs the watch gateway. */
    suspend fun probe(ip: String): Boolean = withContext(Dispatchers.IO) {
        tsnode.Tsnode.probe("$ip:${prefs.targetPort}", 6000).contains("opencode-watch-gateway")
    }

    // ---------------------------------------------------------------- tsnode.Host

    override fun interfaces(): String {
        val sb = StringBuilder()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces()) {
                try {
                    sb.append(ni.name).append(' ').append(ni.index).append(' ').append(ni.mtu).append(' ')
                        .append(ni.isUp).append(' ').append(ni.supportsMulticast()).append(' ')
                        .append(ni.isLoopback).append(' ').append(ni.isPointToPoint).append(' ')
                        .append(ni.supportsMulticast()).append('|')
                    for (ia in ni.interfaceAddresses) {
                        val host = ia.address.hostAddress?.substringBefore('%') ?: continue
                        sb.append(host).append('/').append(ia.networkPrefixLength).append(' ')
                    }
                    sb.append('\n')
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        return sb.toString()
    }

    override fun bindSocket(fd: Int): Boolean {
        // Only steer sockets when the system default is the phone's Bluetooth
        // proxy; otherwise the default network is already the right one.
        if (defaultIsDirect) return true
        val net = wifiNetwork ?: return false
        return try {
            ParcelFileDescriptor.fromFd(fd).use { net.bindSocket(it.fileDescriptor) }
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun onState(stateJSON: String) {
        try {
            val o = json.parseToJsonElement(stateJSON).jsonObject
            fun s(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
            val peers = (o["peers"]?.jsonArray ?: emptyList()).map {
                val p = it.jsonObject
                fun ps(k: String) = (p[k] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
                Peer(ps("name"), ps("dnsName"), ps("ip"), ps("os"), ps("online") == "true")
            }
            _node.value = NodeState(s("phase"), s("authUrl"), s("error"), s("name"), s("ip"), s("tailnet"), s("user"), s("relay"), peers)
        } catch (e: Exception) {
            Log.w("ocw", "bad node state", e)
        }
    }

    override fun log(line: String) {
        Log.i("ocw-ts", line)
    }

    // ------------------------------------------------------------------ networks

    private fun isDirect(caps: NetworkCapabilities?): Boolean =
        caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))

    private fun watchNetworks() {
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    defaultNetwork = network
                    update(network, cm.getNetworkCapabilities(network), cm.getLinkProperties(network))
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    update(network, caps, cm.getLinkProperties(network))
                }

                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                    update(network, cm.getNetworkCapabilities(network), lp)
                }

                override fun onLost(network: Network) {
                    if (defaultNetwork == network) {
                        defaultNetwork = null
                        notifyNode("")
                    }
                }
            })
        } catch (e: Exception) {
            Log.w("ocw", "default network callback failed", e)
        }
    }

    private fun update(network: Network, caps: NetworkCapabilities?, lp: LinkProperties?) {
        defaultIsDirect = isDirect(caps)
        if (paused) return
        if (!defaultIsDirect) requestWifi() else if (wifiNetwork == null) notifyNode(lp?.interfaceName ?: "")
    }

    /**
     * When the watch is tethered to the phone its default network is a Bluetooth
     * proxy. Tailscale wants a real IP path, so ask for Wi-Fi while the app runs.
     */
    private fun requestWifi() {
        if (wifiCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                wifiNetwork = network
                notifyNode(cm.getLinkProperties(network)?.interfaceName ?: "")
            }

            override fun onLost(network: Network) {
                if (wifiNetwork == network) wifiNetwork = null
            }
        }
        wifiCallback = cb
        try {
            cm.requestNetwork(
                NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                cb,
            )
        } catch (e: Exception) {
            wifiCallback = null
            Log.w("ocw", "wifi request failed", e)
        }
    }

    private fun notifyNode(ifName: String) {
        if (prefs.mode != "tailscale" || !loaded) return
        scope.launch {
            try {
                tsnode.Tsnode.networkChanged(ifName)
            } catch (_: Throwable) {
            }
        }
    }
}

fun JsonObject.str(key: String): String = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: ""
