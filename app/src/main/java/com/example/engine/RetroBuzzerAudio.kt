package com.example.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread

/**
 * Lightweight zero-permission square-wave synthesizer for CHIP-8 buzzer & boot chime.
 */
class RetroBuzzerAudio {
  private val sampleRate = 22050
  @Volatile private var active = false

  fun playTone(freqHz: Double = 440.0, durationMs: Int = 65, volumeScale: Float = 0.25f) {
    if (active || volumeScale <= 0.01f) return
    active = true
    thread(isDaemon = true) {
      var track: AudioTrack? = null
      try {
        val totalSamples = (sampleRate * durationMs) / 1000
        val buffer = ShortArray(totalSamples)
        val period = sampleRate / freqHz
        val amplitude = (Short.MAX_VALUE * 0.25f * volumeScale.coerceIn(0f, 1f)).toInt()
        for (i in 0 until totalSamples) {
          val phase = (i % period) / period
          buffer[i] = (if (phase < 0.5) amplitude else -amplitude).toShort()
        }
        val minBuf =
          AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
          )
        track =
          AudioTrack.Builder()
            .setAudioAttributes(
              AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            )
            .setAudioFormat(
              AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(maxOf(minBuf, buffer.size * 2))
            .build()

        track.write(buffer, 0, buffer.size)
        track.play()
        Thread.sleep(durationMs.toLong() + 15L)
      } catch (_: Throwable) {
      } finally {
        runCatching { track?.stop() }
        runCatching { track?.release() }
        active = false
      }
    }
  }
}
