package io.ocwatch.app.net

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A window of the PC's agent screen, live (the gateway's /watch/live): its picture as H.264 into a [Surface], its sound
 * as Opus out of the watch's speaker (or earbuds). Both are decoded by the watch's media hardware, so a playing video
 * costs little; the PC sends only frames that changed, and only the part of the window the dial shows, at the dial's
 * size ([requestVideo]).
 *
 * State for the screen ([window], [shown], ...) is written on the main thread. Decoding runs on two threads of its own.
 */
class LiveStream(context: Context, private val api: Api, val cardId: String) {
    /** The part of the window the surface shows now: [x], [y], [w], [h] in window pixels, decoded at [outW] x [outH]. */
    data class Region(val gen: Int, val x: Int, val y: Int, val w: Int, val h: Int, val outW: Int, val outH: Int, val winW: Int, val winH: Int)

    var windowW by mutableStateOf(0); private set
    var windowH by mutableStateOf(0); private set
    var title by mutableStateOf(""); private set
    var url by mutableStateOf(""); private set
    var program by mutableStateOf(""); private set
    /** The window behind the card now (another may take its place under the same card). */
    var window by mutableStateOf(0L); private set
    /** The PC has described the window (title, program) on this stream: from then on that is what counts. */
    var described by mutableStateOf(false); private set
    /** What is on the surface (null until its first frame). */
    var shown by mutableStateOf<Region?>(null); private set
    /** The picture cannot come this way at all (the screen then shows still pictures for good). */
    var videoError by mutableStateOf<String?>(null); private set
    /**
     * The live picture is not coming for now (the link or the capture keeps failing): still pictures meanwhile, while
     * the live way keeps being tried; it is cleared only by a freshly decoded frame.
     */
    var stale by mutableStateOf(false); private set
    var audioError by mutableStateOf<String?>(null); private set
    var gone by mutableStateOf(false); private set
    var connected by mutableStateOf(false); private set
    /** The newest input the window refused over this socket ("" none yet) and a count that changes with each. */
    var inputRefused by mutableStateOf(""); private set
    var inputRefusals by mutableStateOf(0); private set
    @Volatile private var inputN = 0L
    /** The newest input answered (they are answered in order). */
    @Volatile private var inputDone = 0L

    /**
     * Input to the window (a pointer action, a key, text) over this socket: in order, at once, never waiting for an
     * answer (the PC then gets clicks as far apart as they were made). False when the socket is not up: then the
     * caller sends it the other way (a request of its own).
     */
    fun input(body: JsonObject, madeAt: Long): Boolean {
        val w = ws ?: return false
        if (!connected || closed) return false
        val n = inputN + 1
        val sent = w.send(JsonObject(mapOf("input" to JsonObject(body + mapOf("n" to kotlinx.serialization.json.JsonPrimitive(n), "t" to kotlinx.serialization.json.JsonPrimitive(madeAt))))).toString())
        if (sent) inputN = n
        return sent
    }

    /**
     * Waits until every input sent over the socket has been answered, or the socket went: what goes another way
     * afterwards (a page's back, reload) never overtakes a click still being done. The gateway answers each input
     * within 20 s of starting it. False: still not done after [timeoutMs] (a long line of slow inputs); what was to
     * follow must then not go, or it would overtake them.
     */
    suspend fun inputSettled(timeoutMs: Long = 60_000): Boolean {
        val until = SystemClock.uptimeMillis() + timeoutMs
        while (inputDone < inputN && connected && !closed) {
            if (SystemClock.uptimeMillis() >= until) return false
            kotlinx.coroutines.delay(10)
        }
        return true
    }

