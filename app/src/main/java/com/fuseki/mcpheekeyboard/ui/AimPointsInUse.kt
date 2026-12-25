package com.fuseki.mcpheekeyboard.ui

import com.fuseki.mcpheekeyboard.swipe.KeyGeometry
import com.fuseki.mcpheekeyboard.swipe.SwipeGeometry

/**
 * Which of the learned aim points the keyboard goes by. The borders between the keys do not move while a field is open: aim
 * points that are read in that time come into use when the next field opens. Only while none are in use yet, after a start of
 * the app and on another layout, do they come into use at once. Until then the painted keys count.
 */
class AimPointsInUse {

    var profile: TouchCalibration.Profile = TouchCalibration.EMPTY
        private set

    /** The painted keys count. */
    val none: Boolean get() = profile == TouchCalibration.EMPTY

    /** The keys that they were measured on. */
    var geometry: KeyGeometry = SwipeGeometry.DEFAULT_GEOMETRY
        private set

    private var next: Pair<TouchCalibration.Profile, KeyGeometry>? = null

    /** [profile] has just been read, as measured on [geometry]. Says whether other aim points are in use now. */
    fun learned(profile: TouchCalibration.Profile, geometry: KeyGeometry): Boolean {
        next = profile to geometry
        return none && openField()
    }

    /** Says whether other aim points are in use now. */
    fun openField(): Boolean {
        val (profile, geometry) = next ?: return false
        next = null
        if (profile == this.profile) return false
        this.profile = profile
        this.geometry = geometry
        return true
    }

    /** The layout or its height has changed: nothing is known yet of how its keys are pressed. */
    fun forget() {
        profile = TouchCalibration.EMPTY
        next = null
    }
}
