package io.ocwatch.app.ui

import kotlinx.coroutines.flow.first
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavHostController
import androidx.wear.compose.navigation.currentBackStackEntryAsState
import androidx.wear.compose.material3.AppScaffold
import androidx.compose.ui.platform.LocalView
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.foundation.edgeSwipeToDismiss
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import io.ocwatch.app.App
import io.ocwatch.app.data.Store

/** Navigation with in-memory arguments: detail screens receive live objects, not strings. */
class Nav(private val controller: NavHostController, private val saved: LinkedHashMap<String, String>) {
    private val args = HashMap<String, Any?>()
    private var seq = 0
    // Keys are unique to this process: a back stack restored after Android killed the app names keys this
    // map never had, and those screens are recognised as stale instead of picking up someone else's argument.
    private val run = java.lang.Long.toString(System.nanoTime() and 0xffffff, 36)

    fun go(route: String, arg: Any? = null, options: androidx.navigation.NavOptionsBuilder.() -> Unit = {}) {
        val key = "a$run-${seq++}"
        args[key] = arg
        // What the page is about also goes into saved state, in words: the app ends itself soon after it is left
        // (App.leave) and these pages come back. One too long for that is written to a file then (Kept). A page that
        // only makes sense with the one under it (a list to pick from, a question to confirm) is closed instead.
        if (NavCodec.long(arg)) saved[key] = NavCodec.FAR
        else NavCodec.encode(arg)?.let { saved[key] = if (it.length <= NavCodec.MAX_ONE) it else NavCodec.FAR }
        // The whole of it travels in one binder transaction when the app goes to the background: keep it small,
        // dropping the oldest screens' arguments first (those screens are then closed if ever restored).
        var total = saved.values.sumOf { it.length }
        val it = saved.entries.iterator()
        while (total > NavCodec.MAX_ALL && it.hasNext()) {
            val e = it.next()
            if (e.key == key) continue
            total -= e.value.length
            it.remove()
        }
        controller.navigate("$route/$key") { launchSingleTop = false; options() }
    }

    fun back() {
        controller.popBackStack()
    }

    /** Takes the page at [key] away once it is the one on the dial (it may be under another, seen only in a swipe). */
    suspend fun close(key: String?) {
        controller.currentBackStackEntryFlow.first { it.arguments?.getString("k") == key }
        controller.popBackStack()
    }

    /** Leaves [n] pages at once (one move, not one after another). */
    fun pop(n: Int) {
        repeat(n) { if (controller.previousBackStackEntry != null) controller.popBackStack() }
    }

    /**
     * [route] in place of the top [pops] pages, in ONE navigation (popping first and then going showed a few black
     * frames between the two moves).
     */
    fun replace(route: String, arg: Any? = null, pops: Int = 1) {
        val stack = controller.currentBackStack.value.filter { it.destination.route != null }
        val under = stack.getOrNull(stack.size - pops)?.takeIf { stack.size - pops >= 1 }
        if (under == null) { go(route, arg); return }
        val pattern = under.destination.route!!
        go(route, arg) { popUpTo(pattern) { inclusive = true } }
    }

    fun home() {
        var guard = 0
        while (controller.previousBackStackEntry != null && guard++ < 50) controller.popBackStack()
    }

    fun raw(key: String?): Any? {
        if (key == null) return null
        if (args.containsKey(key)) return args[key]
        val raw = saved[key] ?: return null
        val decoded = NavCodec.decode(if (raw == NavCodec.FAR) App.instance.kept.page(key) ?: return null else raw)
        if (decoded != null || raw == NavCodec.NOTHING) args[key] = decoded
        return decoded
    }

    /** Back after the app was ended, and nothing is left of what this page was about. */
    fun lost(key: String?): Boolean = when {
        key == null || key == "root" || args.containsKey(key) -> false
        else -> saved[key].let { it == null || (it != NavCodec.NOTHING && raw(key) == null) }
    }

