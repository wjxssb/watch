package io.ocwatch.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.Text
import io.ocwatch.app.App
import io.ocwatch.app.data.Msg
import io.ocwatch.app.data.Part
import io.ocwatch.app.data.Transcript
import io.ocwatch.app.net.arr
import io.ocwatch.app.net.get
import io.ocwatch.app.net.long
import io.ocwatch.app.net.obj
import io.ocwatch.app.net.text
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** The tool an agent ends a turn with: a recap, one question, and up to three answers. */
const val NEXT_STEP = "next_step"

/** What a tapped answer writes on the message it sends, so the card knows it was answered and by which key. */
const val NEXT_STEP_MARK = "opencode.next_step"

class StepOption(val label: String, val message: String) {
    /** The words a tap sends say more than the key does: the wearer must read them before they send them. */
    val spellsOut: Boolean get() = message.trim() != label.trim()
}

class NextStep(val recap: String, val ask: String, val options: List<StepOption>)

/** The card as the agent wrote it (`next_step`'s input); missing pieces simply are not there. */
fun parseNextStep(input: JsonElement?): NextStep {
    val options = input["options"].arr.mapNotNull { it.obj }.mapNotNull { o ->
        val label = o["label"].text
        if (label.isBlank()) null else StepOption(label, o["message"].text.ifEmpty { label })
    }
    return NextStep(input["recap"].text, input["ask"].text, options.take(3))
}

/**
 * How the card was answered, from the messages that came after it: null while nothing has, [ANSWERED_IN_CHAT]
 * when the wearer simply wrote something, or the number of the key they tapped. Only the first message after
 * the card counts — once the conversation has gone on, the card is settled whatever it says.
 */
const val ANSWERED_IN_CHAT = -1

fun nextStepAnswer(after: List<JsonObject>, partID: String): Int? {
    val reply = after.firstOrNull { it["type"].text == "user" } ?: return null
    val mark = reply.get("metadata")?.get(NEXT_STEP_MARK).obj ?: return ANSWERED_IN_CHAT
    if (mark["partID"].text != partID) return ANSWERED_IN_CHAT
    return mark["option"]?.let { it.long.toInt() } ?: ANSWERED_IN_CHAT
}

/** The messages of [t] after [msg], in order. */
private fun after(t: Transcript, msg: Msg): List<JsonObject> {
    val at = t.items.indexOfFirst { it.id == msg.id }
    return if (at < 0) emptyList() else t.items.drop(at + 1).map { it.json }
}

/** A card still waiting for an answer: the call finished, it offers answers, and nothing has answered it. */
fun nextStepOpen(t: Transcript, msg: Msg, part: Part): Boolean =
    part.status == "completed" && parseNextStep(part.input).options.isNotEmpty() && nextStepAnswer(after(t, msg), part.id) == null

/**
 * The card as a quote: what it recapped, what it asked, and the answers it offered. A wearer who wants to ask
 * about the question instead of answering it holds the card, and these words go into their next message.
 */
fun nextStepQuote(card: NextStep): String = buildList {
    if (card.recap.isNotEmpty()) add(card.recap)
    if (card.ask.isNotEmpty()) add(card.ask)
    for (o in card.options) add("· " + o.label)
}.joinToString("\n")

/** Long-press on the card: its words join the message being gathered, like a long-press anywhere else. */
fun quoteNextStep(app: App, card: NextStep) {
    val text = nextStepQuote(card)
    if (text.isEmpty()) return
    val draft = AskState.gather(app.store.lastSessionId, app.ui.directory)
    app.store.toast(if (draft.draft.addQuote(Quote(text, "下一步"))) "已引用这张卡" else "已引用过")
}

/**
 * Cards whose answer is on its way. A tap takes a moment to reach the PC, and the keys stay on screen until the
 * answer comes back as a message: without this, two taps sent two messages and started two pieces of work
 * (Codex on #1).
 */
private val answering = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()

fun answeringNextStep(part: Part): Boolean = answering[part.id] == true

/** Sends the answer the wearer tapped as their own next message, marked with the card and key it came from. */
fun answerNextStep(app: App, sessionId: String, msg: Msg, part: Part, index: Int, option: StepOption) {
    if (answering.put(part.id, true) == true) return
    app.store.act("回答") {
        try {
            app.store.prompt(
                sessionId, option.message,
                metadata = mapOf(NEXT_STEP_MARK to mapOf("messageID" to msg.id, "partID" to part.id, "option" to index)),
            )
        } catch (e: Throwable) {
            answering.remove(part.id)                 // it did not go out: the keys work again
            throw e
        }
    }
}

// ------------------------------------------------------------------- in the transcript

/**
 * The card under the answer it belongs to, for as long as the conversation lasts: the recap, the question, and
 * either its keys (while it is open) or what answered it. An open card's keys work here too, so a wearer who
 * scrolled away from the full-screen card can still answer it.
 */
