package com.fuseki.mcpheekeyboard.suggest

import java.util.BitSet

/**
 * Where each word of [from] stands in [to], or -1 where it does not: of the ways to keep the order, one that finds
 * the most words again.
 */
internal fun placesIn(from: List<String>, to: List<String>): IntArray {
    // Of words that differ, whether to go past the one of [from]. One bit for each pair: [to] can be a long document.
    val pastFrom = Array(from.size) { BitSet(to.size) }
    // How many words can be found again from here to the ends, for the row below and this one.
    var below = IntArray(to.size + 1)
    var row = IntArray(to.size + 1)
    for (i in from.indices.reversed()) {
        for (j in to.indices.reversed()) {
            row[j] = if (from[i] == to[j]) below[j + 1] + 1 else maxOf(below[j], row[j + 1])
            pastFrom[i][j] = below[j] >= row[j + 1]
        }
        below = row.also { row = below }
    }
    val places = IntArray(from.size) { -1 }
    var i = 0
    var j = 0
    while (i < from.size && j < to.size) {
        when {
            from[i] == to[j] -> places[i++] = j++
            pastFrom[i][j] -> i++
            else -> j++
        }
    }
    return places
}
