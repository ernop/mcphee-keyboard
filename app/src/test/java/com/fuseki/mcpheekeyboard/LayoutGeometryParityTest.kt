package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.telemetry.LayoutGeometryManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Structural CI guardrail ensuring `eval/layout-geometry.json` (consumed by `scripts/eval-telemetry.py`)
 * stays 100% identical to `KeyboardLayout.computeKeyGeometry(...)` for EVERY `PrefsStore.QwertyDesign`.
 *
 * If a new layout is added or key weights change, run:
 *   ./gradlew :app:testDebugUnitTest --tests com.fuseki.mcpheekeyboard.LayoutGeometryParityTest -Dmcphee.update.geometry=true
 */
class LayoutGeometryParityTest {

    @Test
    fun checkedInLayoutGeometryManifestMatchesAllQwertyDesigns() {
        val manifestPath = resolveManifestPath()
        val expected = LayoutGeometryManifest.buildManifestJson()

        if (
            System.getProperty("mcphee.update.geometry") == "true" ||
            System.getenv("MCPHEE_UPDATE_GEOMETRY") == "true"
        ) {
            Files.createDirectories(manifestPath.parent)
            Files.writeString(manifestPath, expected)
        }

        assertTrue(
            "Missing authoritative layout geometry manifest at $manifestPath. " +
                "Generate it with -Dmcphee.update.geometry=true.",
            Files.isRegularFile(manifestPath),
        )
        val actual = Files.readString(manifestPath)
        assertEquals(
            "eval/layout-geometry.json drifted from KeyboardLayout.kt! " +
                "Regenerate via: ./gradlew :app:testDebugUnitTest --tests com.fuseki.mcpheekeyboard.LayoutGeometryParityTest -Dmcphee.update.geometry=true",
            expected,
            actual,
        )

        // Also assert every QwertyDesign entry is represented in the generated manifest.
        for (design in PrefsStore.QwertyDesign.entries) {
            assertTrue("Design ${design.id} missing from manifest", actual.contains("\"${design.id}\""))
        }
    }

    private fun resolveManifestPath(): Path {
        val candidates = listOf(
            Path.of("../eval/layout-geometry.json"),
            Path.of("eval/layout-geometry.json"),
        )
        return candidates.firstOrNull { Files.exists(it.parent) } ?: Path.of("../eval/layout-geometry.json")
    }
}
