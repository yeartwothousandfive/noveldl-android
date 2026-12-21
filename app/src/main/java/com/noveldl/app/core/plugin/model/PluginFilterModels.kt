package com.noveldl.app.core.plugin.model

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class PluginFilterOption(
    val label: String,
    val value: String,
)

/**
 * Typed representation of an LNReader plugin `filters` entry (`@libs/filterInputs`).
 */
sealed interface PluginFilterDefinition {
    val key: String
    val label: String
    val type: String

    data class Picker(
        override val key: String,
        override val label: String,
        val defaultValue: String,
        val options: List<PluginFilterOption>,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_PICKER
    }

    data class TextInput(
        override val key: String,
        override val label: String,
        val defaultValue: String,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_TEXT
    }

    data class Switch(
        override val key: String,
        override val label: String,
        val defaultValue: Boolean,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_SWITCH
    }

    data class CheckboxGroup(
        override val key: String,
        override val label: String,
        val defaultValue: List<String>,
        val options: List<PluginFilterOption>,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_CHECKBOX
    }

    data class ExcludableCheckboxGroup(
        override val key: String,
        override val label: String,
        val defaultInclude: List<String>,
        val defaultExclude: List<String>,
        val options: List<PluginFilterOption>,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_XCHECKBOX
    }

    data class MultiText(
        override val key: String,
        override val label: String,
        val defaultValue: List<String>,
    ) : PluginFilterDefinition {
        override val type: String = TYPE_MULTI_TEXT
    }

    companion object {
        const val TYPE_PICKER = "Picker"
        const val TYPE_TEXT = "Text"
        const val TYPE_SWITCH = "Switch"
        const val TYPE_CHECKBOX = "Checkbox"
        const val TYPE_XCHECKBOX = "XCheckbox"
        const val TYPE_MULTI_TEXT = "MultiText"
    }
}

sealed interface PluginFilterValue {
    data class Text(val value: String) : PluginFilterValue
    data class Toggle(val value: Boolean) : PluginFilterValue
    data class Checkbox(val selected: Set<String>) : PluginFilterValue
    data class ExcludableCheckbox(
        val include: Set<String>,
        val exclude: Set<String>,
    ) : PluginFilterValue

    data class MultiText(val values: List<String>) : PluginFilterValue
}

/**
 * Parses LNReader plugin `filters` objects into typed definitions and serializes
 * user-selected filter overrides back into the JSON structure expected by `popularNovels`.
 */
object PluginFilterCodec {