    /** The PC's quality step for this link (0: full; higher: it had to send less to keep up), from the picture's description. */
    var step by mutableStateOf(0); private set
    /** When sound last played (uptime ms): something is playing, keep the screen on. */
    @Volatile var lastSound = 0L; private set

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    /** The connection now (main thread), and whether its callbacks still count (any thread). */
    private var ws: WebSocket? = null
    private var current: Listener? = null
    @Volatile private var closed = false
    /** The screen is not in front (the app went to the background). */
    private var stopped = false
    /** The watch's screen is dark. */
    /** The screen is dark (state, so the screen's still pictures stop too). */
    var dark by mutableStateOf(false); private set
    /**
     * Another player took the sound for good (the wearer started music): this window stays quiet from then on rather
     * than take it back, across reconnects, until the wearer turns its sound on again.
     */
    @Volatile private var yielded = false
    /** Dark with nothing playing: the connection rests until the screen is on again. */
    private var darkRest = false
    private var hasSurface = false
    private var failures = 0
    private var everOpen = false
    private val troubles = ArrayDeque<Long>()
    private var videoRequest: String? = null
    private var requested: Region? = null
    @Volatile private var audioOn = false
    /** The streams of this connection, by number (the PC numbers them from 1 again on each connection). */
    private val metas = object : LinkedHashMap<Int, Region>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Region>?) = size > 8
    }
    private val video = VideoSink()
    /** The sound player of this connection: made on the socket's own thread, where its packets arrive after it. */
    @Volatile private var audio: AudioSink? = null
    private val audioLock = Any()

    private fun dropAudio() {
        val old = synchronized(audioLock) { audio.also { audio = null } }
        old?.release()
    }
    private var pings = 0

    /**
     * Frames that carried a real change so far (the screen compares two counts to tell a playing video from a still
     * page): measured, the PC's keep-alive frames of a still page are ~40 bytes and a blinking caret's at most ~140,
     * a playing video's 250 and up.
     */
    @Volatile var frames = 0L; private set

    // ---------------------------------------------------------------- connection (main thread)

    fun connect() {
        if (closed || stopped || darkRest || ws != null) return
        val listener = Listener()
        val socket = api.webSocket("/watch/live", mapOf("card" to cardId), listener)
        if (socket == null) {
            // No link to the PC yet (the app is still connecting): try again shortly.
            main.postDelayed({ connect() }, RECONNECT, 2000)
            return
        }
        current = listener
        ws = socket
    }

    /** Drops the connection (the PC stops capturing); what was asked for is kept for the next one. */
    private fun disconnect() {
        main.removeCallbacksAndMessages(PING)
        main.removeCallbacksAndMessages(RECONNECT)
        main.removeCallbacksAndMessages(RETRY)
        current?.alive = false
        current = null
        ws?.close(1000, null)
        ws = null
        connected = false
        described = false; window = 0L // what the stream said no longer holds: the card's own listing decides until it speaks again
        dropAudio()
    }

    /** The screen went to the background: the PC stops capturing until [resume]. */
    fun pause() {
        if (closed) return
        stopped = true
        disconnect()
    }

    fun resume() {
        if (closed) return
        stopped = false
        connect()
    }

    /**
     * The watch's screen went dark (the wrist turned, a palm over it): no picture to show, so none is sent. Sound that
     * is playing goes on (a video can be listened to); with nothing playing, the stream rests until [screenOn].
     */
    fun screenOff() {
        if (closed || dark) return
        dark = true
        main.removeCallbacksAndMessages(RETRY)
        ws?.send("""{"video":null}""")
        restIfQuiet()
    }

    /** Dark and nothing heard for a few seconds: the connection rests (checked again while sound goes on). */
    private fun restIfQuiet() {
        main.removeCallbacksAndMessages(DARK)
        if (closed || !dark || darkRest) return
        if (SystemClock.uptimeMillis() - lastSound > 3000) { darkRest = true; disconnect(); return }
        main.postDelayed({ restIfQuiet() }, DARK, 3000)
    }

    fun screenOn() {
        if (closed || !dark) return
        dark = false
        main.removeCallbacksAndMessages(DARK)
        if (darkRest) { darkRest = false; connect() } else if (hasSurface) videoRequest?.let { ws?.send(it) }
    }

    /** Ends everything: the socket (the PC stops capturing), the decoders, the sound. */
    fun close() {
        if (closed) return
        disconnect()
        closed = true
        main.removeCallbacksAndMessages(null)
        video.release()
    }

    /** Show [crop] of the window (window pixels; null: all of it) at [outW] x [outH] dial pixels. */
    fun requestVideo(crop: IntArray?, outW: Int, outH: Int) {
        val c = crop?.let { "[${it[0]},${it[1]},${it[2]},${it[3]}]" } ?: "null"
        val body = """{"video":{"crop":$c,"out":[$outW,$outH],"fps":30}}"""
        val w = windowW; val h = windowH
        requested = if (crop != null) Region(-1, crop[0], crop[1], crop[2], crop[3], outW, outH, w, h) else Region(-1, 0, 0, w, h, outW, outH, w, h)
        if (body == videoRequest) return
        videoRequest = body
        if (!dark && hasSurface) ws?.send(body)
    }

    /** The region last asked for (it shows once its first frame is decoded). */
    fun requestedRegion(): Region? = requested

    /**
     * Which part of the window a frame on the surface shows, by the frame's own time (SurfaceTexture.getTimestamp,
     * nanoseconds): the view places each frame where its part belongs in the very draw that shows it. Placing it by
     * [shown] instead (a state the main thread learns a frame or more later) drew the new part where the old one had
     * been: after every drag the picture jumped and left the last place behind (2026-12-04, the user).
     */
    fun regionOfFrame(timestampNs: Long): Region? = placements.floorEntry(timestampNs)?.value
    private val placements = java.util.concurrent.ConcurrentSkipListMap<Long, Region>()

    fun setAudio(on: Boolean) {
        if (audioOn == on) return
        audioOn = on
        if (on) yielded = false
        ws?.send(if (on) """{"audio":true}""" else """{"audio":false}""")
        if (!on) dropAudio()
    }

    /**
     * The surface the picture goes to (null: none now, e.g. a menu covers the screen). With null, the decoder has let
     * go of the old surface when this returns (it may be released right after).
     */
    fun setSurface(surface: Surface?) {
        video.setSurface(surface)
        hasSurface = surface != null
        // Nothing to draw into: the PC stops sending the picture. A new surface needs a whole new picture: the same
        // request again starts a new stream (with a key frame).
        if (surface == null) { main.removeCallbacksAndMessages(RETRY); ws?.send("""{"video":null}""") }
        else if (!dark) videoRequest?.let { ws?.send(it) }
    }

    /**
     * The picture failed (the PC could not capture, the decoder gave up): asked for again a moment later; failing
     * again and again within a minute, the screen goes back to still pictures.
     */
    private fun videoTrouble(why: String) {
        if (closed || dark || !hasSurface) return
        val now = SystemClock.uptimeMillis()
        troubles.addLast(now)
        while (troubles.isNotEmpty() && now - troubles.first() > 60_000) troubles.removeFirst()
        // Failing again and again: still pictures meanwhile, and the live way is tried again now and then.
        if (troubles.size > 3) stale = true
        main.removeCallbacksAndMessages(RETRY)
        main.postDelayed({ if (!closed && !dark && hasSurface) videoRequest?.let { ws?.send(it) } }, RETRY, if (stale) 30_000L else 1500L * troubles.size)
    }

    private fun scheduleReconnect() {
        if (closed || stopped || darkRest) return
        // Dark with nothing to hear: no reason to connect again until the screen is back.
        if (dark && SystemClock.uptimeMillis() - lastSound > 3000) { darkRest = true; return }
        failures++
        // Still pictures meanwhile; the live picture comes back by itself once the link does.
        if (failures >= 3) stale = true
        val delayMs = (1000L shl (failures - 1).coerceAtMost(4))
        main.removeCallbacksAndMessages(RECONNECT)
        main.postDelayed({ connect() }, RECONNECT, delayMs)
    }

    private fun ping() {
        if (closed || ws == null) return
        ws?.send("""{"ping":${++pings}}""")
        main.postDelayed({ ping() }, PING, 10_000)
    }

    /** One connection's callbacks: once it is given up ([alive] false), nothing it still hears counts. */
    private inner class Listener : WebSocketListener() {
        @Volatile var alive = true

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!alive) return
            // A new connection numbers its streams afresh: what the last one described and decoded is forgotten
            // before any of this one's frames arrive (they come after this, on this same thread).
            synchronized(metas) { metas.clear() }
            video.reset()
            main.post {
                if (closed || !alive) return@post
                // The count of failures goes back to zero only once a picture came through again (below): a connection
                // that opens and fails again and again still ends in still pictures.
                // Inputs are numbered and answered per connection: a new one starts with nothing outstanding.
                inputN = 0L; inputDone = 0L
                connected = true; everOpen = true
                if (!dark && hasSurface) videoRequest?.let { webSocket.send(it) }
                if (audioOn) webSocket.send("""{"audio":true}""")
                main.removeCallbacksAndMessages(PING)
                main.postDelayed({ ping() }, PING, 10_000)
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!alive) return
            val m = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            when (m["type"].text) {
                "video" -> {
                    val out = m["out"].arr; val crop = m["crop"].arr; val size = m["size"].arr
                    val r = Region(m["gen"].long.toInt(), crop.getOrNull(0).long.toInt(), crop.getOrNull(1).long.toInt(), crop.getOrNull(2).long.toInt(), crop.getOrNull(3).long.toInt(),
                        out.getOrNull(0).long.toInt(), out.getOrNull(1).long.toInt(), size.getOrNull(0).long.toInt(), size.getOrNull(1).long.toInt())
                    synchronized(metas) { metas[r.gen] = r }
                    val st = m["step"].long.toInt()
                    main.post { if (!closed && alive) step = st }
                }
                "audio" -> {
                    val head = runCatching { Base64.decode(m["head"].text, Base64.DEFAULT) }.getOrNull() ?: return
                    if (closed || !alive || !audioOn) return
                    // Made here, on the thread its packets come on: none of them can arrive before it is ready.
                    val sink = runCatching { AudioSink(head) }
                    val made = sink.getOrNull()
                    val old = synchronized(audioLock) {
                        if (made != null && alive && audioOn && !closed) audio.also { audio = made } else null.also { made?.release() }
                    }
                    old?.release()
                    main.post { audioError = if (made != null) null else "No sound: ${sink.exceptionOrNull()?.message}" }
                }
                else -> main.post { if (!closed && alive) onText(m) }
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!alive || bytes.size < 8) return
            val b = bytes.toByteArray()
            val kind = b[0].toInt()
            val key = b[1].toInt() and 1 == 1
            val gen = ((b[2].toInt() and 0xff) shl 8) or (b[3].toInt() and 0xff)
            when (kind) {
                1 -> video.feed(gen, key, b)
                2 -> audio?.feed(b)
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = main.post {
            if (!alive) return@post
            alive = false
            current = null; ws = null; connected = false; described = false; window = 0L
            inputDone = inputN   // its unanswered inputs are never awaited (they are the gateway's to finish)
            // Ended on purpose by the PC (the window closed, another screen took over, the watch was unpaired): not
            // again. Anything else, a plain close included, is an interruption (the watch's own closes never get here:
            // their listener is no longer alive).
            if (gone || code == 4000 || code == 4004 || code == 4401) { if (!gone) videoError = videoError ?: "The live picture ended"; return@post }
            scheduleReconnect()
        }.let { }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = main.post {
            if (!alive) return@post
            alive = false
            current = null; ws = null; connected = false; described = false; window = 0L
            inputDone = inputN   // its unanswered inputs are never awaited (they are the gateway's to finish)
            // An old gateway has no live windows: still pictures, as before.
            if (response?.code == 404 || response?.code == 400) { videoError = "The PC cannot send a live picture"; return@post }
            scheduleReconnect()
        }.let { }
    }

    private fun onText(m: JsonObject) {
        when (m["type"].text) {
            "card" -> {
                val size = m["size"].arr
                windowW = size.getOrNull(0).long.toInt(); windowH = size.getOrNull(1).long.toInt()
                title = m["title"].text; url = m["url"].text; program = m["program"].text; window = m["window"].long; described = true
            }
            "error" -> if (m["what"].text == "audio") audioError = m["error"].text.ifEmpty { "No sound" } else videoTrouble(m["error"].text.ifEmpty { "The live picture failed" })
            "gone" -> { gone = true; close() }
            "input" -> {
                inputDone = maxOf(inputDone, m["n"].long)
                if (m["error"] != null) { inputRefused = m["error"].text.ifEmpty { "The window did not take it" }; inputRefusals++ }
            }
        }
    }

    // ---------------------------------------------------------------- picture

    private inner class VideoSink {
        private val thread = HandlerThread("ocw-live-video").apply { start() }
        private val h = Handler(thread.looper)
        private var surface: Surface? = null
        private var codec: MediaCodec? = null
        private var codecGen = -1
        private var firstOut = false
        private val queue = ArrayDeque<Pair<ByteArray, Long>>()
        private val inputs = ArrayDeque<Int>()

        fun setSurface(s: Surface?) {
            val done = java.util.concurrent.CountDownLatch(1)
            val posted = h.post {
                if (s !== surface) { stopCodec(); surface = s }
                done.countDown()
            }
            // Going away: wait (briefly) until the decoder no longer draws into the old surface. A stream already
            // closed has no decoder thread left (nothing draws, nothing to wait for).
            if (s == null && posted) done.await(1, java.util.concurrent.TimeUnit.SECONDS)
        }

        /** A new connection: its streams are new, so is the decoder's. */
        fun reset() = h.post { stopCodec() }.let { }

        fun feed(gen: Int, key: Boolean, data: ByteArray) = h.post {
            val s = surface ?: return@post
            if (gen != codecGen) {
                // A new stream (another part of the window, another size): only from its key frame on.
                if (!key) return@post
                val meta = synchronized(metas) { metas[gen] } ?: return@post
                if (!startCodec(s, meta)) return@post
                codecGen = gen
            }
            if (queue.size > 90) {
                // The decoder fell far behind: start over from a fresh key frame.
                queue.clear(); stopCodec()
                main.post { videoTrouble("Decoding cannot keep up") }
                return@post
            }
            queue.addLast(data to SystemClock.elapsedRealtimeNanos() / 1000)
            pumpInput()
            if (data.size > 8 + 200) frames++
        }.let { }

        private fun startCodec(s: Surface, meta: Region): Boolean {
            stopCodec()
            return try {
                val c = codec ?: MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also { codec = it }
                val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, meta.outW, meta.outH)
                f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                f.setInteger(MediaFormat.KEY_PRIORITY, 0)
                c.setCallback(object : MediaCodec.Callback() {
                    override fun onInputBufferAvailable(mc: MediaCodec, index: Int) { if (mc === codec) { inputs.addLast(index); pumpInput() } }
                    override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                        if (mc !== codec) return
                        // Told before the frame reaches the surface: the view must know its part when it draws it.
                        if (!firstOut && info.size > 0) {
                            placements[info.presentationTimeUs * 1000] = meta
                            while (placements.size > 8) placements.pollFirstEntry()
                        }
                        runCatching { mc.releaseOutputBuffer(index, info.size > 0) }
                        if (!firstOut && info.size > 0) {
                            firstOut = true
                            main.post { if (!closed) { shown = meta; failures = 0; stale = false; troubles.clear() } }
                        }
                    }
                    override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) {
                        if (mc !== codec) return
                        stopCodec(release = true)
                        main.post { videoTrouble("Picture decoding failed") }
                    }
                    override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {}
                }, h)
                c.configure(f, s, null, 0)
                c.start()
                firstOut = false
                true
            } catch (e: Exception) {
                stopCodec(release = true)
                main.post { if (!closed) videoError = "No decoder: ${e.message ?: e.javaClass.simpleName}" }
                false
            }
        }

        private fun pumpInput() {
            val c = codec ?: return
            while (inputs.isNotEmpty() && queue.isNotEmpty()) {
                val index = inputs.removeFirst()
                val (data, pts) = queue.removeFirst()
                try {
                    val buf = c.getInputBuffer(index) ?: continue
                    buf.clear()
                    buf.put(data, 8, data.size - 8)
                    c.queueInputBuffer(index, 0, data.size - 8, pts, 0)
                } catch (_: Exception) {
                    return
                }
            }
        }

        private fun stopCodec(release: Boolean = false) {
            codecGen = -1
            queue.clear(); inputs.clear()
            val c = codec ?: return
            runCatching { c.stop() }
            if (release) { runCatching { c.release() }; codec = null }
        }

        fun release() = h.post {
            stopCodec(release = true)
            surface = null
            thread.quitSafely()
        }.let { }
    }

    // ---------------------------------------------------------------- sound

    private inner class AudioSink(head: ByteArray) {
        private val thread = HandlerThread("ocw-live-audio").apply { start() }
        private val h = Handler(thread.looper)
        private lateinit var codec: MediaCodec
        private lateinit var track: AudioTrack
        private val inputs = ArrayDeque<Int>()
        private val queue = ArrayDeque<ByteArray>()
        private var written = 0L
        private val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                h.post {
                    if (change < 0) { stopTrack(); h.removeCallbacksAndMessages(KEEP) }
                    // Another player took the sound for good (the wearer started music): this page stays quiet
                    // rather than take it back; for a moment (a notification): it pauses until the focus returns.
                    if (change == AudioManager.AUDIOFOCUS_LOSS) yielded = true
                    held = change < 0
                }
            }
            .build()
        /** Audio focus is asked for when there is something to hear (a silent page never stops the wearer's music). */
        private var focused = false
        private var held = false
        @Volatile private var released = false

        init {
            try { setUp(head) } catch (e: Exception) {
                // Half made (no decoder for this format, no audio output): nothing of it is left behind.
                if (::codec.isInitialized) runCatching { codec.release() }
                if (::track.isInitialized) runCatching { track.release() }
                thread.quitSafely()
                throw e
            }
        }

        private fun setUp(head: ByteArray) {
            val rate = 48000
            val preSkip = if (head.size >= 12) (head[10].toInt() and 0xff) or ((head[11].toInt() and 0xff) shl 8) else 312
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, rate, 1)
            f.setByteBuffer("csd-0", ByteBuffer.wrap(head))
            f.setByteBuffer("csd-1", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(preSkip * 1_000_000_000L / rate).flip() as ByteBuffer)
            f.setByteBuffer("csd-2", ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(80_000_000L).flip() as ByteBuffer)
            val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(min, rate * 2 * 3 / 10)) // 300 ms
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            // How much the track holds (and so how far it is behind): Android starts a streaming track only once this
            // is full, and again after it has run dry; [keep] sees to both.
            track.bufferSizeInFrames = MARK
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            codec.setCallback(object : MediaCodec.Callback() {
                override fun onInputBufferAvailable(mc: MediaCodec, index: Int) { if (!released) { inputs.addLast(index); pump() } }
                override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                    if (released) return
                    try {
                        val out = mc.getOutputBuffer(index)
                        // Only what can be heard counts as sound (asks for the focus, keeps the screen on): near-silence
                        // is decoded but neither asks nor plays.
                        val audible = out != null && info.size > 0 && peak(out, info.offset, info.size) > 40
                        if (audible && !focused && !yielded) {
                            focused = am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                            if (focused) held = false
                        }
                        if (out != null && info.size > 0 && focused && !yielded && !held) {
                            val pcm = ByteArray(info.size)
                            out.position(info.offset); out.get(pcm)
                            pending.addLast(pcm); pendingBytes += pcm.size
                            // Never far behind the PC: what waits beyond the budget goes, oldest first.
                            while (pendingBytes - pendingOff > BUDGET && pending.size > 1) { pendingBytes -= pending.removeFirst().size; pendingOff = 0 }
                            drain()
                            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) runCatching { track.play() }
                            if (!h.hasMessages(0, KEEP)) h.postDelayed({ keep() }, KEEP, 20)
                            if (audible) {
                                lastSound = SystemClock.uptimeMillis()
                                heardAt = lastSound
                                // Quiet for a while (the video paused or ended): the focus goes back to whoever wants it.
                                h.removeCallbacksAndMessages(QUIET)
                                h.postDelayed({ letGo() }, QUIET, 2500)
                            }
                        }
                        mc.releaseOutputBuffer(index, false)
                    } catch (_: Exception) {}
                }
                override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) { main.post { if (!closed) audioError = "Sound decoding failed" } }
                override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) {}
            }, h)
            codec.configure(f, null, null, 0)
            codec.start()
        }

        /** Sound decoded but not yet taken by the track (a write takes only what fits), oldest first. */
        private val pending = ArrayDeque<ByteArray>()
        private var pendingBytes = 0
        private var pendingOff = 0
        private val zeros = ByteArray(MARK * 2)

        /** As much of what waits as the track takes now; the rest waits for [keep]. */
        private fun drain() {
            while (pending.isNotEmpty()) {
                val first = pending.first()
                val n = runCatching { track.write(first, pendingOff, first.size - pendingOff, AudioTrack.WRITE_NON_BLOCKING) }.getOrDefault(-1)
                if (n <= 0) return
                written += n / 2
                pendingOff += n
                if (pendingOff < first.size) return
                pending.removeFirst(); pendingBytes -= first.size; pendingOff = 0
            }
        }

        /**
         * Every 20 ms while sound is on: what waits goes in as room frees up, and a track about to run dry gets silence,
         * so it never stops and always reaches its start mark (Android plays a streaming track only once it is full: a short
         * sound after a pause would hang there).
         */
        private fun keep() {
            if (released || held || !focused) return
            drain()
            if (pending.isEmpty()) {
                val queued = written - (track.playbackHeadPosition.toLong() and 0xffffffffL)
                // Always to the full mark: a track waiting to start (or to start again) plays once it is full, and a running
                // one never runs dry; real sound then waits behind at most [MARK] of silence.
                if (queued < MARK) {
                    val n = runCatching { track.write(zeros, 0, ((MARK - queued) * 2).toInt().coerceIn(0, zeros.size), AudioTrack.WRITE_NON_BLOCKING) }.getOrDefault(0)
                    if (n > 0) written += n / 2
                }
            }
            h.postDelayed({ keep() }, KEEP, 20)
        }

        /** Silent and empty (the focus went, or quiet for a while): the next sound starts it afresh. */
        private fun stopTrack() {
            runCatching { track.pause(); track.flush() }
            written = 0
            pending.clear(); pendingBytes = 0; pendingOff = 0
        }

        /** The loudest sample of 16-bit PCM (little-endian) in [buf] from [offset], [size] bytes. */
        private fun peak(buf: ByteBuffer, offset: Int, size: Int): Int {
            var max = 0
            var i = offset
            val end = offset + size - 1
            while (i < end) {
                val v = (buf.get(i).toInt() and 0xff) or (buf.get(i + 1).toInt() shl 8)
                val a = if (v < 0) -v else v
                if (a > max) max = a
                i += 2
            }
            return max
        }

        private fun letGo() {
            if (released || !focused) return
            am.abandonAudioFocusRequest(focus)
            focused = false
            h.removeCallbacksAndMessages(KEEP)
            stopTrack()
            held = false // a pause for someone else ends with giving the focus up; the next sound asks anew
        }

        fun feed(data: ByteArray) = h.post {
            if (released) return@post
            if (queue.size > 50) queue.removeFirst() // a second's worth waiting: the oldest go
            queue.addLast(data)
            pump()
        }.let { }

        private fun pump() {
            while (inputs.isNotEmpty() && queue.isNotEmpty()) {
                val index = inputs.removeFirst()
                val data = queue.removeFirst()
                try {
                    val buf = codec.getInputBuffer(index) ?: continue
                    buf.clear(); buf.put(data, 8, data.size - 8)
                    codec.queueInputBuffer(index, 0, data.size - 8, SystemClock.elapsedRealtimeNanos() / 1000, 0)
                } catch (_: Exception) { return }
            }
        }

        fun release() {
            released = true
            h.post {
                runCatching { codec.stop() }; runCatching { codec.release() }
                runCatching { track.pause(); track.flush() }; runCatching { track.release() }
                if (focused) am.abandonAudioFocusRequest(focus)
                thread.quitSafely()
            }
        }
    }

    companion object {
        private const val MARK = 48000 / 10
        private const val BUDGET = 48000 * 2 * 15 / 100
        private val QUIET = Any()
        private val KEEP = Any()
        private val PING = Any()
        private val RECONNECT = Any()
        private val RETRY = Any()
        private val DARK = Any()

        /** When any window was last heard (uptime ms). */
        @Volatile private var heardAt = 0L

        /** A window is being listened to: in the dark one goes on until nothing was heard for three to six seconds ([restIfQuiet]). */
        fun heard(): Boolean = heardAt > 0 && SystemClock.uptimeMillis() - heardAt < 7_000
    }
}
