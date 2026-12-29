package io.github.vladburda.chromecastshare.stream

/**
 * Keeps captured sound on the clock.
 *
 * A capture source can deliver nothing for a while, or run slightly fast or slow. The AAC
 * frames are timed by counting samples, so any gap has to be filled with silence and any
 * surplus dropped. Otherwise sound and picture would drift apart.
 */
class PcmClock(private val sampleRate: Int, private val startNs: Long) {
    /** Samples per channel handed on so far. */
    var position = 0L
        private set

    sealed interface Action {
        /** Write this many samples of silence, then the captured ones. */
        data class Pass(val silenceBefore: Int) : Action

        data object Drop : Action
    }

    /** Decides what to do with `samples` that were captured just before `nowNs`. */
    fun advance(samples: Int, nowNs: Long): Action {
        val expected = (nowNs - startNs) * sampleRate / 1_000_000_000
        val behind = expected - (position + samples)
        val tolerance = sampleRate / 10
        if (behind < -tolerance && samples > 0) return Action.Drop
        val silence = if (behind > tolerance) behind.toInt() else 0
        position += silence + samples
        return Action.Pass(silence)
    }
}
