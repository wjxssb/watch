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
