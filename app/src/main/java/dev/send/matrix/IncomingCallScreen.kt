package dev.send.matrix

import android.animation.ValueAnimator
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.circle
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath

private val AnswerGreen = Color(0xFF1E8E3E)
private val DeclineRed = Color(0xFFD93025)

/** What the caller's picture stands on: it breathes between a circle and a scalloped cookie. */
private val RING_SHAPE: Morph by lazy {
    Morph(
        RoundedPolygon.circle(12).normalized(),
        RoundedPolygon.star(12, innerRadius = 0.88f, rounding = CornerRounding(0.3f), innerRounding = CornerRounding(0.3f)).normalized(),
    )
}

/** Whether the ring may move: Settings → Show expressive animations, and Android's own animations on. */
@Composable
private fun ringMoves(): Boolean {
    val context = LocalContext.current
    val expressive by remember(context) { SendSettings.get(context) }.expressiveAnimations.collectAsState()
    return expressive && remember { ValueAnimator.areAnimatorsEnabled() }
}

/**
 * Who calls, and the answer: the picture large on a slowly turning shape with rings going out from it, a round green
 * Answer and red Decline that change shape under the finger. It is all there in the first frame; only its place and
 * size settle after. With animations off it is a still picture. In landscape the answer stands beside the caller.
 */
@Composable
internal fun IncomingCallScreen(
    callerName: String,
    roomName: String?,
    video: Boolean,
    onAnswer: () -> Unit,
    onDecline: () -> Unit,
    /** For a video call: to be seen or not is the answering one's choice. */
    onAnswerWithoutVideo: () -> Unit = {},
    /** Which account is called, where there are several. */
    account: String? = null,
    callerAvatarUrl: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val moving = ringMoves()
    val entrance = remember { Animatable(if (moving) 0f else 1f) }
    LaunchedEffect(moving) {
        if (moving) entrance.animateTo(1f, spring(dampingRatio = 0.65f, stiffness = 260f)) else entrance.snapTo(1f)
    }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .background(Brush.verticalGradient(listOf(colors.primaryContainer.copy(alpha = 0.7f), colors.surfaceContainer)))
                .statusBarsPadding().navigationBarsPadding(),
        ) {
            val wide = maxWidth > maxHeight
            val low = maxHeight < 640.dp
            val picture = min(if (low) 104.dp else 160.dp, maxWidth * 0.4f)
            val button = if (low) 72.dp else 88.dp

            val caller: @Composable (Modifier) -> Unit = { modifier ->
                // It scrolls only where large text or a small window leaves no room; the answer stays in place.
                Column(
                    modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = if (video) str(R.string.incoming_video_call) else str(R.string.incoming_voice_call),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(if (low) 0.dp else 24.dp))
                    Portrait(callerName, callerAvatarUrl, picture, moving, entrance.asState())
                    Spacer(Modifier.height(if (low) 0.dp else 16.dp))
                    Column(
                        Modifier.graphicsLayer { translationY = (1f - entrance.value) * 32.dp.toPx() },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = callerName,
                            modifier = Modifier.semantics { heading() },
                            style = if (low) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!roomName.isNullOrBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(roomName, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                        if (account != null) {
                            Spacer(Modifier.height(4.dp))
                            Text(str(R.string.to, account), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
            val answers: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.padding(bottom = if (low) 16.dp else 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (video) {
                        FilledTonalButton(onClick = onAnswerWithoutVideo, modifier = Modifier.heightIn(min = if (low) 48.dp else 56.dp)) {
                            Icon(Icons.Filled.VideocamOff, contentDescription = null, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(str(R.string.answer_without_video))
                        }
                        Spacer(Modifier.height(if (low) 16.dp else 40.dp))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        CallAnswerButton(Icons.Filled.CallEnd, str(R.string.decline), DeclineRed, button, moving, ringing = false, onClick = onDecline)
                        CallAnswerButton(if (video) Icons.Filled.Videocam else Icons.Filled.Call, str(R.string.answer), AnswerGreen, button, moving, ringing = moving, onClick = onAnswer)
                    }
                }
            }
            if (wide) {
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    caller(Modifier.weight(1f))
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) { answers(Modifier) }
                }
            } else {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { caller(Modifier) }
                    answers(Modifier)
                }
            }
        }
    }
}

