package com.fuseki.mcpheekeyboard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The library in the app and the one these tests load are built by hand, so each can be older than its
 * source, and the tests would then say nothing about the code that is here.
 */
class HarperLibraryTest {

    @Test
    fun theLibrariesAreBuiltFromTheSourceThatIsHere() {
        val root = listOf(File("."), File("..")).first { File(it, "harper-jni").isDirectory }
        fun read(path: String) = File(root, path).readText(Charsets.ISO_8859_1)
        for (library in listOf("app/src/main/jniLibs/arm64-v8a", "harper-jni/target/release").map { "$it/libharper_jni.so" }) {
            val built = read(library)
            for (source in listOf("src/lib.rs", "Cargo.toml", "Cargo.lock").map { "harper-jni/$it" }) {
                assertTrue("$library is older than $source; ./scripts/build-harper-jni.sh builds it", read(source) in built)
            }
        }
    }
}
