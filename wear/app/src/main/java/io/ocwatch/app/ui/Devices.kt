package io.ocwatch.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.Text

/** What a Bluetooth input device is for: a controller plays games, a keyboard or a mouse works the desktop and the apps. */
enum class InputKind(val label: String, val use: String) {
    Pad("Controller", "Games only"),
    Keyboard("Keyboard", "The desktop and every app"),
    Mouse("Mouse", "The desktop and every app"),
    KeyboardMouse("Keyboard and mouse", "The desktop and every app"),
}

private fun InputKind.icon(): ImageVector = when (this) {
    InputKind.Pad -> Ic.Gamepad
    InputKind.Keyboard, InputKind.KeyboardMouse -> Ic.Keyboard
    InputKind.Mouse -> Ic.Mouse
}

/**
 * What a device is, from its Bluetooth class (peripheral: keyboard, pointing, gamepad/joystick) or, for devices that
 * do not say (many Bluetooth LE ones), from its name; null when it is not an input device.
 */
@SuppressLint("MissingPermission")
internal fun inputKind(d: BluetoothDevice): InputKind? {
    val cls = runCatching { d.bluetoothClass }.getOrNull()
    if (cls != null && cls.majorDeviceClass == BluetoothClass.Device.Major.PERIPHERAL) {
        val c = cls.deviceClass
        val keyboard = c and 0x40 != 0
        val pointing = c and 0x80 != 0
        val sub = c and 0x3C
        return when {
            sub == 0x04 || sub == 0x08 -> InputKind.Pad            // joystick, gamepad
            keyboard && pointing -> InputKind.KeyboardMouse
            keyboard -> InputKind.Keyboard
            pointing -> InputKind.Mouse
            else -> InputKind.Pad                                    // remote controls and the like: as a controller
        }
    }
    val name = runCatching { d.name }.getOrNull().orEmpty().lowercase()
    return when {
        Regex("controller|gamepad|xbox|dualsense|dualshock|wireless controller|pro controller|8bitdo|joy-?con|手柄").containsMatchIn(name) -> InputKind.Pad
        Regex("keyboard|keys|键盘|k\\d{3}|mx keys|mx mechanical|mechanical|keychron|hhkb").containsMatchIn(name) -> InputKind.Keyboard
        Regex("mouse|鼠标|mx anywhere|mx master|trackpad").containsMatchIn(name) -> InputKind.Mouse
        else -> null
    }
}

/** What finding and pairing need: Android 12 on, the two Bluetooth permissions; before that, location (for discovery). */
private val BT_PERMISSIONS: Array<String> =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private fun btAllowed(ctx: Context) = BT_PERMISSIONS.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

/** The names of the external input devices connected right now (the system's own list; it does not give addresses). */
private fun connectedNames(ctx: Context): Set<String> {
    val im = ctx.getSystemService(InputManager::class.java) ?: return emptySet()
    return im.inputDeviceIds.toList().mapNotNull { id -> android.view.InputDevice.getDevice(id) }
        .filter { !it.isVirtual && it.isExternal }.map { it.name.trim().lowercase() }.toSet()
}

/** Connected as an input device: one of the system's input devices bears its name (or starts with it: "… Keyboard"). */
@SuppressLint("MissingPermission")
private fun isLive(d: BluetoothDevice, names: Set<String>): Boolean {
    val n = runCatching { d.name }.getOrNull()?.trim()?.lowercase().orEmpty()
    return n.isNotEmpty() && names.any { it == n || it.startsWith("$n ") }
}

/**
 * Pairs one device, start to end, one attempt at a time, as the watch's own settings do: discovery stopped, a moment
 * for the radio to settle (an LE device asked while it still scanned timed out at once: reason 105), then the bond
 * alone; the system shows the passkey and finishes it. Every way it can fail (refused, no answer within 20 s, the
 * bond refused) comes to one place: up to four attempts, then the end. On the watch the chip's encryption start after a
 * granted pairing fails now and then (link timeout, SMP_CONN_TOUT); the Xbox controller paired on an immediate second
 * attempt (2026-11-29 21:45). Work and callbacks of an attempt
 * that is over (superseded, or the screen left) do nothing but close what they opened.
 */
