package com.livetracker.feature.map

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Injects local HarfBuzz-shaped Bengali font faces (`NotoSansBengali-{Regular,Bold}.ttf` bundled
 * in `assets/fonts/`) into remote MapLibre style JSONs so conjuncts, matras, and vowel signs in
 * Bengali place/road labels shape properly on MapLibre Native 11.13+ (we run 13.8.0).
 *
 * Only Unicode Bengali (`U+0980-09FF`) and ZWJ/ZWNJ (`U+200C-200D`) are mapped here; Latin,
 * digits, and all other scripts continue to use the style's existing `glyphs` PBF server.
 */
object MapStyleFontPatcher {
    private val logger = Logger.getLogger("MapStyleFontPatcher")
    private val cache = ConcurrentHashMap<String, String>()
    private val json = Json { ignoreUnknownKeys = true }

    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 8_000
    internal const val BENGALI_REGULAR_ASSET = "asset://fonts/NotoSansBengali-Regular.ttf"
    internal const val BENGALI_BOLD_ASSET = "asset://fonts/NotoSansBengali-Bold.ttf"
    private val BENGALI_UNICODE_RANGES = listOf("U+0980-09FF", "U+200C-200D")

    private val KNOWN_STYLE_FONTS =
        setOf(
            "Noto Sans Regular",
            "Noto Sans Bold",
            "Noto Sans Italic",
            "noto_sans_regular",
            "noto_sans_bold",
        )

