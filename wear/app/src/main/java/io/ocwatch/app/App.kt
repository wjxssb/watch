package io.ocwatch.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.ocwatch.app.data.Store
import io.ocwatch.app.game.GameActivity
import io.ocwatch.app.net.Api
import io.ocwatch.app.net.Link
import io.ocwatch.app.net.LiveStream
import io.ocwatch.app.net.Prefs
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.path
import io.ocwatch.app.ui.Haptics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What is only there to make a page quick to show (pictures, texts worked out, lists read before): let go when the app
 * is not looked at but has to stay, or when the watch runs short of memory. Each cache puts itself on the list.
 */
object Spare {
    private val drops = ArrayList<() -> Unit>()
    @Synchronized fun add(drop: () -> Unit) { drops.add(drop) }
    @Synchronized fun drop() = drops.forEach { runCatching(it) }
}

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

    /** The watch's fonts with those for mathematics behind them: made on a thread of their own while the first page is got ready. */
    internal val fonts = java.util.concurrent.FutureTask { io.ocwatch.app.ui.loadTextFonts(this) }

    /** What the wearer has begun, kept through the app's end ([leave]). */
    internal val kept by lazy { io.ocwatch.app.ui.Kept(java.io.File(filesDir, "away")) }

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
        io.ocwatch.app.ui.NavCodec.placeOf = store::placeOf
        link.start()
        // On screen = any of our activities started (the conversation, the text entry over it…). Moving between
        // them is not leaving the app; only the last one stopping is.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            override fun onActivityPreCreated(a: android.app.Activity, b: android.os.Bundle?) = forPages()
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
        // When the app is not on screen, turn events into notifications; and take them back once they are settled.
        store.scope.launch { store.alerts.collect { alert -> launch { Notifier.alert(this@App, alert) } } }
    }

    /** True while the activity is in front of the wearer. */
    @Volatile var visible = false

    /** The display is off with the app still in front (a watch leaves it there for a while before it shows the time). */
    @Volatile var dark = false
        private set
    private var darkRest: Job? = null

    /**
     * Dark is away in all but name: with nothing going on the link goes and so do the caches. The pages stay as they are,
     * and what they ask the PC for waits for the link to be back ([Link.baseUrlSoon]). A game, or a window that is being
     * listened to, is something going on.
     */
    private val display = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: android.content.Intent) {
            dark = i.action == android.content.Intent.ACTION_SCREEN_OFF
            darkRest?.cancel()
            if (!visible) return
            if (!dark) { link.resume(); store.connectNow(); return }
            darkRest = store.scope.launch {
                do delay(30_000) while (Held.any() || settingUp() || GameActivity.playingNow() != null || LiveStream.heard() || !quiet())
                if (dark && visible) { pauseLink(); lighten() }
            }
        }
    }

    /** This process has shown pages: not one that only goes on watching the PC ([LinkService] on its own). */
    var paged = false
        private set

    /** The first page of this process is about to be made: what the wearer had begun when the last one ended comes back. */
    private fun forPages() {
        if (paged) return
        paged = true
        Thread(fonts, "fonts").start()
        registerReceiver(display, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply { addAction(android.content.Intent.ACTION_SCREEN_ON) })
        store.showRecent()
        kept.read()
        store.scope.launch {
            withContext(Dispatchers.IO) { kept.talks()?.let(store::readTranscripts) }?.let(store::takeTranscripts)
        }
        // Watched on for by a process of its own that never came: this watch does not bring it back, so the app stays.
        prefs.awaited.takeIf { it > 0 }?.let { since ->
            val now = System.currentTimeMillis()
            val restarted = since < now - android.os.SystemClock.elapsedRealtime()
            if (!restarted && now - since > 60_000) prefs.notBack++
            prefs.awaited = 0
        }
    }

    /** Nothing running, nothing waiting for an answer, nothing just sent, and the last refresh was complete. */
    fun quiet(): Boolean {
        // The link was let go of because it was quiet: nothing can have been heard since.
        if (link.resting) return true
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
    private fun pauseLink(): Job? {
        store.disconnect()
        // Idle keep-alive sockets too: nothing of ours stays open while the app is away and idle.
        runCatching { store.api.http.connectionPool.evictAll() }
        return link.pause()
    }

    /** On screen again: the link comes back (it may have been dropped while the app was away). */
    fun foregrounded() {
        visible = true
        dark = false
        darkRest?.cancel()
        alone = false
        kept.open = null
        leaving?.cancel()
        link.resume()
        store.connectNow()
    }

    /**
     * Off screen. With something running or waiting, the foreground service goes on watching it; and after a short
     * grace (a glance away and back costs nothing) the app ends itself, see [leave].
     */
    fun backgrounded() {
        visible = false
        LinkService.startIfNeeded(this, store)
        // Whatever becomes of the app from here on, what was begun is on disk.
        kept.write(whole = false)
        leaveIn(AWAY_MS)
    }

    /** The service has nothing more to watch, or may not go on ([overdue]): with no page on screen either, the app is done. */
    fun serviceEnded(overdue: Boolean) {
        if (!visible) { alone = overdue; leaveIn(500) }
    }

    /** Something may still go on, but Android lets nothing of ours watch it any longer. */
    private var alone = false

    private var leaving: Job? = null

    private fun leaveIn(ms: Long) {
        leaving?.cancel()
        leaving = store.scope.launch {
            delay(minOf(ms, LINK_MS))
            // Work that began only after the app was left is watched too: Android lets a service be started for five seconds.
            if (ms > LINK_MS && !LinkService.running) LinkService.startIfNeeded(this@App, store)
            // Android takes the network from an app some five seconds after it was left. Let go of before that, the PC
            // hears of it, and does not go on calling a watch that is gone (such a call can cross the first one of the
            // next start, which then waits five seconds for the second); and the node does not try in vain to get back.
            if (!LinkService.running && quiet() && !Held.any() && !settingUp()) pauseLink()
            delay(ms - minOf(ms, LINK_MS))
            leave()
        }
    }

    /**
     * Not looked at any more: everything is given back. A process that has drawn pages keeps some 70 MB for as long as
     * it lives, whatever is let go inside it (the drawing engine, fonts, compiled code, a heap grown for lists), a
     * twentieth of all a watch has. So what the wearer had before them is written down ([Kept], and Android's own saved
     * state for the pages) and the process ends itself. Opened again, the app starts where it was left.
     *
     * With work going on, [LinkService] is asked for first: Android brings a service back by itself a second later, in a
     * new process that has nothing but the connection, about a third of the size.
     */
    private suspend fun leave() {
        // A message on its way, keys being typed, a recording being fetched: that first.
        // So does the way in, half gone: a sign-in open on the phone, a PC asked and not answered yet.
        val since = android.os.SystemClock.elapsedRealtime()
        while (Held.any() || (settingUp() && android.os.SystemClock.elapsedRealtime() - since < Held.MOST_MS)) delay(3_000)
        // Something goes on and no service could be started for it: the app stays for it, with only what that takes.
        while (!LinkService.running && !quiet() && !alone) { lighten(); delay(60_000) }
        val watched = LinkService.running
        // This watch does not bring the service back (see [forPages]): stay with it, as light as it goes.
        if (watched && prefs.notBack >= 2) { lighten(); return }
        val talks = if (paged) store.transcriptsJson() else null
        val going = if (watched) store.goingOn().toString() else null
        if (paged && !kept.write(whole = true)) { lighten(); return }
        withContext(Dispatchers.IO) { talks?.let(kept::writeTalks); going?.let(kept::writeGoing) }
        if (!watched) withTimeoutOrNull(2_000) { pauseLink()?.join() }
        // The app is being opened this moment (the page is on its way to the screen): it stays after all.
        val me = android.app.ActivityManager.RunningAppProcessInfo().also(android.app.ActivityManager::getMyMemoryState)
        if (visible || me.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        if (watched) prefs.awaited = System.currentTimeMillis()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun settingUp() = prefs.targetHost.isEmpty() || prefs.knownHost != prefs.targetHost || link.node.value.phase == "needs_login"

    /** Away, but not free to go: what only the pages need is let go, and what the network library had read in. */
    private suspend fun lighten() {
        Spare.drop()
        withContext(Dispatchers.IO) { link.rest() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if (level == TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_RUNNING_CRITICAL || level >= TRIM_MEMORY_BACKGROUND) Spare.drop()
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
        kept.forget()
        store.reset()
        usage.forget()
        prefs.forgetTarget()
        ui.targetHost = ""
        ui.targetName = ""
    }

    fun switchMode(mode: String) {
        // The way already in use, tapped again: nothing to change (it used to forget the PC and ask for one).
        if (ui.mode == mode) return
        kept.forget()
        store.reset()
        usage.forget()
        link.switchMode(mode)
        ui.mode = mode
        ui.targetHost = ""
        ui.targetName = ""
    }

    companion object {
        lateinit var instance: App
        /** How long a glance away may take before the app gives everything back. */
        const val AWAY_MS = 10_000L
        const val LINK_MS = 4_000L
    }
}
