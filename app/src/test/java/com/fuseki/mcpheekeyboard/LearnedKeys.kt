package com.fuseki.mcpheekeyboard

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry
import com.fuseki.mcpheekeyboard.ui.AimLearning
import com.fuseki.mcpheekeyboard.ui.TouchCalibration

/** What is learned from [presses] in one field: each with the letter it was meant for and its place, in the units of [geometry]. */
internal fun learnedFrom(
    presses: List<Triple<Char, Float, Float>>,
    geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY,
): TouchCalibration.Profile {
    val learning = AimLearning(geometry)
    for ((meant, x, y) in presses) learning.add(meant, x.toDouble(), y.toDouble())
    return TouchCalibration.Profile(learning.aims(), learning.presses)
}
