/// Keeps captured sound on the clock.
///
/// iOS can deliver nothing for a while. The AAC frames are timed by counting samples, so any
/// gap has to be filled with silence and any surplus dropped. Otherwise sound and picture
/// would drift apart.
struct PcmClock {
    enum Action: Equatable {
        /// Write this many samples of silence, then the captured ones.
        case pass(silenceBefore: Int)
        case drop
    }

    let sampleRate: Int
    let startUs: Int64

    /// Samples per channel handed on so far.
    private(set) var position: Int64 = 0

    init(sampleRate: Int, startUs: Int64) {
        self.sampleRate = sampleRate
        self.startUs = startUs
    }

    /// Decides what to do with `samples` whose last one was heard at `endUs`.
    mutating func advance(samples: Int, endUs: Int64) -> Action {
        let expected = (endUs - startUs) * Int64(sampleRate) / 1_000_000
        let behind = expected - (position + Int64(samples))
        let tolerance = Int64(sampleRate / 10)
        if behind < -tolerance && samples > 0 { return .drop }
        let silence = behind > tolerance ? behind : 0
        position += silence + Int64(samples)
        return .pass(silenceBefore: Int(silence))
    }
}
