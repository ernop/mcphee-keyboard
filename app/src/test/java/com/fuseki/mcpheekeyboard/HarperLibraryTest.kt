package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.mcphee.McpheeNativeBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * The unified native library (`libmcphee_jni.so`) for Android arm64-v8a and host Linux x86_64 is
 * built by `./scripts/build-mcphee-jni.sh`. Verify both binaries embed the exact SHA-256 digest of
 * `mcphee-jni/` + `../mcphee/core/` + `../mcphee/spec/` so stale `.so` artifacts can never pass tests.
 */
class HarperLibraryTest {

    @Test
    fun theLibrariesAreBuiltFromTheSourceThatIsHere() {
        val root = listOf(File("."), File("..")).first { File(it, "mcphee-jni").isDirectory }
        val mcpheeDir = File(root, "../mcphee").canonicalFile
        val coreSrcDir = File(mcpheeDir, "core/src")
        assertTrue("Expected canonical ../mcphee/core/src at $coreSrcDir", coreSrcDir.isDirectory)

        val entries = mutableListOf(
            "mcphee-jni/Cargo.toml" to File(root, "mcphee-jni/Cargo.toml"),
            "mcphee-jni/build.rs" to File(root, "mcphee-jni/build.rs"),
            "mcphee-jni/src/lib.rs" to File(root, "mcphee-jni/src/lib.rs"),
            "mcphee/core/Cargo.toml" to File(mcpheeDir, "core/Cargo.toml"),
            "mcphee/spec/rules.json" to File(mcpheeDir, "spec/rules.json"),
            "mcphee/spec/vocabulary.json" to File(mcpheeDir, "spec/vocabulary.json"),
        )
        coreSrcDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".rs") }
            ?.sortedBy { it.name }
            ?.forEach { f -> entries.add("mcphee/core/src/${f.name}" to f) }
        entries.sortBy { it.first }

        val md = MessageDigest.getInstance("SHA-256")
        for ((label, file) in entries) {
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

        for (rel in listOf("app/src/main/jniLibs/arm64-v8a/libmcphee_jni.so", "mcphee-jni/target/release/libmcphee_jni.so")) {
            val bin = File(root, rel)
            assertTrue("Missing $rel; build with ./scripts/build-mcphee-jni.sh", bin.isFile)
            val content = bin.readText(Charsets.ISO_8859_1)
            assertTrue(
                "$rel is older than mcphee-jni / ../mcphee/core sources; rebuild with ./scripts/build-mcphee-jni.sh",
                expectedMarker in content,
            )
        }
    }
}