@Composable
fun NextStepRow(t: Transcript, msg: Msg, part: Part) {
    val app = LocalApp.current
    val card = remember(part.input) { parseNextStep(part.input) }
    val answer = nextStepAnswer(after(t, msg), part.id)
    val open = part.status == "completed" && card.options.isNotEmpty() && answer == null
    Row(Modifier.fillMaxWidth()) {
        // The same mark the PC's card has: a bright edge while it waits, a quiet one once it is settled.
        Box(Modifier.width(3.dp).heightIn(min = 40.dp).clip(RoundedCornerShape(2.dp)).background(if (open) T.c.accent else T.c.line))
        val ctx = androidx.compose.ui.platform.LocalContext.current
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(4.dp, 14.dp, 14.dp, 4.dp)).background(T.c.surface)
                // Holding the card quotes it; a tap on it does nothing, so the keys below stay the only way to answer.
                .pointerInput(part.id) { detectTapGestures(onLongPress = { Haptics.click(ctx); quoteNextStep(app, card) }) }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Forward, null, Modifier.size(11.dp), tint = if (open) T.c.accent else T.c.faint)
                Spacer(Modifier.width(4.dp))
                Text("下一步", style = T.t.tiny, color = if (open) T.c.accent else T.c.faint)
            }
            if (card.recap.isNotEmpty()) Text(card.recap, style = T.t.small, color = T.c.text)
            if (card.ask.isNotEmpty()) Text(card.ask, style = T.t.body.copy(fontWeight = FontWeight.SemiBold), color = T.c.text)
            if (open) {
                val sending = answeringNextStep(part)
                for ((i, o) in card.options.withIndex()) StepKey(o, first = i == 0, compact = true, waiting = sending) {
                    answerNextStep(app, t.sessionId, msg, part, i, o)
                }
            } else if (card.ask.isNotEmpty() && answer != null) {
                val chosen = card.options.getOrNull(answer)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Check, null, Modifier.size(11.dp), tint = T.c.green)
                    Spacer(Modifier.width(4.dp))
                    Text(chosen?.label ?: "在对话里回答了", style = T.t.tiny, color = T.c.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** One answer: the key's own words, and under them, when they differ, what a tap will say in the wearer's name. */
@Composable
private fun StepKey(option: StepOption, first: Boolean, compact: Boolean, waiting: Boolean = false, onClick: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(
        Modifier.fillMaxWidth().heightIn(min = if (compact) 38.dp else 46.dp)
            .clip(RoundedCornerShape(if (compact) 14.dp else 20.dp))
            .background(if (first) T.c.accent else T.c.surfaceHi)
            .alpha(if (waiting) 0.55f else 1f)
            .clickable(enabled = !waiting) { Haptics.click(ctx); onClick() }
            .padding(horizontal = 12.dp, vertical = if (compact) 7.dp else 9.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            option.label, style = (if (compact) T.t.small else T.t.body).copy(fontWeight = FontWeight.SemiBold),
            color = if (first) T.c.onAccent else T.c.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        // The agent wrote these words; the wearer answers for what they read (never for what they did not see).
        if (option.spellsOut) Text(
            option.message, style = T.t.tiny,
            color = if (first) T.c.onAccent.copy(alpha = 0.75f) else T.c.muted,
            maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp),
        )
    }
}

// ------------------------------------------------------------------- over the conversation

/**
 * The card the newest answer ended on, over the conversation, the way a permission is: the question, its answers
 * as keys big enough for a finger, each with the words it will send, and the way to say something else. It is
 * only ever the live one: once the session has moved on, the card is settled and acts no more.
 */
@Composable
fun NextStepSheet(sessionId: String, t: Transcript, msg: Msg, part: Part, onDismiss: () -> Unit) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val card = remember(part.input) { parseNextStep(part.input) }
    // Back puts the card away and leaves the conversation where it was, instead of leaving the session.
    androidx.activity.compose.BackHandler(enabled = true) { onDismiss() }
    ListScreen { ctx ->
        item {
            val held = androidx.compose.ui.platform.LocalContext.current
            Column(
                // The same hold as on the card in the conversation: the question itself goes into a message.
                morph(ctx.spec).fillMaxWidth().padding(horizontal = 12.dp)
                    .pointerInput(part.id) { detectTapGestures(onLongPress = { Haptics.click(held); quoteNextStep(app, card) }) },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Ic.Forward, null, Modifier.size(13.dp), tint = T.c.accent)
                    Spacer(Modifier.width(4.dp))
                    Text("下一步", style = T.t.tiny, color = T.c.accent)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    card.ask.ifEmpty { card.recap }, style = T.t.title, color = T.c.text,
                    textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (card.ask.isNotEmpty() && card.recap.isNotEmpty()) item {
            Text(
                card.recap, style = T.t.small, color = T.c.muted, textAlign = TextAlign.Center,
                modifier = reading(ctx).padding(horizontal = 12.dp),
            )
        }
        items(card.options.size, key = { "o$it" }) { i ->
            val sending = answeringNextStep(part)
            StepKey(card.options[i], first = i == 0, compact = false, modifierOf = morph(ctx.spec), waiting = sending) {
                answerNextStep(app, sessionId, msg, part, i, card.options[i])
            }
        }
        item {
            Item("说点别的", icon = Ic.Keyboard, tint = T.c.muted, modifier = morph(ctx.spec)) {
                nav.go("compose", Drafts.forSession(sessionId))
            }
        }
        // The card stays in the transcript either way: this only puts it away to read what led to it.
        item { Item("先看对话", icon = Ic.Up, tint = T.c.muted, modifier = morph(ctx.spec), onClick = onDismiss) }
    }
}

/**
 * The card the conversation is waiting on now: the newest message is an answer that ended on one, and nothing
 * has answered it. Null once anything came after it — a settled card never acts again.
 */
fun liveNextStep(t: Transcript): Pair<Msg, Part>? {
    // Notes between the turns (a run ending, a model change) are not the conversation moving on; a message is.
    val last = t.items.lastOrNull { it.type == "assistant" || it.type == "user" } ?: return null
    if (last.type != "assistant") return null
    val part = last.parts.lastOrNull { it.kind == "tool" && it.name == NEXT_STEP } ?: return null
    return if (nextStepOpen(t, last, part)) last to part else null
}

/** [StepKey] where the row brings its own modifier (the curved list gives each row one). */
@Composable
private fun StepKey(option: StepOption, first: Boolean, compact: Boolean, modifierOf: Modifier, waiting: Boolean = false, onClick: () -> Unit) {
    Box(modifierOf) { StepKey(option, first, compact, waiting, onClick) }
}
