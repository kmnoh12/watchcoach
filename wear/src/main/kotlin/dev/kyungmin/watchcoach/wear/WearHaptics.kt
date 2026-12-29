package dev.kyungmin.watchcoach.wear

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

/**
 * Owns watch haptic patterns for set clocks, rest countdowns, rep ticks, and workout cues.
 */
internal class WearHaptics(private val context: Context) {
    private fun vibrator(): Vibrator? = context.getSystemService(Vibrator::class.java)

    fun setClock() {
        vibrator()?.vibrate(VibrationEffect.createOneShot(120, VibrationEffect.DEFAULT_AMPLITUDE))
    }

    fun restCountdown() {
        val vibrator = vibrator() ?: return
        val amplitude = if (vibrator.hasAmplitudeControl()) 255 else VibrationEffect.DEFAULT_AMPLITUDE
        vibrateRest(vibrator, VibrationEffect.createOneShot(70L, amplitude))
    }

    /** Three short pulses then one long pulse: stronger and longer than a rep tick. */
    fun restEnd() {
        val vibrator = vibrator() ?: return
        val timings = longArrayOf(0L, 100L, 70L, 100L, 70L, 200L)
        val amplitudes = intArrayOf(0, 255, 0, 255, 0, 255)
        vibrateRest(vibrator,
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes, -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    @Suppress("DEPRECATION")
    private fun vibrateRest(vibrator: Vibrator, effect: VibrationEffect) {
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } else {
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }

    fun repShort(running: Boolean, force: Boolean = false) {
        if (!running && !force) return
        val vibrator = vibrator() ?: return
        // Full strength and 100 ms: a 55 ms pulse barely spins the watch motor up, so it was hard to feel mid-set.
        // The target pulse stays distinct as two long pulses.
        val amplitude = if (vibrator.hasAmplitudeControl()) REP_TICK_AMPLITUDE else VibrationEffect.DEFAULT_AMPLITUDE
        vibrator.vibrate(VibrationEffect.createOneShot(REP_TICK_MS, amplitude))
    }

    fun targetReached(running: Boolean, force: Boolean = false) {
        if (!running && !force) return
        val vibrator = vibrator() ?: return
        // Two long full-strength pulses: the target is reached but the set can still go on.
        val timings = longArrayOf(0L, 300L, 100L, 300L)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, intArrayOf(0, 255, 0, 255), -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    fun setComplete() {
        val vibrator = vibrator() ?: return
        // Three long full-strength pulses (about 1.1 s), like an incoming call: the set is over.
        val timings = longArrayOf(0L, 300L, 100L, 300L, 100L, 300L)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, intArrayOf(0, 255, 0, 255, 0, 255), -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    fun ready(running: Boolean) {
        if (!running) return
        val vibrator = vibrator() ?: return
        val timings = longArrayOf(0L, 100L, 70L, 180L)
        val amplitudes = intArrayOf(0, 255, 0, 255)
        vibrator.vibrate(
            if (vibrator.hasAmplitudeControl()) VibrationEffect.createWaveform(timings, amplitudes, -1)
            else VibrationEffect.createWaveform(timings, -1),
        )
    }

    fun completed() {
        vibrator()?.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0L, 150L, 70L, 220L), -1),
        )
    }

    companion object {
        private const val REP_TICK_AMPLITUDE = 255
        private const val REP_TICK_MS = 100L
    }
}