@SuppressLint("MissingPermission")
internal class Pairing(private val ctx: Context, private val adapter: BluetoothAdapter, val device: BluetoothDevice, private val onEnd: (Boolean?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var gen = 0
    private var attempt = 0
    private var ended = false
    private var bondingIn = -1                // the attempt the running bond belongs to (its news counts, no other's)
    private var deadline: Runnable? = null

    fun start() { attempt++; run() }

    private companion object { const val MAX_ATTEMPTS = 4 }

    private fun askBond(my: Int): Boolean {
        val ok = runCatching { device.createBond() }.getOrDefault(false) == true
        if (ok) bondingIn = my
        return ok
    }

    private fun run() {
        val my = ++gen
        main.removeCallbacksAndMessages(null)
        runCatching { adapter.cancelDiscovery() }
        val le = device.type == BluetoothDevice.DEVICE_TYPE_LE || device.type == BluetoothDevice.DEVICE_TYPE_DUAL
        // A bond the system is still working on (its dialog open, an earlier attempt's): waited for, never doubled.
        if (device.bondState == BluetoothDevice.BOND_BONDING) { bondingIn = my; return }
        // Getting to a bond: no answer within 20 s is a failure like any other (the system's own dialog, once the bond
        // runs, has its own time and decides).
        deadline = Runnable {
            if (my != gen || ended) return@Runnable
            if (device.bondState == BluetoothDevice.BOND_BONDING) { bondingIn = my; return@Runnable }     // started meanwhile
            if (bondingIn == my) {
                // Asked for and accepted, yet not running: given 20 s more, then not known (it may still take effect).
                main.postDelayed({
                    if (my != gen || ended) return@postDelayed
                    when (device.bondState) {
                        BluetoothDevice.BOND_BONDED -> finish(true)          // its news was missed: it paired
                        BluetoothDevice.BOND_NONE -> finish(null)            // not known (it may still take effect)
                        else -> Unit                                         // it runs now: the system decides
                    }
                }, 20_000)
                return@Runnable
            }
            fail(my)
        }
        main.postDelayed(deadline!!, 20_000)
        // Asked as the watch's own settings ask: the bond alone, once discovery has stopped (an LE connection made while
        // the radio still scans fails at once: reason 105). Never a GATT link of ours first: on the watch it raced the
        // bond's own connection ("Ignore connection from"), and after the passkey was typed the encryption never
        // started (SMP_STATE_ENCRYPTION_PENDING until the keyboard gave up, 2026-11-29). An LE device waits 3 s, each attempt:
        // a name lookup the search began cannot be cancelled ("Unable to cancel RNR") and was still running when the
        // controller's encryption failed.
        main.postDelayed({
            if (my != gen || ended) return@postDelayed
            if (device.bondState == BluetoothDevice.BOND_BONDING) { bondingIn = my; return@postDelayed }   // started meanwhile: waited for
            if (!askBond(my)) fail(my)
        }, if (le) 3_000 else 500)
    }

    /** The bond's news for this device (from the screen's receiver). */
    fun bond(state: Int) {
        if (ended) return
        when (state) {
            BluetoothDevice.BOND_BONDING -> {
                bondingIn = gen; main.removeCallbacksAndMessages(null)        // it runs: the system's dialog decides now
                if (aborting) {
                    stopBond()                          // asked to stop before it ran: asked again now that it runs
                    main.postDelayed({ if (!ended) finish(if (device.bondState == BluetoothDevice.BOND_BONDED) true else null) }, 40_000)
                }
            }
            BluetoothDevice.BOND_BONDED -> finish(true)
            BluetoothDevice.BOND_NONE -> if (bondingIn == gen || aborting) fail(gen)      // the bond ended without pairing
        }
    }

    private fun fail(my: Int) {
        if (my != gen || ended) return
        if (attempt < MAX_ATTEMPTS && !aborting) start() else finish(false)
    }

    private fun finish(ok: Boolean?) {
        if (ended) return
        ended = true
        main.removeCallbacksAndMessages(null)
        onEnd(ok)
    }

    /** The screen is left: nothing more happens, and what is open is closed. */
    fun cancel() {
        ended = true
        main.removeCallbacksAndMessages(null)
    }

    /** Asked to stop by the wearer; it ends when the system says how its bond ended (or at once when none was asked). */
    var aborting = false
        private set

    /**
     * 取消: no more attempts; a bond that was asked for (or runs) is asked to stop, and the end waits for its result
     * (it may still pair: then that is what is said). False when the system would not stop it.
     */
    fun abort(): Boolean {
        if (ended) return true
        aborting = true
        main.removeCallbacksAndMessages(null)
        if (bondingIn != gen && device.bondState != BluetoothDevice.BOND_BONDING) { finish(false); return true }
        val ok = stopBond()
        // Never waits forever; with no answer the outcome is not known (said so), not "cancelled".
        main.postDelayed({ if (!ended) finish(if (device.bondState == BluetoothDevice.BOND_BONDED) true else null) }, 40_000)
        return ok
    }

    private fun stopBond(): Boolean =
        runCatching { device.javaClass.getMethod("cancelBondProcess").invoke(device) as? Boolean ?: false }.getOrDefault(false)

}

/** Unpairs (the watch's own settings do the same); false when the system does not let an app do it. */
@SuppressLint("MissingPermission")
internal fun forgetDevice(d: BluetoothDevice): Boolean =
    runCatching { d.javaClass.getMethod("removeBond").invoke(d) as? Boolean ?: false }.getOrDefault(false)

/** BluetoothHidHost.ACTION_CONNECTION_STATE_CHANGED (the class is hidden; the broadcast reaches apps with BLUETOOTH_CONNECT). */
private const val ACTION_HID_STATE = "android.bluetooth.input.profile.action.CONNECTION_STATE_CHANGED"

/**
 * The system's HID host, held while a screen shows (null until it answers, or where the system gives none): which
 * paired device is connected is asked of it by address. Closed when the screen goes, also one that answers after.
 */
@Composable
private fun rememberHidHost(adapter: BluetoothAdapter?): android.bluetooth.BluetoothProfile? {
    val ctx = LocalContext.current
    var proxy by remember { mutableStateOf<android.bluetooth.BluetoothProfile?>(null) }
    DisposableEffect(adapter) {
        var gone = false
        var held: android.bluetooth.BluetoothProfile? = null
        runCatching {
            adapter?.getProfileProxy(ctx.applicationContext, object : android.bluetooth.BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, p: android.bluetooth.BluetoothProfile) {
                    if (gone) { runCatching { adapter.closeProfileProxy(4, p) }; return }
                    held = p; proxy = p
                }
                // The service went away (it may come back to the same proxy): not asked meanwhile, still closed at the end.
                override fun onServiceDisconnected(profile: Int) { proxy = null }
            }, 4)
        }
        onDispose { gone = true; held?.let { p -> runCatching { adapter?.closeProfileProxy(4, p) } }; held = null; proxy = null }
    }
    return proxy
}