    fun parseDefinitions(filtersObject: JsonObject?): List<PluginFilterDefinition> {
        if (filtersObject == null || filtersObject.isEmpty()) return emptyList()
        val definitions = ArrayList<PluginFilterDefinition>(filtersObject.size)
        for ((key, element) in filtersObject) {
            val obj = element as? JsonObject ?: continue
            val rawType = obj["type"].asStringOrNull()?.trim().orEmpty()
            if (rawType.isEmpty()) continue
            val label = obj["label"].asStringOrNull()?.trim().takeUnless { it.isNullOrEmpty() }
                ?: formatFallbackLabel(key)
            val valueEl = obj["value"]

            val definition = when {
                rawType.equals(PluginFilterDefinition.TYPE_PICKER, ignoreCase = true) -> {
                    val options = parseOptions(obj["options"])
                    val defaultVal = valueEl.asStringOrNull()
                        ?: options.firstOrNull()?.value
                        ?: ""
                    PluginFilterDefinition.Picker(
                        key = key,
                        label = label,
                        defaultValue = defaultVal,
                        options = options,
                    )
                }

                rawType.equals(PluginFilterDefinition.TYPE_TEXT, ignoreCase = true) -> {
                    PluginFilterDefinition.TextInput(
                        key = key,
                        label = label,
                        defaultValue = valueEl.asStringOrNull().orEmpty(),
                    )
                }

                rawType.equals(PluginFilterDefinition.TYPE_SWITCH, ignoreCase = true) -> {
                    val defaultBool = (valueEl as? JsonPrimitive)?.booleanOrNull
                        ?: valueEl.asStringOrNull()?.equals("true", ignoreCase = true)
                        ?: false
                    PluginFilterDefinition.Switch(
                        key = key,
                        label = label,
                        defaultValue = defaultBool,
                    )
                }

                rawType.equals(PluginFilterDefinition.TYPE_CHECKBOX, ignoreCase = true) -> {
                    PluginFilterDefinition.CheckboxGroup(
                        key = key,
                        label = label,
                        defaultValue = parseStringList(valueEl),
                        options = parseOptions(obj["options"]),
                    )
                }

                rawType.equals(PluginFilterDefinition.TYPE_XCHECKBOX, ignoreCase = true) -> {
                    val valueObj = valueEl as? JsonObject
                    PluginFilterDefinition.ExcludableCheckboxGroup(
                        key = key,
                        label = label,
                        defaultInclude = parseStringList(valueObj?.get("include")),
                        defaultExclude = parseStringList(valueObj?.get("exclude")),
                        options = parseOptions(obj["options"]),
                    )
                }

                rawType.equals(PluginFilterDefinition.TYPE_MULTI_TEXT, ignoreCase = true) -> {
                    PluginFilterDefinition.MultiText(
                        key = key,
                        label = label,
                        defaultValue = parseStringList(valueEl),
                    )
                }

                else -> null
            }
            if (definition != null) {
                definitions += definition
            }
        }
        return definitions
    }

    fun defaultValues(definitions: List<PluginFilterDefinition>): Map<String, PluginFilterValue> =
        definitions.associate { def -> def.key to defaultValueFor(def) }

    fun defaultValueFor(definition: PluginFilterDefinition): PluginFilterValue = when (definition) {
        is PluginFilterDefinition.Picker -> PluginFilterValue.Text(definition.defaultValue)
        is PluginFilterDefinition.TextInput -> PluginFilterValue.Text(definition.defaultValue)
        is PluginFilterDefinition.Switch -> PluginFilterValue.Toggle(definition.defaultValue)
        is PluginFilterDefinition.CheckboxGroup -> PluginFilterValue.Checkbox(definition.defaultValue.toSet())
        is PluginFilterDefinition.ExcludableCheckboxGroup -> PluginFilterValue.ExcludableCheckbox(
            include = definition.defaultInclude.toSet(),
            exclude = definition.defaultExclude.toSet(),
        )

        is PluginFilterDefinition.MultiText -> PluginFilterValue.MultiText(definition.defaultValue)
    }

    fun countActiveOverrides(
        definitions: List<PluginFilterDefinition>,
        values: Map<String, PluginFilterValue>,
    ): Int = definitions.count { def ->
        val current = values[def.key] ?: return@count false
        !isDefaultValue(def, current)
    }

    /**
     * Serializes only the filter entries that differ from their plugin defaults so untouched
     * filters retain their exact plugin-defined structure. Returns `null` when all values match defaults.
     */
    fun toFiltersJson(
        definitions: List<PluginFilterDefinition>,
        values: Map<String, PluginFilterValue>,
    ): String? {
        if (definitions.isEmpty() || values.isEmpty()) return null
        val overrides = buildJsonObject {
            for (def in definitions) {
                val current = values[def.key] ?: continue
                if (isDefaultValue(def, current)) continue
                put(def.key, encodeEntry(def, current))
            }
        }
        return if (overrides.isEmpty()) null else overrides.toString()
    }

