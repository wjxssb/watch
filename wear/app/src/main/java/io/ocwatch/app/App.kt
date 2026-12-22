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
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.path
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
    /** What OpenCode used, day by day (the Usage pages). */
    val usage by lazy {
        io.ocwatch.app.data.UsageBook(
            java.io.File(filesDir, "usage.json"), owner = { prefs.targetHost },
            oldest = { api.get("/api/session", mapOf("limit" to "1", "order" to "asc"))["data"].arr.firstOrNull().path("time", "created").long },
            ask = { from, to -> io.ocwatch.app.ui.usage(store, from, to) },
        )
    }

    /** A screen to open as soon as the main UI is up: (route, string argument). */
    val pendingRoute = mutableStateOf<Pair<String, Any?>?>(null)
    /** Keys of a keyboard paired with the watch, taken by the screen that types them into something (a live window). */
    @Volatile var keyHook: ((android.view.KeyEvent) -> Boolean)? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        link = Link(this, prefs)
        api = Api(link)
        store = Store(api, link)
        ui = UiSettings(prefs)
        Haptics.enabled = prefs.haptics
        store.showRecent()
        link.start()
        // On screen = any of our activities started (the conversation, the text entry over it…). Moving between
        // them is not leaving the app; only the last one stopping is.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityStarted(a: android.app.Activity) {
                if (started++ == 0) { foregrounded(); LinkService.stop(a) }
            }
            override fun onActivityStopped(a: android.app.Activity) {
                if (--started == 0 && !a.isChangingConfigurations) backgrounded()
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // When the app is not on screen, turn events into notifications.
        store.scope.launch {
            store.alerts.collect { alert -> if (!visible) Notifier.alert(this@App, store, alert) }
        }
    }

    /** True while the activity is in front of the wearer. */
    @Volatile var visible = false

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val idleDisconnect = object : Runnable {
        override fun run() {
            if (visible) return
            // Still busy (no foreground service could be started for it): look again later rather than never.
            if (quiet()) pauseLink() else main.postDelayed(this, 60_000)
        }
    }

    /** Nothing running, nothing waiting for an answer, nothing just sent, and the last refresh was complete. */
    fun quiet(): Boolean {
        if (System.currentTimeMillis() - store.lastActionAt <= 120_000) return false
        // Not read completely: busy for up to ten minutes; after that what is held is stale (the PC cannot be
        // reached) and must not keep the watch connected for ever.
        // A command a conversation left in the background counts while it is young: its end is news the wearer waits
        // for. A watcher or server that runs for hours does not keep the watch connected (and its battery spent).
        val idle = store.busy.isEmpty() && store.permissions.isEmpty() && store.forms.isEmpty() && !store.youngJobRunning()
        // A session that was producing output a moment ago may be between steps: give it a minute.
        if (System.currentTimeMillis() - store.lastLiveActivityAt < 60_000) return false
        if (!store.refreshIncomplete) return idle
        if (store.stateUnknown()) return false
        // Unknown for over ten minutes: quiet only if nothing at all has happened live for ten minutes, and what
        // is held was not refreshed by an event in that time either.
        val now = System.currentTimeMillis()
        if (now - store.lastLiveActivityAt < 10 * 60_000) return false
        return idle || now - store.lastStateEventAt > 10 * 60_000
    }

    /** Idle and away: close the event stream, stop the Tailscale node and give back the Wi-Fi request. */
    private fun pauseLink() {
        store.disconnect()
        // Idle keep-alive sockets too: nothing of ours stays open while the app is away and idle.
        runCatching { store.api.http.connectionPool.evictAll() }
        link.pause()
    }

    /** On screen again: the link comes back (it may have been dropped while the app was away). */
    fun foregrounded() {
        visible = true
        main.removeCallbacks(idleDisconnect)
        link.resume()
        store.connectNow()
    }

    /**
     * Off screen. With something running or waiting, the foreground service keeps the link; otherwise it is
     * dropped after a short grace (a glance away and back costs nothing), so an idle watch keeps its radio quiet.
     */
    fun backgrounded() {
        visible = false
        LinkService.startIfNeeded(this, store)
        main.removeCallbacks(idleDisconnect)
        main.postDelayed(idleDisconnect, 30_000)
    }

    /** The service saw everything go quiet while the app is away: close the link now. */
    fun linkNoLongerNeeded() {
        main.removeCallbacks(idleDisconnect)
        if (!visible) main.post(idleDisconnect)
    }

    fun setTarget(host: String, name: String) {
        prefs.knownHost = prefs.knownHost      // what was known before this one, said while it is still the target
        prefs.targetHost = host
        prefs.targetName = name
        ui.targetHost = host
        ui.targetName = name
        link.applyTarget()
    }

    fun forgetTarget() {
        store.reset()
        usage.forget()
        prefs.forgetTarget()
        ui.targetHost = ""
        ui.targetName = ""
    }

    fun switchMode(mode: String) {
        // The way already in use, tapped again: nothing to change (it used to forget the PC and ask for one).
        if (ui.mode == mode) return
        store.reset()
        usage.forget()
        link.switchMode(mode)
        ui.mode = mode
        ui.targetHost = ""
        ui.targetName = ""
    }

    companion object {
        lateinit var instance: App
    }
}
