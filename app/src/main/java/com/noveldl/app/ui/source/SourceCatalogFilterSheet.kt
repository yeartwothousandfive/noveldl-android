package com.noveldl.app.ui.source

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noveldl.app.core.plugin.model.PluginFilterCodec
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.model.PluginFilterOption
import com.noveldl.app.core.plugin.model.PluginFilterValue

private const val AUTO_COLLAPSE_OPTION_THRESHOLD = 8

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceCatalogFilterSheet(
    definitions: List<PluginFilterDefinition>,
    currentValues: Map<String, PluginFilterValue>,
    onDismiss: () -> Unit,
    onApply: (Map<String, PluginFilterValue>) -> Unit,
    onReset: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var draftValues by remember(definitions, currentValues) {
        mutableStateOf(PluginFilterCodec.defaultValues(definitions) + currentValues)
    }
    val draftActiveCount = remember(definitions, draftValues) {
        PluginFilterCodec.countActiveOverrides(definitions, draftValues)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = if (draftActiveCount > 0) "Filters ($draftActiveCount)" else "Filters",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        val hadCommittedOverrides =
                            PluginFilterCodec.countActiveOverrides(definitions, currentValues) > 0
                        draftValues = PluginFilterCodec.defaultValues(definitions)
                        if (hadCommittedOverrides) {
                            onReset()
                        }
                    },
                    enabled = draftActiveCount > 0 ||
                        PluginFilterCodec.countActiveOverrides(definitions, currentValues) > 0,
                ) {
                    Text("Reset")
                }
                Button(onClick = { onApply(draftValues) }) {
                    Text("Apply")
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(
                    items = definitions,
                    key = { it.key },
                ) { definition ->
                    val value = draftValues[definition.key]
                        ?: PluginFilterCodec.defaultValueFor(definition)
                    PluginFilterRow(
                        definition = definition,
                        value = value,
                        onValueChange = { updated ->
                            draftValues = draftValues + (definition.key to updated)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PluginFilterRow(
    definition: PluginFilterDefinition,
    value: PluginFilterValue,
    onValueChange: (PluginFilterValue) -> Unit,
) {
    when (definition) {
        is PluginFilterDefinition.Picker -> PickerFilterControl(
            definition = definition,
            selectedValue = (value as? PluginFilterValue.Text)?.value ?: definition.defaultValue,
            onSelect = { onValueChange(PluginFilterValue.Text(it)) },
        )

        is PluginFilterDefinition.TextInput -> TextFilterControl(
            definition = definition,
            text = (value as? PluginFilterValue.Text)?.value ?: definition.defaultValue,
            onTextChange = { onValueChange(PluginFilterValue.Text(it)) },
        )

        is PluginFilterDefinition.Switch -> SwitchFilterControl(
            definition = definition,
            checked = (value as? PluginFilterValue.Toggle)?.value ?: definition.defaultValue,
            onCheckedChange = { onValueChange(PluginFilterValue.Toggle(it)) },
        )

        is PluginFilterDefinition.CheckboxGroup -> CheckboxGroupFilterControl(
            definition = definition,
            selected = (value as? PluginFilterValue.Checkbox)?.selected ?: definition.defaultValue.toSet(),
            onToggle = { optionValue ->
                val current = (value as? PluginFilterValue.Checkbox)?.selected
                    ?: definition.defaultValue.toSet()
                val next = if (optionValue in current) current - optionValue else current + optionValue
                onValueChange(PluginFilterValue.Checkbox(next))
            },
        )

        is PluginFilterDefinition.ExcludableCheckboxGroup -> ExcludableCheckboxGroupFilterControl(
            definition = definition,
            include = (value as? PluginFilterValue.ExcludableCheckbox)?.include
                ?: definition.defaultInclude.toSet(),
            exclude = (value as? PluginFilterValue.ExcludableCheckbox)?.exclude
                ?: definition.defaultExclude.toSet(),
            onCycle = { optionValue ->
                val xVal = value as? PluginFilterValue.ExcludableCheckbox
                val inc = xVal?.include ?: definition.defaultInclude.toSet()
                val exc = xVal?.exclude ?: definition.defaultExclude.toSet()
                val next = when {
                    optionValue in inc -> PluginFilterValue.ExcludableCheckbox(
                        include = inc - optionValue,
                        exclude = exc + optionValue,
                    )

                    optionValue in exc -> PluginFilterValue.ExcludableCheckbox(
                        include = inc,
                        exclude = exc - optionValue,
                    )

                    else -> PluginFilterValue.ExcludableCheckbox(
                        include = inc + optionValue,
                        exclude = exc,
                    )
                }
                onValueChange(next)
            },
        )

        is PluginFilterDefinition.MultiText -> MultiTextFilterControl(
            definition = definition,
            values = (value as? PluginFilterValue.MultiText)?.values ?: definition.defaultValue,
            onValuesChange = { onValueChange(PluginFilterValue.MultiText(it)) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickerFilterControl(
    definition: PluginFilterDefinition.Picker,
    selectedValue: String,
    onSelect: (String) -> Unit,
) {
    val displayOptions = remember(definition) {
        val hasDefaultOption = definition.options.any { it.value == definition.defaultValue }
        if (hasDefaultOption) {
            definition.options
        } else {
            val defaultLabel = if (definition.defaultValue.isEmpty()) "Any" else definition.defaultValue
            listOf(PluginFilterOption(label = defaultLabel, value = definition.defaultValue)) + definition.options
        }
    }
    var expanded by remember(definition.key) { mutableStateOf(false) }
    val selectedLabel = displayOptions.firstOrNull { it.value == selectedValue }?.label
        ?: selectedValue.ifEmpty { "Any" }

    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = selectedLabel,
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(definition.label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            for (option in displayOptions) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = option.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        onSelect(option.value)
                        expanded = false
                    },
                    trailingIcon = if (option.value == selectedValue) {
                        {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun TextFilterControl(
    definition: PluginFilterDefinition.TextInput,
    text: String,
    onTextChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = text,
        onValueChange = onTextChange,
        label = { Text(definition.label) },
        singleLine = true,
        trailingIcon = if (text.isNotEmpty()) {
            {
                IconButton(onClick = { onTextChange("") }) {
                    Icon(Icons.Rounded.Clear, contentDescription = "Clear ${definition.label}")
                }
            }
        } else {
            null
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun SwitchFilterControl(
    definition: PluginFilterDefinition.Switch,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = definition.label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CheckboxGroupFilterControl(
    definition: PluginFilterDefinition.CheckboxGroup,
    selected: Set<String>,
    onToggle: (String) -> Unit,
) {
    var expanded by remember(definition.key) {
        mutableStateOf(definition.options.size <= AUTO_COLLAPSE_OPTION_THRESHOLD)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CollapsibleFilterHeader(
            label = definition.label,
            summary = if (selected.isEmpty()) null else "${selected.size} selected",
            expanded = expanded,
            onToggleExpand = { expanded = !expanded },
        )
        if (expanded) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (option in definition.options) {
                    val isSelected = option.value in selected
                    FilterChip(
                        selected = isSelected,
                        onClick = { onToggle(option.value) },
                        label = {
                            Text(
                                text = option.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExcludableCheckboxGroupFilterControl(
    definition: PluginFilterDefinition.ExcludableCheckboxGroup,
    include: Set<String>,
    exclude: Set<String>,
    onCycle: (String) -> Unit,
) {
    var expanded by remember(definition.key) {
        mutableStateOf(definition.options.size <= AUTO_COLLAPSE_OPTION_THRESHOLD)
    }
    val summary = buildList {
        if (include.isNotEmpty()) add("+${include.size}")
        if (exclude.isNotEmpty()) add("-${exclude.size}")
    }.joinToString(" / ").ifEmpty { null }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CollapsibleFilterHeader(
            label = definition.label,
            summary = summary,
            expanded = expanded,
            onToggleExpand = { expanded = !expanded },
        )
        if (expanded) {
            Text(
                text = "Tap to include, tap again to exclude",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (option in definition.options) {
                    val isIncluded = option.value in include
                    val isExcluded = option.value in exclude
                    val chipColors = if (isExcluded) {
                        FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.errorContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onErrorContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    } else {
                        FilterChipDefaults.filterChipColors()
                    }
                    FilterChip(
                        selected = isIncluded || isExcluded,
                        onClick = { onCycle(option.value) },
                        colors = chipColors,
                        label = {
                            Text(
                                text = option.label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = when {
                            isIncluded -> {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Included",
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            }

                            isExcluded -> {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Excluded",
                                        modifier = Modifier.size(FilterChipDefaults.IconSize),
                                    )
                                }
                            }

                            else -> null
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MultiTextFilterControl(
    definition: PluginFilterDefinition.MultiText,
    values: List<String>,
    onValuesChange: (List<String>) -> Unit,
) {
    var pendingInput by remember(definition.key) { mutableStateOf("") }

    fun addPending() {
        val trimmed = pendingInput.trim()
        if (trimmed.isEmpty()) return
        if (trimmed !in values) {
            onValuesChange(values + trimmed)
        }
        pendingInput = ""
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = pendingInput,
            onValueChange = { pendingInput = it },
            label = { Text(definition.label) },
            placeholder = { Text("Add value") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addPending() }),
            trailingIcon = {
                IconButton(
                    onClick = { addPending() },
                    enabled = pendingInput.isNotBlank(),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Add ${definition.label}")
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
        if (values.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (item in values) {
                    InputChip(
                        selected = true,
                        onClick = { onValuesChange(values - item) },
                        label = { Text(item) },
                        trailingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove $item",
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun CollapsibleFilterHeader(
    label: String,
    summary: String?,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        if (summary != null) {
            Text(
                text = summary,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Spacer(modifier = Modifier.size(6.dp))
        }
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = if (expanded) "Collapse $label" else "Expand $label",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
