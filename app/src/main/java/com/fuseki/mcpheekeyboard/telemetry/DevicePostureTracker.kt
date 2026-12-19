package com.fuseki.mcpheekeyboard.telemetry

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Active-only device tilt and screen-rotation tracker for typing posture telemetry.
 *
 * Registers a low-rate [Sensor.TYPE_GRAVITY] (or [Sensor.TYPE_ACCELEROMETER] if hardware has no
 * gravity sensor) listener ONLY while the IME input view is visible (`onStartInputView` ->
 * `onFinishInputView`), ensuring zero background sensor/battery drain.
 */
class DevicePostureTracker(context: Context) {

    data class PostureSnapshot(
        val pitchDeg: Float? = null,
        val rollDeg: Float? = null,
        val rotationDeg: Int? = null,
    )

    private val sensorManager = context.applicationContext.getSystemService(SensorManager::class.java)
    private val tiltSensor: Sensor? =
        sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var snapshot: PostureSnapshot = PostureSnapshot()

    private var smoothedGx: Float = 0f
    private var smoothedGy: Float = 0f
    private var smoothedGz: Float = 0f
    private var hasGravitySample: Boolean = false

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val vals = event.values
            if (vals.size < 3) return
            val gx = vals[0]
            val gy = vals[1]
            val gz = vals[2]
            if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return

            if (!hasGravitySample || event.sensor?.type == Sensor.TYPE_GRAVITY) {
                smoothedGx = gx
                smoothedGy = gy
                smoothedGz = gz
                hasGravitySample = true
            } else {
                // Light low-pass filter when falling back to raw accelerometer.
                smoothedGx = ACCEL_ALPHA * smoothedGx + (1f - ACCEL_ALPHA) * gx
                smoothedGy = ACCEL_ALPHA * smoothedGy + (1f - ACCEL_ALPHA) * gy
                smoothedGz = ACCEL_ALPHA * smoothedGz + (1f - ACCEL_ALPHA) * gz
            }

            val tilt = computeTiltDegrees(smoothedGx, smoothedGy, smoothedGz) ?: return
            val prev = snapshot
            val newPitch = (tilt.first * 10f).roundToInt() / 10f
            val newRoll = (tilt.second * 10f).roundToInt() / 10f
            if (
                prev.pitchDeg == null ||
                prev.rollDeg == null ||
                abs(newPitch - prev.pitchDeg) >= MIN_PUBLISH_DELTA_DEG ||
                abs(newRoll - prev.rollDeg) >= MIN_PUBLISH_DELTA_DEG
            ) {
                snapshot = prev.copy(pitchDeg = newPitch, rollDeg = newRoll)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    fun currentPosture(): PostureSnapshot = snapshot

    fun start(surfaceRotation: Int) {
        updateSurfaceRotation(surfaceRotation)
        if (active) return
        val sm = sensorManager ?: return
        val sensor = tiltSensor ?: return
        hasGravitySample = false
        active = sm.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    fun updateSurfaceRotation(surfaceRotation: Int) {
        val deg = surfaceRotationToDegrees(surfaceRotation)
        val prev = snapshot
        if (prev.rotationDeg != deg) {
            snapshot = prev.copy(rotationDeg = deg)
        }
    }

    fun stop() {
        if (!active) return
        active = false
        runCatching { sensorManager?.unregisterListener(sensorListener) }
    }

    companion object {
        private const val ACCEL_ALPHA = 0.80f
        private const val MIN_PUBLISH_DELTA_DEG = 0.5f
        private const val MIN_GRAVITY_NORM = 1.0f

        fun surfaceRotationToDegrees(surfaceRotation: Int): Int = when (surfaceRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }

        /**
         * Computes `(pitchDeg, rollDeg)` from the Android device gravity vector `(gx, gy, gz)`.
         *
         * - `pitchDeg` (`-180..+180`): screen forward inclination from flat face-up (`0°` = flat on
         *   table, `+90°` = held vertical upright, `±180°` = held face-down overhead).
         * - `rollDeg` (`-90..+90`): left/right tilt (`+` = right edge tilted down, `-` = left edge
         *   tilted down).
         */
        fun computeTiltDegrees(gx: Float, gy: Float, gz: Float): Pair<Float, Float>? {
            if (!gx.isFinite() || !gy.isFinite() || !gz.isFinite()) return null
            val norm = hypot(hypot(gx.toDouble(), gy.toDouble()), gz.toDouble())
            if (norm < MIN_GRAVITY_NORM) return null
            val pitch = (atan2(gy.toDouble(), gz.toDouble()) * (180.0 / PI)).toFloat()
            val roll = (atan2(gx.toDouble(), hypot(gy.toDouble(), gz.toDouble())) * (180.0 / PI)).toFloat()
            return pitch to roll
        }
    }
}