    /** The arguments too long for the saved state, as text (Kept writes them to a file). */
    internal fun far(): Map<String, String> = saved.filterValues { it == NavCodec.FAR }.keys
        .mapNotNull { k -> ((if (args.containsKey(k)) NavCodec.encode(args[k]) else App.instance.kept.page(k)) ?: return@mapNotNull null).let { k to it } }.toMap()

    /** The pictures being marked anywhere on the way back, by id; null for one not looked at since the app started. */
    internal fun marking(): Map<String, MarkArgs?> = saved.filterValues { it.startsWith(NavCodec.MARK) }.map { (k, v) -> v.drop(1) to args[k] as? MarkArgs }.toMap()

    init { now = this }

    companion object {
        /** The app's one navigation, once it is there. */
        @Volatile internal var now: Nav? = null
    }

    /** A screen left the back stack for good: its argument (and whatever it holds) can go. */
    fun release(key: String?) {
        if (key != null) {
            args.remove(key)
            saved.remove(key)
            held.remove(key)
            cleanups.remove(key)?.forEach { runCatching { it() } }
        }
    }

    // Things a screen keeps for as long as its place in the navigation exists (not just while it is drawn: a screen
    // opened on top takes it out of composition), with what to do when that place is finally gone.
    private val held = HashMap<String, Any>()
    private val cleanups = HashMap<String, MutableList<() -> Unit>>()

    /** The object kept for the screen at [key], made by [create] the first time (and [onGone] run when it is released). */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> hold(key: String, create: () -> T, onGone: (T) -> Unit = {}): T =
        held[key] as? T ?: create().also { v ->
            held[key] = v
            cleanups.getOrPut(key) { ArrayList() }.add { onGone(v) }
        }

    /** The argument for a screen, or null when it is missing or of another type. */
    inline fun <reified A> arg(key: String?): A? = raw(key) as? A
}

/**
 * A place inside a conversation: what a page about one of its messages, tool calls or thoughts is written down as. The
 * thing itself is found again once the conversation is there ([Within]).
 */
internal data class InTalk(val session: String, val message: String, val index: Int = -1, val part: String = "")

/**
 * Screen arguments that can be written down as text and rebuilt after the app was ended: ids, paths, file and
 * terminal references, texts, places in a conversation, unsent messages (by their conversation; Kept has them).
 * Callbacks cannot; null for those.
 */
internal object NavCodec {
    const val MAX_ONE = 16_000 // characters for one screen's argument
    const val MAX_ALL = 120_000 // for all of them together
    const val NOTHING = "n" // a screen that needs no argument
    const val FAR = "@" // the argument is in Kept's file
    const val MARK = "K"

    /** Where in the conversations held a message or a part of one is (set by the app). */
    var placeOf: (Any) -> InTalk? = { null }

    private fun place(at: InTalk) = io.ocwatch.app.net.jsonOf("s" to at.session, "m" to at.message, "i" to at.index, "p" to at.part)

    /** Plainly too long for the saved state, told without writing it down first. */
    fun long(arg: Any?): Boolean = when (arg) {
        is TextArgs -> arg.text.length
        is CodeArgs -> arg.code.length
        is DiagramArgs -> arg.src.length
        else -> 0
    } > MAX_ONE

