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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.Text

/** What a Bluetooth input device is for: a controller plays games, a keyboard or a mouse works the desktop and the apps. */
enum class InputKind(val label: String, val use: String) {
    Pad("手柄", "只用于游戏"),
    Keyboard("键盘", "用于桌面和所有应用"),
    Mouse("鼠标", "用于桌面和所有应用"),
    KeyboardMouse("键盘鼠标", "用于桌面和所有应用"),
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
        Regex("keyboard|keys|键盘|k380|mx keys").containsMatchIn(name) -> InputKind.Keyboard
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
    var pairing by remember { mutableStateOf<String?>(null) }
    val found = remember { mutableStateMapOf<String, BluetoothDevice>() }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { allowed = btAllowed(ctx) }
    val enable = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { tick++ }
    val on = allowed && adapter?.isEnabled == true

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
                    BluetoothAdapter.ACTION_DISCOVERY_STARTED -> scanning = true
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> scanning = false
                    BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                        val d = androidx.core.content.IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                        val state = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)
                        if (d != null && d.address == pairing && state != BluetoothDevice.BOND_BONDING) {
                            pairing = null
                            if (state == BluetoothDevice.BOND_BONDED) { Haptics.done(c); store.toast("已配对：${d.name}") }
                            else store.toast("没有配对上，再试一次")
                        }
                        tick++
                    }
                    else -> tick++
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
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
            runCatching { ctx.unregisterReceiver(receiver) }
            im?.unregisterInputDeviceListener(inputs)
            runCatching { adapter.cancelDiscovery() }
        }
    }

    ListScreen { lc ->
        item(key = "title") { Heading("手柄 · 键盘 · 鼠标", modifier = morph(lc.spec)) }
        when {
            adapter == null -> item { Note("这只手表没有蓝牙", morph(lc.spec)) }
            !allowed -> item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    PillButton("允许使用蓝牙", icon = Ic.Bluetooth) { ask.launch(BT_PERMISSIONS) }
                }
            }
            adapter.isEnabled != true -> item {
                Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                    PillButton("打开蓝牙", icon = Ic.Bluetooth) { enable.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                }
            }
            else -> {
                val seen = tick           // read again whenever something changed
                if (seen < 0) return@ListScreen
                val live = connectedNames(ctx)
                val paired = runCatching { adapter.bondedDevices }.getOrDefault(emptySet()).mapNotNull { d -> inputKind(d)?.let { d to it } }
                    .sortedWith(compareBy({ !isLive(it.first, live) }, { it.second.ordinal }))
                if (paired.isNotEmpty()) {
                    item(key = "s-paired") { Section("已配对", morph(lc.spec)) }
                    for ((d, kind) in paired) item(key = "p-" + d.address) {
                        val connected = isLive(d, live)
                        Item(d.name ?: kind.label, sub = (if (connected) "已连接" else "按一下它的键就会连上") + " · " + kind.use,
                            icon = kind.icon(), tint = if (connected) T.c.green else T.c.muted, modifier = morph(lc.spec))
                    }
                }
                val nearby = found.values.filter { it.bondState != BluetoothDevice.BOND_BONDED }
                    .map { it to inputKind(it) }.sortedWith(compareBy({ it.second == null }, { it.first.name.orEmpty() }))
                item(key = "s-near") {
                    Row(morph(lc.spec).fillMaxWidth().padding(end = 14.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Section("附近", Modifier.weight(1f))
                        if (scanning) Dots(modifier = androidx.compose.ui.Modifier.padding(top = 6.dp))
                    }
                }
                for ((d, kind) in nearby) item(key = "n-" + d.address) {
                    val busy = pairing == d.address
                    Item(d.name ?: d.address, sub = if (busy) "配对中…" else kind?.let { it.label + " · " + it.use } ?: "点一下配对",
                        icon = kind?.icon() ?: Ic.Bluetooth, tint = if (kind != null) T.c.accent else T.c.muted, modifier = morph(lc.spec)) {
                        if (pairing != null) return@Item
                        runCatching { adapter.cancelDiscovery() }
                        pairing = d.address
                        if (runCatching { d.createBond() }.getOrDefault(false) != true) { pairing = null; store.toast("没有配对上，再试一次") }
                    }
                }
                if (nearby.isEmpty()) item(key = "hint") {
                    Note(if (scanning) "让手柄、键盘或鼠标进入配对模式（多半是长按配对键，直到灯快闪）" else "没有找到", morph(lc.spec))
                }
                if (!scanning) item(key = "again") {
                    Row(morph(lc.spec).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        PillButton("再找一次", icon = Ic.Search, primary = false) { found.clear(); runCatching { adapter.startDiscovery() } }
                    }
                }
            }
        }
    }
}

/** A short centred line of help (no row of its own to tap). */
@Composable
private fun Note(text: String, modifier: Modifier = Modifier) {
    Text(text, style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center, modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp))
}
