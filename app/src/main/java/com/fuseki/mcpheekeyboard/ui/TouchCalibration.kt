package com.fuseki.mcpheekeyboard.ui

import kotlin.math.sqrt

/**
 * What the recorded presses say about how the user presses one painted layout at one height: the aim points of the
 * letter keys ([AimLearning]) and where Space presses land. Both are measured from the painted keys, never from
 * the borders that follow from them, so what is learned cannot feed on itself.
 */
object TouchCalibration {

    /**
     * Where Space presses land on one layout and keyboard height, in canonical x. Measured from Space
     * presses alone, whatever is known of the letters, and usable once there are [MIN_SPACE_PRESSES].
     */
    data class SpaceReach(
        val count: Int,
        val meanX: Float,
        val stdX: Float,
    ) {
        val isReady: Boolean get() = count >= MIN_SPACE_PRESSES

        companion object {
            val NONE = SpaceReach(count = 0, meanX = 0f, stdX = 0f)
        }
    }

    /** Names the presses a [Profile] is built from: one layout revision ([KeyboardLayout.geometryId]) at one height. */
    fun profileKey(geometryId: String, heightPresetId: String): String = "$geometryId:$heightPresetId"

    data class Profile(
        /** By letter, where the user aims. The letters of one key have the same. */
        val aims: List<Aim> = List(26) { Aim.PAINTED },
        /** How many presses the aim points come from. */
        val presses: Int = 0,
        /** The [profileKey] of the presses that were read; empty before any were. */
        val geometryKey: String = "",
        val spaceReach: SpaceReach = SpaceReach.NONE,
    )

    /** Nothing learned: every key is pressed in its painted middle. */
    val EMPTY = Profile()

    private const val MIN_SPACE_PRESSES = 8

    /**
     * Mean and spread of [count] Space press positions (canonical x) from their sum and sum of
     * squares. Non-finite sums give [SpaceReach.NONE].
     */
    fun buildSpaceReach(count: Int, sumX: Double, sumXSq: Double): SpaceReach {
        if (count <= 0 || !sumX.isFinite() || !sumXSq.isFinite()) return SpaceReach.NONE
        val mean = sumX / count
        val variance = (sumXSq / count - mean * mean).coerceAtLeast(0.0)
        return SpaceReach(count = count, meanX = mean.toFloat(), stdX = sqrt(variance).toFloat())
    }
}