    fun encode(arg: Any?): String? = when (arg) {
        null -> NOTHING
        is ComposeArgs -> if (Drafts.holds(arg)) "C" + (arg.sessionId ?: "") else null
        is Draft -> Drafts.ownerOf(arg)?.let { "D$it" }
        is MarkArgs -> MARK + arg.id
        is io.ocwatch.app.data.Part -> placeOf(arg)?.let { "I" + place(it) }
        is io.ocwatch.app.data.Msg -> placeOf(arg)?.let { "I" + place(it) }
        is MessageArgs -> "I" + place(InTalk(arg.sessionId, arg.msg.id))
        is ThoughtArgs -> "I" + place(InTalk(arg.t.sessionId, arg.msgId, arg.index))
        is InTalk -> "I" + place(arg)
        is DiagramArgs -> "g" + io.ocwatch.app.net.jsonOf("t" to arg.src, "b" to arg.base, "a" to arg.art)
        is AgentUsageArgs -> "u" + io.ocwatch.app.net.jsonOf("a" to arg.agent, "l" to arg.label)
        is PriceArgs -> "m" + arg.model
        is Tree -> "w" + io.ocwatch.app.net.jsonOf("d" to arg.directory, "r" to arg.root, "b" to arg.branch, "f" to arg.files, "p" to arg.additions, "m" to arg.deletions, "s" to arg.sessions, "n" to arg.running, "g" to arg.git)
        is TableArgs -> "L" + kotlinx.serialization.json.JsonObject(mapOf(
            "b" to kotlinx.serialization.json.JsonPrimitive(arg.base),
            "r" to kotlinx.serialization.json.JsonArray(arg.rows.map { row -> kotlinx.serialization.json.JsonArray(row.map { kotlinx.serialization.json.JsonPrimitive(it) }) }),
        ))
        is List<*> -> if (arg.all { row -> row is List<*> && row.all { it is String } }) "T" + kotlinx.serialization.json.JsonArray(arg.map { row -> kotlinx.serialization.json.JsonArray((row as List<*>).map { kotlinx.serialization.json.JsonPrimitive(it as String) }) }) else null
        // Bounded by MAX_ONE in Nav.go: saved state travels through a binder transaction.
        is String -> "s$arg"
        is kotlinx.serialization.json.JsonObject -> "J$arg"
        is CodeArgs -> "c" + io.ocwatch.app.net.jsonOf("t" to arg.code, "l" to arg.lang, "b" to arg.base)
        is OpenArgs -> "o" + io.ocwatch.app.net.jsonOf("t" to arg.target, "b" to arg.baseDir, "g" to arg.copyOf, "k" to arg.link)
        is TermArgs -> "t" + io.ocwatch.app.net.jsonOf("p" to arg.ptyId, "n" to arg.title, "c" to arg.cols, "d" to arg.directory)
        is PagesArgs -> "p" + io.ocwatch.app.net.jsonOf("p" to arg.path, "d" to arg.digest, "n" to arg.pages, "s" to arg.start, "t" to arg.trim)
        is DocFind -> "f" + io.ocwatch.app.net.jsonOf("p" to arg.path, "d" to arg.digest, "q" to arg.query)
        is DiffArgs -> "d" + io.ocwatch.app.net.jsonOf("s" to arg.sessionId, "r" to arg.directory, "m" to arg.mode)
        is BrowseArgs -> if (arg.onPick == null) "b" + io.ocwatch.app.net.jsonOf("p" to arg.path, "k" to arg.pickDirectory) else null
        is TextArgs -> "x" + io.ocwatch.app.net.jsonOf("n" to arg.title, "t" to arg.text, "m" to arg.mono)
        is MediaArgs -> "M" + io.ocwatch.app.net.jsonOf("p" to arg.path, "n" to arg.title, "k" to arg.kind.name)
        else -> null
    }

