package io.ocwatch.app.net

import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException

class ApiException(val status: Int, val code: String, message: String) : IOException(message)

// ---------------------------------------------------------------- JSON helpers

val LenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

val JsonElement?.obj: JsonObject? get() = this as? JsonObject
val JsonElement?.arr: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()
val JsonElement?.text: String get() = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content ?: ""
val JsonElement?.long: Long get() = (this as? JsonPrimitive)?.longOrNull ?: (this as? JsonPrimitive)?.doubleOrNull?.toLong() ?: 0L
val JsonElement?.double: Double get() = (this as? JsonPrimitive)?.doubleOrNull ?: 0.0
val JsonElement?.bool: Boolean get() = (this as? JsonPrimitive)?.booleanOrNull ?: false
operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
fun JsonElement?.path(vararg keys: String): JsonElement? {
    var cur: JsonElement? = this
    for (k in keys) cur = (cur as? JsonObject)?.get(k)
    return cur
}

fun jsonOf(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(
    pairs.filter { it.second != null }.associate { (k, v) -> k to toJson(v) },
)

fun toJson(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { it.key.toString() to toJson(it.value) })
    is Iterable<*> -> JsonArray(v.map { toJson(it) })
    else -> JsonPrimitive(v.toString())
}

// ------------------------------------------------------------------------- API

/** One lock per file a download writes, so two screens never fill the same .part file. */
private val downloading = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

class Api(private val link: Link) {
    private val prefs get() = link.prefs
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /** Long-lived streams: no read timeout; liveness is judged by heartbeats. */
    private val streamHttp: OkHttpClient = http.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private fun authHeader() = "Bearer ${prefs.deviceId}.${prefs.secret}"

    fun url(path: String, query: Map<String, String?> = emptyMap()): okhttp3.HttpUrl? {
        val base = link.baseUrl() ?: return null
        val b = (base + path).toHttpUrl().newBuilder()
        for ((k, v) in query) if (v != null) b.addQueryParameter(k, v)
        return b.build()
    }

    /** [url], once the way to the PC is there ([Link.baseUrlSoon]). */
    private suspend fun urlSoon(path: String, query: Map<String, String?> = emptyMap()): okhttp3.HttpUrl {
        link.baseUrlSoon()
        return url(path, query) ?: throw ApiException(0, "not_connected", "Not connected")
    }

    /** Who asks, and that this app knows what "ocw" says of words still being written: an older one would add them twice. */
    fun authorized(builder: Request.Builder): Request.Builder = builder.header("authorization", authHeader()).header("x-ocw-words", "1")

