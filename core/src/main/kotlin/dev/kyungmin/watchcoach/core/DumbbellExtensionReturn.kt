package dev.kyungmin.watchcoach.core

import kotlin.math.max
import kotlin.math.min

internal class DumbbellExtensionReturn(handwardX: Int, displayUpY: Int, sideKnown: Boolean) {
    private val preferred = DumbbellExtensionStroke(handwardX, displayUpY)
    private val mirrored = if (sideKnown) null else DumbbellExtensionStroke(-handwardX, displayUpY)
    private var selected: DumbbellExtensionStroke? = null

    fun reset() {
        preferred.reset()
        mirrored?.reset()
        selected = null
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        selected?.let { return it.add(sample) }
        return choose(preferred.add(sample), mirrored?.add(sample))
    }

    fun finish(): ProfiledMotionRepEvent? {
        selected?.let { return it.finish() }
        return choose(preferred.finish(), mirrored?.finish())
    }

    // With no wrist setting, use the first observed full overhead return. Keep
    // that direction for the set so the other half of the stroke cannot count.
    private fun choose(preferredEvent: ProfiledMotionRepEvent?, mirroredEvent: ProfiledMotionRepEvent?): ProfiledMotionRepEvent? {
        if (preferredEvent != null) {
            selected = preferred
            return preferredEvent
        }
        if (mirroredEvent != null) selected = mirrored
        return mirroredEvent
    }
}

/**
 * On the left wrist the overhead swing rotates mainly around Y and Z. Gravity moves
 * toward +X as the elbow bends and back toward +Y as it straightens. Require both
 * signals: a wrist turn alone can also be the dumbbell passing in front of the head.
 *
 * The right wrist makes the mirrored movement: watch X points to the elbow there ([handwardX] is -1), so X
 * gravity and the Y/Z turn change sign while Y gravity stays the same. A watch worn half a turn around
 * ([displayUpY] is -1) also reverses its Y axis, for gravity and for the turn.
 */
private class DumbbellExtensionStroke(
    private val handwardX: Int,
    private val displayUpY: Int,
) {
    private var lastNs = 0L
    private var firstSample = true
    private var startNs = 0L
    private var turnNs = 0L
    private var rate = 0.0
    private var gravityX = 0.0
    private var gravityY = 0.0
    private var bottomX = 0.0
    private var openingBent = false
    private var lowering = 0.0
    private var rising = 0.0
    private var risePeak = 0.0

    fun reset() {
        clearStroke()
        lastNs = 0L
        firstSample = true
    }

    private fun clearStroke() {
        startNs = 0L
        turnNs = 0L
        lowering = 0.0
        rising = 0.0
        risePeak = 0.0
        openingBent = false
    }

    fun add(sample: SensorSample): ProfiledMotionRepEvent? {
        val now = sample.timestampNs
        val x = sample.accelerationX.toDouble() * handwardX
        val y = sample.accelerationY.toDouble() * displayUpY
        val z = sample.accelerationZ.toDouble()
        val swing = (sample.gyroscopeY + sample.gyroscopeZ * displayUpY) * 0.70710678 * handwardX
        if (sample.sensorAccuracy == 0 || !x.isFinite() || !y.isFinite() || !z.isFinite() || !swing.isFinite()) {
            clearStroke()
            lastNs = 0L
            firstSample = false
            return null
        }
        val gap = now - lastNs
        if (lastNs == 0L || gap !in 1L..200_000_000L) {
            // A recording can begin with the elbow already bent. Never re-arm this
            // exception after a gap or after the first swing.
            clearStroke()
            openingBent = firstSample && x > 4.0 && y > 2.0 && z < 3.0
            firstSample = false
            gravityX = x
            bottomX = x
            gravityY = y
            rate = 0.0
            lastNs = now
            return null
        }
        lastNs = now
        // Keep the stroke across a brief dropped packet, without integrating a
        // single gyro reading over the whole missing interval.
        val dt = min(gap / 1e9, 0.05)
        rate += (swing - rate) * dt / (dt + 0.025)
        gravityX += (x - gravityX) * dt / (dt + 0.025)
        gravityY += (y - gravityY) * dt / (dt + 0.025)

        if (rate > 0.18) {
            if (rising > 0.2) clearStroke()
            if (startNs == 0L) startNs = now
            lowering += rate * dt
            bottomX = gravityX
            if (lowering > 0.15) openingBent = false
        } else if (rate < -0.18) {
            if (lowering < 0.3 && !openingBent) {
                clearStroke()
                return null
            }
            if (turnNs == 0L) {
                turnNs = now
                if (startNs == 0L) startNs = now
            }
            rising -= rate * dt
            risePeak = max(risePeak, -rate)
        }

        return completedReturn(now, finishing = false)
    }

    // A recording can end at the top, before the last few samples of braking.
    fun finish(): ProfiledMotionRepEvent? {
        val event = completedReturn(lastNs, finishing = true)
        clearStroke()
        return event
    }

    private fun completedReturn(now: Long, finishing: Boolean): ProfiledMotionRepEvent? {
        // Close during the final deceleration, before any put-down or next descent.
        // A partial upward turn while moving the weight forward cannot close a stroke.
        if (rising < max(0.5, lowering * 0.6)) return null
        // A brief slowdown partway up can look like a stop. Require the overhead
        // orientation even on the slow path before accepting that slowdown.
        if (gravityX >= 2.0 || gravityY <= 4.0 || bottomX - gravityX <= 3.5) return null
        // A continuous return can pass the overhead orientation without a pause.
        // The opening ascent has no measured descent to compare against.
        val reachedTop = !openingBent && gravityY > 7.0 && rising >= lowering * 0.85
        if (finishing) {
            // Require a measured round trip and a braking wrist, even on a cut recording.
            if (!reachedTop || rising < lowering * 0.9 || rate < -risePeak * 0.7) return null
        } else {
            val brakingRate = if (reachedTop) max(0.3, risePeak * 0.3) else 0.3
            if (rate < -brakingRate) return null
        }
        val event = ProfiledMotionRepEvent(
            startNs, turnNs, now, (now - startNs) / 1_000_000L,
            risePeak, rising, bottomX - gravityX, confidence = 0.8,
        )
        clearStroke()
        return event
    }
}
