package com.otcanalyzer.pro

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager

object AlertFeedback {

    fun notifySignal(context: Context, isBuy: Boolean) {
        vibratePulse(context, isBuy)
        playTone(isBuy)
    }

    private fun vibratePulse(context: Context, isBuy: Boolean) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (!vibrator.hasVibrator()) return

            // BUY = 2 crisp short pulses; SELL = 1 longer pulse + 1 short pulse
            val pattern = if (isBuy) {
                longArrayOf(0L, 90L, 70L, 120L)
            } else {
                longArrayOf(0L, 200L, 80L, 90L)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, -1)
            }
        } catch (_: Exception) {
        }
    }

    private fun playTone(isBuy: Boolean) {
        try {
            val toneGen = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            val tone = if (isBuy) {
                ToneGenerator.TONE_PROP_ACK
            } else {
                ToneGenerator.TONE_PROP_BEEP2
            }
            toneGen.startTone(tone, 180)
        } catch (_: Exception) {
        }
    }
}
