package io.ocwatch.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * One icon family drawn for this app: 24-unit grid, 1.9-unit round strokes, no
 * fills except small dots. Thin enough to stay crisp at 16 dp on a 340 dpi
 * round panel, open shapes so they do not turn into blobs.
 */
object Ic {
    private fun line(name: String, vararg strokes: String, fills: List<String> = emptyList(), width: Float = 1.9f): ImageVector {
        val b = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        for (d in strokes) {
            b.addPath(
                addPathNodes(d), stroke = SolidColor(Color.White), strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
            )
        }
        for (d in fills) b.addPath(addPathNodes(d), fill = SolidColor(Color.White))
        return b.build()
    }

    private fun dot(x: Float, y: Float, r: Float = 1.3f) = "M${x - r},${y}a$r,$r 0 1,0 ${2 * r},0a$r,$r 0 1,0 ${-2 * r},0z"

    /** The app mark: a prompt chevron and cursor. */
    val Prompt = line("prompt", "M7,7.5 L12,12 L7,16.5", "M13.5,16.5 H18", width = 2.2f)
    val Plus = line("plus", "M12,5.5 V18.5", "M5.5,12 H18.5")
    val Mic = line("mic", "M12,4 a2.8,2.8 0 0,1 2.8,2.8 V11.2 a2.8,2.8 0 0,1 -5.6,0 V6.8 A2.8,2.8 0 0,1 12,4z", "M6.5,11 a5.5,5.5 0 0,0 11,0", "M12,16.5 V20")
    val Keyboard = line("keyboard", "M4.5,7 H19.5 a1.5,1.5 0 0,1 1.5,1.5 V15.5 a1.5,1.5 0 0,1 -1.5,1.5 H4.5 a1.5,1.5 0 0,1 -1.5,-1.5 V8.5 A1.5,1.5 0 0,1 4.5,7z", "M9,14 H15", fills = listOf(dot(7f, 10.5f, 0.9f), dot(10.3f, 10.5f, 0.9f), dot(13.7f, 10.5f, 0.9f), dot(17f, 10.5f, 0.9f)))
    val Send = line("send", "M12,19 V5.5", "M6.5,11 L12,5.5 L17.5,11")
    val Stop = line("stop", "M8,8 H16 V16 H8z", width = 2.2f)
    val Chat = line("chat", "M5,6.5 H19 a1.5,1.5 0 0,1 1.5,1.5 V15 a1.5,1.5 0 0,1 -1.5,1.5 H11 L7,20 V16.5 H5 A1.5,1.5 0 0,1 3.5,15 V8 A1.5,1.5 0 0,1 5,6.5z")
    val Terminal = line("terminal", "M4.5,5.5 H19.5 a1.5,1.5 0 0,1 1.5,1.5 V17 a1.5,1.5 0 0,1 -1.5,1.5 H4.5 A1.5,1.5 0 0,1 3,17 V7 A1.5,1.5 0 0,1 4.5,5.5z", "M7,10 L9.5,12 L7,14", "M12,14.5 H16")
    val Computer = line("computer", "M4.5,5 H19.5 a1.2,1.2 0 0,1 1.2,1.2 V15 a1.2,1.2 0 0,1 -1.2,1.2 H4.5 A1.2,1.2 0 0,1 3.3,15 V6.2 A1.2,1.2 0 0,1 4.5,5z", "M9,19.5 H15", "M12,16.2 V19.5")
    val Model = line("model", "M12,3.5 L19.5,7.75 V16.25 L12,20.5 L4.5,16.25 V7.75z", "M4.5,7.75 L12,12 L19.5,7.75", "M12,12 V20.5")
    val Agent = line("agent", "M7,9 H17 a2,2 0 0,1 2,2 V16 a2,2 0 0,1 -2,2 H7 a2,2 0 0,1 -2,-2 V11 A2,2 0 0,1 7,9z", "M12,9 V5.5", "M3,13 V15", "M21,13 V15", fills = listOf(dot(9.3f, 13.2f, 1.1f), dot(14.7f, 13.2f, 1.1f), dot(12f, 4.6f, 1.2f)))
    val Plug = line("plug", "M9,4 V8", "M15,4 V8", "M6.5,8 H17.5 V11 a5.5,5.5 0 0,1 -11,0z", "M12,16.5 V20.5")
    val Sliders = line("sliders", "M5,7 H11", "M15,7 H19", "M5,12 H8", "M12,12 H19", "M5,17 H13", "M17,17 H19", "M13,5 V9", "M10,10 V14", "M15,15 V19")
    val Search = line("search", "M10.5,5 a5.5,5.5 0 1,0 0.01,0", "M14.6,14.6 L19,19")
    val More = line("more", fills = listOf(dot(6f, 12f, 1.6f), dot(12f, 12f, 1.6f), dot(18f, 12f, 1.6f)))
    val Check = line("check", "M5.5,12.5 L10,17 L18.5,7.5", width = 2.2f)
    val Lock = line("lock", "M6.5,11 H17.5 a1.5,1.5 0 0,1 1.5,1.5 V18.5 a1.5,1.5 0 0,1 -1.5,1.5 H6.5 A1.5,1.5 0 0,1 5,18.5 V12.5 A1.5,1.5 0 0,1 6.5,11z", "M8.5,11 V8 a3.5,3.5 0 0,1 7,0 V11", fills = listOf(dot(12f, 15.5f, 1.3f)))
    val Unlock = line("unlock", "M6.5,11 H17.5 a1.5,1.5 0 0,1 1.5,1.5 V18.5 a1.5,1.5 0 0,1 -1.5,1.5 H6.5 A1.5,1.5 0 0,1 5,18.5 V12.5 A1.5,1.5 0 0,1 6.5,11z", "M8.5,11 V8 a3.5,3.5 0 0,1 6.8,-1.2", fills = listOf(dot(12f, 15.5f, 1.3f)))
    /** A speaker with its sound, and without. */
    val Volume = line("volume", "M4.5,9.5 H8 L12.5,5.5 V18.5 L8,14.5 H4.5z", "M15.5,9 a4,4 0 0,1 0,6", "M18,6.5 a7.5,7.5 0 0,1 0,11")
    val Mute = line("mute", "M4.5,9.5 H8 L12.5,5.5 V18.5 L8,14.5 H4.5z", "M15.5,9.5 L20,14", "M20,9.5 L15.5,14")
    val Reply = line("reply", "M9.5,6.5 L4.5,11.5 L9.5,16.5", "M4.5,11.5 H13.5 a6,6 0 0,1 6,6 V19")
    val Close = line("close", "M6.5,6.5 L17.5,17.5", "M17.5,6.5 L6.5,17.5")
    val Back = line("back", "M14.5,6 L8.5,12 L14.5,18")
    val Forward = line("forward", "M9.5,6 L15.5,12 L9.5,18")
    val Down = line("down", "M6,9.5 L12,15.5 L18,9.5")
    val Up = line("up", "M6,14.5 L12,8.5 L18,14.5")
    val Refresh = line("refresh", "M19,12 a7,7 0 1,1 -2.2,-5.1", "M19.5,4.5 V8 H16")
    val Fork = line("fork", "M7,7.5 V16.5", "M17,7.5 V9 a4,4 0 0,1 -4,4 H11 a4,4 0 0,0 -4,4", fills = listOf(dot(7f, 5.5f, 1.8f), dot(17f, 5.5f, 1.8f), dot(7f, 18.5f, 1.8f)))
    val Undo = line("undo", "M8,6 L4.5,9.5 L8,13", "M4.5,9.5 H14 a5,5 0 0,1 0,10 H10")
    val Redo = line("redo", "M16,6 L19.5,9.5 L16,13", "M19.5,9.5 H10 a5,5 0 0,0 0,10 H14")
    val Compact = line("compact", "M12,3.5 V9.5", "M9,7 L12,10 L15,7", "M12,20.5 V14.5", "M9,17 L12,14 L15,17", "M5,12 H19")
    val Diff = line("diff", "M12,4.5 V11.5", "M8.5,8 H15.5", "M8.5,17 H15.5", "M5,20.5 H19")
    val File = line("file", "M7,3.5 H13.5 L18.5,8.5 V19 a1.5,1.5 0 0,1 -1.5,1.5 H7 A1.5,1.5 0 0,1 5.5,19 V5 A1.5,1.5 0 0,1 7,3.5z", "M13.5,3.5 V8.5 H18.5")
    val Folder = line("folder", "M4.5,6 H9.5 L11.5,8.5 H19.5 a1.2,1.2 0 0,1 1.2,1.2 V17.5 a1.2,1.2 0 0,1 -1.2,1.2 H4.5 A1.2,1.2 0 0,1 3.3,17.5 V7.2 A1.2,1.2 0 0,1 4.5,6z")
    val Clock = line("clock", "M12,4 a8,8 0 1,0 0.01,0", "M12,8 V12.3 L15,14")
    val Bolt = line("bolt", "M13,3.5 L6,13.5 H11.5 L10.5,20.5 L18,10.5 H12.5z")
    /** Not let through: a circle with a stroke across it (the shield's tick reads as approved). */
    val Block = line("block", "M12,4 a8,8 0 1,0 0.01,0z", "M6.4,6.4 L17.6,17.6")
    val Shield = line("shield", "M12,3.5 L19,6 V11.5 c0,4.5 -3,7.6 -7,9 c-4,-1.4 -7,-4.5 -7,-9 V6z", "M9,12 L11.3,14.3 L15.3,9.8")
    val Form = line("form", "M6,6.5 H18", "M6,12 H18", "M6,17.5 H13", fills = listOf(dot(17f, 17.5f, 1.4f)))
    val Trash = line("trash", "M5,7 H19", "M9.5,7 V4.8 H14.5 V7", "M7,7 L7.8,19 a1.2,1.2 0 0,0 1.2,1.1 H15 a1.2,1.2 0 0,0 1.2,-1.1 L17,7", "M10.3,10.5 V16.5", "M13.7,10.5 V16.5")
    val Pencil = line("pencil", "M5,19 L5.8,15.2 L15.8,5.2 a1.6,1.6 0 0,1 2.3,0 l0.7,0.7 a1.6,1.6 0 0,1 0,2.3 L8.8,18.2z", "M14,7 L17,10")
    /** Windows on the computer's screen (the workbench): one window in front of another. */
    val Windows = line("windows", "M8,8 V6 a1.5,1.5 0 0,1 1.5,-1.5 H19 a1.5,1.5 0 0,1 1.5,1.5 V13.5 a1.5,1.5 0 0,1 -1.5,1.5 H17", "M5,8 H15.5 a1.5,1.5 0 0,1 1.5,1.5 V18 a1.5,1.5 0 0,1 -1.5,1.5 H5 A1.5,1.5 0 0,1 3.5,18 V9.5 A1.5,1.5 0 0,1 5,8z", "M3.5,11.5 H17")
    val Stack = line("stack", "M12,4 L20,8.2 L12,12.4 L4,8.2z", "M4,12.2 L12,16.4 L20,12.2", "M4,16.2 L12,20.4 L20,16.2")
    val Eye = line("eye", "M2.8,12 C5,7.8 8.2,5.8 12,5.8 s7,2 9.2,6.2 c-2.2,4.2 -5.4,6.2 -9.2,6.2 s-7,-2 -9.2,-6.2z", "M12,9.3 a2.7,2.7 0 1,0 0.01,0")
    val Warn = line("warn", "M12,4.5 L20.5,19 H3.5z", "M12,10 V14", fills = listOf(dot(12f, 16.6f, 1.1f)))
    /** Apps: three rounded app tiles and a round one (the collection of programs; not the nine dots of "everything"). */
    val Apps = line("apps",
        "M4,6.2 a2.2,2.2 0 0,1 2.2,-2.2 H8.8 a2.2,2.2 0 0,1 2.2,2.2 V8.8 a2.2,2.2 0 0,1 -2.2,2.2 H6.2 a2.2,2.2 0 0,1 -2.2,-2.2z",
        "M13,6.2 a2.2,2.2 0 0,1 2.2,-2.2 H17.8 a2.2,2.2 0 0,1 2.2,2.2 V8.8 a2.2,2.2 0 0,1 -2.2,2.2 H15.2 a2.2,2.2 0 0,1 -2.2,-2.2z",
        "M4,15.2 a2.2,2.2 0 0,1 2.2,-2.2 H8.8 a2.2,2.2 0 0,1 2.2,2.2 V17.8 a2.2,2.2 0 0,1 -2.2,2.2 H6.2 a2.2,2.2 0 0,1 -2.2,-2.2z",
        "M12.9,16.5 a3.6,3.6 0 1,0 7.2,0 a3.6,3.6 0 1,0 -7.2,0z")
    val Mesh = line("mesh", fills = listOf(dot(6f, 6f, 1.7f), dot(12f, 6f, 1.7f), dot(18f, 6f, 1.7f), dot(6f, 12f, 1.7f), dot(12f, 12f, 1.7f), dot(18f, 12f, 1.7f), dot(6f, 18f, 1.7f), dot(12f, 18f, 1.7f), dot(18f, 18f, 1.7f)))
    val Image = line("image", "M5,5.5 H19 a1.5,1.5 0 0,1 1.5,1.5 V17 a1.5,1.5 0 0,1 -1.5,1.5 H5 A1.5,1.5 0 0,1 3.5,17 V7 A1.5,1.5 0 0,1 5,5.5z", "M4,16 L8.5,11.5 L12.5,15.5 L15,13 L20,17.5", fills = listOf(dot(15.5f, 9.3f, 1.3f)))
    val Thought = line("thought", "M9,18.5 H15", "M10,21 H14", "M12,3.5 a6,6 0 0,0 -3.6,10.8 c0.7,0.6 1.1,1.2 1.1,2.2 h5 c0,-1 0.4,-1.6 1.1,-2.2 A6,6 0 0,0 12,3.5z")
    val Wrench = line("wrench", "M14.5,4.2 a4.5,4.5 0 0,0 -4.2,6.1 L4.6,16 a1.9,1.9 0 0,0 2.7,2.7 L13,13 a4.5,4.5 0 0,0 6.1,-4.2 L16.4,11.5 L13.8,10.9 L13.2,8.3z")
    val Globe = line("globe", "M12,4 a8,8 0 1,0 0.01,0", "M4,12 H20", "M12,4 c-2.6,2.4 -3.6,5 -3.6,8 s1,5.6 3.6,8 c2.6,-2.4 3.6,-5 3.6,-8 s-1,-5.6 -3.6,-8z")
    val Copy = line("copy", "M9,8 H17.5 a1.5,1.5 0 0,1 1.5,1.5 V18.5 a1.5,1.5 0 0,1 -1.5,1.5 H9 a1.5,1.5 0 0,1 -1.5,-1.5 V9.5 A1.5,1.5 0 0,1 9,8z", "M5,16 V5.5 A1.5,1.5 0 0,1 6.5,4 H15")
    val Play = line("play", "M8,5.5 L18,12 L8,18.5z")
    val Pause = line("pause", "M9,6 V18", "M15,6 V18", width = 2.4f)
    val Gauge = line("gauge", "M5.2,17.5 a8,8 0 1,1 13.6,0", "M12,13 L15.5,8.5", fills = listOf(dot(12f, 13f, 1.4f)))
    val Branch = line("branch", "M7,5 V19", "M17,5 V8 a5,5 0 0,1 -5,5 H7", fills = listOf(dot(7f, 4.5f, 1.6f), dot(17f, 4.5f, 1.6f), dot(7f, 19.5f, 1.6f)))
    val Target = line("target", "M12,4 a8,8 0 1,0 0.01,0", "M12,8.5 a3.5,3.5 0 1,0 0.01,0", fills = listOf(dot(12f, 12f, 1.1f)))
    val Book = line("book", "M5,5 H10.5 a1.5,1.5 0 0,1 1.5,1.5 V19.5 a1.5,1.5 0 0,0 -1.5,-1.5 H5z", "M19,5 H13.5 a1.5,1.5 0 0,0 -1.5,1.5 V19.5 a1.5,1.5 0 0,1 1.5,-1.5 H19z")
    val Puzzle = line("puzzle", "M9,5 a2,2 0 0,1 4,0 V6.5 H17.5 V11 H19 a2,2 0 0,1 0,4 H17.5 V19.5 H13 V18 a2,2 0 0,0 -4,0 V19.5 H4.5 V15 H6 a2,2 0 0,0 0,-4 H4.5 V6.5 H9z")
    val Chart = line("chart", "M5,19.5 V11", "M10,19.5 V5", "M15,19.5 V13.5", "M20,19.5 V8.5", width = 2.2f)
    val Link = line("link", "M10,14 a4,4 0 0,0 5.7,0 l3,-3 a4,4 0 0,0 -5.7,-5.7 l-1.2,1.2", "M14,10 a4,4 0 0,0 -5.7,0 l-3,3 a4,4 0 0,0 5.7,5.7 l1.2,-1.2")
    val Power = line("power", "M12,4 V11.5", "M7.5,6.8 a7,7 0 1,0 9,0")
    val Info = line("info", "M12,4 a8,8 0 1,0 0.01,0", "M12,11 V16.5", fills = listOf(dot(12f, 7.9f, 1.15f)))
    val Pin = line("pin", "M9,4 H15 L14,9.5 L17,13 H7 L10,9.5z", "M12,13 V20")
    val Rotate = line("rotate", "M12,4 a8,8 0 1,0 8,8", "M12,4 H16.5", "M12,4 V8.5")
    val Phone = line("phone", "M8.5,3.5 H15.5 a1.5,1.5 0 0,1 1.5,1.5 V19 a1.5,1.5 0 0,1 -1.5,1.5 H8.5 A1.5,1.5 0 0,1 7,19 V5 A1.5,1.5 0 0,1 8.5,3.5z", "M10.5,17.5 H13.5")
    val Text = line("text", "M5,6.5 H19", "M12,6.5 V18.5", "M9,18.5 H15")
    val ArrowUp = line("arrowUp", "M12,19 V5.5", "M6.5,11 L12,5.5 L17.5,11", width = 2.2f)
    val ArrowDown = line("arrowDown", "M12,5 V18.5", "M6.5,13 L12,18.5 L17.5,13", width = 2.2f)
    /** The desktop keys (the live window's key pad), drawn like the rest. */
    val Paste = line("paste", "M8.5,5 H6.5 A1.5,1.5 0 0,0 5,6.5 V19 a1.5,1.5 0 0,0 1.5,1.5 H17.5 a1.5,1.5 0 0,0 1.5,-1.5 V6.5 A1.5,1.5 0 0,0 17.5,5 H15.5", "M9.5,3.5 H14.5 a1,1 0 0,1 1,1 V6 a1,1 0 0,1 -1,1 H9.5 a1,1 0 0,1 -1,-1 V4.5 A1,1 0 0,1 9.5,3.5z", "M12,10.5 V16.5", "M9.5,14 L12,16.5 L14.5,14")
    val Backspace = line("backspace", "M9,6 H18.5 a1.5,1.5 0 0,1 1.5,1.5 V16.5 a1.5,1.5 0 0,1 -1.5,1.5 H9 L3.5,12z", "M11.5,9.5 L16,14.5", "M16,9.5 L11.5,14.5")
    val DeleteKey = line("delete-key", "M15,6 H5.5 A1.5,1.5 0 0,0 4,7.5 V16.5 a1.5,1.5 0 0,0 1.5,1.5 H15 L20.5,12z", "M8,9.5 L12.5,14.5", "M12.5,9.5 L8,14.5")
    val Tab = line("tab", "M4,12 H16.5", "M12.5,8 L16.5,12 L12.5,16", "M20,7 V17")
    /** The caret at a line's start / end (unlike Tab's arrow). */
    val Home = line("home-key", "M5.5,6 V18", "M9.5,9 H19", "M9.5,15 H15.5")
    val End = line("end-key", "M18.5,6 V18", "M5,9 H14.5", "M8.5,15 H14.5")
    val PageUp = line("page-up", "M7,12 L12,7 L17,12", "M7,17 L12,12 L17,17")
    val PageDown = line("page-down", "M7,7 L12,12 L17,7", "M7,12 L12,17 L17,12")
    val SelectAll = line("select-all", "M5,8 V6.5 A1.5,1.5 0 0,1 6.5,5 H8", "M16,5 H17.5 A1.5,1.5 0 0,1 19,6.5 V8", "M19,16 V17.5 A1.5,1.5 0 0,1 17.5,19 H16", "M8,19 H6.5 A1.5,1.5 0 0,1 5,17.5 V16", "M8.5,10 H15.5", "M8.5,14 H13")
    /** The key pad itself: four keys. */
    val Keys = line("keys", "M5.5,5 H9.5 a1,1 0 0,1 1,1 V10 a1,1 0 0,1 -1,1 H5.5 a1,1 0 0,1 -1,-1 V6 A1,1 0 0,1 5.5,5z", "M14.5,5 H18.5 a1,1 0 0,1 1,1 V10 a1,1 0 0,1 -1,1 H14.5 a1,1 0 0,1 -1,-1 V6 A1,1 0 0,1 14.5,5z", "M5.5,13 H9.5 a1,1 0 0,1 1,1 V18 a1,1 0 0,1 -1,1 H5.5 a1,1 0 0,1 -1,-1 V14 A1,1 0 0,1 5.5,13z", "M14.5,13 H18.5 a1,1 0 0,1 1,1 V18 a1,1 0 0,1 -1,1 H14.5 a1,1 0 0,1 -1,-1 V14 A1,1 0 0,1 14.5,13z")
    val Enter = line("enter", "M19,6 V11.5 a2.5,2.5 0 0,1 -2.5,2.5 H5.5", "M9.5,10 L5.5,14 L9.5,18", width = 2.2f)
    val Shrink = line("shrink", "M9.5,5 V9.5 H5", "M14.5,5 V9.5 H19", "M9.5,19 V14.5 H5", "M14.5,19 V14.5 H19")
    /** A game controller: the game stream. */
    val Mouse = line("mouse", "M12,3.5 a5.5,5.5 0 0,1 5.5,5.5 V15 a5.5,5.5 0 0,1 -11,0 V9 A5.5,5.5 0 0,1 12,3.5z", "M12,3.8 V8.5")
    val Bluetooth = line("bluetooth", "M7,7.6 L16.6,16.2 L12,20.3 V3.7 L16.6,7.8 L7,16.4")
    val Gamepad = line("gamepad", "M7.2,8 H16.8 a4,4 0 0,1 3.9,3.1 L21.7,15.8 a2.3,2.3 0 0,1 -4,2 L15.6,15.6 H8.4 L6.3,17.8 a2.3,2.3 0 0,1 -4,-2 L3.3,11.1 A4,4 0 0,1 7.2,8z", "M8,10.4 V13.6", "M6.4,12 H9.6", fills = listOf(dot(15.4f, 11f, 1.1f), dot(17.4f, 13f, 1.1f)))
    val Expand = line("expand", "M5,9.5 V5 H9.5", "M19,9.5 V5 H14.5", "M5,14.5 V19 H9.5", "M19,14.5 V19 H14.5")
}
