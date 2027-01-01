package dev.send.matrix

import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.icu.text.BreakIterator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

// ---- Emoji-only messages ---------------------------------------------------------------------------------------

/** Most emoji a message may have to be drawn large, without a bubble. */
private const val JUMBO_LIMIT = 3

private fun isEmoji(cluster: String): Boolean {
    val points = cluster.codePoints().toArray()
    fun has(point: Int, property: Int) = UCharacter.hasBinaryProperty(point, property)
    // Digits and "©" are only emoji when a variation selector says so.
    return points.any { has(it, UProperty.EMOJI_PRESENTATION) } || (points.any { has(it, UProperty.EMOJI) } && 0xFE0F in points)
}

/** How many emoji [text] is made of when it is nothing but one to three of them, else 0. */
internal fun jumboEmoji(text: String): Int {
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > 64) return 0
    // Nothing below © (U+00A9, the lowest emoji) can be one, and the variation selector that makes
    // a digit or © into one sits far above it, so plain ASCII words — most short messages, and
    // this runs for every bubble that scrolls into view — never build an ICU BreakIterator or
    // split into clusters only to be told they are not emoji.
    if (trimmed.none { it >= '©' }) return 0
    val clusters = BreakIterator.getCharacterInstance().run {
        setText(trimmed)
        generateSequence(first()) { next().takeIf { it != BreakIterator.DONE } }.toList().zipWithNext { start, end -> trimmed.substring(start, end) }
    }.filter { it.isNotBlank() }
    return if (clusters.size in 1..JUMBO_LIMIT && clusters.all(::isEmoji)) clusters.size else 0
}

// ---- Full-screen effects (Settings → Show expressive animations) -------------------------------------------------

internal enum class ScreenEffect { Confetti, Hearts, Balloons, Snow, Fireworks }

/** A festive phrase: words, matched whole in lower-case text, or an emoji a message of just emoji may carry. */
private class EffectPhrase(val text: String) {
    val words: Regex? = if (text.none { it.isLetter() }) null
        else Regex("(^|[^\\p{L}])${Regex.escape(text)}($|[^\\p{L}]|s\\b)")
}

private val EFFECT_PHRASES = listOf(
    ScreenEffect.Fireworks to listOf("happy new year"),
    ScreenEffect.Balloons to listOf("happy birthday", "🎈"),
    ScreenEffect.Confetti to listOf("congratulations", "congrats", "🎉", "🎊"),
    ScreenEffect.Hearts to listOf("i love you", "love you", "happy valentine", "❤️", "😍", "🥰"),
    ScreenEffect.Snow to listOf("merry christmas", "happy holidays", "let it snow", "❄️"),
).map { (effect, phrases) -> effect to phrases.map(::EffectPhrase) }

/** The effect a message sets off: a festive phrase in a short message, or a message of just such an emoji. */
internal fun screenEffectFor(text: String): ScreenEffect? {
    if (text.length > 120) return null
    val lower = text.lowercase()
    val emojiOnly = jumboEmoji(text) > 0
    // The phrases' patterns are compiled once, above: compiling them per message was most of this's cost.
    return EFFECT_PHRASES.firstOrNull { (_, phrases) ->
        phrases.any { phrase -> phrase.words?.containsMatchIn(lower) ?: (emojiOnly && phrase.text in text) }
    }?.first
}

internal const val SCREEN_EFFECT_TAG = "screenEffect"
private const val EFFECT_MS = 3_200

/**
 * Watches the newest message for one that sets an effect off. Only the tail is looked at, and only whether
 * it has been the tail before: building a set of every loaded message's key on every diff (a reaction, a
 * receipt) was the conversation's tax for a party trick. Older history paged in never becomes the tail, and
 * a message that was the tail when it arrived doesn't play again when the one after it is deleted. A festive
 * message that lands in the middle of the list (a gap filled) is missed, where it used to play.
 */
internal class ScreenEffectWatcher(private val openedAt: Long) {
    private val seenTails = HashSet<String>()
    private var started = false