    private suspend fun execute(request: Request, client: OkHttpClient = http): Response =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    // Cancelled while the response was on its way: nobody will read it, so close it here.
                    cont.resume(response) { _, value, _ -> value.close() }
                }
            })
        }

    suspend fun raw(
        method: String,
        path: String,
        body: JsonElement? = null,
        query: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): String = withContext(Dispatchers.IO) {
        val u = urlSoon(path, query)
        val rb = when {
            body != null -> body.toString().toRequestBody(jsonType)
            method == "POST" || method == "PUT" || method == "PATCH" -> "{}".toRequestBody(jsonType)
            else -> null
        }
        val req = authorized(Request.Builder().url(u)).method(method, rb).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        execute(req).use { res ->
            val text = res.body.string()
            if (!res.isSuccessful) throw refusal(res.code, text)
            text
        }
    }

    private fun refusal(status: Int, text: String): ApiException {
        val o = runCatching { LenientJson.parseToJsonElement(text) }.getOrNull()
        val code = o["error"].text.ifEmpty { o["_tag"].text.ifEmpty { o["name"].text } }
        return ApiException(status, code, o["message"].text.ifEmpty { o["detail"].text.ifEmpty { code.ifEmpty { "HTTP $status" } } })
    }

    suspend fun call(
        method: String,
        path: String,
        body: JsonElement? = null,
        query: Map<String, String?> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ): JsonElement {
        val text = raw(method, path, body, query, headers)
        if (text.isBlank()) return JsonNull
        // Not where it is asked for: that is the thread that draws, and a conversation is a hundred kilobytes of it.
        return withContext(Dispatchers.Default) { runCatching { LenientJson.parseToJsonElement(text) }.getOrElse { JsonPrimitive(text) } }
    }

    suspend fun get(path: String, query: Map<String, String?> = emptyMap()) = call("GET", path, null, query)
    suspend fun post(path: String, body: JsonElement? = null, query: Map<String, String?> = emptyMap()) = call("POST", path, body, query)
    suspend fun put(path: String, body: JsonElement? = null, query: Map<String, String?> = emptyMap()) = call("PUT", path, body, query)
    suspend fun patch(path: String, body: JsonElement? = null) = call("PATCH", path, body)
    suspend fun delete(path: String, query: Map<String, String?> = emptyMap()) = call("DELETE", path, null, query)

    /** Unwraps `{location, data}` envelopes. */
    suspend fun data(path: String, query: Map<String, String?> = emptyMap()): JsonElement? {
        val r = get(path, query)
        return r["data"] ?: r
    }

    /**
     * Whether a folder is there on the PC. Only the answer's status is waited for, not the list of what is in it: that
     * is half a megabyte for some folders, and nobody asked for it.
     */
    suspend fun folderThere(path: String): Boolean = withContext(Dispatchers.IO) {
        val u = urlSoon("/api/fs/list", mapOf("path" to path))
        execute(authorized(Request.Builder().url(u)).get().build()).use { it.code !in setOf(400, 403, 404, 500) }
    }

    fun loc(directory: String?): Map<String, String?> =
        if (directory.isNullOrEmpty()) emptyMap() else mapOf("location[directory]" to directory)

    suspend fun bytes(path: String, query: Map<String, String?> = emptyMap()): ByteArray = withContext(Dispatchers.IO) {
        val u = urlSoon(path, query)
        execute(authorized(Request.Builder().url(u)).build()).use { res ->
            if (!res.isSuccessful) throw ApiException(res.code, "", "HTTP ${res.code}")
            res.body.bytes()
        }
    }

    /**
     * Saves a response straight to a file, telling how far it has come (bytes done, bytes expected or -1).
     * Used for a recording the watch plays from its own storage: megabytes must not go through memory, and
     * the wearer watches the ring fill while they travel.
     */
    suspend fun download(
        path: String,
        query: Map<String, String?> = emptyMap(),
        into: java.io.File,
        timeoutSeconds: Long = 600,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ): java.io.File = withContext(Dispatchers.IO) {
        // One download at a time per destination: a wearer who leaves a recording and opens it again would
        // otherwise have two downloads writing the same .part file, and the second one's rename would fail
        // although its own request succeeded (Codex on #1, round 2).
        downloading.getOrPut(into.path) { Mutex() }.withLock { downloadInto(path, query, into, timeoutSeconds, onProgress) }
    }

    private suspend fun downloadInto(
        path: String,
        query: Map<String, String?>,
        into: java.io.File,
        timeoutSeconds: Long,
        onProgress: (Long, Long) -> Unit,
    ): java.io.File = withContext(Dispatchers.IO) {
        val u = urlSoon(path, query)
        // A transcode on the PC runs before the first byte arrives: this read waits for it.
        val client = streamHttp.newBuilder().readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
        val part = java.io.File(into.parentFile, into.name + ".part")
        execute(authorized(Request.Builder().url(u)).build(), client).use { res ->
            if (!res.isSuccessful) {
                val text = runCatching { res.body.string() }.getOrDefault("")
                val o = runCatching { LenientJson.parseToJsonElement(text) }.getOrNull()
                throw ApiException(res.code, o["error"].text, o["error"].text.ifEmpty { "HTTP ${res.code}" })
            }
            val total = res.body.contentLength()
            part.parentFile?.mkdirs()
            part.outputStream().use { out ->
                res.body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        // The screen it belongs to may be gone: stop writing rather than finish into a file
                        // another download has taken over.
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        }
        if (!part.renameTo(into)) {
            part.delete()
            throw ApiException(0, "", "Not saved")
        }
        into
    }

    suspend fun postBytes(path: String, payload: ByteArray, query: Map<String, String?> = emptyMap()): ByteArray = withContext(Dispatchers.IO) {
        val u = urlSoon(path, query)
        val req = authorized(Request.Builder().url(u)).post(payload.toRequestBody("application/octet-stream".toMediaType())).build()
        execute(req).use { res ->
            if (!res.isSuccessful) throw ApiException(res.code, "", "HTTP ${res.code}")
            res.body.bytes()
        }
    }

    /** Calls a plugin RPC and returns its `output`. */
    suspend fun rpc(id: String, method: String, input: JsonElement, directory: String? = null): JsonElement? =
        post("/api/rpc/$id/$method", jsonOf("input" to input), loc(directory))["output"]

    /**
     * One request to the workbench's window feed (application and web windows), relayed by the gateway.
     * Returns the reply and, for picture requests, the image bytes.
     */
    suspend fun feed(body: JsonElement, timeoutSeconds: Long = 45): Pair<JsonObject, ByteArray?> = withContext(Dispatchers.IO) {
        val u = urlSoon("/watch/feed")
        val req = authorized(Request.Builder().url(u)).post(body.toString().toRequestBody(jsonType)).build()
        val client = if (timeoutSeconds > 40) streamHttp.newBuilder().readTimeout(timeoutSeconds, TimeUnit.SECONDS).build() else http
        execute(req, client).use { res ->
            val type = res.header("content-type") ?: ""
            if (type.startsWith("image/")) {
                val meta = res.header("x-ocw-feed")?.let { runCatching { LenientJson.parseToJsonElement(java.net.URLDecoder.decode(it, "UTF-8")) }.getOrNull() } as? JsonObject
                return@use (meta ?: JsonObject(emptyMap())) to res.body.bytes()
            }
            val o = runCatching { LenientJson.parseToJsonElement(res.body.string()) }.getOrNull() as? JsonObject ?: JsonObject(emptyMap())
            if (o["ok"].bool == false || !res.isSuccessful) {
                // The watch's own Tailscale node answers 502 {"error":"tailnet_unreachable"} when the PC cannot be
                // reached at all: that is the code, as on every other request (it is the link, not the window).
                val code = o["code"].text.ifEmpty { o["error"].text.takeIf { it == "tailnet_unreachable" } ?: "" }
                throw ApiException(res.code, code, when (code) {
                    "NO_FEED" -> "The window service is not running on the PC"
                    "RUNNING" -> "That app is already running"
                    else -> o["error"].text.ifEmpty { "The window did not take it" }
                })
            }
            o to null
        }
    }

    /**
     * The server's event stream. Emits one JSON object per event and completes
     * when the stream ends or stays silent past the heartbeat window; the caller
     * reconnects. It is asked for the moment there is a way to the PC, however long
     * that takes, and not on the caller's thread ([asked]: just before; [open]: from
     * now on everything that happens is heard).
     */
    fun events(asked: () -> Unit, open: () -> Unit): Flow<JsonObject> = callbackFlow {
        while (link.baseUrlSoon() == null) kotlinx.coroutines.delay(150)
        val u = urlSoon("/api/event")
        asked()
        val req = authorized(Request.Builder().url(u)).header("accept", "text/event-stream").build()
        val call = streamHttp.newBuilder().readTimeout(50, TimeUnit.SECONDS).build().newCall(req)
        val thread = Thread {
            try {
                call.execute().use { res ->
                    if (!res.isSuccessful) throw refusal(res.code, res.body.string())
                    val src = res.body.source()
                    val data = StringBuilder()
                    var first = true
                    while (true) {
                        val line = src.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    if (first) { first = false; open() }
                                    val el = runCatching { LenientJson.parseToJsonElement(data.toString()) }.getOrNull()
                                    // Never drop an event: if the reader falls this far behind, end the stream so the
                                    // caller reconnects and starts from a fresh snapshot.
                                    (el as? JsonObject)?.let { if (trySend(it).isFailure) throw IOException("event backlog") }
                                    data.setLength(0)
                                }
                            }
                            line.startsWith("data:") -> data.append(line, if (line.length > 5 && line[5] == ' ') 6 else 5, line.length)
                        }
                    }
                }
                close()
            } catch (e: Exception) {
                close(if (e is CancellationException) null else e)
            }
        }
        thread.isDaemon = true
        thread.name = "ocw-events"
        thread.start()
        awaitClose { call.cancel() }
    }.buffer(512).flowOn(Dispatchers.IO)

    fun webSocket(path: String, query: Map<String, String?>, listener: WebSocketListener): WebSocket? {
        val u = url(path, query) ?: return null
        val req = authorized(Request.Builder().url(u)).build()
        return streamHttp.newWebSocket(req, listener)
    }
}