/**
 * Connected as an input device: the HID host's state for this address when it can be asked. Else the system's input
 * devices by name, and only a name that can be this device's alone: an input device counts for it when no other paired
 * device's name would match that input as well (two controllers of one model share a name; "Xbox" would also match
 * "Xbox Wireless Controller"). When a name cannot tell, it is not shown as connected, so 连接 stays offered.
 */
@SuppressLint("MissingPermission")
private fun connectedNow(d: BluetoothDevice, hid: android.bluetooth.BluetoothProfile?, names: Set<String>, adapter: BluetoothAdapter?): Boolean {
    val state = hid?.let { runCatching { it.getConnectionState(d) }.getOrNull() }
    if (state != null) return state == android.bluetooth.BluetoothProfile.STATE_CONNECTED
    val mine = runCatching { d.name }.getOrNull()?.trim()?.lowercase().orEmpty()
    if (mine.isEmpty()) return false
    val others = runCatching { adapter?.bondedDevices }.getOrNull().orEmpty().filter { it.address != d.address }
        .mapNotNull { runCatching { it.name }.getOrNull()?.trim()?.lowercase()?.takeIf { n -> n.isNotEmpty() } }
    fun matches(input: String, n: String) = input == n || input.startsWith("$n ")
    return names.any { input -> matches(input, mine) && others.none { matches(input, it) } }
}

/** How an in-app 连接 ended. */
internal enum class Joined {
    /** The system's HID host has this very device connected (its address, not a name). */
    Connected,
    /** No link came within the time: the device is off, asleep, or connected to another host. */
    NotOn,
    /** A link came but the HID host did not take it, or it ended: the bond may well be fine (out of range, a radio hiccup, or the system not letting it be an input device). */
    Dropped,
    /** The device no longer takes this watch's bond: its keys reported missing, authentication failed, or the bond is gone. */
    Refused,
    /** A Bluetooth Classic device the system would not let the app ask (it connects itself at a key press). */
    NoWay,
}

/**
 * 连接 for a device paired before, all inside the app: the bond it has is used as it is, never paired again.
 *
 * Android lets only system apps ask the HID host to connect (BluetoothHidHost.connect is privileged): that call always
 * said no here, the watch's Bluetooth settings opened instead, and the connection failed there too (2026-11-30, the
 * Xbox controller's second connection). What an app may do is open the device's Bluetooth LE link itself. The system's
 * HID host is waiting for that device (it went on the stack's accept list when it was paired), takes the link over,
 * encrypts it with the existing bond, and the controller becomes an input device.
 *
 * In order: any discovery is stopped first and the radio given a moment (the device list starts one each time it
 * opens, and an LE connection asked while the radio scans fails at once: reason 105, seen while pairing 2026-11-29);
 * then the link. Connected is the HID host's own state for this address (its broadcast, and its proxy asked), never an
 * input device's name (another controller of the same model would count). Only firm evidence makes [Joined.Refused]
 * (keys missing, an authentication failure, the bond gone); a link that ends or is not taken over is [Joined.Dropped]
 * and the bond is kept. Only our own client is closed at the end: a link the HID host took over stays up.
 */
@SuppressLint("MissingPermission")
internal class Reconnect(ctx: Context, private val adapter: BluetoothAdapter, val device: BluetoothDevice, private val onEnd: (Joined) -> Unit) {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var gatt: android.bluetooth.BluetoothGatt? = null
    private var hid: android.bluetooth.BluetoothProfile? = null        // the HID host, while its service is there
    private var owned: android.bluetooth.BluetoothProfile? = null      // the proxy we hold, closed at the end whatever happened
    private var ended = false
    private var registered = false
    private var linked = false

