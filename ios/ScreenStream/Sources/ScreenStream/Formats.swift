import Foundation

/// What a player has to know about the picture before the first frame.
public struct VideoFormat {
    let width: Int
    let height: Int
    let sps: Data
    let pps: Data

    public init(width: Int, height: Int, sps: Data, pps: Data) {
        self.width = width
        self.height = height
        self.sps = Data(sps) // a slice would not count from zero
        self.pps = Data(pps)
    }

    /// For example `avc1.64002a`: profile, constraints and level, copied from the SPS.
    var codec: String {
        "avc1." + sps[1...3].map { String(format: "%02x", $0) }.joined()
    }
}

/// `config` is the AudioSpecificConfig of the AAC encoder.
public struct AudioFormat {
    let sampleRate: Int
    let channels: Int
    let config: Data
    let codec = "mp4a.40.2"

    public init(sampleRate: Int, channels: Int, config: Data) {
        self.sampleRate = sampleRate
        self.channels = channels
        self.config = config
    }

    /// AAC-LC at 48 kHz in stereo.
    static let stereo48k = AudioFormat(sampleRate: 48_000, channels: 2, config: Data([0x11, 0x90]))
}
