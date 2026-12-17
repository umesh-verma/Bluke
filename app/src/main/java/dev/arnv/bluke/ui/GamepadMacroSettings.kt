package dev.arnv.bluke.ui

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.arnv.bluke.R
import dev.arnv.bluke.data.MacroRepository
import kotlinx.coroutines.launch
import java.util.Locale

internal fun gamepadMacroSlotLabel(context: Context, slot: Int): String =
    context.getString(R.string.ui_macro_slot_label, slot + 1)

/** "2.4 s · 6 presses" or "2.4 s · Loop · M1", for menus and settings rows. */
internal fun gamepadMacroSummary(context: Context, macro: GamepadMacro, showPresses: Boolean): String {
    val seconds = String.format(Locale.getDefault(), "%.1f", macro.durationMillis / 1000.0)
    val parts = mutableListOf(context.getString(R.string.ui_macro_duration_s, seconds))
    if (showPresses) {
        val presses = macro.pressCount
        parts += context.resources.getQuantityString(R.plurals.ui_macro_presses, presses, presses)
    }
    if (macro.loop) parts += context.getString(R.string.ui_loop)
    macro.slot?.let { parts += gamepadMacroSlotLabel(context, it) }
    return parts.joinToString(" · ")
}

/** The Macros group in Controller settings: rename, loop, button and delete. */
@Composable
internal fun GamepadMacroSettingsSection(repository: MacroRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val macros by repository.macros.collectAsState(initial = null)
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val list = macros

    if (list != null) {
        SettingsCardGroup(
            title = context.getString(R.string.ui_macros),
            items = if (list.isEmpty()) {
                listOf(
                    SettingsItemData(
                        title = context.getString(R.string.ui_no_macros_yet),
                        subtitle = context.getString(R.string.ui_no_macros_yet_hint),
                        icon = { Icon(Icons.Default.Bolt, null, tint = MaterialTheme.colorScheme.primary) },
                    )
                )
            } else {
                list.map { macro ->
                    SettingsItemData(
                        title = macro.name,
                        subtitle = gamepadMacroSummary(context, macro, showPresses = true),
                        icon = {
                            Icon(
                                if (macro.loop) Icons.Default.Repeat else Icons.Default.Bolt,
                                null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = { editingId = macro.id },
                    )
                }
            },
        )

        val editing = list.firstOrNull { it.id == editingId }
        if (editing != null) {
            GamepadMacroEditDialog(
                macro = editing,
                allMacros = list,
                onDismiss = { editingId = null },
                onSave = { name, loop, slot ->
                    scope.launch {
                        repository.update { current ->
                            val renamed = current.map {
                                if (it.id == editing.id) it.copy(name = name, loop = loop) else it
                            }
                            assignGamepadMacroSlot(renamed, editing.id, slot)
                        }
                    }
                    editingId = null
                },
                onDelete = {
                    scope.launch { repository.update { current -> current.filterNot { it.id == editing.id } } }
                    editingId = null
                },
            )
        }
    }
}

@Composable
private fun GamepadMacroEditDialog(
    macro: GamepadMacro,
    allMacros: List<GamepadMacro>,
    onDismiss: () -> Unit,
    onSave: (name: String, loop: Boolean, slot: Int?) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var name by rememberSaveable(macro.id) { mutableStateOf(macro.name) }
    var loop by rememberSaveable(macro.id) { mutableStateOf(macro.loop) }
    var slot by rememberSaveable(macro.id) { mutableStateOf(macro.slot) }
    var confirmDelete by remember(macro.id) { mutableStateOf(false) }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.ui_delete_s, macro.name)) },
            confirmButton = {
                TextButton(onClick = onDelete, modifier = Modifier.testTag("confirm_delete_macro_btn")) {
                    Text(stringResource(R.string.ui_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.ui_cancel)) }
            },
        )
    } else {
        val slotHolder = slot?.let { chosen -> allMacros.firstOrNull { it.slot == chosen && it.id != macro.id } }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.ui_edit_macro)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        gamepadMacroSummary(context, macro.copy(loop = false, slot = null), showPresses = true),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(GAMEPAD_MACRO_MAX_NAME_LENGTH) },
                        label = { Text(stringResource(R.string.ui_macro_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("edit_macro_name_field"),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { loop = !loop }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.ui_loop), style = MaterialTheme.typography.titleSmall)
                            Text(
                                stringResource(R.string.ui_loop_until_stopped),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = loop,
                            onCheckedChange = { loop = it },
                            modifier = Modifier.testTag("macro_loop_switch"),
                        )
                    }
                    Text(stringResource(R.string.ui_controller_button), style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = slot == null,
                            onClick = { slot = null },
                            label = { Text(stringResource(R.string.ui_none)) },
                        )
                        for (index in 0 until GAMEPAD_MACRO_SLOT_COUNT) {
                            FilterChip(
                                selected = slot == index,
                                onClick = { slot = index },
                                label = { Text(gamepadMacroSlotLabel(context, index)) },
                                modifier = Modifier.testTag("macro_slot_chip_$index"),
                            )
                        }
                    }
                    if (slotHolder != null) {
                        Text(
                            stringResource(
                                R.string.ui_moves_s_away_from_s,
                                gamepadMacroSlotLabel(context, slotHolder.slot ?: 0),
                                slotHolder.name
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = cleanGamepadMacroName(name).isNotEmpty(),
                    onClick = { onSave(cleanGamepadMacroName(name), loop, slot) },
                    modifier = Modifier.testTag("save_macro_edit_btn"),
                ) { Text(stringResource(R.string.ui_save)) }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("delete_macro_btn")) {
                        Text(stringResource(R.string.ui_delete), color = MaterialTheme.colorScheme.error)
                    }
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.ui_cancel)) }
                }
            },
        )
    }
}