    private val news = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val d = androidx.core.content.IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            if (d?.address != device.address) return
            when (i.action) {
                ACTION_HID_STATE -> if (i.getIntExtra(android.bluetooth.BluetoothProfile.EXTRA_STATE, -1) == android.bluetooth.BluetoothProfile.STATE_CONNECTED) finish(Joined.Connected)
                ACTION_KEY_MISSING -> finish(Joined.Refused)
                BluetoothDevice.ACTION_BOND_STATE_CHANGED ->
                    if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED) == BluetoothDevice.BOND_NONE) finish(Joined.Refused)
            }
        }
    }

    private val callback = object : android.bluetooth.BluetoothGattCallback() {
        override fun onConnectionStateChange(g: android.bluetooth.BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (ended) return@post
                if (newState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                    // The HID host takes the link from here (encryption, its services, the input device): within seconds.
                    linked = true
                    check()
                    main.postDelayed({ if (!ended) finish(if (hidConnected()) Joined.Connected else Joined.Dropped) }, 20_000)
                } else if (newState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                    finish(when {
                        hidConnected() -> Joined.Connected
                        status in AUTH_FAILURES || device.bondState != BluetoothDevice.BOND_BONDED -> Joined.Refused
                        linked -> Joined.Dropped
                        else -> Joined.NotOn
                    })
                }
            }
        }
    }

    fun start() {
        ContextCompat.registerReceiver(app, news, IntentFilter().apply {
            addAction(ACTION_HID_STATE); addAction(ACTION_KEY_MISSING); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        }, ContextCompat.RECEIVER_EXPORTED)
        registered = true
        // The HID host's proxy: asked for this address's state (already connected, and after the link came).
        runCatching {
            adapter.getProfileProxy(app, object : android.bluetooth.BluetoothProfile.ServiceListener {
                // Called on the main thread: the proxy is kept or closed right here, never left in a queue that end() clears.
                override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                    if (ended) { runCatching { adapter.closeProfileProxy(HID_HOST, proxy) }; return }
                    owned = proxy; hid = proxy
                    check()
                }
                override fun onServiceDisconnected(profile: Int) { hid = null }
            }, HID_HOST)
        }
        runCatching { adapter.cancelDiscovery() }
        if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) {
            // No LE link to open: the HID host is asked where the system allows it; else the device connects itself.
            askHidHost(app, adapter, device) { ok -> main.post { if (!ok && !ended) finish(Joined.NoWay) } }
            main.postDelayed({ if (!ended) finish(if (hidConnected()) Joined.Connected else Joined.NoWay) }, 15_000)
            return
        }
        main.postDelayed({
            if (ended) return@postDelayed
            gatt = runCatching { device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
            if (gatt == null) finish(Joined.NotOn)
        }, 600)
        main.postDelayed({ if (!ended && !linked) finish(Joined.NotOn) }, 35_000)
    }

    /** The screen is left: nothing more is said; a link the HID host took stays, ours is closed. */
    fun cancel() { if (!ended) end(dropLink = !hidConnected()) }

    private fun hidConnected(): Boolean =
        runCatching { hid?.getConnectionState(device) == android.bluetooth.BluetoothProfile.STATE_CONNECTED }.getOrDefault(false)

    private fun check() { if (!ended && hidConnected()) finish(Joined.Connected) }

    private fun finish(how: Joined) {
        if (ended) return
        end(dropLink = how != Joined.Connected)
        onEnd(how)
    }

    private fun end(dropLink: Boolean) {
        ended = true
        main.removeCallbacksAndMessages(null)
        if (registered) { registered = false; runCatching { app.unregisterReceiver(news) } }
        gatt?.let { g -> if (dropLink) runCatching { g.disconnect() }; runCatching { g.close() } }
        gatt = null
        owned?.let { p -> runCatching { adapter.closeProfileProxy(HID_HOST, p) } }
        owned = null; hid = null
    }

    private companion object {
        const val HID_HOST = 4                  // BluetoothProfile.HID_HOST
        /** Android 15's broadcast when the device no longer has this watch's keys (hidden constant). */
        const val ACTION_KEY_MISSING = "android.bluetooth.device.action.KEY_MISSING"
        /** Link ends that mean the keys did not match: HCI authentication failure, PIN or key missing, MIC failure; GATT auth failure. */
        val AUTH_FAILURES = setOf(0x05, 0x06, 0x3D, 0x89)
    }
}

/** Asks the HID host to connect, which only system apps may; [done] false when the system says no. */
@SuppressLint("MissingPermission")
private fun askHidHost(ctx: Context, adapter: BluetoothAdapter, d: BluetoothDevice, done: (Boolean) -> Unit) {
    val hidHost = 4         // BluetoothProfile.HID_HOST
    val asked = runCatching {
        adapter.getProfileProxy(ctx, object : android.bluetooth.BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                val ok = runCatching { proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, d) as? Boolean ?: false }.getOrDefault(false)
                runCatching { adapter.closeProfileProxy(hidHost, proxy) }
                done(ok)
            }
            override fun onServiceDisconnected(profile: Int) {}
        }, hidHost)
    }.getOrDefault(false)
    if (!asked) done(false)
}

/** Disconnects an input device (it stays paired); [done] false when the system keeps that to itself. */
@SuppressLint("MissingPermission")
internal fun disconnectDevice(ctx: Context, adapter: BluetoothAdapter, d: BluetoothDevice, done: (Boolean) -> Unit) {
    val hidHost = 4         // BluetoothProfile.HID_HOST
    val asked = runCatching {
        adapter.getProfileProxy(ctx, object : android.bluetooth.BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                val ok = runCatching { proxy.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(proxy, d) as? Boolean ?: false }.getOrDefault(false)
                runCatching { adapter.closeProfileProxy(hidHost, proxy) }
                done(ok)
            }
            override fun onServiceDisconnected(profile: Int) {}
        }, hidHost)
    }.getOrDefault(false)
    if (!asked) done(false)
}

