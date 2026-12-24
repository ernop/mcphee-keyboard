package com.fuseki.mcpheekeyboard

import java.io.File

/** KeyboardService's text, for the wiring no JVM test can run. */
object ServiceSource {
    val main: File = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        .resolve("com/fuseki/mcpheekeyboard")

    /** The service's functions by name; overloads are joined. */
    val functions: Map<String, String> by lazy {
        val text = main.resolve("KeyboardService.kt").readText()
        val starts = Regex("""(?m)^    (?:override |private |internal |suspend |inline )*fun """)
            .findAll(text).map { it.range.first }.toList() + text.length
        starts.zipWithNext { a, b -> text.substring(a, b) }
            .groupBy { it.substringAfter("fun ").substringBefore("(") }
            .mapValues { (_, bodies) -> bodies.joinToString("\n") }
    }

    fun function(name: String): String = functions.getValue(name)
}
