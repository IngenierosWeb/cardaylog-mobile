package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Shared accessible single-selection control; callers own the meaning of each option. */
@Composable internal fun <T> RadioChoiceGroup(
    label: String,
    options: List<T>,
    selected: T,
    enabled: Boolean,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Text(label, style = MaterialTheme.typography.labelLarge)
    Column(Modifier.selectableGroup()) {
        options.forEach { option ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                selected = selected == option, enabled = enabled, role = Role.RadioButton,
                onClick = { onSelect(option) }), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = selected == option, onClick = null, enabled = enabled)
                Text(optionLabel(option))
            }
        }
    }
}
