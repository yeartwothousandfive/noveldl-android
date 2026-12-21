package com.noveldl.app.core.plugin.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginFilterCodecTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesAllSixFilterTypesAndHandlesMalformedEntries() {
        val raw = json.parseToJsonElement(
            """
            {
              "genre": {
                "type": "Picker",
                "label": "Genre",
                "value": "",
                "options": [
                  {"label": "Fantasy", "value": "fantasy"},
                  {"label": "Sci-Fi", "value": "scifi"},
                  {"label": "Duplicate Fantasy", "value": "fantasy"}
                ]
              },
              "author_query": {
                "type": "Text",
                "label": "",
                "value": "default-author"
              },
              "completed_only": {
                "type": "Switch",
                "label": "Completed Only",
                "value": true
              },
              "tags": {
                "type": "Checkbox",
                "label": "Tags",
                "value": ["magic"],
                "options": [
                  {"label": "Action", "value": "action"},
                  {"label": "Magic", "value": "magic"}
                ]
              },
              "warnings": {
                "type": "XCheckbox",
                "label": "Content Warnings",
                "value": {"include": ["mild"], "exclude": ["grim"]},
                "options": [
                  {"label": "Mild", "value": "mild"},
                  {"label": "Grim", "value": "grim"}
                ]
              },
              "custom_terms": {
                "type": "MultiText",
                "label": "Custom Terms",
                "value": ["alchemy"]
              },
              "unknown_widget": {
                "type": "Slider",
                "label": "Unsupported",
                "value": 5
              },
              "not_an_object": "ignored"
            }
            """.trimIndent(),
        ) as JsonObject

        val defs = PluginFilterCodec.parseDefinitions(raw)
        assertEquals(6, defs.size)

        val picker = defs[0] as PluginFilterDefinition.Picker
        assertEquals("genre", picker.key)
        assertEquals("Genre", picker.label)
        assertEquals("", picker.defaultValue)
        assertEquals(2, picker.options.size)

        val text = defs[1] as PluginFilterDefinition.TextInput
        assertEquals("Author query", text.label)
        assertEquals("default-author", text.defaultValue)

        val toggle = defs[2] as PluginFilterDefinition.Switch
        assertTrue(toggle.defaultValue)

        val checkbox = defs[3] as PluginFilterDefinition.CheckboxGroup
        assertEquals(listOf("magic"), checkbox.defaultValue)
        assertEquals(2, checkbox.options.size)

        val xCheckbox = defs[4] as PluginFilterDefinition.ExcludableCheckboxGroup
        assertEquals(listOf("mild"), xCheckbox.defaultInclude)
        assertEquals(listOf("grim"), xCheckbox.defaultExclude)

        val multiText = defs[5] as PluginFilterDefinition.MultiText
        assertEquals(listOf("alchemy"), multiText.defaultValue)
    }

    @Test
    fun toFiltersJsonReturnsNullForDefaultsAndSerializesOnlyOverrides() {
        val defs = listOf(
            PluginFilterDefinition.Picker(
                key = "genre",
                label = "Genre",
                defaultValue = "",
                options = listOf(
                    PluginFilterOption("Fantasy", "fantasy"),
                    PluginFilterOption("Mystery", "mystery"),
                ),
            ),
            PluginFilterDefinition.Switch(
                key = "completed",
                label = "Completed",
                defaultValue = false,
            ),
            PluginFilterDefinition.CheckboxGroup(
                key = "tags",
                label = "Tags",
                defaultValue = emptyList(),
                options = listOf(
                    PluginFilterOption("Action", "action"),
                    PluginFilterOption("Drama", "drama"),
                ),
            ),
            PluginFilterDefinition.ExcludableCheckboxGroup(
                key = "themes",
                label = "Themes",
                defaultInclude = emptyList(),
                defaultExclude = emptyList(),
                options = listOf(
                    PluginFilterOption("Space", "space"),
                    PluginFilterOption("Horror", "horror"),
                ),
            ),
            PluginFilterDefinition.MultiText(
                key = "keywords",
                label = "Keywords",
                defaultValue = emptyList(),
            ),
        )

        val defaults = PluginFilterCodec.defaultValues(defs)
        assertEquals(0, PluginFilterCodec.countActiveOverrides(defs, defaults))
        assertNull(PluginFilterCodec.toFiltersJson(defs, defaults))

        val updated = defaults + mapOf(
            "genre" to PluginFilterValue.Text("fantasy"),
            "tags" to PluginFilterValue.Checkbox(setOf("drama", "action")),
            "themes" to PluginFilterValue.ExcludableCheckbox(
                include = setOf("space"),
                exclude = setOf("horror"),
            ),
            "keywords" to PluginFilterValue.MultiText(listOf("portal", "guild")),
        )

        assertEquals(4, PluginFilterCodec.countActiveOverrides(defs, updated))

        val serialized = PluginFilterCodec.toFiltersJson(defs, updated)!!
        val parsed = json.parseToJsonElement(serialized).jsonObject

        // Untouched switch must not be serialized so plugin default metadata stays intact.
        assertEquals(setOf("genre", "tags", "themes", "keywords"), parsed.keys)
        assertEquals("fantasy", parsed["genre"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        // Checkbox values follow option declaration order.
        assertEquals(
            listOf("action", "drama"),
            parsed["tags"]!!.jsonObject["value"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        val themesVal = parsed["themes"]!!.jsonObject["value"]!!.jsonObject
        assertEquals(
            listOf("space"),
            themesVal["include"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("horror"),
            themesVal["exclude"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            listOf("portal", "guild"),
            parsed["keywords"]!!.jsonObject["value"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }
}
