package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The unified native library (`libmcphee_jni.so`) for Android arm64-v8a and host Linux x86_64 is
 * built by `./scripts/build-mcphee-jni.sh`. Verify both binaries embed the exact SHA-256 digest of
 * `mcphee-jni/` (including `Cargo.lock`) + `../mcphee/core/` + `../mcphee/spec/`, contain no host
 * home paths, and that packaged Android `assets/mcphee/spec/` matches canonical `../mcphee/spec/`.
 */
class HarperLibraryTest {

    private fun collectRsFiles(dir: File, labelPrefix: String, out: MutableList<Pair<String, File>>) {
        val children = dir.listFiles()?.sortedBy { it.name }.orEmpty()
        for (child in children) {
            if (child.isDirectory) {
                collectRsFiles(child, "$labelPrefix/${child.name}", out)
            } else if (child.isFile && child.name.endsWith(".rs")) {
                out.add("$labelPrefix/${child.name}" to child)
            }
        }
    }

    @Test
    fun theLibrariesAreBuiltFromTheSourceThatIsHere() {
        val root = listOf(File("."), File("..")).first { File(it, "mcphee-jni").isDirectory }
        val mcpheeDir = File(root, "../mcphee").canonicalFile
        val coreSrcDir = File(mcpheeDir, "core/src")
        val typingSrcDir = File(mcpheeDir, "typing/src")
        val jniSrcDir = File(root, "mcphee-jni/src")
        assertTrue("Expected canonical ../mcphee/core/src at $coreSrcDir", coreSrcDir.isDirectory)
        assertTrue("Expected canonical ../mcphee/typing/src at $typingSrcDir", typingSrcDir.isDirectory)
        assertTrue("Expected mcphee-jni/src at $jniSrcDir", jniSrcDir.isDirectory)

        val entries = mutableListOf(
            "mcphee-jni/Cargo.toml" to File(root, "mcphee-jni/Cargo.toml"),
            "mcphee-jni/Cargo.lock" to File(root, "mcphee-jni/Cargo.lock"),
            "mcphee-jni/build.rs" to File(root, "mcphee-jni/build.rs"),
            "mcphee/core/Cargo.toml" to File(mcpheeDir, "core/Cargo.toml"),
            "mcphee/typing/Cargo.toml" to File(mcpheeDir, "typing/Cargo.toml"),
            "mcphee/spec/rules.json" to File(mcpheeDir, "spec/rules.json"),
            "mcphee/spec/vocabulary.json" to File(mcpheeDir, "spec/vocabulary.json"),
        )
        collectRsFiles(jniSrcDir, "mcphee-jni/src", entries)
        collectRsFiles(coreSrcDir, "mcphee/core/src", entries)
        collectRsFiles(typingSrcDir, "mcphee/typing/src", entries)
        entries.sortBy { it.first }

        val md = MessageDigest.getInstance("SHA-256")
        for ((label, file) in entries) {
            assertTrue("Missing source file for digest: $file", file.isFile)
            val bytes = file.readBytes()
            md.update(label.toByteArray(Charsets.UTF_8))
            md.update(byteArrayOf('\n'.code.toByte()))
            md.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
            md.update(byteArrayOf('\n'.code.toByte()))
            md.update(bytes)
            md.update(byteArrayOf('\n'.code.toByte()))
        }
        val expectedDigest = md.digest().joinToString("") { "%02x".format(it) }
        val expectedMarker = "MCPHEE_JNI_SHA256=$expectedDigest"

        assertEquals(
            "Loaded host libmcphee_jni.so digest mismatch; rebuild with ./scripts/build-mcphee-jni.sh",
            expectedDigest,
            McpheeNativeBridge.buildDigest(),
        )

        val homeDir = System.getProperty("user.home").orEmpty()
        for (rel in listOf("app/src/main/jniLibs/arm64-v8a/libmcphee_jni.so", "mcphee-jni/target/release/libmcphee_jni.so")) {
            val bin = File(root, rel)
            assertTrue("Missing $rel; build with ./scripts/build-mcphee-jni.sh", bin.isFile)
            val content = bin.readText(Charsets.ISO_8859_1)
            assertTrue(
                "$rel is older than mcphee-jni / ../mcphee/core sources; rebuild with ./scripts/build-mcphee-jni.sh",
                expectedMarker in content,
            )
            if (homeDir.length > 3) {
                assertFalse(
                    "$rel leaked host home directory path ($homeDir); rebuild with --remap-path-prefix",
                    homeDir in content,
                )
            }
        }

        // Packaged Android spec assets must stay byte-for-byte identical to canonical ../mcphee/spec/.
        for (specFile in listOf("rules.json", "vocabulary.json")) {
            val canonical = File(mcpheeDir, "spec/$specFile").readBytes()
            val packaged = File(root, "app/src/main/assets/mcphee/spec/$specFile").readBytes()
            assertArrayEquals(
                "Packaged assets/mcphee/spec/$specFile drifted from ../mcphee/spec/$specFile; run ./scripts/sync-mcphee.sh",
                canonical,
                packaged,
            )
        }
    }
}