    private fun isDefaultValue(
        definition: PluginFilterDefinition,
        value: PluginFilterValue,
    ): Boolean = when (definition) {
        is PluginFilterDefinition.Picker ->
            value is PluginFilterValue.Text && value.value == definition.defaultValue

        is PluginFilterDefinition.TextInput ->
            value is PluginFilterValue.Text && value.value == definition.defaultValue

        is PluginFilterDefinition.Switch ->
            value is PluginFilterValue.Toggle && value.value == definition.defaultValue

        is PluginFilterDefinition.CheckboxGroup ->
            value is PluginFilterValue.Checkbox && value.selected == definition.defaultValue.toSet()

        is PluginFilterDefinition.ExcludableCheckboxGroup ->
            value is PluginFilterValue.ExcludableCheckbox &&
                value.include == definition.defaultInclude.toSet() &&
                value.exclude == definition.defaultExclude.toSet()

        is PluginFilterDefinition.MultiText ->
            value is PluginFilterValue.MultiText && value.values == definition.defaultValue
    }

    private fun encodeEntry(
        definition: PluginFilterDefinition,
        value: PluginFilterValue,
    ): JsonObject = buildJsonObject {
        put("type", definition.type)
        when (definition) {
            is PluginFilterDefinition.Picker,
            is PluginFilterDefinition.TextInput,
            -> {
                val text = (value as? PluginFilterValue.Text)?.value.orEmpty()
                put("value", text)
            }

            is PluginFilterDefinition.Switch -> {
                val checked = (value as? PluginFilterValue.Toggle)?.value ?: false
                put("value", checked)
            }

            is PluginFilterDefinition.CheckboxGroup -> {
                val selected = (value as? PluginFilterValue.Checkbox)?.selected.orEmpty()
                val ordered = orderByOptions(selected, definition.options)
                put(
                    "value",
                    buildJsonArray {
                        for (item in ordered) add(JsonPrimitive(item))
                    },
                )
            }

            is PluginFilterDefinition.ExcludableCheckboxGroup -> {
                val xValue = value as? PluginFilterValue.ExcludableCheckbox
                val include = orderByOptions(xValue?.include.orEmpty(), definition.options)
                val exclude = orderByOptions(xValue?.exclude.orEmpty(), definition.options)
                put(
                    "value",
                    buildJsonObject {
                        put(
                            "include",
                            buildJsonArray {
                                for (item in include) add(JsonPrimitive(item))
                            },
                        )
                        put(
                            "exclude",
                            buildJsonArray {
                                for (item in exclude) add(JsonPrimitive(item))
                            },
                        )
                    },
                )
            }

            is PluginFilterDefinition.MultiText -> {
                val items = (value as? PluginFilterValue.MultiText)?.values.orEmpty()
                put(
                    "value",
                    buildJsonArray {
                        for (item in items) add(JsonPrimitive(item))
                    },
                )
            }
        }
    }

    private fun orderByOptions(
        selected: Set<String>,
        options: List<PluginFilterOption>,
    ): List<String> {
        if (selected.isEmpty()) return emptyList()
        val ordered = ArrayList<String>(selected.size)
        val remaining = LinkedHashSet(selected)
        for (option in options) {
            if (remaining.remove(option.value)) {
                ordered += option.value
            }
        }
        ordered += remaining
        return ordered
    }

    private fun parseOptions(element: JsonElement?): List<PluginFilterOption> {
        val array = element as? JsonArray ?: return emptyList()
        val seen = HashSet<String>()
        val result = ArrayList<PluginFilterOption>(array.size)
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            val value = obj["value"].asStringOrNull() ?: continue
            if (!seen.add(value)) continue
            val label = obj["label"].asStringOrNull()?.trim().takeUnless { it.isNullOrEmpty() }
                ?: value
            result += PluginFilterOption(label = label, value = value)
        }
        return result
    }

    private fun parseStringList(element: JsonElement?): List<String> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { it.asStringOrNull() }
    }

    private fun JsonElement?.asStringOrNull(): String? {
        val primitive = this as? JsonPrimitive ?: return null
        return primitive.contentOrNull
    }

    private fun formatFallbackLabel(key: String): String =
        key.replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
}
