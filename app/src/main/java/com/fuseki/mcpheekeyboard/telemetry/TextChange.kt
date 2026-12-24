package com.fuseki.mcpheekeyboard.telemetry

/** How one text became another: [inserted] took the place of [removed], [prefixLen] and [suffixLen] characters around it stayed. */
data class TextChange(val prefixLen: Int, val suffixLen: Int, val removed: String, val inserted: String) {

    companion object {
        /**
         * The smallest change that turns [old] into [new]. Repeated letters can leave its place open
         * (an "l" typed into "hello"); the place whose new text ends at [caret] is then the one edited.
         * A character of two UTF-16 units is never split.
         */
        fun between(old: String, new: String, caret: Int = new.length): TextChange {
            val shorter = minOf(old.length, new.length)
            var prefix = 0
            while (prefix < shorter && old[prefix] == new[prefix]) prefix++
            var suffix = 0
            while (suffix < shorter && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
            if (prefix + suffix > shorter) {
                suffix = (new.length - caret).coerceIn(shorter - prefix, suffix)
                prefix = shorter - suffix
            }
            if (splitsPair(old, prefix) || splitsPair(new, prefix)) prefix--
            if (splitsPair(old, old.length - suffix) || splitsPair(new, new.length - suffix)) suffix--
            return TextChange(
                prefixLen = prefix,
                suffixLen = suffix,
                removed = old.substring(prefix, old.length - suffix),
                inserted = new.substring(prefix, new.length - suffix),
            )
        }

        private fun splitsPair(text: String, at: Int): Boolean =
            at in 1 until text.length && text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()
    }
}
