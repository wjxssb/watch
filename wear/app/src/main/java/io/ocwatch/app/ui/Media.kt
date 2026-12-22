package io.ocwatch.app.ui

import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.App
import io.ocwatch.app.net.ApiException
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

// ------------------------------------------------------------------ what a file is

/** What a file in a conversation is, which decides how it is shown and what opens it. */
enum class FileKind { Image, Video, Audio, Doc }

private val VIDEO_EXT = setOf("mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "mpg", "mpeg", "ts", "3gp", "ogv")
private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "wma", "amr", "aiff", "aif", "mka")

/** The kind of a file, by its type where there is one and by its name otherwise. */
fun fileKindOf(uri: String, mime: String = ""): FileKind = when {
    mime.startsWith("image/") -> FileKind.Image
    mime.startsWith("video/") -> FileKind.Video
    mime.startsWith("audio/") -> FileKind.Audio
    uri.startsWith("data:image/") -> FileKind.Image
    uri.startsWith("data:video/") -> FileKind.Video
    uri.startsWith("data:audio/") -> FileKind.Audio
    // A type that says what it is has the last word: a TypeScript file is text whose name ends in .ts, which is
    // also the name of a transport stream (Codex on #1, round 5).
    mime.startsWith("text/") || mime == "application/json" || mime == "application/typescript" || mime == "application/javascript" -> FileKind.Doc
    else -> {
        val ext = uri.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        when {
            ext in VIDEO_EXT -> FileKind.Video
            ext in AUDIO_EXT -> FileKind.Audio
            isImageUri(uri, mime) -> FileKind.Image
            else -> FileKind.Doc
        }
    }
}

/** A length as a watch shows it: 0:42, 7:05, 1:02:30. Nothing for a length that is not known ([zero] shows 0:00). */
fun clockOf(seconds: Double, zero: Boolean = false): String {
    if (seconds <= 0) return if (zero) "0:00" else ""
    val total = seconds.toLong()
    val s = total % 60
    val m = (total / 60) % 60
    val h = total / 3600
    return if (h > 0) String.format(java.util.Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(java.util.Locale.ROOT, "%d:%02d", m, s)
}

/** A moment as a mark names it: 0:12.4 — the tenth is what tells one frame from the next. */
fun stampOf(seconds: Double): String {
    val safe = seconds.coerceAtLeast(0.0)
    val whole = kotlin.math.floor(safe)
    val tenth = kotlin.math.floor((safe - whole) * 10).toInt().coerceIn(0, 9)
    return clockOf(whole, zero = true) + "." + tenth
}

/**
 * The picture of one moment, from the file itself: a film's own frame, or the sound around it drawn as a wave.
 * [version] names the bytes it is of, so a recording written again at the same path is not answered out of the
 * picture cache with the frame of the one before it (Codex on #1, round 2).
 */
fun mediaFrame(path: String, seconds: Double, size: Int = 640, version: String = ""): String =
    // Locale.ROOT: on a watch set to a language that writes 12,45 the PC would be sent a moment it cannot read,
    // and every mark would fail with a 400 (Codex on #1).
    "gw:/watch/media?op=frame&t=" + String.format(java.util.Locale.ROOT, "%.2f", seconds.coerceAtLeast(0.0)) +
        "&size=$size" + (if (version.isEmpty()) "" else "&v=" + pctEncode(version)) + "&path=" + pctEncode(path)

// ------------------------------------------------------------------ what the PC says about it

/** What the PC says a recording is (gateway `/watch/media?op=info`). */
class MediaInfo(val json: JsonObject) {
    val video: Boolean get() = json["video"].bool
    val audio: Boolean get() = json["audio"].bool
    val seconds: Double get() = json["seconds"].double
    val width: Int get() = json["width"].long.toInt()
    val height: Int get() = json["height"].long.toInt()
    val bytes: Long get() = json["bytes"].long
    val name: String get() = json["name"].text
    /** Why it cannot be played here ("too_long"), empty when it can. */
    val refused: String get() = json["refused"].text
    /** Which bytes these are (the PC's inode, size and time): another version is another recording. */
    val version: String get() = json["version"].text
}

private const val UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~"

/** A value for a query, percent-encoded: a space is %20, never "+", so a path arrives as it was written. */
fun pctEncode(s: String): String = buildString {
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt().toChar()
        if (b > 0 && UNRESERVED.indexOf(c) >= 0) append(c) else append('%').append("%02X".format(b))
    }
}

