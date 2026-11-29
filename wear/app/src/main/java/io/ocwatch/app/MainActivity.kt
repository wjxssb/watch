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
        route(intent)
        // The launch mark (splash_icon) hands over to the app in one short move: it shrinks a little and fades while
        // the first screen, already drawn underneath, shows through.
        if (android.os.Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { view ->
            view.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).setDuration(220)
                .setInterpolator(android.view.animation.PathInterpolator(0.4f, 0f, 0.2f, 1f))
                .withEndAction { view.remove() }.start()
        }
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
            name == "cardClose" -> io.ocwatch.app.ui.CardClose(raw, "微信", fromCard = false)
            name == "textb64" -> io.ocwatch.app.ui.TextArgs("公式测试", String(android.util.Base64.decode(raw, android.util.Base64.DEFAULT)))
            else -> raw
        }
        (application as App).pendingRoute.value = (if (name == "textb64") "text" else name) to arg
    }
}
