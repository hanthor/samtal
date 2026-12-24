package dev.send.matrix

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

@OptIn(ExperimentalSharedTransitionApi::class)
internal val LocalSendSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

/** The top-level screen's enter/exit scope; null outside [SendScreenHost] (overlays, fixtures), where nothing is shared. */
internal val LocalSendScreenScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

/**
 * Top-level screens (list, conversation, sign-in) switch with Messages' fragment open/close transitions; elements
 * marked with [sendSharedElement] / [sendSharedBounds] (the conversation's avatar and name) move between them.
 * Screens are ordered by [screen]: a higher number opens forward, a lower one goes back.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun SendScreenHost(screen: Int, modifier: Modifier = Modifier, content: @Composable (Int) -> Unit) {
    SharedTransitionLayout(modifier) {
        CompositionLocalProvider(LocalSendSharedTransitionScope provides this) {
            AnimatedContent(
                targetState = screen,
                transitionSpec = { if (targetState > initialState) SendMotion.open else SendMotion.close },
                label = "SendScreen",
            ) { target ->
                CompositionLocalProvider(LocalSendScreenScope provides this) { content(target) }
            }
        }
    }
}

/** Shared elements travel on the spatial default spring, which settles with the 300ms screen transition. */
@OptIn(ExperimentalSharedTransitionApi::class)
private val SharedBounds = BoundsTransform { _, _ -> SendMotion.spatialDefault() }

/** Same content on both screens (the avatar): it moves and resizes between them. No-op outside [SendScreenHost]. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.sendSharedElement(key: Any): Modifier {
    val transition = LocalSendSharedTransitionScope.current ?: return this
    val screen = LocalSendScreenScope.current ?: return this
    return with(transition) {
        this@sendSharedElement.sharedElement(rememberSharedContentState(key), screen, boundsTransform = SharedBounds)
    }
}

/** Different-looking content on both screens (row name → header title): bounds move, the two cross-fade. */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun Modifier.sendSharedBounds(key: Any): Modifier {
    val transition = LocalSendSharedTransitionScope.current ?: return this
    val screen = LocalSendScreenScope.current ?: return this
    return with(transition) {
        this@sendSharedBounds.sharedBounds(rememberSharedContentState(key), screen, boundsTransform = SharedBounds)
    }
}

internal fun sharedAvatarKey(roomId: String) = "avatar-$roomId"
internal fun sharedTitleKey(roomId: String) = "title-$roomId"