/** The still of a recording (a film's frame, a voice note's wave) as a picture the watch can load. */
fun mediaPoster(path: String, size: Int = 420, version: String = ""): String =
    "gw:/watch/media?op=poster&size=$size" + (if (version.isEmpty()) "" else "&v=" + pctEncode(version)) + "&path=" + pctEncode(path)

private class Remembered(val info: MediaInfo, val at: Long)

/** How long what the PC said about a recording is taken as still true: a file written again keeps its path. */
private const val INFO_FRESH_MS = 15_000L

private val mediaInfos = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, Remembered>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Remembered>?) = size > 64
}).also { io.ocwatch.app.Spare.add { it.clear() } }

suspend fun mediaInfo(app: App, path: String): MediaInfo? {
    val now = android.os.SystemClock.elapsedRealtime()
    mediaInfos[path]?.let { if (now - it.at < INFO_FRESH_MS) return it.info }
    val j = runCatching { app.api.get("/watch/media", mapOf("op" to "info", "path" to path)).obj }.getOrNull() ?: return null
    return MediaInfo(j).also { mediaInfos[path] = Remembered(it, now) }
}

// ------------------------------------------------------------------ the copy on the watch

/** Playable copies kept on the watch; the oldest go when they take more than this. */
private const val MEDIA_CACHE_BYTES = 192L * 1024 * 1024

private fun mediaDir(ctx: android.content.Context) = java.io.File(ctx.cacheDir, "media").apply { mkdirs() }

private fun pruneMedia(dir: java.io.File, keep: java.io.File) {
    val files = dir.listFiles()?.sortedBy { it.lastModified() } ?: return
    var total = files.sumOf { it.length() }
    for (f in files) {
        if (total <= MEDIA_CACHE_BYTES) return
        if (f == keep) continue
        total -= f.length()
        f.delete()
    }
}

/**
 * The recording at [path], playable, on the watch's own storage: the PC makes one small copy of it and it is
 * saved here once. [onProgress] follows the download (0..1, or -1 while the PC is still making the copy).
 */
