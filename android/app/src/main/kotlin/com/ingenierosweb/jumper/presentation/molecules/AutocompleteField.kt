package com.ingenierosweb.jumper.presentation.molecules

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Suggestions aid typing; the field always accepts the user's own text. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AutocompleteField(
    label: String,
    value: String,
    suggestions: List<String>,
    onValueChange: (String) -> Unit,
    enabled: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded && enabled && suggestions.isNotEmpty(),
        onExpandedChange = { expanded = it }, modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(value = value, onValueChange = { onValueChange(it); expanded = true },
            label = { Text(label) }, enabled = enabled, singleLine = true,
            keyboardOptions = keyboardOptions, modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryEditable))
        ExposedDropdownMenu(expanded = expanded && enabled && suggestions.isNotEmpty(),
            onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 224.dp)) {
            suggestions.take(12).forEach { suggestion ->
                DropdownMenuItem(text = { Text(suggestion) }, onClick = {
                    onValueChange(suggestion)
                    expanded = false
                })
            }
        }
    }
}