/**
 * 手柄 · 键盘 · 鼠标: pairs Bluetooth input devices with the watch itself (the watch's own Bluetooth settings list
 * mostly earphones). Paired ones show whether they are connected; nearby ones in pairing mode are found while this
 * screen is open, and one tap pairs. A controller is only for games; a keyboard and a mouse work the desktop and every
 * app (the PC's programs in their windows, and the watch's own screens).
 */
@SuppressLint("MissingPermission")
@Composable
fun DevicesScreen() {
    val ctx = LocalContext.current
    val store = LocalApp.current.store
    val adapter = remember { ctx.getSystemService(BluetoothManager::class.java)?.adapter }
    var allowed by remember { mutableStateOf(btAllowed(ctx)) }
    var tick by remember { mutableIntStateOf(0) }           // anything changed: read the lists again
    var scanning by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf<Pairing?>(null) }
    // A keyboard pairs by a number shown here and typed on it (then Enter); some devices only want it confirmed.
    var passkey by remember { mutableStateOf<Pair<String, Boolean>?>(null) }     // (number, typed on the device)
    val nav = LocalNav.current
    val found = remember { mutableStateMapOf<String, BluetoothDevice>() }
    val hid = rememberHidHost(adapter)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = btAllowed(ctx) }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }
    // Bluetooth turned on or off anywhere (Quick Settings too), also while this screen shows it off: followed.
    DisposableEffect(Unit) {
        val power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { tick++ } }
        ContextCompat.registerReceiver(ctx, power, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        onDispose { runCatching { ctx.unregisterReceiver(power) } }
    }
    val on = tick >= 0 && allowed && adapter?.isEnabled == true

    // Bluetooth's own news (found, paired, connected) and the system's input devices coming and going.
    DisposableEffect(on) {
        if (!on || adapter == null) return@DisposableEffect onDispose { }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        val d = androidx.core.content.IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                        if (runCatching { d.name }.getOrNull().isNullOrBlank()) return
                        found[d.address] = d
                    }
                    BluetoothDevice.ACTION_PAIRING_REQUEST -> {
                        val who = androidx.core.content.IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        if (who == null || who.address != pairing?.device?.address) return      // another device's: not shown here
                        val variant = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1)
                        val key = i.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, -1)
                        if (key >= 0) passkey = "%06d".format(key).let { it.substring(0, 3) + " " + it.substring(3) } to (variant == 4 || variant == 5)
                    }
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val st = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF)
                        if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) {
                            pairing?.cancel(); pairing = null; passkey = null; scanning = false
                        }
                        tick++
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_STARTED -> scanning = true
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> scanning = false
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val d = androidx.core.content.IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        val state = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                        val p = pairing
                        if (d != null && p != null && d.address == p.device.address) {
                            if (state != BluetoothDevice.BOND_BONDING) passkey = null
                            p.bond(state)                      // BONDING too: a bond that runs is the attempt's
                        }
                        tick++
                    }
                    else -> tick++
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED); addAction(BluetoothDevice.ACTION_PAIRING_REQUEST); addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED); addAction(ACTION_HID_STATE)
        }
        ContextCompat.registerReceiver(ctx, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        val im = ctx.getSystemService(InputManager::class.java)
        val inputs = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { tick++ }
            override fun onInputDeviceRemoved(id: Int) { tick++ }
            override fun onInputDeviceChanged(id: Int) { tick++ }
        }
        im?.registerInputDeviceListener(inputs, Handler(Looper.getMainLooper()))
        runCatching { adapter.startDiscovery() }
        onDispose {
            pairing?.cancel()
            pairing = null; passkey = null
            runCatching { ctx.unregisterReceiver(receiver) }
            im?.unregisterInputDeviceListener(inputs)
            runCatching { adapter.cancelDiscovery() }
        }
    }

    ListScreen { lc ->
        // The title is what it is for, drawn: a controller, a keyboard, a mouse.
        item(key = "title") {
            Row(morph(lc.spec).fillMaxWidth().padding(top = 2.dp, bottom = 2.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, androidx.compose.ui.Alignment.CenterHorizontally)) {
                for (ic in listOf(Ic.Gamepad, Ic.Keyboard, Ic.Mouse)) androidx.wear.compose.material3.Icon(ic, null, Modifier.size(18.dp), tint = T.c.text)
            }
        }
        when {
            adapter == null -> item { Note("No Bluetooth", morph(lc.spec)) }
            !allowed -> item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    RoundAction(Ic.Bluetooth, size = 46.dp, container = T.c.accent, tint = T.c.onAccent, description = "Allow Bluetooth") { ask.launch(BT_PERMISSIONS) }
                }
            }
            adapter.isEnabled != true -> item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    RoundAction(Ic.Power, size = 46.dp, container = T.c.accent, tint = T.c.onAccent, description = "Turn Bluetooth on") { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                }
            }
            else -> {
                val seen = tick           // read again whenever something changed
                if (seen < 0) return@ListScreen
                val live = connectedNames(ctx)
                // Input devices, and whatever was paired here even when its kind cannot be told (it stays manageable).
                val pairedHere = ctx.getSharedPreferences("ocw-devices", Context.MODE_PRIVATE).getStringSet("paired", emptySet()) ?: emptySet()
                val paired = runCatching { adapter.bondedDevices }.getOrDefault(emptySet())
                    .mapNotNull { d -> (inputKind(d) ?: if (d.address in pairedHere) InputKind.KeyboardMouse else null)?.let { d to it } }
                    .sortedWith(compareBy({ !connectedNow(it.first, hid, live, adapter) }, { it.second.ordinal }))
                // Paired: each by its kind's icon and name; green is connected. Nothing else to read.
                for ((d, kind) in paired) item(key = "p-" + d.address) {
                    val connected = connectedNow(d, hid, live, adapter)
                    Item(d.name ?: kind.label, icon = kind.icon(), tint = if (connected) T.c.green else T.c.faint,
                        titleColor = if (connected) T.c.text else T.c.muted,
                        modifier = morph(lc.spec).semantics { stateDescription = if (connected) "Connected" else "Not connected" }) {
                        nav.go("device", d.address)
                    }
                }
                val nearby = found.values.filter { it.bondState != BluetoothDevice.BOND_BONDED }
                    .map { it to inputKind(it) }.sortedWith(compareBy({ it.second == null }, { it.first.name.orEmpty() }))
                // Nearby (in pairing mode): a radar line, the dots while it looks.
                item(key = "s-near") {
                    Row(morph(lc.spec).fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.wear.compose.material3.Icon(Ic.Search, "Nearby", Modifier.size(14.dp), tint = T.c.faint)
                        if (scanning) { androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp)); Dots(color = T.c.faint) }
                    }
                }
                for ((d, kind) in nearby) {
                item(key = "n-" + d.address) {
                    val busy = pairing?.device?.address == d.address
                    Item(d.name ?: d.address, icon = kind?.icon() ?: Ic.Bluetooth, tint = if (kind != null) T.c.accent else T.c.muted,
                        trailingIcon = Ic.Plus, modifier = morph(lc.spec).semantics { stateDescription = if (busy) "Pairing" else "Tap to pair" }) {
                        if (pairing != null) return@Item
                        lateinit var p: Pairing
                        p = Pairing(ctx, adapter, d) { ok ->
                            if (pairing === p) pairing = null
                            passkey = null
                            if (ok == true) { Haptics.done(ctx); store.toast("Paired") }
                            else if (ok == null) store.toast("See whether it is paired")
                            else if (p.aborting) store.toast("Cancelled")
                            else store.toast("Did not pair; try again")
                        }
                        pairing = p
                        // Remembered from the start: whenever it ends up paired (even after an unconfirmed end), it stays listed.
                        ctx.getSharedPreferences("ocw-devices", Context.MODE_PRIVATE).let { sp ->
                            sp.edit().putStringSet("paired", (sp.getStringSet("paired", emptySet()) ?: emptySet()) + d.address).apply()
                        }
                        p.start()
                    }
                }
                }
                // Nothing nearby: what to do, drawn: the device's pairing button held until its light blinks.
                if (nearby.isEmpty() && scanning) item(key = "hint") {
                    Row(morph(lc.spec).fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.wear.compose.material3.Icon(Ic.Gamepad, null, Modifier.size(20.dp), tint = T.c.muted)
                        androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                        androidx.wear.compose.material3.Icon(Ic.Bluetooth, "Hold its pairing key until the light blinks fast", Modifier.size(16.dp), tint = T.c.accent)
                        androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                        Dots(color = T.c.accent)
                    }
                }
                if (!scanning && pairing == null) item(key = "again") {
                    Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        RoundAction(Ic.Refresh, description = "Look again") { found.clear(); runCatching { adapter.startDiscovery() } }
                    }
                }
            }
        }
    }
    // While pairing: the pairing alone, whole screen: the device, what to do, then the number in big type; 取消 ends it.
    val p = pairing
    if (p != null) {
        val k = inputKind(p.device)
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(T.c.bg), contentAlignment = androidx.compose.ui.Alignment.Center) {
            androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 24.dp)) {
                IconDisc(k?.icon() ?: Ic.Bluetooth, T.c.accent, size = 34.dp)
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                Text(p.device.name ?: p.device.address, style = T.t.title, color = T.c.text, maxLines = 1, textAlign = TextAlign.Center)
                androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                val pk = passkey
                if (pk != null) {
                    // The number: typed on the keyboard then Enter (drawn: keyboard … number … ⏎), or compared (✓).
                    Text(pk.first, style = T.t.title.copy(fontSize = androidx.compose.ui.unit.TextUnit(28f, androidx.compose.ui.unit.TextUnitType.Sp),
                        letterSpacing = androidx.compose.ui.unit.TextUnit(2f, androidx.compose.ui.unit.TextUnitType.Sp)), color = T.c.accent)
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        androidx.wear.compose.material3.Icon(if (pk.second) Ic.Keyboard else Ic.Check, if (pk.second) "Type it on the keyboard" else "Confirm when both numbers match", Modifier.size(16.dp), tint = T.c.muted)
                        if (pk.second) {
                            androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                            androidx.wear.compose.material3.Icon(Ic.Enter, "then press enter", Modifier.size(16.dp), tint = T.c.muted)
                        }
                    }
                } else {
                    // Working: the dots; a controller is reminded of its pairing mode by its icon and a blinking Bluetooth mark.
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        if (k == InputKind.Pad) {
                            androidx.wear.compose.material3.Icon(Ic.Bluetooth, "The controller must be pairing: hold its key until the light blinks fast", Modifier.size(16.dp), tint = T.c.accent)
                            androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                        }
                        Dots()
                    }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.size(10.dp))
                if (p.aborting) Dots(color = T.c.muted)
                else RoundAction(Ic.Close, description = "Cancel") {
                    if (!p.abort()) store.toast("Cancel it in the system dialog")
                    tick++                                  // the panel says it is being cancelled until the end comes
                }
            }
        }
    }
}

