package dev.send.matrix

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView

/**
 * The small vibrations Android's own screens answer a touch with. The phone decides what each one feels like, and
 * leaves them all out where touch feedback is turned off. Long presses have theirs from Compose, swipes from
 * [SwipeThreshold].
 */
internal class Haptics(private val view: View) {
    /** A switch or a toggle button went on or off. */
    fun toggle(on: Boolean) = perform(if (on) HapticFeedbackConstants.TOGGLE_ON else HapticFeedbackConstants.TOGGLE_OFF)

    /** Something was done: a message sent, a reaction left. */
    fun confirm() = perform(HapticFeedbackConstants.CONFIRM)

    /** One more, or another one, of several is picked. */
    fun tick() = perform(HapticFeedbackConstants.SEGMENT_TICK)

    private fun perform(constant: Int) {
        view.performHapticFeedback(constant)
    }
}

@Composable
internal fun rememberHaptics(): Haptics {
    val view = LocalView.current
    return remember(view) { Haptics(view) }
}

/** The switch of a row that is toggled as a whole, with a check mark while it is on, as in Android's settings. */
@Composable
internal fun RowSwitch(checked: Boolean) = Switch(
    checked = checked,
    onCheckedChange = null,
    thumbContent = if (!checked) null else ({ Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(SwitchDefaults.IconSize)) }),
)
