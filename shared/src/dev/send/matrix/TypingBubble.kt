package dev.send.matrix

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Messages' incoming "typing" bubble: three dots pulsing in sequence. */
@Composable
internal fun TypingBubble(names: List<String>, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val transition = rememberInfiniteTransition(label = "typing")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(tween(1_200, easing = LinearEasing), RepeatMode.Restart),
        label = "typingPhase",
    )
    val description = when (names.size) {
        0 -> str(R.string.typing)
        1 -> str(R.string.is_typing, names[0])
        2 -> str(R.string.and_are_typing, names[0], names[1])
        else -> plural(R.plurals.people_are_typing, names.size)
    }
    Box(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.CenterStart) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = colors.surfaceContainer,
            modifier = Modifier.semantics { contentDescription = description },
        ) {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(3) { dot ->
                    // Each dot rises and brightens in turn.
                    val distance = ((phase - dot + 3f) % 3f)
                    val lift = if (distance < 1f) kotlin.math.sin(distance * kotlin.math.PI).toFloat() else 0f
                    Box(
                        Modifier
                            .size(8.dp)
                            .graphicsLayer { translationY = -lift * 4.dp.toPx() }
                            .background(colors.onSurfaceVariant.copy(alpha = 0.4f + 0.5f * lift), CircleShape),
                    )
                }
            }
        }
    }
}