    fun decode(s: String): Any? {
        if (s.isEmpty() || s == NOTHING) return null
        val body = s.substring(1)
        if (s[0] == 's') return body
        if (s[0] == 'C') return Drafts.known(body.ifEmpty { null })
        if (s[0] == 'D') return Drafts.known(body.ifEmpty { null })?.draft
        if (s[0] == 'K') return App.instance.kept.mark(body)
        if (s[0] == 'J') return runCatching { io.ocwatch.app.net.LenientJson.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject }.getOrNull()
        if (s[0] == 'T') return runCatching {
            (io.ocwatch.app.net.LenientJson.parseToJsonElement(body) as kotlinx.serialization.json.JsonArray).map { row -> (row as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content } }
        }.getOrNull()
        val o = runCatching { io.ocwatch.app.net.LenientJson.parseToJsonElement(body) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
        fun str(k: String) = (o[k] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
        return when (s[0]) {
            'o' -> OpenArgs(str("t") ?: return null, str("b"), str("g"), str("k") == "true")
            't' -> TermArgs(str("p") ?: return null, str("n") ?: "", str("c")?.toIntOrNull() ?: 0, str("d"))
            'p' -> PagesArgs(str("p") ?: return null, str("d") ?: "", str("n")?.toIntOrNull() ?: 1, str("s")?.toIntOrNull() ?: 1, str("t") == "true")
            'f' -> DocFind(str("p") ?: return null, str("d") ?: "", str("q") ?: "")
            'd' -> DiffArgs(str("s"), str("r"), str("m") ?: "working")
            'b' -> BrowseArgs(str("p") ?: return null, str("k") == "true")
            'c' -> CodeArgs(str("t") ?: return null, str("l") ?: "", str("b"))
            'L' -> TableArgs(
                (o["r"] as? kotlinx.serialization.json.JsonArray)?.map { row -> (row as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content } } ?: return null,
                str("b"),
            )
            'x' -> TextArgs(str("n") ?: "", str("t") ?: "", str("m") == "true")
            'I' -> InTalk(str("s") ?: return null, str("m") ?: return null, str("i")?.toIntOrNull() ?: -1, str("p") ?: "")
            'g' -> DiagramArgs(str("t") ?: return null, str("b"), str("a") == "true")
            'u' -> AgentUsageArgs(o["a"] as? kotlinx.serialization.json.JsonObject ?: return null, str("l") ?: "")
            'm' -> PriceArgs(o)
            'w' -> Tree(
                str("d") ?: return null, str("r") == "true", str("b") ?: "", str("f")?.toIntOrNull() ?: 0, str("p")?.toLongOrNull() ?: 0L, str("m")?.toLongOrNull() ?: 0L,
                str("s")?.toIntOrNull() ?: 0, str("n")?.toIntOrNull() ?: 0, str("g") == "true",
            )
            'M' -> MediaArgs(str("p") ?: return null, str("n") ?: "", runCatching { FileKind.valueOf(str("k") ?: "Video") }.getOrDefault(FileKind.Video))
            else -> null
        }
    }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("no nav") }

/** The navigation's swipe-to-go-back state (see [edgeBackOnly]). */
val LocalSwipeBox = staticCompositionLocalOf<androidx.wear.compose.foundation.SwipeToDismissBoxState?> { null }

/** On content that drags sideways itself, swiping back starts only at the left edge. */
@Composable
fun Modifier.edgeBackOnly(): Modifier {
    val box = LocalSwipeBox.current ?: return this
    return this.edgeSwipeToDismiss(box)
}
val LocalApp = staticCompositionLocalOf<App> { error("no app") }

/** Whether the page on top is one that shows no clock of its own (the app's clock stays away for it). */
object ClocklessPage {
    val routes = setOf("session", "window", "windows")
    var now by mutableStateOf(false)
}

@Composable
fun Root(app: App) {
    val ui = app.ui
    OcwTheme(ui.accent, ui.textScale) {
        CompositionLocalProvider(LocalApp provides app) {
            // The clock hides while an immersive screen's lock is away (see Chrome.kt): the dial is all content.
            AppScaffold(timeText = {
                // Pages that show no clock (a conversation and its windows) keep it away between them too: it used to
                // flash up for a frame each time one of them handed over to another (going back, swiping back).
                androidx.compose.animation.AnimatedVisibility(!Immersive.clockHidden && !ClocklessPage.now, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
                    androidx.wear.compose.material3.TimeText()
                }
            }) {
                Box(Modifier.fillMaxSize()) {
                    Gate(app) { Main(app) }
                    var toast by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(Unit) { app.store.toasts.collect { toast = it } }
                    ToastHost(toast) { toast = null }
                }
            }
        }
    }
}

@Composable
private fun Main(app: App) {
    val store = app.store
    val controller = rememberSwipeDismissableNavController()
    val top by controller.currentBackStackEntryAsState()
    ClocklessPage.now = top?.destination?.route?.substringBefore('/') in ClocklessPage.routes
    // Saved as a flat list: a Bundle hands any Map back as a plain HashMap, losing the order (and the type).
    val savedArgs = androidx.compose.runtime.saveable.rememberSaveable(
        saver = androidx.compose.runtime.saveable.Saver<LinkedHashMap<String, String>, Any>(
            save = { m -> ArrayList<String>(m.size * 2).apply { m.forEach { (k, v) -> add(k); add(v) } } },
            // Also reads the plain map an earlier version saved, rather than failing on it.
            restore = { v ->
                LinkedHashMap<String, String>().apply {
                    when (v) {
                        is List<*> -> for (i in 0 until v.size - 1 step 2) { val k = v[i]; val x = v[i + 1]; if (k is String && x is String) put(k, x) }
                        is Map<*, *> -> v.forEach { (k, x) -> if (k is String && x is String) put(k, x) }
                    }
                }
            },
        ),
    ) { LinkedHashMap<String, String>() }
    val nav = remember(controller) { Nav(controller, savedArgs) }
    val ctx = LocalContext.current

    DisposableEffect(Unit) {
        store.connect()
        onDispose { }
    }
    LaunchedEffect(Unit) {
        store.alerts.collect { a ->
            when (a) {
                is Store.Alert.Permission, is Store.Alert.Form -> Haptics.attention(ctx)
                is Store.Alert.Finished -> if (a.outcome == "succeeded") Haptics.done(ctx) else Haptics.fail(ctx)
                is Store.Alert.Settled -> Unit
            }
        }
    }
    val view = LocalView.current
    val awake = app.ui.keepAwake && store.busy.isNotEmpty()
    DisposableEffect(awake) {
        ScreenAwake.hold(view, "busy", awake)
        onDispose { ScreenAwake.hold(view, "busy", false) }
    }

    LaunchedEffect(app.pendingRoute.value) {
        val (route, arg) = app.pendingRoute.value ?: return@LaunchedEffect
        app.pendingRoute.value = null
        nav.home()
        if (route != "home" && Routes.containsKey(route)) nav.go(route, arg)
    }

    // Selecting text anywhere shows "问问 OpenCode" (instead of the system copy menu), which quotes it in a new message.
    val askToolbar = remember { AskToolbar() }
    // Shared with screens that drag sideways themselves (a live window, a zoomed picture): there, swiping back
    // starts only at the left edge, so a drag in the middle is theirs.
    val swipeBox = androidx.wear.compose.foundation.rememberSwipeToDismissBoxState()
    val beat = remember { Beat() }
    BeatRunner(beat)
    CompositionLocalProvider(
        LocalSwipeBox provides swipeBox, LocalBeat provides beat,
        LocalNav provides nav, LocalLinks provides { target -> openLink(app, nav, target, app.ui.directory.ifEmpty { null }) }, LocalLinkQuote provides { target -> quoteLink(app, target, app.ui.directory.ifEmpty { null }) },
        androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider provides askToolbar, LocalAskToolbar provides askToolbar,
        // Selection kept quiet: neutral grey handles, a soft highlight (the handles' size is fixed by Compose).
        androidx.compose.foundation.text.selection.LocalTextSelectionColors provides androidx.compose.foundation.text.selection.TextSelectionColors(
            handleColor = androidx.compose.ui.graphics.Color(0x808A8A93), backgroundColor = T.c.accent.copy(alpha = 0.28f),
        ),
    ) {
      // A controller's stick and d-pad (or a keyboard's arrows) step through the screen's items in order — the round
      // lists are one column, so up/down is previous/next — and the item stepped to comes into view. A selects it.
      val focus = androidx.compose.ui.platform.LocalFocusManager.current
      Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
          if (e.type != androidx.compose.ui.input.key.KeyEventType.KeyDown) return@onPreviewKeyEvent false
          val dir = when (e.key) {
              androidx.compose.ui.input.key.Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Next
              androidx.compose.ui.input.key.Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Previous
              androidx.compose.ui.input.key.Key.DirectionRight -> androidx.compose.ui.focus.FocusDirection.Right
              androidx.compose.ui.input.key.Key.DirectionLeft -> androidx.compose.ui.focus.FocusDirection.Left
              else -> return@onPreviewKeyEvent false
          }
          focus.moveFocus(dir) || (dir == androidx.compose.ui.focus.FocusDirection.Right && focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Next)) ||
              (dir == androidx.compose.ui.focus.FocusDirection.Left && focus.moveFocus(androidx.compose.ui.focus.FocusDirection.Previous))
      }) {
        SwipeDismissableNavHost(
            navController = controller, startDestination = "home/root",
            state = androidx.wear.compose.navigation.rememberSwipeDismissableNavHostState(swipeBox),
        ) {
            composable("home/{k}") { Home() }
            for ((route, screen) in Routes) {
                composable("$route/{k}") { entry ->
                    val k = entry.arguments?.getString("k")
                    remember(entry) {
                        entry.lifecycle.addObserver(androidx.lifecycle.LifecycleEventObserver { _, e ->
                            if (e == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) nav.release(k)
                        })
                    }
                    // Restored after the app was ended, and nothing is left of what it was about: back to the page under it.
                    if (nav.lost(k)) LaunchedEffect(k) { nav.close(k) } else screen(k)
                }
            }
        }
        // Quotes gather in the conversation's unsent message (the same one Reply and ✎ use).
        // "问问" gathers the quote and stays on the page, so the wearer can keep reading and picking; the capsule
        // at the top ("↪ n · 去问") opens the message when they are ready.
        AskCapsule(askToolbar, sourceOf = { controller.currentBackStackEntry?.id }) { q ->
            val draft = AskState.gather(store.lastSessionId, app.ui.directory)
            // The same words quoted again are recorded once.
            store.toast(if (draft.draft.addQuote(q)) "Quoted" else "Already quoted")
        }
        GatheredCapsule { draft ->
            draft.prompted = draft.draft.text.isNotEmpty()
            nav.go("compose", draft)
        }
      }
    }
}

