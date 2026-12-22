package io.ocwatch.app.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.ocwatch.app.net.LenientJson
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.double
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * What the wearer has begun and not finished, written down whenever the app goes out of sight. From then on the app may
 * end itself to give its memory back (App.leave), and opened again it has to be what was left: unsent messages with
 * everything gathered in them, answers begun on a question, marks drawn on a picture, a page about something too long
 * for Android's own saved state.
 */
internal class Kept(private val dir: File) {
    /** The conversation to show when the app is opened again, when that is another page than the one it was left on. */
    var open: String? = null
    private val file get() = File(dir, "begun.json")
    private val pages get() = File(dir, "pages.json")

    /** Whether all of it is safe; pages and the pictures being marked are only written with [whole] (the app is about to end). */
    @Synchronized
    fun write(whole: Boolean): Boolean =
        runCatching {
            dir.mkdirs()
            if (whole) Drafts.settle(all = true)
            put(file, jsonOf(
                "drafts" to Drafts.toJson(), "target" to AskState.target?.takeIf { Drafts.holds(it) }?.let { it.sessionId ?: "" },
                "open" to open, "copies" to SavedCopies.toJson(), "answers" to Begun.toJson(), "places" to ExplainerPlace.toJson(),
            ).toString())
            // No page was ever shown in this run: what an earlier one kept still stands.
            val nav = Nav.now.takeIf { whole } ?: return true
            put(pages, JsonObject(nav.far().mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }).toString())
            val marking = nav.marking()
            dir.listFiles()?.filter { f -> f.name.startsWith("mark-") && f.nameWithoutExtension.removePrefix("mark-") !in marking }?.forEach { it.delete() }
            for (m in marking.values.filterNotNull()) {
                val picture = File(dir, "mark-${m.id}.jpg")
                if (!picture.exists()) picture.outputStream().use { m.image.asAndroidBitmap().compress(Bitmap.CompressFormat.JPEG, 95, it) }
                put(File(dir, "mark-${m.id}.json"), m.toJson().toString())
            }
        }.onFailure { android.util.Log.w("ocw", "what was begun could not be kept", it) }.isSuccess

    /** The conversations read last (Store.transcriptsJson). */
    fun writeTalks(text: String) { runCatching { put(File(dir, "talks.json"), text) } }
    fun talks(): JsonObject? = json(File(dir, "talks.json"))

    /** What is going on, for the process that goes on watching it (Store.goingOn). Read once. */
    fun writeGoing(text: String) { runCatching { put(File(dir, "going.json"), text) } }
    fun going(): JsonObject? = File(dir, "going.json").let { f -> json(f).also { f.delete() } }

    /** At the start of the app, before anything is drawn (a few kilobytes). */
    fun read() {
        val o = json(file) ?: return
        SavedCopies.take(o["copies"])
        Drafts.take(o["drafts"])
        Begun.take(o["answers"])
        ExplainerPlace.take(o["places"])
        o["target"]?.takeIf { it !is JsonNull }?.let { AskState.target = Drafts.known(it.text.ifEmpty { null }) }
        o["open"].text.takeIf { it.isNotEmpty() }?.let { io.ocwatch.app.App.instance.pendingRoute.value = "session" to it }
    }

    /** The argument of a page that was too long for the saved state, as [NavCodec] wrote it. */
    fun page(key: String): String? = json(pages)?.get(key)?.text?.ifEmpty { null }

    /** A picture that was being marked, with the marks on it. */
    fun mark(id: String): MarkArgs? {
        if (!id.all { it.isLetterOrDigit() }) return null
        val o = json(File(dir, "mark-$id.json")) ?: return null
        val picture = BitmapFactory.decodeFile(File(dir, "mark-$id.jpg").path) ?: return null
        return MarkArgs.of(id, picture.asImageBitmap(), o)
    }

    /** Another PC, or none: nothing of the old one stays. */
    fun forget() {
        Drafts.clear(); Begun.clear(); AskState.target = null
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun put(f: File, text: String) {
        val next = File(f.path + ".new")
        next.writeText(text)
        next.renameTo(f)
    }

    private fun json(f: File): JsonObject? = if (f.exists()) runCatching { LenientJson.parseToJsonElement(f.readText()).obj }.getOrNull() else null
}

/** Answers begun on a question and not sent: kept by the question, whatever page or app comes in between. */
internal object Begun {
    private val map = LinkedHashMap<String, SnapshotStateMap<String, Any?>>()
    private const val MOST = 8

    @Synchronized
    fun of(form: JsonObject): SnapshotStateMap<String, Any?> = map.getOrPut(form["id"].text) {
        mutableStateMapOf<String, Any?>().apply {
            for (f in form["fields"].arr.mapNotNull { it.obj }) f["default"].plain()?.let { put(f["key"].text, it) }
        }
    }.also { while (map.size > MOST) map.remove(map.keys.first()) }

    @Synchronized fun toJson(): JsonObject = JsonObject(map.mapValues { (_, v) -> io.ocwatch.app.net.toJson(v.toMap()) })
    @Synchronized fun take(j: JsonElement?) {
        j.obj?.forEach { (id, v) ->
            map.getOrPut(id) { mutableStateMapOf<String, Any?>().apply { v.obj?.forEach { (k, x) -> put(k, x.plain()) } } }
        }
    }
    @Synchronized fun clear() = map.clear()
}

/** A mark's points as they are written down: x, y, x, y… */
internal fun pointsJson(points: List<Offset>): JsonArray = io.ocwatch.app.net.toJson(points.flatMap { listOf(it.x, it.y) }) as JsonArray
internal fun pointsOf(j: JsonElement?): List<Offset> = j.arr.chunked(2).filter { it.size == 2 }.map { (x, y) -> Offset(x.double.toFloat(), y.double.toFloat()) }
