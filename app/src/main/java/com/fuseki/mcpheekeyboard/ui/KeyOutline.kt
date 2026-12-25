package com.fuseki.mcpheekeyboard.ui

import android.graphics.Path

/** The outline of the key with corners as round as [radius], in px. */
fun KeyCell.outline(radius: Float): Path = Path().also { path ->
    for (corner in roundCorners(radius)) {
        val (x, y, disc) = corner
        path.arcTo(x - disc, y - disc, x + disc, y + disc, corner.from, corner.sweep, false)
    }
    path.close()
}
