import Foundation

struct Sample {
    let data: Data
    let duration: Int
    let key: Bool
}

/// The samples of one track in one segment. `start` counts in the timescale of the track.
struct TrackRun {
    let start: Int64
    let samples: [Sample]
}

/// Writes fragmented MP4 (ISO/IEC 14496-12), the segment format that a Mi Box 4 plays best.
enum Fmp4 {
    static let videoTimescale = 90_000
    private static let videoId = 1
    private static let audioId = 2
    private static let keySample = 0x0200_0000
    private static let deltaSample = 0x0101_0000

    static func initSegment(video: VideoFormat, audio: AudioFormat?) -> Data {
        var out = ByteWriter()
        out.box("ftyp") {
            $0.text("iso5")
            $0.u32(512)
            $0.text("iso5iso6mp41")
        }
        out.box("moov") {
            $0.fullBox("mvhd") {
                $0.u32(0)
                $0.u32(0)
                $0.u32(1000)
                $0.u32(0) // duration: unknown, the stream is live
                $0.u32(0x10000)
                $0.u16(0x100)
                $0.zeros(10)
                matrix(&$0)
                $0.zeros(24)
                $0.u32(audioId + 1)
            }
            videoTrack(&$0, video)
            if let audio { audioTrack(&$0, audio) }
            $0.box("mvex") {
                trackDefaults(&$0, videoId)
                if audio != nil { trackDefaults(&$0, audioId) }
            }
        }
        return out.data
    }

    static func segment(sequence: Int, video: TrackRun, audio: TrackRun?) -> Data {
        var runs = [(id: videoId, run: video)]
        if let audio, !audio.samples.isEmpty { runs.append((audioId, audio)) }
        let content = runs.flatMap(\.run.samples).reduce(0) { $0 + $1.data.count + 12 }

        var out = ByteWriter(capacity: content + 512)
        out.box("styp") {
            $0.text("msdh")
            $0.u32(0)
            $0.text("msdhmsix")
        }
        let fragmentStart = out.size
        var offsets: [Int] = []
        out.box("moof") {
            $0.fullBox("mfhd") { $0.u32(sequence) }
            for (id, run) in runs {
                $0.box("traf") {
                    $0.fullBox("tfhd", flags: 0x020000) { $0.u32(id) } // offsets count from the moof box
                    $0.fullBox("tfdt", version: 1) { $0.u64(run.start) }
                    // Data offset, and duration, size and flags of each sample.
                    $0.fullBox("trun", flags: 0x000701) {
                        $0.u32(run.samples.count)
                        offsets.append($0.size)
                        $0.u32(0)
                        for sample in run.samples {
                            $0.u32(sample.duration)
                            $0.u32(sample.data.count)
                            $0.u32(sample.key ? keySample : deltaSample)
                        }
                    }
                }
            }
        }
        out.box("mdat") {
            for (index, entry) in runs.enumerated() {
                $0.patch(offsets[index], $0.size - fragmentStart)
                for sample in entry.run.samples { $0.bytes(sample.data) }
            }
        }
        return out.data
    }

    private static func matrix(_ out: inout ByteWriter) {
        for value in [0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000] { out.u32(value) }
    }

    private static func trackDefaults(_ out: inout ByteWriter, _ id: Int) {
        out.fullBox("trex") {
            $0.u32(id)
            $0.u32(1)
            $0.zeros(12)
        }
    }

