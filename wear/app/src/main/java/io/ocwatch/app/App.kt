package io.ocwatch.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ocwatch.app.data.Store
import io.ocwatch.app.net.Api
import io.ocwatch.app.net.Link
import io.ocwatch.app.net.Prefs
import io.ocwatch.app.ui.Haptics
import kotlinx.coroutines.launch

/** Settings the UI reacts to immediately; mirrored into Prefs. */
class UiSettings(private val prefs: Prefs) {
    var accent by mutableIntStateOf(prefs.accent)
    var textScale by mutableFloatStateOf(prefs.textScale)
    var haptics by mutableStateOf(prefs.haptics)
    var keepAwake by mutableStateOf(prefs.keepAwake)
    var showThinking by mutableStateOf(prefs.showThinking)
    var mode by mutableStateOf(prefs.mode)
    var targetHost by mutableStateOf(prefs.targetHost)
    var targetName by mutableStateOf(prefs.targetName)
    var directory by mutableStateOf(prefs.directory)

    fun save() {
        prefs.accent = accent
        prefs.textScale = textScale
        prefs.haptics = haptics
        prefs.keepAwake = keepAwake
        prefs.showThinking = showThinking
        prefs.directory = directory
        Haptics.enabled = haptics
    }
}

class App : Application() {
    lateinit var prefs: Prefs
    lateinit var link: Link
    lateinit var api: Api
    lateinit var store: Store
    lateinit var ui: UiSettings

    /** A screen to open as soon as the main UI is up: (route, string argument). */
    val pendingRoute = mutableStateOf<Pair<String, Any?>?>(null)

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        link = Link(this, prefs)
        api = Api(link)
        store = Store(api, link)
        ui = UiSettings(prefs)
        Haptics.enabled = prefs.haptics
        link.start()
        // When the app is not on screen, turn events into notifications.
        store.scope.launch {
            store.alerts.collect { alert -> if (!visible) Notifier.alert(this@App, store, alert) }
        }
    }

    /** True while the activity is in front of the wearer. */
    @Volatile var visible = false

    fun setTarget(host: String, name: String) {
        prefs.targetHost = host
        prefs.targetName = name
        ui.targetHost = host
        ui.targetName = name
        link.applyTarget()
    }

    fun forgetTarget() {
        store.reset()
        prefs.forgetTarget()
        ui.targetHost = ""
        ui.targetName = ""
    }

    fun switchMode(mode: String) {
        store.reset()
        link.switchMode(mode)
        ui.mode = mode
        ui.targetHost = ""
        ui.targetName = ""
    }

    companion object {
        lateinit var instance: App
    }
}
