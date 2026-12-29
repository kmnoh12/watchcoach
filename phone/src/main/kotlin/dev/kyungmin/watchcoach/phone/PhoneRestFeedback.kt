package dev.kyungmin.watchcoach.phone

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator

internal class PhoneRestFeedback(private val context: Context) {
    private val tone = lazy { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80) }

    fun play(ending: Boolean) {
        val mode = context.getSystemService(AudioManager::class.java).ringerMode
        if (mode == AudioManager.RINGER_MODE_SILENT) return
        val effect = if (ending) VibrationEffect.createWaveform(longArrayOf(0, 180, 90, 260), -1)
            else VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)
        runCatching { vibrate(effect) }
        if (mode == AudioManager.RINGER_MODE_NORMAL) {
            // The notification stream mixes with music without claiming audio focus.
            runCatching {
                if (ending) tone.value.startTone(ToneGenerator.TONE_PROP_ACK, 220)
                else tone.value.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrate(effect: VibrationEffect) {
        val vibrator = context.getSystemService(Vibrator::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 33) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } else {
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())
        }
    }

    fun close() {
        if (tone.isInitialized()) tone.value.release()
    }
}
