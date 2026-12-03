package com.vyra.eyetransfer.ui.presets

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vyra.eyetransfer.R
import com.vyra.eyetransfer.domain.presets.Configuration
import com.vyra.eyetransfer.domain.presets.ConfigurationError
import com.vyra.eyetransfer.domain.presets.ConfigurationNaming
import com.vyra.eyetransfer.ui.asString
import com.vyra.eyetransfer.ui.components.AppHeader
import com.vyra.eyetransfer.ui.components.ErrorRow
import com.vyra.eyetransfer.ui.components.Panel
import com.vyra.eyetransfer.ui.components.VyraButton
import com.vyra.eyetransfer.ui.theme.VyraColors
import java.text.DateFormat
import java.util.Date
import java.util.Locale

private fun formatDate(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.getDefault()).format(Date(millis))

@Composable
fun ConfigurationsScreen(vm: ConfigurationsViewModel, onBack: () -> Unit, scrollState: ScrollState) {
    val state by vm.state.collectAsStateWithLifecycle()
    val active = state.active
    val prefix = stringResource(R.string.config_default_prefix)
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxSize().background(VyraColors.Background).statusBarsPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AppHeader(R.string.configs_title)
            TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.btn_back), color = VyraColors.TextPrimary)
            }

            VyraButton(
                stringResource(R.string.btn_new_config), { vm.createNew(prefix) },
                Modifier.fillMaxWidth(), enabled = !state.isBusy, primary = true
            )
            state.error?.let { ErrorRow(it.asString(), vm::dismissError) }

            Panel(stringResource(R.string.config_active_title)) {
                if (active == null) {
                    Text(stringResource(R.string.config_no_active), color = VyraColors.TextMuted, fontSize = 13.sp)
                } else {
                    Text(
                        active.name, color = VyraColors.TextPrimary, fontSize = 18.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        stringResource(R.string.config_saved_at, formatDate(active.updatedAt)),
                        color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
                    )
                    Text(
                        stringResource(if (state.hasUnsavedChanges) R.string.config_state_modified else R.string.config_state_saved),
                        color = if (state.hasUnsavedChanges) VyraColors.AccentText else VyraColors.TextMuted,
                        fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp)
                    )
                    Text(
                        stringResource(R.string.config_modules),
                        color = VyraColors.TextMuted, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp)
                    )
                    Spacer(Modifier.height(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        VyraButton(
                            stringResource(R.string.btn_update_config), vm::saveCurrentIntoActive,
                            Modifier.fillMaxWidth(), enabled = !state.isBusy
                        )
                        VyraButton(
                            stringResource(R.string.btn_rename_config), { renaming = true },
                            Modifier.fillMaxWidth(), enabled = !state.isBusy
                        )
                        VyraButton(
                            stringResource(R.string.btn_delete_config), { deleting = true },
                            Modifier.fillMaxWidth(), enabled = !state.isBusy
                        )
                    }
                }
            }

            Panel(stringResource(R.string.config_saved_title)) {
                if (state.items.isEmpty()) {
                    Text(stringResource(R.string.config_empty), color = VyraColors.TextMuted, fontSize = 13.sp)
                } else {
                    Column(Modifier.selectableGroup()) {
                        for (item in state.items) {
                            ConfigurationRow(item, selected = item.id == state.activeId, enabled = !state.isBusy) {
                                vm.select(item.id)
                            }
                        }
                    }
                }
            }

            Text(stringResource(R.string.config_note), color = VyraColors.TextMuted, fontSize = 12.sp)
        }
    }

    if (renaming && active != null) {
        RenameDialog(
            current = active.name,
            otherNames = state.items.filter { it.id != active.id }.map { it.name },
            onConfirm = { name -> vm.rename(active.id, name); renaming = false },
            onDismiss = { renaming = false }
        )
    }
    if (deleting && active != null) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            containerColor = VyraColors.Panel,
            titleContentColor = VyraColors.TextPrimary,
            textContentColor = VyraColors.TextMuted,
            title = { Text(stringResource(R.string.dlg_delete_title)) },
            text = { Text(stringResource(R.string.dlg_delete_text, active.name)) },
            confirmButton = {
                TextButton(onClick = { vm.delete(active.id); deleting = false }) {
                    Text(stringResource(R.string.btn_delete_config), color = VyraColors.ErrorText)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) {
                    Text(stringResource(R.string.btn_cancel), color = VyraColors.TextPrimary)
                }
            }
        )
    }
}

@Composable
private fun ConfigurationRow(item: Configuration, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(selected = selected, enabled = enabled, onClick = onClick, role = Role.RadioButton)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = VyraColors.Accent, unselectedColor = VyraColors.TextMuted)
        )
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 6.dp, bottom = 6.dp)) {
            Text(item.name, color = VyraColors.TextPrimary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(formatDate(item.updatedAt), color = VyraColors.TextMuted, fontSize = 12.sp)
        }
        if (selected) {
            Text(stringResource(R.string.config_active_badge), color = VyraColors.AccentText, fontSize = 12.sp)
        }
    }
}

@Composable
private fun RenameDialog(
    current: String,
    otherNames: List<String>,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(current) }
    val error = ConfigurationNaming.validate(text, otherNames)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VyraColors.Panel,
        titleContentColor = VyraColors.TextPrimary,
        title = { Text(stringResource(R.string.dlg_rename_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { if (it.length <= ConfigurationNaming.MAX_LENGTH) text = it },
                singleLine = true,
                label = { Text(stringResource(R.string.dlg_name_label)) },
                isError = error != null,
                supportingText = {
                    error?.let {
                        Text(
                            when (it) {
                                ConfigurationError.NAME_EMPTY -> stringResource(R.string.err_name_empty)
                                ConfigurationError.NAME_TOO_LONG ->
                                    stringResource(R.string.err_name_too_long, ConfigurationNaming.MAX_LENGTH)
                                ConfigurationError.NAME_TAKEN -> stringResource(R.string.err_name_taken)
                                ConfigurationError.NOT_FOUND -> stringResource(R.string.err_config_not_found)
                            }
                        )
                    }
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = VyraColors.Accent,
                    cursorColor = VyraColors.Accent,
                    focusedLabelColor = VyraColors.TextPrimary
                )
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = error == null) {
                Text(stringResource(R.string.btn_save), color = if (error == null) VyraColors.AccentText else VyraColors.TextMuted)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.btn_cancel), color = VyraColors.TextPrimary)
            }
        }
    )
}
