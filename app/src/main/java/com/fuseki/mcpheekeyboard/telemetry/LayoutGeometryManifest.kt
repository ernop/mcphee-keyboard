package com.fuseki.mcpheekeyboard.telemetry

import com.fuseki.mcpheekeyboard.PrefsStore
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.KeyCode
import com.fuseki.mcpheekeyboard.ui.KeyboardLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.math.roundToInt

/**
 * Single authoritative exporter of canonical 2D letter geometry for every [PrefsStore.QwertyDesign].
 *
 * Verified against `eval/layout-geometry.json` by `LayoutGeometryParityTest` so Python offline
 * evaluators (`scripts/eval-telemetry.py`) never drift from `KeyboardLayout.kt`.
 */
object LayoutGeometryManifest {

    private val prettyJson = Json { prettyPrint = true }

    fun buildManifestJson(): String {
        val root: JsonObject = buildJsonObject {
            put("version", JsonPrimitive(2))
            put("rowAspect", JsonPrimitive(round4(SwipeGeometry.ROW_ASPECT)))
            put(
                "keyCodes",
                buildJsonObject {
                    for ((code, name) in keyCodeNames()) put(code.toString(), JsonPrimitive(name))
                },
            )
            put(
                "lineage",
                buildJsonObject {
                    for (entry in PrefsStore.LayoutLineage.allEntries()) {
                        put(
                            entry.recordedDesign,
                            buildJsonObject {
                                put("currentLayoutId", JsonPrimitive(entry.currentLayoutId))
                                put("disposition", JsonPrimitive(entry.disposition))
                            },
                        )
                    }
                },
            )
            put(
                "designs",
                buildJsonObject {
                    for (design in PrefsStore.QwertyDesign.entries) {
                        val geom = KeyboardLayout.computeKeyGeometry(design)
                        put(
                            design.id,
                            buildJsonObject {
                                put("chipCode", JsonPrimitive(design.chipCode))
                                put("family", JsonPrimitive(design.family.id))
                                put("tier", JsonPrimitive(design.tier.name.lowercase()))
                                put("letterKeyCount", JsonPrimitive(design.letterKeyCount))
                                put("geometryId", JsonPrimitive(KeyboardLayout.geometryId(design)))
                                put("supportsQwertySwipe", JsonPrimitive(design.supportsQwertySwipe))
                                put("hasMergedKeys", JsonPrimitive(geom.hasMergedKeys))
                                put("maxLetterRowY", JsonPrimitive(round4(geom.maxLetterRowY)))
                                put("spacebarOutlierY", JsonPrimitive(round4(geom.spacebarOutlierY)))
                                put("rowWidth", JsonPrimitive(round4(KeyboardLayout.canonicalRowWidth(design))))
                                put(
                                    "rowHeights",
                                    JsonArray(KeyboardLayout.rowHeightScales(design).map { JsonPrimitive(round4(it)) }),
                                )
                                put("spaceNeighbors", JsonPrimitive(geom.spaceNeighbors))
                                put(
                                    "spaceBelowX",
                                    buildJsonObject {
                                        for (ch in geom.spaceNeighbors) {
                                            val i = ch - 'a'
                                            put(
                                                ch.toString(),
                                                JsonArray(listOf(JsonPrimitive(round4(geom.spaceBelowX[2 * i])), JsonPrimitive(round4(geom.spaceBelowX[2 * i + 1])))),
                                            )
                                        }
                                    },
                                )
                                put(
                                    "keys",
                                    buildJsonObject {
                                        for (i in 0 until 26) {
                                            val ch = ('a'.code + i).toChar().toString()
                                            put(
                                                ch,
                                                JsonArray(
                                                    listOf(
                                                        JsonPrimitive(round4(geom.keyX(i))),
                                                        JsonPrimitive(round4(geom.keyY(i))),
                                                    ),
                                                ),
                                            )
                                        }
                                    },
                                )
                                put(
                                    "mergedGroups",
                                    buildJsonObject {
                                        for (i in 0 until 26) {
                                            val grp = geom.mergedGroups[i]
                                            if (grp.length >= 2) {
                                                val ch = ('a'.code + i).toChar().toString()
                                                put(ch, JsonPrimitive(grp))
                                            }
                                        }
                                    },
                                )
                            },
                        )
                    }
                },
            )
        }
        return prettyJson.encodeToString(JsonObject.serializer(), root) + "\n"
    }

    /** Every `const val` of [KeyCode] (`-2` to `ENTER`, ...), read from the object itself so it cannot drift. */
    fun keyCodeNames(): List<Pair<Int, String>> = KeyCode::class.java.declaredFields
        .filter { java.lang.reflect.Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType }
        .map { it.getInt(null) to it.name }
        .sortedByDescending { it.first }

    private fun round4(v: Float): Double = (v.toDouble() * 10_000.0).roundToInt() / 10_000.0
}