/**
 * A page about something inside a conversation: shown at once when it was opened from there; after the app was ended
 * the conversation is read again first and the thing looked for in it ([find]). Gone from there, the page goes too.
 */
@Composable
private fun <A : Any> Within(k: String?, live: (Any?) -> A?, find: (io.ocwatch.app.data.Transcript, InTalk) -> A?, show: @Composable (A) -> Unit) {
    val nav = LocalNav.current
    val store = LocalApp.current.store
    val arg = nav.raw(k)
    val at = arg as? InTalk
    val t = remember(at) { at?.let { store.transcript(it.session) } }
    if (t != null) OnDial(t)
    val found = remember(at) { androidx.compose.runtime.derivedStateOf { if (t != null) find(t, at!!) else null } }.value
    val it = live(arg) ?: found
    when {
        // One place to show it from, however it was come by: what the page itself keeps (where it was scrolled to) is kept by it.
        it != null -> show(it)
        t == null -> LaunchedEffect(k) { nav.close(k) }
        t.error.isNotEmpty() -> Centered(Ic.Warn, "Not here any more", t.error, action = "Back", onAction = { nav.back() })
        t.loaded && !t.stale -> LaunchedEffect(at) { nav.close(k) }
        else -> Centered(title = "", busy = true)
    }
}