    private static func track(
        _ out: inout ByteWriter, id: Int, timescale: Int, handler: String, width: Int, height: Int,
        mediaHeader: (inout ByteWriter) -> Void, sampleEntry: (inout ByteWriter) -> Void
    ) {
        out.box("trak") {
            $0.fullBox("tkhd", flags: 3) {
                $0.zeros(8)
                $0.u32(id)
                $0.zeros(8)
                $0.zeros(8)
                $0.zeros(4)
                $0.u16(handler == "soun" ? 0x100 : 0)
                $0.u16(0)
                matrix(&$0)
                $0.u32(width << 16)
                $0.u32(height << 16)
            }
            $0.box("mdia") {
                $0.fullBox("mdhd") {
                    $0.zeros(8)
                    $0.u32(timescale)
                    $0.u32(0)
                    $0.u16(0x55c4) // language: undetermined
                    $0.u16(0)
                }
                $0.fullBox("hdlr") {
                    $0.u32(0)
                    $0.text(handler)
                    $0.zeros(13)
                }
                $0.box("minf") {
                    mediaHeader(&$0)
                    $0.box("dinf") {
                        $0.fullBox("dref") {
                            $0.u32(1)
                            $0.fullBox("url ", flags: 1) { _ in }
                        }
                    }
                    $0.box("stbl") {
                        $0.fullBox("stsd") {
                            $0.u32(1)
                            sampleEntry(&$0)
                        }
                        $0.fullBox("stts") { $0.u32(0) }
                        $0.fullBox("stsc") { $0.u32(0) }
                        $0.fullBox("stsz") { $0.zeros(8) }
                        $0.fullBox("stco") { $0.u32(0) }
                    }
                }
            }
        }
    }

    private static func videoTrack(_ out: inout ByteWriter, _ format: VideoFormat) {
        track(
            &out, id: videoId, timescale: videoTimescale, handler: "vide",
            width: format.width, height: format.height,
            mediaHeader: { $0.fullBox("vmhd", flags: 1) { $0.zeros(8) } },
            sampleEntry: {
                $0.box("avc1") {
                    $0.zeros(6)
                    $0.u16(1)
                    $0.zeros(16)
                    $0.u16(format.width)
                    $0.u16(format.height)
                    $0.u32(0x480000)
                    $0.u32(0x480000)
                    $0.u32(0)
                    $0.u16(1)
                    $0.zeros(32)
                    $0.u16(24)
                    $0.u16(0xffff)
                    $0.box("avcC") {
                        $0.u8(1)
                        $0.bytes(format.sps[1...3])
                        $0.u8(0xff) // a unit length takes four bytes
                        $0.u8(0xe1)
                        $0.u16(format.sps.count)
                        $0.bytes(format.sps)
                        $0.u8(1)
                        $0.u16(format.pps.count)
                        $0.bytes(format.pps)
                        // The High profiles add the chroma format and bit depths: 4:2:0, 8 bits.
                        if format.sps[1] >= 100 { $0.bytes(Data([0xfd, 0xf8, 0xf8, 0])) }
                    }
                }
            }
        )
    }

    private static func audioTrack(_ out: inout ByteWriter, _ format: AudioFormat) {
        track(
            &out, id: audioId, timescale: format.sampleRate, handler: "soun", width: 0, height: 0,
            mediaHeader: { $0.fullBox("smhd") { $0.zeros(4) } },
            sampleEntry: {
                $0.box("mp4a") {
                    $0.zeros(6)
                    $0.u16(1)
                    $0.zeros(8)
                    $0.u16(format.channels)
                    $0.u16(16)
                    $0.u32(0)
                    $0.u32(format.sampleRate << 16)
                    $0.fullBox("esds") {
                        let config = format.config
                        descriptor(&$0, 3, 3 + 2 + 13 + 2 + config.count + 3) {
                            $0.u16(audioId)
                            $0.u8(0)
                            descriptor(&$0, 4, 13 + 2 + config.count) {
                                $0.u8(0x40) // MPEG-4 audio
                                $0.u8(0x15)
                                $0.zeros(11)
                                descriptor(&$0, 5, config.count) { $0.bytes(config) }
                            }
                            descriptor(&$0, 6, 1) { $0.u8(2) }
                        }
                    }
                }
            }
        )
    }

    private static func descriptor(
        _ out: inout ByteWriter, _ tag: Int, _ length: Int, _ content: (inout ByteWriter) -> Void
    ) {
        out.u8(tag)
        out.u8(length)
        content(&out)
    }
}
