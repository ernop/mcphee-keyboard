package com.fuseki.mcpheekeyboard.telemetry

/** How one text became another: [inserted] took the place of [removed], [prefixLen] and [suffixLen] characters around it stayed. */
data class TextChange(val prefixLen: Int, val suffixLen: Int, val removed: String, val inserted: String) {

    companion object {
        /**
         * The smallest change that turns [old] into [new]. Repeated letters can leave its place open
         * (an "l" typed into "hello"); the place whose new text ends at [caret] is then the one edited.
         * A character of two UTF-16 units is never split.
         */
        fun between(old: String, new: String, caret: Int = new.length): TextChange =
            smallest(old, new) { least, most -> (new.length - caret).coerceIn(least, most) }

        /** [between] for a change made away from the caret: where its place is open, no word is cut. */
        fun betweenWords(old: String, new: String): TextChange {
            val (shorter, longer) = if (old.length < new.length) old to new else new to old
            return smallest(old, new) { least, most ->
                (least..most).firstOrNull { !cutsWord(longer, shorter.length - it) && !cutsWord(longer, longer.length - it) }
                    ?: least
            }
        }

        /** [suffixIn] picks how much of the end stays where repeated letters leave that open between two lengths. */
        private inline fun smallest(old: String, new: String, suffixIn: (least: Int, most: Int) -> Int): TextChange {
            val shorter = minOf(old.length, new.length)
            var prefix = 0
            while (prefix < shorter && old[prefix] == new[prefix]) prefix++
            if (splitsPair(old, prefix) || splitsPair(new, prefix)) prefix--
            var suffix = 0
            while (suffix < shorter && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
            if (splitsPair(old, old.length - suffix) || splitsPair(new, new.length - suffix)) suffix--
            if (prefix + suffix > shorter) {
                suffix = suffixIn(shorter - prefix, suffix)
                // Both ends of that range lie between characters, so the unit before is in it too.
                if (splitsPair(old, old.length - suffix)) suffix++
                prefix = shorter - suffix
            }
            return TextChange(
                prefixLen = prefix,
                suffixLen = suffix,
                removed = old.substring(prefix, old.length - suffix),
                inserted = new.substring(prefix, new.length - suffix),
            )
        }

        private fun splitsPair(text: String, at: Int): Boolean =
            at in 1 until text.length && text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()

        private fun cutsWord(text: String, at: Int): Boolean =
            at in 1 until text.length && text[at - 1].isLetterOrDigit() && text[at].isLetterOrDigit()
    }
}