    /** The effect [messages]' newest message sets off, as its key and effect; null where it sets off none. */
    fun onMessages(messages: List<MatrixMessage>): Pair<String, ScreenEffect>? {
        val tail = messages.lastOrNull() ?: return null
        val fresh = started && tail.key !in seenTails
        seenTails += tail.key
        started = true
        if (!fresh || tail.timestampMillis < openedAt || tail.call != null || tail.deleted) return null
        return screenEffectFor(tail.text)?.let { tail.key to it }
    }
}

/** Plays the newest message's effect over the conversation as it is sent or arrives; what was there before stays still. */
@Composable
internal fun ScreenEffects(messages: List<MatrixMessage>, enabled: Boolean, modifier: Modifier = Modifier) {
    val watcher = remember { ScreenEffectWatcher(System.currentTimeMillis()) }
    var playing by remember { mutableStateOf<Pair<String, ScreenEffect>?>(null) }
    LaunchedEffect(messages, enabled) {
        // Watched even while off, so turning it on doesn't play what arrived meanwhile.
        val effect = watcher.onMessages(messages)
        if (enabled && effect != null) playing = effect
    }
    val (key, effect) = playing ?: return
    androidx.compose.runtime.key(key) {
        val progress = remember { Animatable(0f) }
        LaunchedEffect(Unit) {
            progress.animateTo(1f, tween(EFFECT_MS, easing = LinearEasing))
            playing = null
        }
        val particles = remember { List(if (effect == ScreenEffect.Balloons) 14 else 70) { Particle(Random(key.hashCode() * 31 + it)) } }
        Canvas(modifier.fillMaxSize().testTag(SCREEN_EFFECT_TAG)) { draw(effect, particles, progress.value) }
    }
}

/** Fixed random traits of one piece; where it is follows from the time alone. */
private class Particle(random: Random) {
    val x = random.nextFloat()
    val delay = random.nextFloat() * .35f
    val speed = .8f + random.nextFloat() * .5f
    val size = .6f + random.nextFloat() * .8f
    val sway = random.nextFloat() * 2 * PI.toFloat()
    val spin = (random.nextFloat() - .5f) * 1_440f
    val color = PARTY[random.nextInt(PARTY.size)]
    val burst = random.nextInt(5)
}

private val PARTY = listOf(0xFFEA4335, 0xFFFBBC04, 0xFF34A853, 0xFF4285F4, 0xFFF538A0, 0xFFA142F4).map(::Color)

private fun DrawScope.heart(center: Offset, width: Float, color: Color, alpha: Float) = drawPath(
    Path().apply {
        moveTo(center.x, center.y + width * .45f)
        cubicTo(center.x - width * .9f, center.y - width * .15f, center.x - width * .35f, center.y - width * .7f, center.x, center.y - width * .2f)
        cubicTo(center.x + width * .35f, center.y - width * .7f, center.x + width * .9f, center.y - width * .15f, center.x, center.y + width * .45f)
        close()
    },
    color, alpha = alpha,
)