suspend fun mediaFile(app: App, path: String, onProgress: (Float) -> Unit): java.io.File = withContext(Dispatchers.IO) {
    val ctx = app.applicationContext
    val dir = mediaDir(ctx)
    // Which bytes this is a copy of, as the PC says now: a recording written again at the same path is another
    // recording, and playing the old copy of it would show the wearer something that is no longer there — and the
    // frame they then mark would come from the new one (Codex on #1).
    val info = mediaInfo(app, path)
    val key = sha256Hex(path + "\u0000" + (info?.version ?: "")).take(24)
    val known = dir.listFiles()?.firstOrNull { it.name.startsWith(key) && !it.name.endsWith(".part") }
    if (known != null && known.length() > 0) {
        known.setLastModified(System.currentTimeMillis())
        return@withContext known
    }
    val out = java.io.File(dir, key + if (info?.video != false) ".mp4" else ".m4a")
    onProgress(-1f)
    io.ocwatch.app.Held.during {
        app.api.download("/watch/media", mapOf("op" to "play", "size" to "540", "path" to path), out) { done, total ->
            onProgress(if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
        }
    }
    pruneMedia(dir, out)
    out
}

// ------------------------------------------------------------------ the player

/** The glass a key or a label sits on when it is over a picture: dark enough to read against any frame. */
private val OVER_GLASS = Color(0xE0101014)

/** A recording to play: the file on the PC, and what to call it on screen. */
class MediaArgs(val path: String, val title: String = "", val kind: FileKind = FileKind.Video)

/**
 * A recording from the conversation, played on the watch. The PC makes one small copy, the watch saves it and
 * plays it with its own decoder, so the sound comes out of the watch and it can be moved about freely.
 *
 * The dial is all picture (a voice note shows its wave instead); the rim is where it has got to; a tap brings
 * the keys up or puts them away, and they go by themselves while it runs.
 */
@Composable
fun MediaScreen(args: MediaArgs) {
    NoClock() // the recording gets the whole dial; the clock used to sit on top of its name
    val app = LocalApp.current
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val view = LocalView.current
    var info by remember(args.path) { mutableStateOf<MediaInfo?>(null) }
    var file by remember(args.path) { mutableStateOf<java.io.File?>(null) }
    var progress by remember(args.path) { mutableStateOf(-1f) }
    var error by remember(args.path) { mutableStateOf("") }
    var refused by remember(args.path) { mutableStateOf("") }

    LaunchedEffect(args.path) {
        val i = mediaInfo(app, args.path)
        info = i
        if (i == null) { error = "This file will not open"; return@LaunchedEffect }
        if (i.refused.isNotEmpty()) { refused = i.refused; return@LaunchedEffect }
        try {
            file = mediaFile(app, args.path) { progress = it }
        } catch (e: ApiException) {
            if (e.code == "too_long") refused = "too_long" else error = app.store.describe(e)
        } catch (e: Exception) {
            error = app.store.describe(e)
        }
    }

    val name = args.title.ifEmpty { info?.name ?: displayName(args.path) }
    val quote = { Haptics.click(ctx); quoteMedia(app, args.path, name) }
    // Long-press holds everywhere this recording is: while it waits, while it plays, and on the note that it is
    // too long to play here — a wearer who cannot watch it here can still ask about it.
    val held = Modifier.fillMaxSize().pointerInput(args.path) { detectTapGestures(onLongPress = { quote() }) }
    when {
        error.isNotEmpty() -> Box(held) {
            Centered(Ic.Warn, name, error, action = "Open it on the PC's screen", onAction = { openOnPc(app, args.path) })
        }
        refused.isNotEmpty() -> Box(held) {
            Centered(
                Ic.Play, name,
                listOf(clockOf(info?.seconds ?: 0.0), "Too long for the watch").filter { it.isNotEmpty() }.joinToString(" · "),
                action = "Open it on the PC's screen", onAction = { openOnPc(app, args.path); nav.back() },
            )
        }
        file == null -> Box(held) { PreparingMedia(args, info, progress) }
        else -> Player(args, info, file!!, name, view, ctx, quote)
    }
}

/** While the PC makes the copy and it travels: its still behind, the rim filling as it comes. */
@Composable
private fun PreparingMedia(args: MediaArgs, info: MediaInfo?, progress: Float) {
    Box(Modifier.fillMaxSize().background(T.c.bg), contentAlignment = Alignment.Center) {
        if (info != null) RemoteImage(
            mediaPoster(args.path, 480, info.version), Modifier.fillMaxSize().padding(26.dp).clip(RoundedCornerShape(18.dp)),
            size = 480, scale = androidx.compose.ui.layout.ContentScale.Crop, interactive = false,
        )
        Box(Modifier.fillMaxSize().background(T.c.bg.copy(alpha = 0.66f)))
        Bezel(progress = progress.coerceAtLeast(0f), busy = progress < 0f)
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            IconDisc(if (info?.video == false) Ic.Volume else Ic.Play, T.c.accent, size = 44.dp)
            Spacer(Modifier.height(7.dp))
            Text(
                if (progress < 0f) "The PC is getting it ready" else "${(progress * 100).toInt()}%",
                style = T.t.title, color = T.c.text, textAlign = TextAlign.Center,
            )
            if (info != null && info.seconds > 0) Text(clockOf(info.seconds), style = T.t.tiny, color = T.c.muted)
        }
    }
}