/**
 * One paired device: what it is and is for, whether it is connected, and the usual Bluetooth ways: disconnect (it
 * stays paired and comes back when it is turned on or a key is pressed) and unpair (红: asked once more). Where the
 * system keeps a way to itself, the watch's own Bluetooth settings open instead.
 */
@SuppressLint("MissingPermission")
@Composable
fun DeviceScreen(address: String) {
    val ctx = LocalContext.current
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val adapter = remember { ctx.getSystemService(BluetoothManager::class.java)?.adapter }
    val d = remember(address) { runCatching { adapter?.getRemoteDevice(address) }.getOrNull() }
    var tick by remember { mutableIntStateOf(0) }
    // The one red ✓ armed now (null: none): unpair or re-pair; its line shows under the buttons while it lasts.
    var armed by remember { mutableStateOf<String?>(null) }
    var joining by remember { mutableStateOf<Reconnect?>(null) }   // an in-app 连接 running
    val hid = rememberHidHost(adapter)
    var refused by remember { mutableStateOf(false) }               // the last 连接 found the bond no longer accepted
    var dropped by remember { mutableStateOf(false) }               // the last 连接 linked but was not taken as an input device
    if (d == null || adapter == null) { LaunchedEffect(Unit) { nav.back() }; return }
    DisposableEffect(address) { onDispose { joining?.cancel(); joining = null } }
    DisposableEffect(address) {
        val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { tick++ } }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED); addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(ACTION_HID_STATE)
        }, ContextCompat.RECEIVER_EXPORTED)
        // Connected is when the system has it as an input device: followed as those come and go.
        val im = ctx.getSystemService(InputManager::class.java)
        val inputs = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) { tick++ }
            override fun onInputDeviceRemoved(id: Int) { tick++ }
            override fun onInputDeviceChanged(id: Int) { tick++ }
        }
        im?.registerInputDeviceListener(inputs, Handler(Looper.getMainLooper()))
        onDispose { runCatching { ctx.unregisterReceiver(receiver) }; im?.unregisterInputDeviceListener(inputs) }
    }
    fun systemSettings(why: String) {
        store.toast(why)
        runCatching { ctx.startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    val kind = inputKind(d)
    val seen = tick
    val connected = seen >= 0 && connectedNow(d, hid, connectedNames(ctx), adapter)
    val bonded = d.bondState == BluetoothDevice.BOND_BONDED
    LaunchedEffect(bonded) { if (!bonded) nav.back() }        // unpaired: nothing more here
    var notFound by remember { mutableStateOf(false) }            // the last 连接 found nothing: it may be paired elsewhere
    val busy = joining != null
    // One red ✓ at a time, its line on screen with it, for 4 s, and never past a change of the connection.
    LaunchedEffect(armed) { if (armed != null) { kotlinx.coroutines.delay(4_000); armed = null } }
    LaunchedEffect(connected, busy) { armed = null }
    val repairSure = armed == "repair"
    val sure = armed == "unpair"
    fun join() {
        if (joining != null) return
        refused = false; dropped = false; notFound = false; armed = null
        lateinit var r: Reconnect
        r = Reconnect(ctx, adapter, d) { how ->
            if (joining === r) joining = null
            when (how) {
                Joined.Connected -> { Haptics.done(ctx); store.toast("Connected") }
                Joined.NotOn -> { notFound = true; store.toast(if (kind == InputKind.Pad) "No controller found" else "Not found") }
                Joined.Dropped -> { dropped = true; store.toast("It connected and dropped") }
                Joined.Refused -> { refused = true; store.toast("Pair it again") }
                Joined.NoWay -> store.toast("Press one of its keys")
            }
        }
        joining = r
        r.start()
    }
    // One look: the device as a big icon whose ring says its state (green: connected; turning: connecting), its name,
    // and round icon buttons, no words (each says what it does to TalkBack and on a long look: its description).
  // The screen, and over it in a fixed place (never scrolled away) the armed ✓'s meaning while it is armed.
  androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
    ListScreen { lc ->
        item {
            androidx.compose.foundation.layout.Column(morph(lc.spec).fillMaxWidth().padding(top = 4.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                DeviceBadge(kind?.icon() ?: Ic.Bluetooth, connected = connected, busy = busy, what = kind?.label ?: "Devices")
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                Text(d.name ?: kind?.label ?: "Devices", style = T.t.title, color = T.c.text, maxLines = 1, textAlign = TextAlign.Center,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp))
            }
        }
        // The buttons and, while a red ✓ is armed, its meaning right under them: one block, so they are always seen together.
        item {
          androidx.compose.foundation.layout.Column(morph(lc.spec).fillMaxWidth(), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp, androidx.compose.ui.Alignment.CenterHorizontally),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (!connected) {
                    // 连接: the bond it has, inside the app. While it runs the button is the waiting dots.
                    if (busy) androidx.compose.foundation.layout.Box(Modifier.size(46.dp).clip(androidx.compose.foundation.shape.CircleShape).background(T.c.surfaceHi),
                        contentAlignment = androidx.compose.ui.Alignment.Center) { Dots() }
                    else RoundAction(Ic.Link, size = 46.dp, container = T.c.accent, tint = T.c.onAccent, description = "Connect") { join() }
                    // Not found, or no longer taken: pair it again (the old bond goes; 附近 then pairs it as the first time).
                    // Two taps (↻, then a red ✓): it removes the bond, and "not found" may only mean the device is off.
                    if (!busy && (refused || notFound)) RoundAction(if (repairSure) Ic.Check else Ic.Refresh,
                        container = if (repairSure) T.c.red.copy(alpha = 0.9f) else T.c.surfaceHi, tint = if (repairSure) T.c.bg else T.c.text,
                        description = if (repairSure) "Pair again (the current pairing goes)" else "Pair again") {
                        if (!repairSure) armed = "repair"
                        else {
                            armed = null
                            if (forgetDevice(d)) store.toast("Hold the pairing key → Nearby")
                            else systemSettings("Unpair it in Bluetooth settings")
                        }
                    }
                    // Linked but not taken as an input device: only the system's settings can allow it (offered, never opened by itself).
                    if (!busy && dropped) RoundAction(Ic.Sliders, description = "Bluetooth settings") { systemSettings("Open its \"input device\"") }
                } else {
                    RoundAction(Ic.Close, description = "Disconnect") {
                        disconnectDevice(ctx, adapter, d) { ok ->
                            Handler(Looper.getMainLooper()).post { if (ok) store.toast("Disconnected") else systemSettings("Disconnect it in Bluetooth settings") }
                        }
                    }
                }
                // Unpair: the bin, then a red check to be sure.
                RoundAction(if (sure) Ic.Check else Ic.Trash, container = T.c.red.copy(alpha = if (sure) 0.9f else 0.16f),
                    tint = if (sure) T.c.bg else T.c.red, description = if (sure) "Unpair it" else "Unpair") {
                    if (!sure) armed = "unpair"
                    else {
                        if (forgetDevice(d)) { Haptics.done(ctx); store.toast("Unpaired") } else systemSettings("Unpair it in Bluetooth settings")
                        armed = null
                    }
                }
            }
          }
        }
        // While connecting a controller: what to do, as a picture: its power button.
        if (busy && kind == InputKind.Pad) item {
            Row(morph(lc.spec).fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.wear.compose.material3.Icon(Ic.Gamepad, null, Modifier.size(16.dp), tint = T.c.muted)
                androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                androidx.wear.compose.material3.Icon(Ic.Power, "Press the controller's Xbox key", Modifier.size(16.dp), tint = T.c.accent)
            }
        }
    }
    val a = armed
    if (a != null) Text(if (a == "repair") "✓ again: drop the pairing and pair anew" else "✓ again: unpair", style = T.t.small, color = T.c.text, textAlign = TextAlign.Center,
        modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(bottom = 22.dp, start = 30.dp, end = 30.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).background(T.c.red.copy(alpha = 0.92f)).padding(horizontal = 10.dp, vertical = 5.dp))
  }
}

