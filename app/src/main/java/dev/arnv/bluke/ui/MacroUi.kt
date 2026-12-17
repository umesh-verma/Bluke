package dev.arnv.bluke.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import dev.arnv.bluke.R
import dev.arnv.bluke.data.MacroRepository
import kotlinx.coroutines.launch
import java.util.Locale

private const val ASKED_MACRO_NOTIFICATIONS_PREFERENCE = "asked_macro_notification_permission"

/**
 * Returns a function that asks once, on Android 13 and later, to show notifications, so a
 * macro playing in the background shows its Stop button. Called after a macro is saved.
 */
@Composable
internal fun rememberMacroNotificationPermissionRequest(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return remember(context, launcher) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                val preferences = context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE)
                if (!preferences.getBoolean(ASKED_MACRO_NOTIFICATIONS_PREFERENCE, false)) {
                    preferences.edit { putBoolean(ASKED_MACRO_NOTIFICATIONS_PREFERENCE, true) }
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
    }
}

private val RecordRed = Color(0xFFE53935)
private val PlayingAmber = Color(0xFFFFB300)

/** "M1": an on-screen controller macro button. */
internal fun gamepadMacroSlotLabel(context: Context, slot: Int): String =
    context.getString(R.string.ui_macro_slot_label, slot + 1)

/** "Fn+1": a keyboard macro shortcut. */
internal fun keyboardMacroSlotLabel(context: Context, slot: Int): String =
    context.getString(R.string.ui_macro_fn_slot_label, slot + 1)

/** "2.4 s · 6 presses" or "2.4 s · Loop · M1", for menus and settings rows. */
internal fun macroSummary(
    context: Context,
    macro: SavedMacro,
    showPresses: Boolean,
    slotLabel: (Int) -> String,
    showLoopAndSlot: Boolean = true,
): String {
    val seconds = String.format(Locale.getDefault(), "%.1f", macro.durationMillis / 1000.0)
    val parts = mutableListOf(context.getString(R.string.ui_macro_duration_s, seconds))
    if (showPresses) {
        val presses = macro.pressCount
        parts += context.resources.getQuantityString(R.plurals.ui_macro_presses, presses, presses)
    }
    if (showLoopAndSlot) {
        if (macro.loop) parts += context.getString(R.string.ui_loop)
        macro.slot?.let { parts += slotLabel(it) }
    }
    return parts.joinToString(" · ")
}

