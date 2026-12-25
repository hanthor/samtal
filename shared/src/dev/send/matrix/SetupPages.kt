package dev.send.matrix

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal class SetupButton(val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** The first page: a conversation around the stool, a greeting, and one wide button on. */
@Composable
internal fun WelcomePage(greeted: Boolean, onGreeted: () -> Unit, onStart: () -> Unit, onAbout: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val words: @Composable () -> Unit = {
                Text(str(R.string.welcome_to_samtal), style = MaterialTheme.typography.displayMedium, color = colors.onSurface, modifier = Modifier.semantics { heading() })
                Text(
                    str(R.string.fast_end_to_end_encrypted_messages_and),
                    style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp),
                )
            }
            val buttons: @Composable () -> Unit = {
                SetupPrimaryButton(SetupButton(str(R.string.get_started), onClick = onStart), Modifier.fillMaxWidth(), arrow = true)
                TextButton(onClick = onAbout, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(str(R.string.about_licenses)) }
            }
            if (maxWidth >= 600.dp) Row(Modifier.fillMaxSize().padding(horizontal = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { WelcomeHero(greeted, onGreeted) }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 24.dp)) {
                    words()
                    Spacer(Modifier.height(32.dp))
                    buttons()
                }
            } else Column(Modifier.fillMaxSize()) {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 24.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) { WelcomeHero(greeted, onGreeted) }
                        Column { words() }
                    }
                }
                Column(Modifier.padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 8.dp)) { buttons() }
            }
        }
    }
}

/**
 * A page of Android's setup: the way back in the top corner, level with the icon in the middle; title and description
 * at the start, the content or a picture under them, and the buttons held at the bottom in equal widths: the way on at
 * the end, the way around at the start. Wide windows put the title beside the content.
 */
@Composable
internal fun SetupPage(
    title: String,
    description: String,
    icon: ImageVector,
    art: (@Composable () -> Unit)? = null,
    primary: SetupButton? = null,
    secondary: SetupButton? = null,
    onBack: (() -> Unit)? = null,
    busy: Boolean = false,
    error: String = "",
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    // A failure shows under the title, wherever the page was scrolled to.
    LaunchedEffect(error) { if (error.isNotBlank()) scroll.animateScrollTo(0) }
    val header: @Composable ColumnScope.() -> Unit = {
        Text(title, style = MaterialTheme.typography.headlineLarge, color = colors.onSurface, modifier = Modifier.semantics { heading() })
        Text(description, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
        AnimatedVisibility(
            visible = busy,
            enter = fadeIn(SendMotion.effectsDefault()) + expandVertically(SendMotion.sizeChange()),
            exit = fadeOut(SendMotion.effectsFast()) + shrinkVertically(SendMotion.sizeChange()),
        ) { WavyProgress(Modifier.fillMaxWidth().padding(top = 24.dp).semantics { contentDescription = str(R.string.connecting_2) }) }
        if (error.isNotBlank()) Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 24.dp).semantics { liveRegion = LiveRegionMode.Polite },
            shape = RoundedCornerShape(20.dp),
            color = colors.errorContainer,
        ) { Text(error, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp)) }
    }
    Surface(Modifier.fillMaxSize(), color = colors.surfaceContainer) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            Box(Modifier.fillMaxWidth().padding(top = 8.dp).height(48.dp), contentAlignment = Alignment.Center) {
                if (onBack != null) FilledIconButton(
                    onClick = onBack,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = colors.surfaceContainerHighest, contentColor = colors.onSurface),
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = 20.dp).size(48.dp),
                ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str(R.string.back), modifier = Modifier.size(20.dp)) }
                Icon(icon, contentDescription = null, tint = colors.primary, modifier = Modifier.size(48.dp))
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                if (maxWidth >= 600.dp && (content != null || art != null)) {
                    Row(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 40.dp, vertical = 24.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                        Column(Modifier.weight(1f), content = header)
                        Column(Modifier.weight(1f)) {
                            if (art != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { art() }
                            content?.invoke(this)
                        }
                    }
                } else {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 24.dp).padding(top = 32.dp, bottom = 24.dp)) {
                        header()
                        if (art != null) Box(Modifier.fillMaxWidth().padding(top = 56.dp), contentAlignment = Alignment.Center) { art() }
                        if (content != null) {
                            Spacer(Modifier.height(32.dp))
                            content()
                        }
                    }
                }
            }
            if (primary != null || secondary != null) Row(
                Modifier.widthIn(max = 560.dp).fillMaxWidth().align(Alignment.End).padding(horizontal = 24.dp).padding(top = 16.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (secondary != null) OutlinedButton(
                    onClick = secondary.onClick, enabled = secondary.enabled,
                    contentPadding = PaddingValues(horizontal = 20.dp), modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                ) { Text(secondary.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center) }
                if (primary != null) SetupPrimaryButton(primary, Modifier.weight(1f))
            }
        }
    }
}

/** Setup's thick button, which squares off under the finger. */
@Composable
private fun SetupPrimaryButton(button: SetupButton, modifier: Modifier, arrow: Boolean = false) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(if (pressed) 16.dp else 28.dp, SendMotion.spatialFast(), label = "corner")
    Button(
        onClick = button.onClick, enabled = button.enabled, interactionSource = interaction, shape = RoundedCornerShape(corner),
        contentPadding = PaddingValues(horizontal = 20.dp), modifier = modifier.heightIn(min = 56.dp),
    ) {
        Text(button.label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (arrow) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.padding(start = 12.dp).size(24.dp))
    }
}

/** Cards of one list: rounded outside, nearly square where they meet. */
private fun segment(first: Boolean, last: Boolean) = RoundedCornerShape(
    topStart = if (first) 24.dp else 4.dp, topEnd = if (first) 24.dp else 4.dp,
    bottomStart = if (last) 24.dp else 4.dp, bottomEnd = if (last) 24.dp else 4.dp,
)

@Composable
internal fun SetupAction(icon: ImageVector, title: String, detail: String?, enabled: Boolean, first: Boolean = false, last: Boolean = false, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink = if (enabled) 1f else 0.38f
    Surface(shape = segment(first, last), color = colors.surfaceBright) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = colors.primary.copy(alpha = ink))
            Column(Modifier.weight(1f).padding(horizontal = 20.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = colors.onSurface.copy(alpha = ink))
                if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant.copy(alpha = ink))
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null, tint = colors.onSurfaceVariant.copy(alpha = ink))
        }
    }
}