/** The caller's picture, or their initial. What moves around it is only drawn, so nothing is composed again for it. */
@Composable
private fun Portrait(name: String, url: String?, size: Dp, moving: Boolean, entrance: State<Float>) {
    val colors = MaterialTheme.colorScheme
    var wave: State<Float>? = null
    var turn: State<Float>? = null
    if (moving) {
        val motion = rememberInfiniteTransition(label = "ring")
        wave = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "wave")
        turn = motion.animateFloat(0f, 1f, infiniteRepeatable(tween(16_000, easing = LinearEasing)), label = "turn")
    }
    Box(Modifier.size(size * 1.6f), contentAlignment = Alignment.Center) {
        // A picture: there is nothing in it for TalkBack.
        Spacer(
            Modifier.fillMaxSize().clearAndSetSemantics { }.drawWithCache {
                val path = android.graphics.Path()
                val inner = size.toPx() / 2f
                val outer = this.size.minDimension / 2f
                val shape = size.toPx() * 1.26f
                onDrawBehind {
                    wave?.let { at ->
                        for (ring in 0..2) {
                            val out = (at.value + ring / 3f) % 1f
                            drawCircle(colors.primary.copy(alpha = 0.22f * (1f - out)), radius = inner + (outer - inner) * out)
                        }
                    }
                    val turned = turn?.value ?: 0f
                    // Out to the cookie and back, four times a turn; still, it is the cookie.
                    val breath = if (turn == null) 1f else 0.5f - 0.5f * kotlin.math.cos(turned * 8f * Math.PI.toFloat())
                    path.rewind()
                    RING_SHAPE.toPath(breath, path)
                    val grown = shape * (0.7f + 0.3f * entrance.value)
                    rotate(360f * turned) {
                        val corner = Offset(center.x - grown / 2f, center.y - grown / 2f)
                        drawContext.transform.translate(corner.x, corner.y)
                        scale(grown, pivot = Offset.Zero) { drawPath(path.asComposePath(), colors.tertiaryContainer) }
                        drawContext.transform.translate(-corner.x, -corner.y)
                    }
                }
            },
        )
        Box(Modifier.graphicsLayer { val by = 0.82f + 0.18f * entrance.value; scaleX = by; scaleY = by }) {
            Avatar(name = name, size = size, url = url)
        }
    }
}

/** A large round answer that squares off under the finger; [ringing] sets the icon on it shaking now and then. */
@Composable
private fun CallAnswerButton(icon: ImageVector, label: String, color: Color, size: Dp, moving: Boolean, ringing: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateIntAsState(
        targetValue = if (pressed) 28 else 50,
        animationSpec = if (moving) spring(dampingRatio = 0.6f, stiffness = 800f) else snap(),
        label = "corner",
    )
    var shake: State<Float>? = null
    if (ringing) {
        shake = rememberInfiniteTransition(label = "answer").animateFloat(
            0f, 0f,
            infiniteRepeatable(
                keyframes {
                    durationMillis = 1600
                    0f at 0
                    -16f at 100
                    14f at 200
                    -10f at 300
                    6f at 400
                    0f at 500
                },
            ),
            label = "shake",
        )
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            modifier = Modifier.size(size),
            // The spring runs past its end; a corner can't.
            shape = RoundedCornerShape(percent = corner.coerceIn(0, 50)),
            interactionSource = interaction,
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = Color.White),
        ) {
            Icon(icon, contentDescription = label, modifier = Modifier.size(size * 0.42f).graphicsLayer { rotationZ = shake?.value ?: 0f })
        }
        Spacer(Modifier.height(8.dp))
        // The button says it already.
        Text(label, Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
    }
}
