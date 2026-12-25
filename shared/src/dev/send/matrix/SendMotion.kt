package dev.send.matrix

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset

/**
 * Motion values measured from Google Messages' bytecode and resources
 * (Messages-Motion-Specs workflow). Every value is a public Material 3 /
 * AndroidX default; no Messages code is used.
 */
internal object SendMotion {
    // Material 3 MotionScheme.standard spring tokens (all present in Messages).
    fun <T> spatialFast(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.9f, stiffness = 1400f)
    fun <T> spatialDefault(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.9f, stiffness = 700f)
    fun <T> spatialSlow(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.9f, stiffness = 300f)
    fun <T> effectsFast(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 3800f)
    fun <T> effectsDefault(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)
    fun <T> effectsSlow(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 800f)

    // Messages' most-used springs: no bounce at StiffnessMediumHigh (26 sites) and
    // StiffnessMedium (14 sites, size changes / expand-shrink).
    fun <T> snappy(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1500f)
    fun <T> sizeChange(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 400f)

    /** Lazy list placement (rows moving on reorder, insert, remove): the spatial default spring, settled to the pixel. */
    fun placement(): FiniteAnimationSpec<IntOffset> = spring(dampingRatio = 0.9f, stiffness = 700f, visibilityThreshold = IntOffset.VisibilityThreshold)

    /** Swipe gestures (reply, archive) settle back or off-screen on the same spring. */
    fun <T> swipeSettle(): FiniteAnimationSpec<T> = spatialDefault()

    // The path (0,0) C(.05,0 .1333,.06 .1667,.4) C(.2083,.82 .25,1 1,1), as one curve on each side of its knee.
    private const val EMPHASIZED_KNEE = 1f / 6f
    private val emphasizedStart = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    private val emphasizedRest = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

    /**
     * M3 emphasized easing (`motionEasingEmphasizedInterpolator`, "fast out extra slow in"), used by Messages'
     * screen transitions and MDC's extended FAB change-size specs.
     */
    private val emphasized = Easing { fraction ->
        if (fraction < EMPHASIZED_KNEE) 0.4f * emphasizedStart.transform(fraction / EMPHASIZED_KNEE)
        else 0.4f + 0.6f * emphasizedRest.transform((fraction - EMPHASIZED_KNEE) / (1f - EMPHASIZED_KNEE))
    }
    private const val SCREEN_MS = 300

    private fun <T> screen() = tween<T>(SCREEN_MS, easing = emphasized)

    // MDC m3_extended_fab_change_size_{collapse,expand}_motion_spec (the resources Messages ships): width, height
    // and padding change over motionDurationMedium4 (400ms); the label fades out after motionDurationShort1 (50ms)
    // over motionDurationShort2 (100ms) on collapse, and in after short2 (100ms) over motionDurationShort4 (200ms)
    // on expand; every property uses the emphasized easing.
    const val FAB_CHANGE_SIZE_MS = 400
    fun <T> fabChangeSize(): FiniteAnimationSpec<T> = tween(FAB_CHANGE_SIZE_MS, easing = emphasized)
    fun <T> fabLabelCollapse(): FiniteAnimationSpec<T> = tween(100, delayMillis = 50, easing = emphasized)
    fun <T> fabLabelExpand(): FiniteAnimationSpec<T> = tween(200, delayMillis = 100, easing = emphasized)

    /** Forward navigation (e.g. list -> conversation): new screen grows in from 85%, old grows to 115%. */
    val open: ContentTransform
        get() = (scaleIn(screen(), initialScale = 0.85f) + fadeIn(tween(50, delayMillis = 50, easing = LinearEasing)))
            .togetherWith(scaleOut(screen(), targetScale = 1.15f) + fadeOut(tween(50, delayMillis = 50, easing = LinearEasing)))

    /** Back navigation: returning screen settles from 110%, leaving screen shrinks to 90%. */
    val close: ContentTransform
        get() = (scaleIn(screen(), initialScale = 1.1f) + fadeIn(tween(50, delayMillis = 66, easing = LinearEasing)))
            .togetherWith(scaleOut(screen(), targetScale = 0.9f) + fadeOut(tween(50, delayMillis = 66, easing = LinearEasing)))

    // Android setup's shared X axis (setupdesign's anim-v34): a quarter of the width over 450ms, out fast and in after.
    private const val SETUP_MS = 450
    private fun setupStep(direction: Int): ContentTransform {
        val slide = tween<IntOffset>(SETUP_MS, easing = emphasized)
        return (slideInHorizontally(slide) { direction * it / 4 } + fadeIn(tween(350, delayMillis = 100, easing = LinearEasing)))
            .togetherWith(slideOutHorizontally(slide) { -direction * it / 4 } + fadeOut(tween(100, easing = LinearEasing)))
    }

    /** From one setup page to the next, and back. */
    val setupForward: ContentTransform get() = setupStep(1)
    val setupBack: ContentTransform get() = setupStep(-1)

    val openEnter: EnterTransition
        get() = scaleIn(screen(), initialScale = 0.85f) + fadeIn(tween(50, delayMillis = 50, easing = LinearEasing))
    val closeExit: ExitTransition
        get() = scaleOut(screen(), targetScale = 0.9f) + fadeOut(tween(50, delayMillis = 66, easing = LinearEasing))
}

/** `animateItem` on SendMotion's tokens: rows fade in/out and slide to new places (reorder, insert, remove). */
internal fun LazyItemScope.sendItemPlacement(fadeIn: Boolean = true): Modifier = Modifier.animateItem(
    fadeInSpec = if (fadeIn) SendMotion.effectsDefault() else null,
    placementSpec = SendMotion.placement(),
    fadeOutSpec = SendMotion.effectsFast(),
)