    /**
     * Fetches [styleUrl] on IO dispatcher, injects Bengali `font-faces` (and optional Pitch Black
     * `#000000` background/land override), and caches the result in memory per `(styleUrl, pitchBlack)`.
     * Returns `null` on network/parse error so the caller can fall back to URI.
     */
    suspend fun fetchAndPatch(
        styleUrl: String,
        pitchBlack: Boolean = false,
    ): String? {
        val cacheKey = "$styleUrl|pb=$pitchBlack"
        cache[cacheKey]?.let { return it }
        return withContext(Dispatchers.IO) {
            runCatching {
                val connection =
                    (URL(styleUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = CONNECT_TIMEOUT_MS
                        readTimeout = READ_TIMEOUT_MS
                    }
                try {
                    val code = connection.responseCode
                    if (code !in 200..299) {
                        error("HTTP $code fetching style $styleUrl")
                    }
                    val raw = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val withFonts = injectBengaliFontFaces(raw)
                    val patched = if (pitchBlack) applyPitchBlackOverride(withFonts) else withFonts
                    cache[cacheKey] = patched
                    patched
                } finally {
                    connection.disconnect()
                }
            }.onFailure { error ->
                logger.log(Level.WARNING, "Failed to fetch/patch style $styleUrl; falling back to URI", error)
            }.getOrNull()
        }
    }

    /**
     * Overrides `background` and landcover/building base fills to pure `#000000` OLED black
     * for the Pitch Black theme without requiring a separate map server or `Activity.recreate()`.
     */
    fun applyPitchBlackOverride(styleJson: String): String {
        val root =
            runCatching { json.parseToJsonElement(styleJson).jsonObject }
                .getOrElse { return styleJson }
        val rawLayers = root["layers"] as? JsonArray ?: return styleJson
        val updatedLayers =
            buildJsonArray {
                rawLayers.forEach { elem ->
                    val layerObj = elem as? JsonObject
                    val id = layerObj?.get("id")?.let { (it as? JsonPrimitive)?.content }.orEmpty()
                    val type = layerObj?.get("type")?.let { (it as? JsonPrimitive)?.content }.orEmpty()
                    val paint = layerObj?.get("paint") as? JsonObject
                    if (layerObj != null && type == "background" && paint != null) {
                        add(
                            buildJsonObject {
                                layerObj.forEach { (k, v) -> if (k != "paint") put(k, v) }
                                put(
                                    "paint",
                                    buildJsonObject {
                                        paint.forEach { (k, v) ->
                                            if (k == "background-color") put(k, JsonPrimitive("#000000")) else put(k, v)
                                        }
                                    },
                                )
                            },
                        )
                    } else if (layerObj != null &&
                        type == "fill" &&
                        paint != null &&
                        (id == "land" || id.startsWith("landcover") || id == "landuse_residential")
                    ) {
                        add(
                            buildJsonObject {
                                layerObj.forEach { (k, v) -> if (k != "paint") put(k, v) }
                                put(
                                    "paint",
                                    buildJsonObject {
                                        paint.forEach { (k, v) ->
                                            if (k == "fill-color") put(k, JsonPrimitive("#000000")) else put(k, v)
                                        }
                                    },
                                )
                            },
                        )
                    } else {
                        add(elem)
                    }
                }
            }
        return json.encodeToString(
            JsonObject.serializer(),
            buildJsonObject {
                root.forEach { (k, v) -> if (k != "layers") put(k, v) }
                put("layers", updatedLayers)
            },
        )
    }

    /**
     * Pure helper that adds `font-faces` entries for every `text-font` literal found in [styleJson]
     * (plus [KNOWN_STYLE_FONTS]) pointing to bundled Noto Sans Bengali TTFs.
     */
    fun injectBengaliFontFaces(styleJson: String): String {
        val root =
            runCatching { json.parseToJsonElement(styleJson).jsonObject }
                .getOrElse { return styleJson }

        val discoveredFonts = linkedSetOf<String>()
        discoveredFonts.addAll(KNOWN_STYLE_FONTS)
        root["layers"]
            ?.let { runCatching { it.jsonArray }.getOrNull() }
            ?.forEach { layer ->
                val textFont =
                    (layer as? JsonObject)
                        ?.get("layout")
                        ?.let { it as? JsonObject }
                        ?.get("text-font")
                if (textFont != null) {
                    collectStringLiterals(textFont, discoveredFonts)
                }
            }

        val existingFontFaces = (root["font-faces"] as? JsonObject).orEmpty()
        val updatedFontFaces =
            buildJsonObject {
                existingFontFaces.forEach { (key, value) -> put(key, value) }
                discoveredFonts.forEach { fontName ->
                    val targetAsset =
                        if (fontName.contains("bold", ignoreCase = true)) {
                            BENGALI_BOLD_ASSET
                        } else {
                            BENGALI_REGULAR_ASSET
                        }
                    val existingList = existingFontFaces[fontName] as? JsonArray
                    val alreadyHasBengali =
                        existingList?.any { entry ->
                            (entry as? JsonObject)?.get("url")?.toString()?.contains("NotoSansBengali") == true
                        } == true
                    if (!alreadyHasBengali) {
                        val bengaliEntry =
                            buildJsonObject {
                                put("url", JsonPrimitive(targetAsset))
                                put(
                                    "unicode-range",
                                    buildJsonArray {
                                        BENGALI_UNICODE_RANGES.forEach { add(JsonPrimitive(it)) }
                                    },
                                )
                            }
                        put(
                            fontName,
                            buildJsonArray {
                                existingList?.forEach { add(it) }
                                add(bengaliEntry)
                            },
                        )
                    }
                }
            }

        val patchedRoot =
            buildJsonObject {
                root.forEach { (key, value) ->
                    if (key != "font-faces") put(key, value)
                }
                put("font-faces", updatedFontFaces)
            }
        return json.encodeToString(JsonObject.serializer(), patchedRoot)
    }

    private fun collectStringLiterals(
        element: JsonElement,
        out: MutableSet<String>,
    ) {
        when (element) {
            is JsonPrimitive -> {
                if (element.isString && element.content.isNotBlank() && !isExpressionKeyword(element.content)) {
                    out.add(element.content)
                }
            }
            is JsonArray -> element.forEach { collectStringLiterals(it, out) }
            is JsonObject -> Unit
        }
    }

    private fun isExpressionKeyword(value: String): Boolean =
        value in setOf("literal", "case", "match", "get", "coalesce", "has", "all", "any", "step", "interpolate")
}
