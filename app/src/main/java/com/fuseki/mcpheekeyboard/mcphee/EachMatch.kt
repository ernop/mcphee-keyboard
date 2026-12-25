package com.fuseki.mcpheekeyboard.mcphee

/**
 * Calls [use] with the start and end of each match in [text]. One matcher goes through all of it: Kotlin's `findAll` and
 * `replace` make a new one for every match, and on Android each of those copies the text, which takes seconds with a long one.
 */
internal inline fun Regex.forEachMatch(text: CharSequence, use: (start: Int, end: Int) -> Unit) {
    val matcher = toPattern().matcher(text)
    while (matcher.find()) use(matcher.start(), matcher.end())
}
