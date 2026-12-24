package dev.send.matrix

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath
import kotlinx.coroutines.launch

/** What the stool stands on, one shape for each thing that happens; each fills the square from 0 to 1. */
private val HERO_SHAPES: List<RoundedPolygon> by lazy {
    listOf(
        RoundedPolygon.circle(12),
        RoundedPolygon.star(6, innerRadius = 0.76f, rounding = CornerRounding(0.35f), innerRounding = CornerRounding(0.35f)),
        RoundedPolygon.star(8, innerRadius = 0.84f, rounding = CornerRounding(0.2f), innerRounding = CornerRounding(0.2f)),
        RoundedPolygon.star(12, innerRadius = 0.9f, rounding = CornerRounding(0.3f), innerRounding = CornerRounding(0.3f)),
    ).map { it.normalized() }
}
private val HERO_MORPHS: List<Morph> by lazy { HERO_SHAPES.zipWithNext { from, to -> Morph(from, to) } }

// Material 3's expressive spatial springs (https://m3.material.io/blog/m3-expressive-motion-theming).
private fun <T> popIn(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.6f, stiffness = 800f)
private fun <T> glide(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
private fun <T> settle(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 200f)

/** Time passing, on the clock of the animations: with animations off in Android, none of it does. */
private suspend fun beat(millis: Int) {
    Animatable(0f).animateTo(1f, tween(millis, easing = LinearEasing))
}

/**
 * A conversation around the stool: it lands, someone asks, someone answers, and a call starts. One thing moves at a
 * time, the shape under it changing with each; after about four seconds it is a still picture.
 */
@Composable
internal fun WelcomeHero(played: Boolean, onPlayed: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val done = remember { played }
    val start = if (done) 1f else 0f
    val ground = remember { Animatable(start) }
    val stool = remember { Animatable(start) }
    val shape = remember { Animatable(if (done) HERO_MORPHS.size.toFloat() else 0f) }
    val question = remember { Animatable(start) }
    val answer = remember { Animatable(start) }
    val call = remember { Animatable(start) }
    // How many of the two have finished typing.
    var written by remember { mutableIntStateOf(if (done) 2 else 0) }
    LaunchedEffect(Unit) {
        if (done) return@LaunchedEffect
        launch { ground.animateTo(1f, settle()) }
        beat(140)
        launch { stool.animateTo(1f, popIn()) }
        beat(460)
        launch { question.animateTo(1f, popIn()) }
        beat(650)
        written = 1
        launch { shape.animateTo(1f, settle()) }
        beat(600)
        launch { answer.animateTo(1f, popIn()) }
        beat(750)
        written = 2
        launch { shape.animateTo(2f, settle()) }
        beat(700)
        launch { call.animateTo(1f, popIn()) }
        shape.animateTo(3f, settle())
        onPlayed()
    }
    // A picture, not something to read out or to touch.
    Box(modifier.requiredSize(312.dp, 288.dp).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        Spacer(
            Modifier.size(252.dp).graphicsLayer { scaleX = ground.value; scaleY = ground.value }.drawWithCache {
                val path = android.graphics.Path()
                onDrawBehind {
                    val at = shape.value
                    val step = at.toInt().coerceIn(0, HERO_MORPHS.size - 1)
                    path.rewind()
                    // Springs run past their end; a shape can only go so far.
                    HERO_MORPHS[step].toPath((at - step).coerceIn(0f, 1f), path)
                    rotate(45f * at) {
                        scale(this.size.minDimension, pivot = Offset.Zero) { drawPath(path.asComposePath(), colors.primaryContainer) }
                    }
                }
            },
        )
        SendBrandLogo(
            size = 112.dp,
            modifier = Modifier.graphicsLayer {
                // Dropped into place, on its feet.
                val landed = stool.value
                transformOrigin = TransformOrigin(0.5f, 1f)
                alpha = (landed * 3f).coerceIn(0f, 1f)
                translationY = -56.dp.toPx() * (1f - landed)
                scaleY = 0.8f + 0.2f * landed
                scaleX = 1.2f - 0.2f * landed
            },
        )
        HeroBubble(
            str(R.string.fika_at_three), typing = written < 1, color = colors.surfaceBright, ink = colors.onSurface,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 6.dp, bottomEnd = 24.dp),
            modifier = Modifier.align(Alignment.TopStart).offset(x = 4.dp, y = 20.dp).popping(question, TransformOrigin(0f, 1f)),
        )
        HeroBubble(
            str(R.string.save_me_a_stool), typing = written < 2, color = colors.primary, ink = colors.onPrimary,
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp, bottomStart = 24.dp, bottomEnd = 6.dp),
            modifier = Modifier.align(Alignment.BottomEnd).offset(x = (-4).dp, y = (-16).dp).popping(answer, TransformOrigin(1f, 1f)),
        )
        Box(
            Modifier.align(Alignment.TopEnd).offset(x = (-14).dp, y = 44.dp).popping(call, TransformOrigin.Center).size(60.dp).background(colors.tertiary, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Call, contentDescription = null, tint = colors.onTertiary, modifier = Modifier.size(28.dp)) }
    }
}

private fun Modifier.popping(progress: Animatable<Float, *>, from: TransformOrigin) = graphicsLayer {
    transformOrigin = from
    scaleX = progress.value
    scaleY = progress.value
    alpha = (progress.value * 4f).coerceIn(0f, 1f)
}

/** Three dots, then the words; the bubble grows from its own corner to fit them. */
@Composable
private fun HeroBubble(words: String, typing: Boolean, color: Color, ink: Color, shape: Shape, modifier: Modifier) {
    Surface(modifier = modifier, shape = shape, color = color, contentColor = ink) {
        AnimatedContent(
            targetState = typing,
            transitionSpec = { (fadeIn(tween(150, delayMillis = 60)) togetherWith fadeOut(tween(60))).using(SizeTransform(clip = false) { _, _ -> glide() }) },
            contentAlignment = Alignment.CenterStart,
            label = "bubble",
        ) { dots ->
            Box(Modifier.heightIn(min = 48.dp).padding(horizontal = 18.dp), contentAlignment = Alignment.CenterStart) {
                if (dots) TypingDots(ink) else Text(words, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun TypingDots(color: Color) {
    val wave = rememberInfiniteTransition(label = "typing")
    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { dot ->
            val up by wave.animateFloat(
                0f, 1f, infiniteRepeatable(tween(300, easing = FastOutSlowInEasing), RepeatMode.Reverse, StartOffset(dot * 110)), label = "dot",
            )
            Box(Modifier.size(8.dp).graphicsLayer { translationY = -4.dp.toPx() * up; alpha = 0.5f + 0.5f * up }.background(color, CircleShape))
        }
    }
}
