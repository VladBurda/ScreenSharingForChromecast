import CoreMedia
import VideoToolbox

public enum StreamError: LocalizedError {
    case encoder(String, OSStatus)
    case server(String)

    public var errorDescription: String? {
        switch self {
        case .encoder(let part, let status): "\(part): \(status)"
        case .server(let reason): reason
        }
    }
}

/// The clock that iOS uses to time captured pictures and sound.
public enum HostClock {
    public static var nowUs: Int64 { us(CMClockGetTime(CMClockGetHostTimeClock())) }

    static func us(_ time: CMTime) -> Int64 {
        CMTimeConvertScale(time, timescale: 1_000_000, method: .default).value
    }
}

/// Encodes pictures of one fixed size to H.264 and feeds them into the stream.
final class VideoEncoder {
    private let width: Int
    private let height: Int
    private let fps: Int
    private let bitrate: Int
    private let stream: LiveStream
    private var session: VTCompressionSession?
    private var renewed = false

    init(width: Int, height: Int, fps: Int, bitrate: Int, stream: LiveStream) throws {
        self.width = width
        self.height = height
        self.fps = fps
        self.bitrate = bitrate
        self.stream = stream
        session = try makeSession()
    }

    deinit { stop() }

    func stop() {
        if let session { VTCompressionSessionInvalidate(session) }
        session = nil
    }

    func encode(_ picture: CVPixelBuffer, timeUs: Int64, key: Bool) throws {
        // iOS can take the hardware encoder away, for example when the app leaves the screen.
        // A new one has to begin with a key frame.
        var status = submit(picture, timeUs, key: key || renewed)
        if status != noErr {
            stop()
            session = try makeSession()
            renewed = true
            status = submit(picture, timeUs, key: true)
        }
        guard status == noErr else { throw StreamError.encoder("H.264", status) }
        renewed = false
    }

    private func submit(_ picture: CVPixelBuffer, _ timeUs: Int64, key: Bool) -> OSStatus {
        guard let session else { return kVTInvalidSessionErr }
        let options = key ? [kVTEncodeFrameOptionKey_ForceKeyFrame: true] as CFDictionary : nil
        return VTCompressionSessionEncodeFrame(
            session, imageBuffer: picture, presentationTimeStamp: CMTime(value: timeUs, timescale: 1_000_000),
            duration: .invalid, frameProperties: options, infoFlagsOut: nil
        ) { [stream, width, height] status, _, sample in
            guard status == noErr, let sample else { return }
            Self.deliver(sample, width, height, to: stream)
        }
    }

    private static func deliver(_ sample: CMSampleBuffer, _ width: Int, _ height: Int, to stream: LiveStream) {
        guard let data = try? sample.dataBuffer?.dataBytes() else { return }
        let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
        let key = attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool != true
        if key, let description = sample.formatDescription,
            let sps = parameterSet(description, 0), let pps = parameterSet(description, 1)
        {
            stream.setVideoFormat(VideoFormat(width: width, height: height, sps: sps, pps: pps))
        }
        stream.addVideo(timeUs: HostClock.us(sample.presentationTimeStamp), data: data, key: key)
    }

    private static func parameterSet(_ description: CMFormatDescription, _ index: Int) -> Data? {
        var pointer: UnsafePointer<UInt8>?
        var size = 0
        let status = CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
            description, parameterSetIndex: index, parameterSetPointerOut: &pointer,
            parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil)
        guard status == noErr, let pointer else { return nil }
        return Data(bytes: pointer, count: size)
    }

    private func makeSession() throws -> VTCompressionSession {
        var created: VTCompressionSession?
        let status = VTCompressionSessionCreate(
            allocator: nil, width: Int32(width), height: Int32(height), codecType: kCMVideoCodecType_H264,
            encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
            outputCallback: nil, refcon: nil, compressionSessionOut: &created)
        guard status == noErr, let created else { throw StreamError.encoder("H.264", status) }
        let properties: [CFString: Any] = [
            kVTCompressionPropertyKey_RealTime: true,
            kVTCompressionPropertyKey_ProfileLevel: kVTProfileLevel_H264_High_AutoLevel,
            kVTCompressionPropertyKey_AllowFrameReordering: false,
            kVTCompressionPropertyKey_AverageBitRate: bitrate,
            kVTCompressionPropertyKey_ExpectedFrameRate: fps,
            // Only a fallback. The caller asks for each key frame.
            kVTCompressionPropertyKey_MaxKeyFrameInterval: fps,
        ]
        for (name, value) in properties {
            let status = VTSessionSetProperty(created, key: name, value: value as CFTypeRef)
            // A device may lack a tuning option, but B-frames would break the stream.
            if status != noErr && name == kVTCompressionPropertyKey_AllowFrameReordering {
                throw StreamError.encoder("H.264", status)
            }
        }
        return created
    }
}
