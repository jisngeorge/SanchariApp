package com.sanchari.bus.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import java.io.IOException

class StopAlertAlarm(private val context: Context, private val onError: () -> Unit) {
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var hasFocus = false
    private var vibrating = false
    @Volatile internal var soundPlaying = false
        private set
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            releasePlayer()
            onError()
        }
    }

    fun start() {
        stop()
        if (vibrator.hasVibrator()) {
            val pattern = longArrayOf(0, 500, 500, 500, 1500)
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), attributes)
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(pattern, 0, attributes)
            }
            vibrating = true
        }
        val focusResult = if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener(focusListener).build()
            focus = request
            audio.requestAudioFocus(request)
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        }
        hasFocus = focusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!hasFocus) {
            onError()
            return
        }
        val tone = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
        if (tone == null) {
            onError()
            return
        }
        try {
            val media = MediaPlayer()
            player = media
            media.setAudioAttributes(attributes)
            media.setDataSource(context, tone)
            media.isLooping = true
            media.setOnErrorListener { _, _, _ ->
                releasePlayer()
                onError()
                true
            }
            media.setOnPreparedListener { prepared ->
                if (player === prepared) {
                    prepared.start()
                    soundPlaying = true
                }
            }
            media.prepareAsync()
        } catch (e: IOException) {
            releasePlayer()
            onError()
        } catch (e: SecurityException) {
            releasePlayer()
            onError()
        } catch (e: IllegalArgumentException) {
            releasePlayer()
            onError()
        } catch (e: IllegalStateException) {
            releasePlayer()
            onError()
        }
    }

    private fun releasePlayer() {
        soundPlaying = false
        player?.release()
        player = null
    }

    fun stop() {
        releasePlayer()
        if (vibrating) vibrator.cancel()
        vibrating = false
        if (hasFocus) {
            if (Build.VERSION.SDK_INT >= 26) {
                focus?.let(audio::abandonAudioFocusRequest)
            } else {
                @Suppress("DEPRECATION")
                audio.abandonAudioFocus(focusListener)
            }
        }
        hasFocus = false
        focus = null
    }
}
