package dev.send.matrix

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/** Account data with [LabelSettings] by label. The labels themselves are room tags, which other Matrix apps know too. */
internal const val LABELS_EVENT_TYPE = "dev.send.labels"
private const val LABEL_PREFIX = "u."
/** Matrix allows 255 bytes for a tag, the prefix included. */
private const val MAX_TAG_BYTES = 255

/** What a label does to the conversations under it. */
internal data class LabelSettings(
    /** They stay out of the main list; the label's chip and the search show them. */
    val hidden: Boolean = false,
    /** What they may notify for; a conversation's own setting still counts too. */
    val notifications: NotificationLevel = NotificationLevel.All,
)

/** A label with how many conversations are under it. */
internal data class ListLabel(val tag: String, val conversations: Int, val settings: LabelSettings) {
    val name: String get() = labelName(tag)
}

internal fun isLabelTag(tag: String): Boolean = tag.startsWith(LABEL_PREFIX) && labelName(tag).isNotBlank()
internal fun labelName(tag: String): String = tag.removePrefix(LABEL_PREFIX)
internal fun labelTag(name: String): String = LABEL_PREFIX + name.trim()

/** Why [name] can't be a new label beside [taken]; null when it can. */
internal fun labelProblem(name: String, taken: List<String>): String? = when {
    labelTag(name).toByteArray().size > MAX_TAG_BYTES -> "This name is too long."
    taken.any { labelName(it).equals(name.trim(), ignoreCase = true) } -> "You already have a label with this name."
    else -> null
}

internal fun parseLabelSettings(json: JSONObject?): Map<String, LabelSettings> {
    val labels = json?.optJSONObject("labels") ?: return emptyMap()
    return labels.keys().asSequence().filter(::isLabelTag).associateWith { tag ->
        val entry = labels.optJSONObject(tag) ?: JSONObject()
        LabelSettings(
            hidden = entry.optBoolean("hidden"),
            notifications = when (entry.optString("notifications")) {
                "mentions" -> NotificationLevel.Mentions
                "off" -> NotificationLevel.Off
                else -> NotificationLevel.All
            },
        )
    }
}

internal fun labelSettingsJson(settings: Map<String, LabelSettings>): JSONObject {
    val labels = JSONObject()
    settings.forEach { (tag, label) ->
        val entry = JSONObject()
        if (label.hidden) entry.put("hidden", true)
        when (label.notifications) {
            NotificationLevel.All -> Unit
            NotificationLevel.Mentions -> entry.put("notifications", "mentions")
            NotificationLevel.Off -> entry.put("notifications", "off")
        }
        labels.put(tag, entry)
    }
    return JSONObject().put("labels", labels)
}

/** The labels on [rooms] and those that only have settings, by name. */
internal fun listLabels(rooms: List<MatrixRoom>, settings: Map<String, LabelSettings>): List<ListLabel> {
    val counts = rooms.filter { it.encrypted }.flatMap { it.labels }.groupingBy { it }.eachCount()
    return (counts.keys + settings.keys).map { ListLabel(it, counts[it] ?: 0, settings[it] ?: LabelSettings()) }.sortedBy { it.name.lowercase() }
}

/** What can be done with labels. */
internal class LabelActions(
    val set: (rooms: List<MatrixRoom>, add: Set<String>, remove: Set<String>) -> Unit,
    val change: (tag: String, settings: LabelSettings) -> Unit,
    val rename: (tag: String, name: String) -> Unit,
    /** Takes the label off its conversations (after the user confirmed). */
    val delete: (tag: String) -> Unit,
)

internal const val NEW_LABEL_TAG = "newLabel"

/** What is being changed in [LabelDialog]: the labels of [rooms]. */
@Stable
internal class LabelEdits(private val rooms: List<MatrixRoom>, val labels: List<ListLabel>) {
    private var changes by mutableStateOf<Map<String, Boolean>>(emptyMap())
    /** A new label's name. */
    var name by mutableStateOf("")
    val problem: String? get() = labelProblem(name, labels.map { it.tag })
    val add: Set<String> get() = changes.filterValues { it }.keys + listOfNotNull(labelTag(name).takeIf { name.isNotBlank() })
    val remove: Set<String> get() = changes.filterValues { !it }.keys
    val canSave: Boolean get() = problem == null && (name.isNotBlank() || changes.isNotEmpty())

