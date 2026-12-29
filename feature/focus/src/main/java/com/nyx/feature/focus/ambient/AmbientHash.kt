package com.nyx.feature.focus.ambient

/**
 * Deterministic integer hashing for procedural instancing.
 *
 * Every per-instance attribute in the ambient layer is derived from `(seed, index, channel)` with
 * this hash rather than a `Random`. That makes the field identical on every device, on every run
 * and in tests, and it allocates nothing while sampling.
 */
internal object AmbientHash {

  private const val KEY_INDEX = -0x61c88647 // 0x9E3779B9
  private const val KEY_CHANNEL = -0x7a143595 // 0x85EBCA6B
  private const val MIX_A = 0x7FEB352D
  private val MIX_B = 0x846CA68B.toInt()

  /** Deterministic value in `[0, 1)` for an instance index and a channel. */
  fun unit(seed: Int, index: Int, channel: Int): Float {
    var h = seed xor (index * KEY_INDEX) xor (channel * KEY_CHANNEL)
    h = h xor (h ushr 16)
    h *= MIX_A
    h = h xor (h ushr 15)
    h *= MIX_B
    h = h xor (h ushr 16)
    return (h ushr 8).toFloat() / 16_777_216f
  }
}
