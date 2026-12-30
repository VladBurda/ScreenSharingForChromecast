import CoreMedia
import VideoToolbox

/// Turns captured pictures into a steady video in the shape of a TV.
///
/// The system delivers a picture only when something on the screen changes, in the shape of the
/// phone. A live stream needs frames all the time, so the last picture is repeated at a fixed
/// rate, with black bars around it.
public final class ScreenFeed: @unchecked Sendable {
    /// Hand captured pictures to `show` on this queue.
    public let queue = DispatchQueue(label: "screen-feed", qos: .userInteractive)

    private static let width = 1920
    private static let height = 1080
    private static let fps: Int64 = 30
    private static let keyFrameEvery = LiveStream.segmentUs * fps / 1_000_000

    private let encoder: VideoEncoder
    private let onError: @Sendable (Error) -> Void
    private let scaler: VTPixelTransferSession
    private let pool: CVPixelBufferPool
    private var picture: CVPixelBuffer?
    private var timer: DispatchSourceTimer?
    private var startUs: Int64 = 0
    private var frame: Int64 = -1
    private var segment: Int64 = -1

    /// `onError` is called at most once, from another thread.
    public init(stream: LiveStream, bitrate: Int, onError: @escaping @Sendable (Error) -> Void) throws {
        encoder = try VideoEncoder(
            width: Self.width, height: Self.height, fps: Int(Self.fps), bitrate: bitrate, stream: stream)
        self.onError = onError

        var scaler: VTPixelTransferSession?
        let status = VTPixelTransferSessionCreate(allocator: nil, pixelTransferSessionOut: &scaler)
        guard let scaler else { throw StreamError.encoder("Scaler", status) }
        let properties: [CFString: Any] = [
            kVTPixelTransferPropertyKey_ScalingMode: kVTScalingMode_Letterbox,
            kVTPixelTransferPropertyKey_DestinationColorPrimaries: kCVImageBufferColorPrimaries_ITU_R_709_2,
            kVTPixelTransferPropertyKey_DestinationTransferFunction: kCVImageBufferTransferFunction_ITU_R_709_2,
            kVTPixelTransferPropertyKey_DestinationYCbCrMatrix: kCVImageBufferYCbCrMatrix_ITU_R_709_2,
        ]
        VTSessionSetProperties(scaler, propertyDictionary: properties as CFDictionary)
        self.scaler = scaler

        var pool: CVPixelBufferPool?
        let buffers: [CFString: Any] = [
            kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange,
            kCVPixelBufferWidthKey: Self.width,
            kCVPixelBufferHeightKey: Self.height,
            kCVPixelBufferIOSurfacePropertiesKey: [CFString: Any](),
        ]
        let made = CVPixelBufferPoolCreate(nil, nil, buffers as CFDictionary, &pool)
        guard let pool else { throw StreamError.encoder("Scaler", made) }
        self.pool = pool
    }

    public func start() {
        queue.sync {
            let timer = DispatchSource.makeTimerSource(flags: .strict, queue: queue)
            timer.schedule(deadline: .now(), repeating: 1 / Double(Self.fps), leeway: .milliseconds(2))
            timer.setEventHandler { [weak self] in self?.tick() }
            startUs = HostClock.nowUs
            timer.resume()
            self.timer = timer
        }
    }

    public func stop() {
        queue.sync {
            timer?.cancel()
            timer = nil
            encoder.stop()
        }
    }

    /// `crop` is the part of the buffer, in pixels, that holds the screen.
    public func show(_ captured: CVPixelBuffer, crop: CGRect? = nil) {
        if let crop { Self.setVisible(crop, of: captured) }
        var next: CVPixelBuffer?
        guard CVPixelBufferPoolCreatePixelBuffer(nil, pool, &next) == kCVReturnSuccess, let next else { return }
        if VTPixelTransferSessionTransferImage(scaler, from: captured, to: next) == noErr { picture = next }
    }

    private static func setVisible(_ crop: CGRect, of buffer: CVPixelBuffer) {
        let width = CGFloat(CVPixelBufferGetWidth(buffer))
        let height = CGFloat(CVPixelBufferGetHeight(buffer))
        // The offsets go from the middle of the buffer to the middle of the visible part.
        let aperture: [CFString: Any] = [
            kCVImageBufferCleanApertureWidthKey: crop.width,
            kCVImageBufferCleanApertureHeightKey: crop.height,
            kCVImageBufferCleanApertureHorizontalOffsetKey: crop.midX - width / 2,
            kCVImageBufferCleanApertureVerticalOffsetKey: crop.midY - height / 2,
        ]
        CVBufferSetAttachment(
            buffer, kCVImageBufferCleanApertureKey, aperture as CFDictionary, .shouldNotPropagate)
    }

    private func tick() {
        guard timer != nil, let picture else { return }
        // Counted from the start, so that rounding does not add up. Late frames are skipped.
        let due = (HostClock.nowUs - startUs) * Self.fps / 1_000_000
        guard due > frame else { return }
        frame = due
        // Compared by segment and not by frame, because a busy phone skips frames.
        let key = frame / Self.keyFrameEvery != segment
        segment = frame / Self.keyFrameEvery
        do {
            try encoder.encode(picture, timeUs: startUs + frame * 1_000_000 / Self.fps, key: key)
        } catch {
            timer?.cancel()
            timer = nil
            onError(error)
        }
    }
}