private fun DrawScope.draw(effect: ScreenEffect, particles: List<Particle>, time: Float) {
    // Everything has faded out by the end, wherever it is.
    val fade = ((1f - time) / .2f).coerceIn(0f, 1f)
    particles.forEach { p ->
        val t = ((time - p.delay) / (1f - .35f) * p.speed).coerceAtLeast(0f)
        if (t <= 0f) return@forEach
        val swing = sin(p.sway + t * 7f) * 18.dp.toPx()
        val unit = 10.dp.toPx() * p.size
        when (effect) {
            ScreenEffect.Confetti -> {
                val at = Offset(p.x * size.width + swing, -unit + t * (size.height + 2 * unit))
                rotate(p.spin * t, at) {
                    // Turning in the air: the strip narrows and widens.
                    val width = unit * (.25f + .75f * kotlin.math.abs(cos(p.sway + t * 9f)))
                    drawRect(p.color, Offset(at.x - width / 2, at.y - unit * .3f), Size(width, unit * .6f), alpha = fade)
                }
            }
            ScreenEffect.Snow -> drawCircle(
                Color(0xFFAECBFA), unit * .4f, Offset(p.x * size.width + swing * 1.5f, -unit + t * .8f * size.height), alpha = fade * .9f,
            )
            ScreenEffect.Hearts -> heart(
                Offset(p.x * size.width + swing, size.height + unit - t * size.height * 1.05f), unit * 1.8f, if (p.burst % 2 == 0) Color(0xFFEA4335) else Color(0xFFF538A0), fade * .9f,
            )
            ScreenEffect.Balloons -> {
                val width = 44.dp.toPx() * p.size
                val at = Offset(p.x * size.width + swing, size.height + width * 1.5f - t * (size.height + width * 3))
                drawLine(p.color, Offset(at.x, at.y + width * .6f), Offset(at.x - swing * .4f, at.y + width * 1.5f), 1.5.dp.toPx(), alpha = fade * .7f)
                drawOval(p.color, Offset(at.x - width / 2, at.y - width * .6f), Size(width, width * 1.2f), alpha = fade * .92f)
                drawOval(Color.White, Offset(at.x - width * .28f, at.y - width * .42f), Size(width * .18f, width * .3f), alpha = fade * .45f)
            }
            ScreenEffect.Fireworks -> {
                // Five shells, one after another; each piece flies out from its shell and sinks as it dims.
                val shell = Random(p.burst * 97 + 5)
                val center = Offset(size.width * (.15f + .7f * shell.nextFloat()), size.height * (.15f + .35f * shell.nextFloat()))
                val local = ((time - p.burst * .15f) / .35f).coerceIn(0f, 1f)
                if (local > 0f && local < 1f) {
                    val reach = (1f - (1f - local).pow(3)) * 130.dp.toPx() * (.5f + p.x * .5f)
                    drawCircle(PARTY[p.burst], unit * .35f, center + Offset(cos(p.sway) * reach, sin(p.sway) * reach + local * local * 50.dp.toPx()), alpha = 1f - local)
                }
            }
        }
    }
}

// ---- Reactions ---------------------------------------------------------------------------------------------------

internal const val REACTIONS_SHEET_TAG = "reactionsSheet"

/** Who reacted with what; tapping your own reaction takes it back. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReactionsSheet(message: MatrixMessage, ownUserId: String?, nameOf: (userId: String) -> String, onRemove: (emoji: String) -> Unit, onDismiss: () -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(message.reactions.isEmpty()) { if (message.reactions.isEmpty()) dismiss() }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        ReactionList(message, ownUserId, nameOf, onRemove)
    }
}

@Composable
internal fun ReactionList(message: MatrixMessage, ownUserId: String?, nameOf: (userId: String) -> String, onRemove: (emoji: String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    // Everyone who reacted, in the order they are listed; the sheet composes the rows on screen
    // and scrolls to the rest, where a column composed all five hundred of a busy message at once
    // (and had nowhere to scroll to). Nobody is capped out of the list.
    val rows = remember(message.reactions, message.reactionSenders) {
        message.reactions.flatMap { emoji -> message.reactionSenders[emoji].orEmpty().map { userId -> emoji to userId } }
    }
    LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 600.dp).navigationBarsPadding().padding(bottom = 16.dp).testTag(REACTIONS_SHEET_TAG),
    ) {
        item(key = "title") {
            Text(str(R.string.reactions), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp))
        }
        items(rows, key = { (emoji, userId) -> "$emoji $userId" }) { (emoji, userId) ->
            val own = userId == ownUserId
            Row(
                Modifier.fillMaxWidth().then(if (own) Modifier.clickable(onClickLabel = str(R.string.remove_2)) { onRemove(emoji) } else Modifier)
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Avatar(name = nameOf(userId), size = 40.dp)
                Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                    Text(if (own) str(R.string.you) else nameOf(userId), style = MaterialTheme.typography.bodyLarge)
                    if (own) Text(str(R.string.tap_to_remove), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                Box { Text(emoji, fontSize = 24.sp) }
            }
        }
    }
}
