import Foundation

/// Turns encoded frames into a live HLS stream that is kept in memory.
///
/// All times are in microseconds on one clock that picture and sound share. Encoders may call
/// in from different threads.
public final class LiveStream: @unchecked Sendable {
    public static let master = "master.m3u8"
    static let playlist = "live.m3u8"
    static let initSegment = "init.mp4"

    /// Ask the encoder for a key frame this often. Each one starts a segment.
    static let segmentUs: Int64 = 500_000

    /// The box refuses to start with less.
    private static let readySegments = 3

    static let aacFrame = 1024

    // An encoder may place a key frame a little early.
    private static let minSegmentUs = segmentUs * 8 / 10
    private static let maxWaitUs: Int64 = 1_000_000

    // 20 seconds. A TV box plays several seconds behind, and stalls when it falls off the end
    // of the playlist. A few more stay available for a box that is still loading them.
    private static let listedSegments = 40
    private static let keptSegments = listedSegments + 6

    private struct Frame {
        let timeUs: Int64
        let data: Data
        let key: Bool
    }

    private struct Segment {
        let number: Int
        let seconds: Double
        let data: Data

        var name: String { String(format: "seg%06d.m4s", number) }
    }

    private let withAudio: Bool
    private let bitrate: Int
    private let lock = NSLock()
    private var videoFormat: VideoFormat?
    private var audioFormat: AudioFormat?
    private var video: [Frame] = []
    private var audio: [Frame] = []
    private var segments: [Segment] = []
    private var initData: Data?
    private var originUs: Int64 = 0
    private var made = 0

    public init(withAudio: Bool, bitrate: Int) {
        self.withAudio = withAudio
        self.bitrate = bitrate
    }

    /// Whether there is enough for a player to start.
    public var isReady: Bool { segmentsMade >= Self.readySegments }

    var segmentsMade: Int { lock.withLock { made } }

    func setVideoFormat(_ format: VideoFormat) {
        lock.withLock { videoFormat = format }
    }

    func setAudioFormat(_ format: AudioFormat) {
        lock.withLock { audioFormat = format }
    }

    /// `data` is one H.264 picture with a length before each unit, as VideoToolbox delivers it.
    func addVideo(timeUs: Int64, data: Data, key: Bool) {
        lock.withLock {
            guard let last = video.last else {
                // Nothing can be decoded before a key frame.
                if key { video.append(Frame(timeUs: timeUs, data: data, key: key)) }
                return
            }
            guard timeUs > last.timeUs else { return }
            video.append(Frame(timeUs: timeUs, data: data, key: key))
            cut()
        }
    }

    /// `data` is one raw AAC frame.
    func addAudio(timeUs: Int64, data: Data) {
        lock.withLock {
            audio.append(Frame(timeUs: timeUs, data: data, key: true))
            cut()
        }
    }

    /// The content of a file of the stream, or nil if there is no such file (any more).
    public func file(_ name: String) -> Data? {
        lock.withLock {
            guard made > 0 else { return nil }
            switch name {
            case Self.master: return masterList()
            case Self.playlist: return mediaList()
            case Self.initSegment: return initData
            default: return segments.first { $0.name == name }?.data
            }
        }
    }

    private func cut() {
        while let picture = videoFormat, let start = video.first?.timeUs,
            let end = video.first(where: { $0.key && $0.timeUs >= start + Self.minSegmentUs })?.timeUs
        {
            var sound: AudioFormat?
            if withAudio {
                guard let audioFormat else { return }
                sound = audioFormat
                // The sound encoder runs behind. Wait for it, but not for ever.
                let complete = (audio.last?.timeUs ?? .min) >= end
                if !complete && video[video.count - 1].timeUs < end + Self.maxWaitUs { return }
            }
            if initData == nil {
                originUs = start
                initData = Fmp4.initSegment(video: picture, audio: sound)
            }
            publish(start, end, sound)
        }
    }

    private func publish(_ start: Int64, _ end: Int64, _ sound: AudioFormat?) {
        let count = video.firstIndex { $0.timeUs >= end } ?? 0
        let pictures = (0..<count).map { i in
            let length = videoTicks(video[i + 1].timeUs) - videoTicks(video[i].timeUs)
            return Sample(data: video[i].data, duration: Int(length), key: video[i].key)
        }
        video.removeFirst(count)

        var sounds: TrackRun?
        if let sound {
            audio.removeFirst(audio.firstIndex { $0.timeUs >= originUs } ?? audio.count)
            if let first = audio.first?.timeUs {
                let count = audio.firstIndex { $0.timeUs >= end } ?? audio.count
                let samples = audio.prefix(count).map {
                    Sample(data: $0.data, duration: Self.aacFrame, key: true)
                }
                audio.removeFirst(count)
                // Rounded to the nearest sample, so that segments join without a gap.
                let offset = (Double(first - originUs) * Double(sound.sampleRate) / 1e6).rounded()
                sounds = TrackRun(start: Int64(offset), samples: samples)
            }
        }

        let data = Fmp4.segment(
            sequence: made + 1, video: TrackRun(start: videoTicks(start), samples: pictures), audio: sounds)
        segments.append(Segment(number: made, seconds: Double(end - start) / 1e6, data: data))
        made += 1
        segments.removeFirst(max(0, segments.count - Self.keptSegments))
    }

    private func videoTicks(_ timeUs: Int64) -> Int64 {
        (timeUs - originUs) * Int64(Fmp4.videoTimescale) / 1_000_000
    }

    /// Names the codecs, so that the player knows from the start that there is sound.
    private func masterList() -> Data? {
        guard let picture = videoFormat else { return nil }
        let codecs = [picture.codec, withAudio ? audioFormat?.codec : nil].compactMap { $0 }
        return Data(
            """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-STREAM-INF:BANDWIDTH=\(bitrate * 11 / 10),RESOLUTION=\(picture.width)x\(picture.height),\
            CODECS="\(codecs.joined(separator: ","))"
            \(Self.playlist)

            """.utf8)
    }

    private func mediaList() -> Data {
        let listed = segments.suffix(Self.listedSegments)
        let longest = max(1, Int((listed.map(\.seconds).max() ?? 1).rounded()))
        var text = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:\(longest)
            #EXT-X-MEDIA-SEQUENCE:\(listed.first?.number ?? 0)
            #EXT-X-INDEPENDENT-SEGMENTS
            #EXT-X-MAP:URI="\(Self.initSegment)"

            """
        for segment in listed {
            text += String(format: "#EXTINF:%.6f,\n", segment.seconds) + segment.name + "\n"
        }
        return Data(text.utf8)
    }
}