/**
 * A device as one big icon: its ring is its state. Green and whole: connected; a turning arc: connecting; faint: not
 * connected. Nothing to read.
 */
@Composable
private fun DeviceBadge(icon: ImageVector, connected: Boolean, busy: Boolean, what: String) {
    val turn = androidx.compose.animation.core.rememberInfiniteTransition(label = "ring")
    val angle by turn.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(1200,
        easing = androidx.compose.animation.core.LinearEasing)), label = "a")
    val ringColor = if (connected) T.c.green else if (busy) T.c.accent else T.c.faint
    val iconTint = if (connected) T.c.green else if (busy) T.c.accent else T.c.muted
    // TalkBack hears what the ring shows.
    val state = if (connected) "Connected" else if (busy) "Connecting" else "Not connected"
    androidx.compose.foundation.layout.Box(Modifier.size(64.dp).semantics(mergeDescendants = true) { contentDescription = what; stateDescription = state },
        contentAlignment = androidx.compose.ui.Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(64.dp)) {
            val w = 3.dp.toPx()
            val inset = w / 2
            val arc = androidx.compose.ui.geometry.Size(size.width - w, size.height - w)
            val tl = androidx.compose.ui.geometry.Offset(inset, inset)
            if (busy) {
                drawArc(ringColor.copy(alpha = 0.2f), 0f, 360f, false, tl, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
                drawArc(ringColor, angle - 90f, 90f, false, tl, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            } else drawArc(ringColor.copy(alpha = if (connected) 1f else 0.5f), 0f, 360f, false, tl, arc, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
        }
        IconDisc(icon, iconTint, size = 52.dp)
    }
}

/** A short centred line of help (no row of its own to tap). */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
}