/**
 * The Macros toolbar pill. Idle: tap for the menu (record, play, manage). Recording:
 * shows the timer, tap to stop. Playing: shows the macro, tap to stop. Hold to manage.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T : SavedMacro> MacroToolbarButton(
    macros: List<T>,
    isRecording: Boolean,
    recordedMillis: Long,
    playingMacroId: String?,
    slotLabel: (Int) -> String,
    onRecord: () -> Unit,
    onStopRecording: () -> Unit,
    onStopPlayback: () -> Unit,
    onPlay: (T) -> Unit,
    onManage: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val context = LocalContext.current
    var showMenu by remember { mutableStateOf(false) }
    val playingMacro = macros.firstOrNull { it.id == playingMacroId }
    val isPlaying = playingMacroId != null

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(
                    when {
                        isRecording -> RecordRed.copy(alpha = 0.85f)
                        isPlaying -> PlayingAmber.copy(alpha = 0.45f)
                        else -> Color.White.copy(alpha = 0.15f)
                    }
                )
                .combinedClickable(
                    enabled = enabled,
                    onClickLabel = when {
                        isRecording -> context.getString(R.string.ui_stop_recording)
                        isPlaying -> context.getString(R.string.ui_stop_macro)
                        else -> context.getString(R.string.ui_macros)
                    },
                    onLongClickLabel = context.getString(R.string.ui_manage_macros),
                    onClick = {
                        when {
                            isRecording -> onStopRecording()
                            isPlaying -> onStopPlayback()
                            else -> showMenu = true
                        }
                    },
                    onLongClick = onManage,
                )
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = when {
                    isRecording -> Icons.Default.FiberManualRecord
                    isPlaying -> Icons.Default.Stop
                    else -> Icons.Default.Bolt
                },
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(11.dp)
            )
            Text(
                text = when {
                    isRecording -> stringResource(R.string.ui_rec_s, formatMacroClock(recordedMillis))
                    playingMacro != null -> playingMacro.name
                    else -> stringResource(R.string.ui_macros)
                },
                color = Color.White,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 96.dp)
            )
        }

        DropdownMenu(
            expanded = showMenu,
            onDismissRequest = { showMenu = false },
            modifier = Modifier.testTag("macro_menu")
        ) {
            val canRecord = macros.size < MACRO_MAX_COUNT
            DropdownMenuItem(
                text = {
                    Text(
                        if (canRecord) stringResource(R.string.ui_record_macro)
                        else stringResource(R.string.ui_macro_limit_reached)
                    )
                },
                leadingIcon = { Icon(Icons.Default.FiberManualRecord, null, tint = RecordRed) },
                enabled = canRecord,
                onClick = {
                    showMenu = false
                    onRecord()
                },
                modifier = Modifier.testTag("record_macro_item"),
            )
            HorizontalDivider()
            if (macros.isEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.ui_no_macros_yet)) },
                    enabled = false,
                    onClick = {},
                )
            }
            macros.forEach { macro ->
                DropdownMenuItem(
                    text = {
                        Text(
                            macro.name,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 180.dp)
                        )
                    },
                    leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                    trailingIcon = {
                        Text(
                            macroSummary(context, macro, showPresses = false, slotLabel = slotLabel),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    },
                    onClick = {
                        showMenu = false
                        onPlay(macro)
                    },
                )
            }
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.ui_manage_macros)) },
                leadingIcon = { Icon(Icons.Default.Settings, null) },
                onClick = {
                    showMenu = false
                    onManage()
                },
            )
        }
    }
}

/**
 * Asks for a name after a recording. [slotOffer] is the text of an optional
 * "add to a quick-play slot" checkbox, or null when every slot is taken.
 */
@Composable
internal fun SaveMacroDialog(
    summary: String,
    defaultName: String,
    slotOffer: String?,
    onSave: (name: String, useSlot: Boolean) -> Unit,
    onDiscard: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(defaultName) }
    var useSlot by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        // Keep the recording unless Discard is chosen explicitly.
        onDismissRequest = {},
        properties = androidx.compose.ui.window.DialogProperties(dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.ui_save_macro)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MACRO_MAX_NAME_LENGTH) },
                    label = { Text(stringResource(R.string.ui_macro_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("macro_name_field"),
                )
                if (slotOffer != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { useSlot = !useSlot },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = useSlot, onCheckedChange = { useSlot = it })
                        Text(slotOffer)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = cleanMacroName(name).isNotEmpty(),
                onClick = { onSave(cleanMacroName(name), slotOffer != null && useSlot) },
                modifier = Modifier.testTag("save_macro_btn"),
            ) { Text(stringResource(R.string.ui_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDiscard) { Text(stringResource(R.string.ui_discard)) }
        },
    )
}

/** The Macros group in Controller settings. */
@Composable
internal fun GamepadMacroSettingsSection(repository: MacroRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val macros by repository.macros.collectAsState(initial = null)
    MacroSettingsGroup(
        macros = macros,
        emptyHint = context.getString(R.string.ui_no_macros_yet_hint),
        slotTitle = context.getString(R.string.ui_controller_button),
        slotLabel = { gamepadMacroSlotLabel(context, it) },
        onUpdate = { id, name, loop, slot ->
            scope.launch {
                repository.update { current ->
                    val edited = current.map { if (it.id == id) it.copy(name = name, loop = loop) else it }
                    assignMacroSlot(edited, id, slot) { macro, newSlot -> macro.copy(slot = newSlot) }
                }
            }
        },
        onDelete = { id ->
            scope.launch { repository.update { current -> current.filterNot { it.id == id } } }
        },
    )
}

