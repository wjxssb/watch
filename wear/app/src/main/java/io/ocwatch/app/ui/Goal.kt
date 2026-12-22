package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.bool
import io.ocwatch.app.net.get
import io.ocwatch.app.net.jsonOf
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.path
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonObject

/** A goal's state in the wearer's words. */
internal fun goalWords(g: JsonObject): String = when (g["state"].text) {
    "active" -> "Working on it"
    "waiting" -> "Waiting for its background work"
    "paused" -> if (g["blocked"].bool) "It needs you to go on" else "Paused"
    "stopped" -> if (g["exhausted"].bool) "Its budget is used up" else "Stopped"
    "review" -> "Finished: yours to accept"
    "done" -> if (g["verified"].bool) "Done and checked" else "Done"
    else -> g["state"].text
}

/**
 * A conversation's goal: the finish line it works toward by itself, how far it is, and what can be done with it now.
 * The PC says all of it (the goal plugin's own view, the same one the sidebar on the PC shows), including which of the
 * four things can be done at the moment; this page had fallen behind it, and showed the bare record and an "Accept"
 * the PC did not know (2026-12-21).
 */
@Composable
fun GoalScreen(sessionId: String) {
    val store = LocalApp.current.store
    val nav = LocalNav.current
    val set = rememberTextInput { text ->
        store.act("Set the goal") {
            // A command, not a message: sent as words, "/goal …" was only read by the model and no goal was set.
            store.api.post("/api/session/$sessionId/command", jsonOf("name" to "goal", "text" to text))
            store.toast("The goal is set")
            nav.back()
        }
    }
    fun input(m: Map<String, Any>) = jsonOf("input" to m)
    Loaded("goal$sessionId", "Goal", load = {
        store.api.post("/api/rpc/opencode-goal/view", input(mapOf("sessionID" to sessionId))).path("output", "goal").obj ?: JsonObject(emptyMap())
    }) { g, reload ->
        AskWhileSeen(5_000, sessionId, first = false) { reload(); true }
        GoalPage(g, onSet = { set("What should be true when it is done?", null) }) { op ->
            store.act("Goal") {
                val r = store.api.post("/api/rpc/opencode-goal/act", input(mapOf("sessionID" to sessionId, "op" to op)))["output"].obj
                if (r["refused"].text.isNotEmpty()) store.toast("The goal has moved on: look again")
                reload()
            }
        }
    }
}

@Composable
internal fun GoalPage(g: JsonObject, onSet: () -> Unit, onAct: (String) -> Unit) {
    val nav = LocalNav.current
    val can = g["actions"].arr.map { it.text }
    val steps = g["milestones"].arr.mapNotNull { it.obj }
    ListScreen { ctx ->
        if (g.isEmpty()) {
            item { Heading("Goal", sub = "It works on until this is reached", modifier = morph(ctx.spec)) }
            item { Item("Set a goal", icon = Ic.Target, modifier = morph(ctx.spec), onClick = onSet) }
            return@ListScreen
        }
        item { Heading("Goal", sub = goalWords(g), modifier = morph(ctx.spec)) }
        val aim = g["condition"].text
        item {
            Text(aim, style = T.t.small, color = T.c.text, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = morph(ctx.spec).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface)
                    .clickable(onClickLabel = "Read all of it") { nav.go("text", TextArgs("Goal", aim)) }.padding(horizontal = 14.dp, vertical = 9.dp))
        }
        // Only what the PC says can be done now.
        val acts = listOfNotNull(
            if ("confirm" in can) Triple(Ic.Check, "Accept", "confirm") else null,
            if ("resume" in can) Triple(Ic.Play, "Go on", "resume") else null,
            if ("pause" in can) Triple(Ic.Pause, "Pause", "pause") else null,
        )
        if (acts.isNotEmpty()) item {
            Row(morph(ctx.spec).fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                for ((icon, label, op) in acts) RoundAction(icon, label = label, tint = if (op == "confirm") T.c.green else T.c.text) { onAct(op) }
            }
        }
        item {
            Facts(listOfNotNull(
                if (steps.isNotEmpty()) Fact("Steps", "${g["passed"].long} / ${steps.size}", if (g["passed"].long == steps.size.toLong()) T.c.green else T.c.accent) else null,
                Fact("Turns", "${g["turns"].long} / ${g["maxTurns"].long}"),
                Fact("Time", "${spanWords(g["minutes"].long)} / ${spanWords(g["maxMinutes"].long)}"),
            ), morph(ctx.spec))
        }
        if (steps.isNotEmpty()) item {
            Column(morph(ctx.spec).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(T.c.surface).padding(vertical = 5.dp)) {
                for (m in steps) StepLine(m) { nav.go("text", TextArgs(m["title"].text, m["evidence"].text)) }
            }
        }
        val next = g["next"].text
        if (next.isNotEmpty() && g["state"].text != "done") item {
            Item("Next", sub = next, icon = Ic.Forward, tint = T.c.muted, modifier = morph(ctx.spec)) { nav.go("text", TextArgs("Next", next)) }
        }
        val note = g["note"].text
        if (note.isNotEmpty()) item {
            Item(if (g["blocked"].bool) "What it needs" else "Its last word", sub = note, icon = Ic.Chat, tint = if (g["blocked"].bool) T.c.yellow else T.c.muted, modifier = morph(ctx.spec)) { nav.go("text", TextArgs("Goal", note)) }
        }
        if ("clear" in can) item {
            ConfirmItem("Clear the goal", "Tap again to clear it", icon = Ic.Trash, tint = T.c.red, titleColor = T.c.red, modifier = morph(ctx.spec)) { onAct("clear") }
        }
    }
}

/** One step of a goal: its mark, its words, and what shows it (behind a tap, when the PC has any). */
@Composable
private fun StepLine(m: JsonObject, onOpen: () -> Unit) {
    val (icon, tint) = when (m["status"].text) {
        "passed" -> Ic.Check to T.c.green
        "failed" -> Ic.Close to T.c.red
        "in_progress" -> Ic.Play to T.c.accent
        else -> null to T.c.faint
    }
    val shown = m["evidence"].text.isNotEmpty()
    Row(
        Modifier.fillMaxWidth().then(if (shown) Modifier.clickable(onClickLabel = "What shows it", onClick = onOpen) else Modifier).padding(horizontal = 14.dp, vertical = 5.dp).heightIn(min = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
            if (icon != null) Icon(icon, m["status"].text, Modifier.size(13.dp), tint = tint)
            else Box(Modifier.size(5.dp).clip(CircleShape).background(tint))
        }
        Spacer(Modifier.width(8.dp))
        Text(m["title"].text, style = T.t.small, color = if (icon == null) T.c.muted else T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

/** 45m, 3h, 1h 20m. */
internal fun spanWords(minutes: Long): String = when {
    minutes < 60 -> "${minutes}m"
    minutes % 60 == 0L || minutes >= 600 -> "${minutes / 60}h"
    else -> "${minutes / 60}h ${minutes % 60}m"
}