    fun state(label: ListLabel): ToggleableState {
        val on = rooms.count { label.tag in it.labels }
        return when (changes[label.tag]) {
            true -> ToggleableState.On
            false -> ToggleableState.Off
            null -> if (on == 0) ToggleableState.Off else if (on == rooms.size) ToggleableState.On else ToggleableState.Indeterminate
        }
    }

    fun toggle(label: ListLabel) {
        changes = changes + (label.tag to (state(label) != ToggleableState.On))
    }
}

/** Selection bar → ⋮ → Labels: which labels [rooms] are under, and a new one. */
@Composable
internal fun LabelDialog(rooms: List<MatrixRoom>, labels: List<ListLabel>, onSave: (add: Set<String>, remove: Set<String>) -> Unit, onDismiss: () -> Unit) {
    val edits = remember { LabelEdits(rooms, labels) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (rooms.size == 1) "Labels" else "Labels for ${rooms.size} conversations") },
        text = { LabelChoices(edits) },
        confirmButton = { TextButton(onClick = { onSave(edits.add, edits.remove) }, enabled = edits.canSave) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun LabelChoices(edits: LabelEdits) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        edits.labels.forEach { label ->
            val state = edits.state(label)
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).triStateToggleable(state, role = Role.Checkbox) { edits.toggle(label) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TriStateCheckbox(state, onClick = null)
                Text(label.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp))
            }
        }
        OutlinedTextField(
            value = edits.name,
            onValueChange = { edits.name = it },
            label = { Text("New label") },
            singleLine = true,
            isError = edits.problem != null,
            supportingText = edits.problem?.let { { Text(it) } },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag(NEW_LABEL_TAG),
        )
    }
}

/** The pencil after the chips: what each label does, its name, and deleting it. */
@Composable
internal fun LabelsScreen(labels: List<ListLabel>, actions: LabelActions, onBack: () -> Unit) {
    var renaming by remember { mutableStateOf<ListLabel?>(null) }
    var notifying by remember { mutableStateOf<ListLabel?>(null) }
    var deleting by remember { mutableStateOf<ListLabel?>(null) }
    SettingsPage("Labels", onBack) {
        Text(
            if (labels.isEmpty()) "Hold a conversation in the list, then choose Labels in the menu to make one."
            else "Labels are kept on your homeserver, so your other devices have them too.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 28.dp),
        )
        labels.forEach { label ->
            SettingsGroup {
                row {
                    SettingsRow(
                        label.name,
                        if (label.conversations == 1) "1 conversation" else "${label.conversations} conversations",
                        icon = Icons.Outlined.Edit,
                        onClick = { renaming = label },
                    )
                }
                row {
                    SettingsSwitchRow(
                        "Hide from the main list",
                        checked = label.settings.hidden,
                        onChange = { actions.change(label.tag, label.settings.copy(hidden = it)) },
                        summary = "The label's chip and search still show them",
                    )
                }
                row { SettingsRow("Notifications", label.settings.notifications.label, icon = Icons.Outlined.Notifications, onClick = { notifying = label }) }
                row { SettingsRow("Delete label", icon = Icons.Outlined.Delete, titleColor = MaterialTheme.colorScheme.error, onClick = { deleting = label }) }
            }
        }
    }
    renaming?.let { label ->
        TextEntryDialog(
            title = "Rename label", initial = label.name, label = "Name", confirm = "Save", busy = false, error = "",
            validate = { name -> labelProblem(name, labels.map { it.tag } - label.tag) },
            onConfirm = { renaming = null; actions.rename(label.tag, it) },
            onDismiss = { renaming = null },
        )
    }
    notifying?.let { label ->
        ChoiceDialog(
            title = "Notifications for ${label.name}",
            options = NotificationLevel.entries.map { it.label },
            summaries = listOf("Every new message", "Only when someone mentions you", "No notifications from these conversations"),
            selected = label.settings.notifications.ordinal,
            footnote = "Calls still ring. A conversation you turned down further stays that way.",
            onSelect = { index -> notifying = null; actions.change(label.tag, label.settings.copy(notifications = NotificationLevel.entries[index])) },
            onDismiss = { notifying = null },
        )
    }
    deleting?.let { label ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete “${label.name}”?") },
            text = { Text("The conversations under it stay, without this label, on all your devices.") },
            confirmButton = { TextButton(onClick = { deleting = null; actions.delete(label.tag) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}
