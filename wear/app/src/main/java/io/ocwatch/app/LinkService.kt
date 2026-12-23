package io.ocwatch.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import io.ocwatch.app.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps the link to the PC alive after the wearer leaves the app, but only
 * while something is actually happening: a session is running or a request is
 * waiting. It stops itself shortly after everything goes quiet, so an idle
 * watch spends no battery on it.
 *
 * The app's own process ends soon after it is left ([App.leave]); Android then brings this service back alone, in a new
 * process without any page, and it goes on from what the last one knew ([App.kept]).
 */
class LinkService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var quietSince = 0L
    private var said = ""
    private var restAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            val app = application as App
            val store = app.store
            // Alone: once everything has been read, what that took is given back, and now and then again.
            if (!app.paged && !store.refreshIncomplete && SystemClock.elapsedRealtime() >= restAt) {
                restAt = SystemClock.elapsedRealtime() + REST_MS
                store.scope.launch(Dispatchers.IO) { app.link.rest() }
            }
            // Conversations at work, not every agent and script inside them (three research agents are one conversation).
            val active = store.activeConversations()
            val waiting = store.permissions.size + store.forms.size
            // The same test the app uses: also "a prompt was just sent" and "the last refresh was incomplete".
            if (app.quiet()) {
                if (quietSince == 0L) quietSince = System.currentTimeMillis()
                // The process ends once the service is gone (onDestroy): ended before, Android would bring it back.
                if (System.currentTimeMillis() - quietSince > QUIET_MS) { stopSelf(); return }
            } else quietSince = 0L
            val text = words(active, waiting)
            if (text != said) { said = text; Notifier.manager(this@LinkService).notify(STATUS_ID, status(text)) }
            handler.postDelayed(this, if (restAt == 0L && !app.paged) 5_000 else 15_000)
        }
    }

    private fun words(active: Int, waiting: Int) = when {
        waiting > 0 -> "$waiting waiting for you"
        active > 0 -> "$active running"
        else -> "Connected"
    }

    private fun status(text: String): Notification {
        return Notification.Builder(this, Notifier.STATUS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("OpenCode")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(Notifier.open(this, "home", null, 1))
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Notifier.channels(this)
        val app = application as App
        val store = app.store
        // No intent: Android brought the service back, a moment after the app had ended itself.
        val alone = intent == null
        if (alone) app.kept.going()?.let(store::takeGoingOn)
        said = words(store.activeConversations(), store.permissions.size + store.forms.size)
        val up = inFront(status(said))
        // Brought back is only half of it: a watch that then does not let it go on is one that does not bring it back.
        if (alone) { app.prefs.awaited = 0; app.prefs.notBack = if (up) 0 else app.prefs.notBack + 1 }
        // Back at a moment when the app is being opened again: it does its own watching.
        if (!up || (alone && app.visible)) {
            overdue = alone
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (alone) store.connectNow()
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, if (alone) 5_000 else 15_000)
        return START_STICKY
    }

    /**
     * The PC is a device the watch is connected to over the network; a service of that kind may stay for as long as the
     * work on the PC takes. One of the kind used before ("data sync") is ended by Android after six hours.
     */
    private fun inFront(n: Notification): Boolean {
        if (Build.VERSION.SDK_INT < 34) return runCatching { startForeground(STATUS_ID, n) }.isSuccess
        return runCatching { startForeground(STATUS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }.isSuccess ||
            runCatching { startForeground(STATUS_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }.isSuccess
    }

    /** Android's time for a service of this kind is up: gone at once, or it ends the whole app as failed. */
    override fun onTimeout(startId: Int, fgsType: Int) { overdue = true; stopSelf() }
    private var overdue = false

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        super.onDestroy()
        (application as App).serviceEnded(overdue)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val STATUS_ID = 1
        const val QUIET_MS = 30_000L
        private const val REST_MS = 10 * 60_000L

        /** Up and accepted by Android: it goes on, or is brought back, whatever becomes of the app's process. */
        @Volatile var running = false
            private set

        /**
         * Started when the app leaves the screen unless it is plainly idle: something running or waiting, or a
         * prompt sent in the last two minutes that may not have started yet. Starting it later, from the
         * background, is not allowed on current Android, so the decision is made here, generously; the
         * service stops itself after a quiet spell.
         */
        fun startIfNeeded(context: Context, store: Store) {
            val app = context.applicationContext as App
            if (app.quiet()) return
            runCatching { context.startForegroundService(Intent(context, LinkService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LinkService::class.java))
        }
    }
}

/** Alerts shown when the app is not on screen, and taken back when they are not news any more. */
object Notifier {
    const val STATUS = "status"
    const val ALERTS = "alerts"
    /** What a notification of ours is about (a session), and whether that waits for an answer. */
    private const val ABOUT = "ocw.about"
    private const val ASKS = "ocw.asks"

    fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun channels(context: Context) {
        val m = manager(context)
        m.createNotificationChannel(NotificationChannel(STATUS, "Connection", NotificationManager.IMPORTANCE_LOW))
        m.createNotificationChannel(
            NotificationChannel(ALERTS, "Needs you", NotificationManager.IMPORTANCE_HIGH).apply {
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 70, 90, 70, 90, 120)
            },
        )
    }

    fun open(context: Context, route: String, arg: String?, requestCode: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("ocw_route", route)
        if (arg != null) intent.putExtra("ocw_arg", arg)
        return PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    suspend fun alert(app: App, alert: Store.Alert) {
        val store = app.store
        val sid = alert.sessionId
        if (alert is Store.Alert.Settled) {
            // Android lists a notification only a moment after it was given one.
            delay(500)
            return takeBack(app) { about, asks -> (sid.isEmpty() || about == sid) && store.isSettled(about, asks) }
        }
        // The app does not end before it is said ([App.leave]): the process that goes on would not know of it.
        if (!app.visible) Held.during {
            val (title, text) = store.news(alert) ?: return@during
            if (!app.visible) say(app, sid, title, text, asks = alert !is Store.Alert.Finished)
        }
    }

    private fun say(app: App, sid: String, title: String, text: String, asks: Boolean) {
        channels(app)
        val n = Notification.Builder(app, ALERTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            // What waits for an answer goes when it has it, not when it was looked at.
            .setAutoCancel(!asks)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setContentIntent(open(app, "session", sid, sid.hashCode()))
            .addExtras(Bundle().apply { putString(ABOUT, sid); putBoolean(ASKS, asks) })
            .build()
        runCatching { manager(app).notify(sid.hashCode(), n) }
    }

    /** Session [id] is in front of the wearer: that it ended is not news any more. What it asks for is, until it is answered. */
    fun seen(context: Context, id: String) = takeBack(context) { about, asks -> about == id && !asks }

    private inline fun takeBack(context: Context, old: (about: String, asks: Boolean) -> Boolean) {
        for (n in runCatching { manager(context).activeNotifications }.getOrNull().orEmpty()) {
            val about = n.notification.extras.getString(ABOUT) ?: continue
            if (old(about, n.notification.extras.getBoolean(ASKS))) manager(context).cancel(n.id)
        }
    }
}
