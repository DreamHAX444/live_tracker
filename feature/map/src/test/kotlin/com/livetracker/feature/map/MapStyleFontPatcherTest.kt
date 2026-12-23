package com.livetracker.feature.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapStyleFontPatcherTest {
    private val json = Json

    @Test
    fun injectsBengaliFontFacesForDiscoveredAndKnownFonts() {
        val raw =
            """
            {
              "version": 8,
              "glyphs": "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
              "layers": [
                {
                  "id": "place_city",
                  "type": "symbol",
                  "layout": {
                    "text-font": ["Noto Sans Regular"]
                  }
                },
                {
                  "id": "custom_label",
                  "type": "symbol",
                  "layout": {
                    "text-font": ["Custom Map Bold"]
                  }
                }
              ]
            }
            """.trimIndent()

        val patched = json.parseToJsonElement(MapStyleFontPatcher.injectBengaliFontFaces(raw)).jsonObject
        assertEquals(
            "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",
            patched["glyphs"]?.jsonPrimitive?.content,
        )
        assertEquals(2, patched["layers"]?.jsonArray?.size)

        val fontFaces = patched["font-faces"]?.jsonObject
        assertNotNull(fontFaces)

        val regularEntries = fontFaces?.get("Noto Sans Regular")?.jsonArray
        assertNotNull(regularEntries)
        val regularObj = regularEntries!!.first().jsonObject
        assertEquals(MapStyleFontPatcher.BENGALI_REGULAR_ASSET, regularObj["url"]?.jsonPrimitive?.content)
        val ranges = regularObj["unicode-range"]?.jsonArray?.map { it.jsonPrimitive.content }
        assertEquals(listOf("U+0980-09FF", "U+200C-200D"), ranges)

        val boldObj = fontFaces["Custom Map Bold"]?.jsonArray?.first()?.jsonObject
        assertEquals(MapStyleFontPatcher.BENGALI_BOLD_ASSET, boldObj?.get("url")?.jsonPrimitive?.content)

        val vtBoldObj = fontFaces["noto_sans_bold"]?.jsonArray?.first()?.jsonObject
        assertEquals(MapStyleFontPatcher.BENGALI_BOLD_ASSET, vtBoldObj?.get("url")?.jsonPrimitive?.content)
    }

    @Test
    fun preservesExistingFontFaceEntriesAndIsIdempotent() {
        val raw =
            """
            {
              "version": 8,
              "font-faces": {
                "Noto Sans Regular": [
                  { "url": "https://example.com/custom.ttf", "unicode-range": ["U+0900-097F"] }
                ]
              },
              "layers": []
            }
            """.trimIndent()

        val once = MapStyleFontPatcher.injectBengaliFontFaces(raw)
        val twice = MapStyleFontPatcher.injectBengaliFontFaces(once)
        val entries =
            json.parseToJsonElement(twice)
                .jsonObject["font-faces"]
                ?.jsonObject
                ?.get("Noto Sans Regular")
                ?.jsonArray

        assertEquals(2, entries?.size)
        assertTrue(entries!!.any { it.jsonObject["url"]?.jsonPrimitive?.content == "https://example.com/custom.ttf" })
        assertTrue(entries.any { it.jsonObject["url"]?.jsonPrimitive?.content == MapStyleFontPatcher.BENGALI_REGULAR_ASSET })
    }

    @Test
    fun returnsOriginalStringForInvalidJson() {
        val invalid = "{not valid json"
        assertEquals(invalid, MapStyleFontPatcher.injectBengaliFontFaces(invalid))
    }
}
