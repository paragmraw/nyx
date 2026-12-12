package com.example.feature.focus

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.example.core.domain.model.AmbientSoundscape
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Pure offline procedural PCM audio synthesizer for loopable ambient soundscapes
 * (Rain, Café, Forest, Ocean, Fireplace, Ticking Clock, White Noise, Brown Noise).
 */
@Singleton
class AmbientSoundEngine @Inject constructor() {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var playbackJob: Job? = null
  private var currentSoundscape: AmbientSoundscape = AmbientSoundscape.NONE

  fun play(soundscape: AmbientSoundscape) {
    if (soundscape == AmbientSoundscape.NONE) {
      stop()
      return
    }
    if (currentSoundscape == soundscape && playbackJob?.isActive == true) return
    stop()
    currentSoundscape = soundscape
    playbackJob = scope.launch {
      val sampleRate = 22050
      val bufferSize = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_MONO,
        AudioFormat.ENCODING_PCM_16BIT
      ).coerceAtLeast(4096)

      val track = runCatching {
        AudioTrack.Builder()
          .setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_MEDIA)
              .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
              .build()
          )
          .setAudioFormat(
            AudioFormat.Builder()
              .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
              .setSampleRate(sampleRate)
              .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
              .build()
          )
          .setBufferSizeInBytes(bufferSize)
          .setTransferMode(AudioTrack.MODE_STREAM)
          .build()
      }.getOrNull() ?: return@launch

      try {
        track.play()
        val samples = ShortArray(bufferSize / 2)
        var brownAcc = 0.0
        var phase = 0L
        val rng = Random(System.currentTimeMillis())

        while (isActive) {
          for (i in samples.indices) {
            val white = rng.nextDouble(-1.0, 1.0)
            brownAcc = (brownAcc + 0.03 * white).coerceIn(-1.0, 1.0)
            val t = phase.toDouble() / sampleRate.toDouble()
            val signal = when (soundscape) {
              AmbientSoundscape.WHITE_NOISE -> white * 0.14
              AmbientSoundscape.BROWN_NOISE -> brownAcc * 0.28
              AmbientSoundscape.RAIN -> (white * 0.12 + brownAcc * 0.18) * (0.85 + 0.15 * sin(2.0 * PI * 0.2 * t))
              AmbientSoundscape.OCEAN -> brownAcc * 0.30 * (0.45 + 0.55 * sin(2.0 * PI * 0.12 * t))
              AmbientSoundscape.FOREST -> (brownAcc * 0.18 + white * 0.04) * (0.7 + 0.3 * sin(2.0 * PI * 0.08 * t))
              AmbientSoundscape.FIREPLACE -> {
                val crackle = if (rng.nextInt(1800) == 0) rng.nextDouble(-0.7, 0.7) else 0.0
                brownAcc * 0.22 + crackle
              }
              AmbientSoundscape.CAFE -> brownAcc * 0.20 + white * 0.05 * sin(2.0 * PI * 0.5 * t)
              AmbientSoundscape.TICKING_CLOCK -> {
                val frac = phase % sampleRate
                if (frac < 120) sin(2.0 * PI * 1400.0 * t) * (1.0 - frac / 120.0) * 0.45 else 0.0
              }
              AmbientSoundscape.NONE -> 0.0
            }
            samples[i] = (signal.coerceIn(-0.95, 0.95) * Short.MAX_VALUE).toInt().toShort()
            phase++
          }
          track.write(samples, 0, samples.size)
        }
      } finally {
        runCatching {
          track.stop()
          track.release()
        }
      }
    }
  }

  fun stop() {
    currentSoundscape = AmbientSoundscape.NONE
    playbackJob?.cancel()
    playbackJob = null
  }
}