/** The Macros group in Keyboard settings. */
@Composable
internal fun KeyboardMacroSettingsSection(repository: MacroRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val macros by repository.keyboardMacros.collectAsState(initial = null)
    MacroSettingsGroup(
        macros = macros,
        emptyHint = context.getString(R.string.ui_no_keyboard_macros_yet_hint),
        slotTitle = context.getString(R.string.ui_fn_shortcut),
        slotLabel = { keyboardMacroSlotLabel(context, it) },
        onUpdate = { id, name, loop, slot ->
            scope.launch {
                repository.updateKeyboard { current ->
                    val edited = current.map { if (it.id == id) it.copy(name = name, loop = loop) else it }
                    assignMacroSlot(edited, id, slot) { macro, newSlot -> macro.copy(slot = newSlot) }
                }
            }
        },
        onDelete = { id ->
            scope.launch { repository.updateKeyboard { current -> current.filterNot { it.id == id } } }
        },
    )
}

/** Settings rows for saved macros: tap one to rename it, loop it, change its slot or delete it. */
@Composable
private fun <T : SavedMacro> MacroSettingsGroup(
    macros: List<T>?,
    emptyHint: String,
    slotTitle: String,
    slotLabel: (Int) -> String,
    onUpdate: (id: String, name: String, loop: Boolean, slot: Int?) -> Unit,
    onDelete: (id: String) -> Unit,
) {
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    // Nothing until storage has loaded, so the empty state never flashes up.
    if (macros != null) MacroSettingsRows(macros, editingId, { editingId = it }, slotTitle, slotLabel, emptyHint, onUpdate, onDelete)
}

@Composable
private fun <T : SavedMacro> MacroSettingsRows(
    macros: List<T>,
    editingId: String?,
    setEditingId: (String?) -> Unit,
    slotTitle: String,
    slotLabel: (Int) -> String,
    emptyHint: String,
    onUpdate: (id: String, name: String, loop: Boolean, slot: Int?) -> Unit,
    onDelete: (id: String) -> Unit,
) {
    val context = LocalContext.current
    SettingsCardGroup(
        title = context.getString(R.string.ui_macros),
        items = if (macros.isEmpty()) {
            listOf(
                SettingsItemData(
                    title = context.getString(R.string.ui_no_macros_yet),
                    subtitle = emptyHint,
                    icon = { Icon(Icons.Default.Bolt, null, tint = MaterialTheme.colorScheme.primary) },
                )
            )
        } else {
            macros.map { macro ->
                SettingsItemData(
                    title = macro.name,
                    subtitle = macroSummary(context, macro, showPresses = true, slotLabel = slotLabel),
                    icon = {
                        Icon(
                            if (macro.loop) Icons.Default.Repeat else Icons.Default.Bolt,
                            null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    onClick = { setEditingId(macro.id) },
                )
            }
        },
    )

    val editing = macros.firstOrNull { it.id == editingId }
    if (editing != null) {
        MacroEditDialog(
            macro = editing,
            allMacros = macros,
            slotTitle = slotTitle,
            slotLabel = slotLabel,
            onDismiss = { setEditingId(null) },
            onSave = { name, loop, slot ->
                onUpdate(editing.id, name, loop, slot)
                setEditingId(null)
            },
            onDelete = {
                onDelete(editing.id)
                setEditingId(null)
            },
        )
    }
}

@Composable
private fun MacroEditDialog(
    macro: SavedMacro,
    allMacros: List<SavedMacro>,
    slotTitle: String,
    slotLabel: (Int) -> String,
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
                        // Loop and slot are edited below, so only describe the recording itself.
                        macroSummary(context, macro, showPresses = true, slotLabel = slotLabel, showLoopAndSlot = false),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(MACRO_MAX_NAME_LENGTH) },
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
                    Text(slotTitle, style = MaterialTheme.typography.titleSmall)
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = slot == null,
                            onClick = { slot = null },
                            label = { Text(stringResource(R.string.ui_none)) },
                        )
                        for (index in 0 until MACRO_SLOT_COUNT) {
                            FilterChip(
                                selected = slot == index,
                                onClick = { slot = index },
                                label = { Text(slotLabel(index)) },
                                modifier = Modifier.testTag("macro_slot_chip_$index"),
                            )
                        }
                    }
                    if (slotHolder != null) {
                        Text(
                            stringResource(
                                R.string.ui_moves_s_away_from_s,
                                slotLabel(slotHolder.slot ?: 0),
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
                    enabled = cleanMacroName(name).isNotEmpty(),
                    onClick = { onSave(cleanMacroName(name), loop, slot) },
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