/** route name -> screen taking the argument key. */
val Routes: Map<String, @Composable (String?) -> Unit> = mapOf(
    "session" to { k -> SessionScreen(LocalNav.current.arg<String>(k) ?: "") },
    "window" to { k -> WindowScreen(LocalNav.current.arg<String>(k) ?: "") },
    "compose" to { k -> LocalNav.current.arg<ComposeArgs>(k)?.let { ComposeScreen(it) } },
    "composeMore" to { k -> LocalNav.current.arg<ComposeMore>(k)?.let { ComposeMoreScreen(it) } },
    "sessionMenu" to { k -> SessionMenu(LocalNav.current.arg<String>(k) ?: "") },
    "models" to { k -> ModelsScreen(LocalNav.current.arg<Any>(k)) },
    "agents" to { k -> AgentsScreen(LocalNav.current.arg<Any>(k)) },
    "variants" to { k -> LocalNav.current.arg<VariantArgs>(k)?.let { VariantsScreen(it) } },
    "commands" to { k -> LocalNav.current.arg<Draft>(k)?.let { CommandsScreen(it) } },
    "attach" to { k -> LocalNav.current.arg<Draft>(k)?.let { AttachScreen(it) } },
    "directories" to { k -> DirectoriesScreen(LocalNav.current.arg<Any>(k)) },
    "browse" to { k -> BrowseScreen(LocalNav.current.arg<BrowseArgs>(k) ?: BrowseArgs("")) },
    "search" to { _ -> SearchScreen() },
    "tool" to { k ->
        Within(k, { it as? io.ocwatch.app.data.Part }, { t, at ->
            t.find(at.message)?.parts?.let { all -> all.firstOrNull { it.kind == "tool" && at.part.isNotEmpty() && it.id == at.part } ?: all.getOrNull(at.index)?.takeIf { it.kind == "tool" } }
        }) { ToolScreen(it) }
    },
    "thought" to { k ->
        Within(k, { it as? ThoughtArgs }, { t, at -> t.find(at.message)?.parts?.getOrNull(at.index)?.takeIf { it.kind == "reasoning" }?.let { ThoughtArgs(t, at.message, at.index, it) } }) { ThoughtScreen(it) }
    },
    "note" to { k -> Within(k, { it as? io.ocwatch.app.data.Msg }, { t, at -> t.find(at.message) }) { NoteScreen(it) } },
    "message" to { k -> Within(k, { it as? MessageArgs }, { t, at -> t.find(at.message)?.let { MessageArgs(at.session, it) } }) { MessageScreen(it) } },
    "image" to { k -> ImageScreen(LocalNav.current.arg<String>(k) ?: "") },
    "media" to { k -> LocalNav.current.arg<MediaArgs>(k)?.let { MediaScreen(it) } },
    "pages" to { k -> LocalNav.current.arg<PagesArgs>(k)?.let { PagesScreen(it) } },
    "mark" to { k -> LocalNav.current.arg<MarkArgs>(k)?.let { MarkScreen(it) } },
    "workbench" to { k -> WorkbenchScreen(LocalNav.current.arg<String>(k)) },
    "wbFiles" to { k -> WbFilesScreen(LocalNav.current.arg<String>(k) ?: "") },
    "open" to { k ->
        val nav = LocalNav.current
        (nav.arg<OpenArgs>(k) ?: nav.arg<String>(k)?.let { OpenArgs(it) })?.let {
            androidx.compose.runtime.CompositionLocalProvider(LocalOpenCopyOf provides it.copyOf) { OpenScreen(it) }
        }
    },
    "docText" to { k -> LocalNav.current.arg<DocFind>(k)?.let { DocTextScreen(it) } },
    "docFind" to { k -> LocalNav.current.arg<DocFind>(k)?.let { DocFindScreen(it) } },
    "apps" to { k -> AppsScreen(LocalNav.current.arg<String>(k) ?: "") },
    "appsEdit" to { k -> AppsEditScreen(LocalNav.current.arg<String>(k) ?: "") },
    "devices" to { _ -> DevicesScreen() },
    "device" to { k -> LocalNav.current.arg<String>(k)?.let { DeviceScreen(it) } },
    // Debug builds only: screens built from made-up content, for looking at them while they are worked on.
    "demo" to { k -> DemoScreen(LocalNav.current.arg<String>(k) ?: "", k ?: "") },
    // Debug builds only (tests): the key pad of a window by itself; a release build has no such way in from outside.
    "keypad" to { k ->
        val nav = LocalNav.current
        if (io.ocwatch.app.BuildConfig.DEBUG) nav.arg<String>(k)?.let { KeyPad(cardId = it, program = "", title = "", window = 0L, onClose = { nav.back() }, act = { }) }
    },
    "card" to { k -> LocalNav.current.arg<String>(k)?.let { CardScreen(it) } },
    "cardClose" to { k -> LocalNav.current.arg<CardClose>(k)?.let { CardCloseScreen(it) } },
    "quitConfirm" to { k -> LocalNav.current.arg<QuitAsk>(k)?.let { QuitConfirmScreen(it) } },
    "web" to { k -> LocalNav.current.arg<String>(k)?.let { WebScreen(it, k) } },
    "reader" to { k -> LocalNav.current.arg<String>(k)?.let { WebReaderScreen(it) } },
    "explainer" to { k -> LocalNav.current.arg<String>(k)?.let { ExplainerScreen(it) } },
    "code" to { k -> LocalNav.current.arg<CodeArgs>(k)?.let { CodeScreen(it) } },
    "diagram" to { k -> LocalNav.current.arg<DiagramArgs>(k)?.let { DiagramScreen(it) } },
    "table" to { k ->
        when (val a = LocalNav.current.arg<Any>(k)) {
            is TableArgs -> TableScreen(a)
            is List<*> -> @Suppress("UNCHECKED_CAST") TableScreen(TableArgs(a as List<List<String>>))
            else -> Unit
        }
    },
    "text" to { k -> LocalNav.current.arg<TextArgs>(k)?.let { TextScreen(it) } },
    "patch" to { k -> LocalNav.current.arg<TextArgs>(k)?.let { PatchScreen(it) } },
    "queue" to { k -> QueueScreen(LocalNav.current.arg<String>(k) ?: "") },
    "context" to { k -> ContextScreen(LocalNav.current.arg<String>(k) ?: "") },
    "timeline" to { k -> TimelineScreen(LocalNav.current.arg<String>(k) ?: "") },
    "diff" to { k -> DiffScreen(LocalNav.current.arg<DiffArgs>(k) ?: DiffArgs()) },
    "running" to { k -> RunningScreen(LocalNav.current.arg<String>(k) ?: "") },
    "shell" to { k -> LocalNav.current.arg<kotlinx.serialization.json.JsonObject>(k)?.let { ShellScreen(it) } },
    "goal" to { k -> GoalScreen(LocalNav.current.arg<String>(k) ?: "") },
    "terminal" to { k ->
        val nav = LocalNav.current
        (nav.arg<TermArgs>(k) ?: nav.arg<String>(k)?.let { TermArgs(it, "Terminal") })?.let { TerminalScreen(it) }
    },
    "computer" to { _ -> ComputerScreen() },
    "hub" to { _ -> HubScreen() },
    "mcp" to { _ -> McpScreen() },
    "saved" to { _ -> SavedPermissionsScreen() },
    "stats" to { _ -> StatsScreen() },
    "usageDay" to { k -> UsageDayScreen(LocalNav.current.arg<String>(k) ?: "") },
    "prices" to { _ -> PricesScreen() },
    "usageAgent" to { k -> val nav = LocalNav.current; nav.arg<AgentUsageArgs>(k)?.let { AgentUsageScreen(it) } ?: LaunchedEffect(k) { nav.back() } },
    "price" to { k -> val nav = LocalNav.current; nav.arg<PriceArgs>(k)?.let { PriceScreen(it) } ?: LaunchedEffect(k) { nav.back() } },
    "worktrees" to { _ -> WorktreesScreen() },
    "worktree" to { k -> val nav = LocalNav.current; nav.arg<Tree>(k)?.let { WorktreeScreen(it) } ?: LaunchedEffect(k) { nav.back() } },
    "controls" to { _ -> ControlsScreen() },
    "modelRef" to { k -> LocalNav.current.arg<ModelRefArgs>(k)?.let { ModelRefScreen(it) } },
    "settings" to { _ -> SettingsScreen() },
    "connection" to { _ -> val nav = LocalNav.current; ConnectionOptions(LocalApp.current, onKeep = { nav.back() }) { nav.home() } },
)
