package io.ocwatch.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import io.ocwatch.app.ui.Root

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // One app, one task: remove any other task of ours (left by an older version, or opened from a
        // notification), so the watch never keeps two copies of the app in the background.
        runCatching {
            val am = getSystemService(android.app.ActivityManager::class.java)
            for (t in am.appTasks) if (t.taskInfo?.taskId != taskId) t.finishAndRemoveTask()
        }
        // Back after the app was ended: the pages are what was left, whatever it was once opened for.
        if (savedInstanceState == null) route(intent)
        // No hand-over move: the launch window goes at once, and the app's first frame has the same mark in the same
        // place (ui/Launch.kt), so the way in is one thing from the first moment and not three launch animations in a
        // row (the user, 2026-11-29).
        if (android.os.Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { view -> view.remove() }
        setContent { Root(application as App) }
    }

    override fun onStart() {
        super.onStart()
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED && !askedNotifications) {
            askedNotifications = true
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 7)
        }
    }


    private var askedNotifications = false

    /**
     * Devices paired with the watch: a keyboard types into the screen that takes it (a live window), and a controller
     * drives the watch's own screens — the stick and d-pad move between items (Android turns them into d-pad keys),
     * A selects, B goes back.
     */
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.device != null) {
            (application as App).keyHook?.let { if (it(event)) return true }
            // B is "back" through the back dispatcher itself: a back key made here would arrive after the window's
            // own back handling (predictive back) and go nowhere.
            if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_B) {
                if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) onBackPressedDispatcher.onBackPressed()
                return true
            }
            val mapped = when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_BUTTON_A -> android.view.KeyEvent.KEYCODE_DPAD_CENTER
                else -> null
            }
            if (mapped != null) return super.dispatchKeyEvent(android.view.KeyEvent(event.downTime, event.eventTime, event.action, mapped,
                event.repeatCount, event.metaState, event.deviceId, event.scanCode, event.flags, event.source))
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        route(intent)
    }

    /** Opens a specific screen: used by notifications, and by `am start` when testing a debug build. */
    private fun route(intent: Intent?) {
        val name = intent?.getStringExtra("ocw_route") ?: return
        val raw = intent.getStringExtra("ocw_arg")
        // Debug builds: `--es ocw_route compose --es ocw_arg <text>` opens the composer with a draft, without the input sheet.
        val arg: Any? = when {
            !io.ocwatch.app.BuildConfig.DEBUG || raw == null -> raw
            // "!<session>|<command>" opens the composer in command mode for that session.
            name == "compose" && raw.startsWith("!") -> io.ocwatch.app.ui.ComposeArgs(raw.drop(1).substringBefore('|'), raw.substringAfter('|'), shell = true).also { it.prompted = true }
            name == "compose" -> io.ocwatch.app.ui.ComposeArgs(null, raw).also { it.prompted = true }
            name == "cardClose" -> io.ocwatch.app.ui.CardClose(raw, "WeChat", fromCard = false)
            // "media <path>" opens the player on a file of this PC, for looking at it while it is worked on.
            name == "media" -> io.ocwatch.app.ui.MediaArgs(raw)
            name == "textb64" -> io.ocwatch.app.ui.TextArgs("Formula test", String(android.util.Base64.decode(raw, android.util.Base64.DEFAULT)))
            else -> raw
        }
        (application as App).pendingRoute.value = (if (name == "textb64") "text" else name) to arg
    }
}
