import AVFoundation

/// Encodes captured sound to AAC and feeds it into the stream.
public final class SoundEncoder: @unchecked Sendable {
    /// Hand captured sound to `append` on this queue.
    public let queue = DispatchQueue(label: "sound-encoder", qos: .userInteractive)

    private static let rate = 48_000
    private static let bitrate = 160_000

    /// Sound that is this late counts as missing and is replaced with silence.
    private static let patienceUs: Int64 = 300_000

    private let stream: LiveStream
    private let format: AVAudioFormat
    private let encoder: AVAudioConverter
    private let packet: AVAudioCompressedBuffer
    private var resampler: AVAudioConverter?
    private var clock: PcmClock
    private var pending: [[Float]] = [[], []]
    private var packets: Int64 = 0
    private var timer: DispatchSourceTimer?

    public init(stream: LiveStream, startUs: Int64 = HostClock.nowUs) throws {
        var aac = AudioStreamBasicDescription(
            mSampleRate: Double(Self.rate), mFormatID: kAudioFormatMPEG4AAC, mFormatFlags: 0,
            mBytesPerPacket: 0, mFramesPerPacket: UInt32(LiveStream.aacFrame), mBytesPerFrame: 0,
            mChannelsPerFrame: 2, mBitsPerChannel: 0, mReserved: 0)
        guard let format = AVAudioFormat(standardFormatWithSampleRate: Double(Self.rate), channels: 2),
            let output = AVAudioFormat(streamDescription: &aac),
            let encoder = AVAudioConverter(from: format, to: output)
        else { throw StreamError.encoder("AAC", 0) }
        encoder.bitRate = Self.bitrate
        self.stream = stream
        self.format = format
        self.encoder = encoder
        packet = AVAudioCompressedBuffer(
            format: output, packetCapacity: 8, maximumPacketSize: encoder.maximumOutputPacketSize)
        clock = PcmClock(sampleRate: Self.rate, startUs: startUs)
        stream.setAudioFormat(.stereo48k)
    }

    /// Fills the time in which nothing plays, when the system delivers no sound at all.
    public func start() {
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now(), repeating: .milliseconds(100))
        timer.setEventHandler { [weak self] in self?.fill(untilUs: HostClock.nowUs - Self.patienceUs) }
        timer.resume()
        self.timer = timer
    }

    public func stop() {
        timer?.cancel()
        timer = nil
    }

    public func append(_ sample: CMSampleBuffer) {
        guard sample.isValid, sample.numSamples > 0,
            let description = sample.formatDescription
        else { return }
        let source = AVAudioFormat(cmAudioFormatDescription: description)
        try? sample.withAudioBufferList { list, _ in
            guard let captured = AVAudioPCMBuffer(pcmFormat: source, bufferListNoCopy: list.unsafePointer)
            else { return }
            let seconds = Double(captured.frameLength) / source.sampleRate
            let endUs = HostClock.us(sample.presentationTimeStamp) + Int64(seconds * 1e6)
            append(captured, endUs: endUs)
        }
    }

    func append(_ captured: AVAudioPCMBuffer, endUs: Int64) {
        guard let sound = converted(captured), let channels = sound.floatChannelData else { return }
        let count = Int(sound.frameLength)
        guard case .pass(let silence) = clock.advance(samples: count, endUs: endUs) else { return }
        for channel in 0..<2 {
            pending[channel].append(contentsOf: repeatElement(0, count: silence))
            pending[channel].append(contentsOf: UnsafeBufferPointer(start: channels[channel], count: count))
        }
        encode()
    }

    func fill(untilUs: Int64) {
        guard case .pass(let silence) = clock.advance(samples: 0, endUs: untilUs), silence > 0 else { return }
        for channel in 0..<2 { pending[channel].append(contentsOf: repeatElement(0, count: silence)) }
        encode()
    }

    /// The system is asked for this format already. This covers a device that ignores it.
    private func converted(_ captured: AVAudioPCMBuffer) -> AVAudioPCMBuffer? {
        if captured.format == format { return captured }
        if resampler?.inputFormat != captured.format {
            resampler = AVAudioConverter(from: captured.format, to: format)
        }
        let capacity = Double(captured.frameLength) * format.sampleRate / captured.format.sampleRate
        guard let resampler,
            let result = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(capacity) + 64)
        else { return nil }
        return Self.run(resampler, captured, into: result) ? result : nil
    }

    private func encode() {
        let size = LiveStream.aacFrame
        var used = 0
        while pending[0].count - used >= size {
            guard let block = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(size)),
                let channels = block.floatChannelData
            else { break }
            block.frameLength = AVAudioFrameCount(size)
            for channel in 0..<2 {
                pending[channel].withUnsafeBufferPointer {
                    channels[channel].update(from: $0.baseAddress! + used, count: size)
                }
            }
            used += size
            if Self.run(encoder, block, into: packet) { deliver() }
        }
        for channel in 0..<2 { pending[channel].removeFirst(used) }
    }

    private func deliver() {
        guard let descriptions = packet.packetDescriptions else { return }
        for i in 0..<Int(packet.packetCount) {
            let place = descriptions[i]
            let data = Data(bytes: packet.data + Int(place.mStartOffset), count: Int(place.mDataByteSize))
            // The encoder puts some silence of its own in front.
            let sample = packets * Int64(LiveStream.aacFrame) - Int64(encoder.primeInfo.leadingFrames)
            stream.addAudio(timeUs: clock.startUs + sample * 1_000_000 / Int64(Self.rate), data: data)
            packets += 1
        }
    }

    private static func run(_ converter: AVAudioConverter, _ input: AVAudioPCMBuffer, into output: AVAudioBuffer) -> Bool {
        var given = false
        var error: NSError?
        let status = converter.convert(to: output, error: &error) { _, state in
            state.pointee = given ? .noDataNow : .haveData
            defer { given = true }
            return given ? nil : input
        }
        return status != .error
    }
}