@Composable
private fun Player(args: MediaArgs, info: MediaInfo?, file: java.io.File, name: String, view: android.view.View, ctx: android.content.Context, quote: () -> Unit) {
    val player = remember(file) { MediaPlayer() }
    var ready by remember(file) { mutableStateOf(false) }
    var playing by remember(file) { mutableStateOf(false) }
    // Where it stands is kept: back on it (from marking a moment, or after the app was away) it is there, stopped.
    var position by androidx.compose.runtime.saveable.rememberSaveable(file.path) { mutableLongStateOf(0L) }
    var begun by androidx.compose.runtime.saveable.rememberSaveable(file.path) { mutableStateOf(false) }
    var duration by remember(file) { mutableLongStateOf(((info?.seconds ?: 0.0) * 1000).toLong()) }
    var surface by remember(file) { mutableStateOf<android.view.Surface?>(null) }
    var keysAt by remember(file) { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
    val video = info?.video != false
    // The keys go out of the way of a film that is running; a recording of sound has nothing to look at, so
    // they stay.
    val keys = !video || !playing || android.os.SystemClock.uptimeMillis() - keysAt < 3200

    DisposableEffect(file) {
        player.setAudioAttributes(
            android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE).build(),
        )
        runCatching {
            player.setDataSource(file.path)
            player.setOnPreparedListener {
                duration = it.duration.toLong()
                if (begun) it.seekTo(position.coerceIn(0, duration).toInt())
                ready = true
                if (!begun) { it.start(); playing = true; begun = true }
            }
            player.setOnCompletionListener { playing = false; position = duration }
            player.prepareAsync()
        }
        onDispose { runCatching { player.release() } }
    }
    // Leaving the app (Home, the watch face) stops the picture and the sound: the screen going away does not
    // take the composition with it, so it used to play on in the background and come back further along
    // (Codex on #1). What was playing is not resumed by itself: the wearer presses play.
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(owner, ready) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP && ready) {
                runCatching { if (player.isPlaying) { player.pause(); playing = false } }
            }
        }
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch) }
    }
    // A film holds the screen on while it runs; sound alone does not need the dial lit. Held by name, so the
    // conversation's own hold letting go does not put the film out (Codex on #1, round 5).
    DisposableEffect(playing && video) {
        ScreenAwake.hold(view, "player", playing && video)
        onDispose { ScreenAwake.hold(view, "player", false) }
    }
    LaunchedEffect(surface, ready) { if (video && surface != null) runCatching { player.setSurface(surface) } }
    LaunchedEffect(ready, playing) {
        while (isActive && ready) {
            runCatching { position = player.currentPosition.toLong() }
            delay(180)
        }
    }

    fun toggle() {
        keysAt = android.os.SystemClock.uptimeMillis()
        if (!ready) return
        Haptics.tick(ctx)
        if (player.isPlaying) { player.pause(); playing = false } else { player.start(); playing = true }
    }
    val app = LocalApp.current
    val nav = LocalNav.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var marking by remember(file) { mutableStateOf(false) }
    /**
     * The moment it is stopped at, marked up for the agent: the frame comes from the file on the PC, not from the
     * small copy being played, so what is circled is the sharpest the recording has. The mark screen then sends
     * the picture with the recording's name and that moment in words, and the file's path under them.
     */
    fun markMoment() {
        if (marking || !ready) return
        marking = true
        val at = position / 1000.0
        scope.launch {
            try {
                val still = loadPicture(app, mediaFrame(args.path, at, 720, info?.version ?: ""), 720)?.still
                if (still == null) app.store.toast("No picture at this moment")
                else nav.go("mark", MarkArgs(still, "$name at ${stampOf(at)}", app.store.lastSessionId, source = args.path))
            } finally {
                marking = false
            }
        }
    }
    fun seekBy(ms: Long) {
        keysAt = android.os.SystemClock.uptimeMillis()
        if (!ready) return
        Haptics.tick(ctx)
        player.seekTo((position + ms).coerceIn(0, duration).toInt())
        position = (position + ms).coerceIn(0, duration)
    }

    val controls: @Composable (Boolean) -> Unit = { over ->
        // Over a running film the keys sit on a picture that can be any colour at all: the glass under them is
        // dark enough that the words stay readable on a white frame as well as a black one (looked at 2026-12-03).
        val quiet = if (over) OVER_GLASS else T.c.surfaceHi
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RoundAction(Ic.Undo, size = 38.dp, description = "Back 10 s", container = quiet) { seekBy(-10_000) }
                RoundAction(
                    if (playing) Ic.Pause else Ic.Play, size = 58.dp,
                    description = if (playing) "Pause" else "Play", container = T.c.accent, tint = T.c.onAccent,
                ) { toggle() }
                RoundAction(Ic.Redo, size = 38.dp, description = "On 10 s", container = quiet) { seekBy(10_000) }
            }
            Spacer(Modifier.height(8.dp))
            Text(
                clockOf(position / 1000.0, zero = true) + " / " + clockOf(duration / 1000.0, zero = true),
                style = T.t.tiny, color = T.c.text,
                modifier = if (over) Modifier.clip(CircleShape).background(OVER_GLASS).padding(horizontal = 8.dp, vertical = 2.dp) else Modifier,
            )
            // Stopped: the moment can be marked up and asked about. A film that is running has nothing to point at yet.
            if (ready && !playing) {
                Spacer(Modifier.height(7.dp))
                Row(
                    Modifier.clip(CircleShape).background(if (over) OVER_GLASS else T.c.surfaceHi)
                        .clickable { Haptics.click(ctx); markMoment() }
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Ic.Pencil, null, Modifier.size(12.dp), tint = T.c.accent)
                    Spacer(Modifier.width(5.dp))
                    Text(if (marking) "Taking the picture…" else "Mark this moment", style = T.t.tiny, color = T.c.text, maxLines = 1)
                }
            }
        }
    }
    Box(
        Modifier.fillMaxSize().background(T.c.bg)
            // a tap brings the keys back; holding it quotes the recording into the next message
            .combinedClickable(
                remember { MutableInteractionSource() }, null,
                onLongClick = quote,
            ) { keysAt = android.os.SystemClock.uptimeMillis() },
        contentAlignment = Alignment.Center,
    ) {
        if (video) {
            val ratio = if (info != null && info.width > 0 && info.height > 0) info.width.toFloat() / info.height else 16f / 9f
            AndroidView(
                factory = { c ->
                    SurfaceView(c).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) { surface = h.surface }
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) { surface = h.surface }
                            override fun surfaceDestroyed(h: SurfaceHolder) { surface = null }
                        })
                    }
                },
                modifier = if (ratio >= 1f) Modifier.fillMaxWidth().aspectRatio(ratio) else Modifier.fillMaxHeight().aspectRatio(ratio),
            )
            // The keys over the picture, out of the way while it runs.
            androidx.compose.animation.AnimatedVisibility(
                keys, enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut(),
                modifier = Modifier.align(Alignment.Center),
            ) { controls(true) }
        } else {
            // A recording of sound has nothing to look at: its name, its own wave, and the keys, one under the
            // other, as one block in the middle of the dial. Kept short, so the name is not pushed into the
            // curve at the top and the keys are not pushed into it at the bottom (looked at 2026-12-03).
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(name, style = T.t.small, color = T.c.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                Spacer(Modifier.height(7.dp))
                RemoteImage(
                    mediaPoster(args.path, 480, info?.version ?: ""), Modifier.fillMaxWidth().height(26.dp), size = 480,
                    scale = androidx.compose.ui.layout.ContentScale.FillBounds, interactive = false,
                )
                Spacer(Modifier.height(9.dp))
                controls(false)
            }
        }
        // Where it has got to, on the rim: nothing of the picture is given up for a bar.
        Bezel(progress = if (duration > 0) position.toFloat() / duration else 0f, busy = !ready, track = true)
    }
}

/** Opens the file on the PC's own screen, in the program that belongs to it. */
/**
 * Long-press on a recording — its card in the conversation, the player, or the note that it is too long to play
 * here: the file itself joins the message being gathered, so the next question can be about it. The same gesture
 * and the same words as a long-press on any other file.
 */
fun quoteMedia(app: App, path: String, name: String = "") {
    val draft = AskState.gather(app.store.lastSessionId, app.ui.directory)
    app.store.toast(if (draft.draft.addFile(path)) "Quoted " + name.ifEmpty { displayName(path) } else "Already quoted")
}

fun openOnPc(app: App, path: String) {
    app.store.act("Open on the PC") {
        app.api.post("/watch/open", io.ocwatch.app.net.jsonOf("target" to path))
        app.store.toast("Opened on the PC")
    }
}
