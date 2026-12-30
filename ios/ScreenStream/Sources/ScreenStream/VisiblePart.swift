import CoreGraphics

/// The pixels of a captured buffer that hold the screen, or nil to use the whole buffer.
///
/// The system reports the rectangle in points. The screen touches either both sides or top and
/// bottom of the buffer, so a rectangle that does not is a misunderstanding, and using it
/// would cut off part of the screen.
public func visiblePart(contentRect: CGRect, scale: CGFloat, buffer: CGSize) -> CGRect? {
    let whole = CGRect(origin: .zero, size: buffer)
    for factor in [scale, 1] {
        let pixels = contentRect.applying(CGAffineTransform(scaleX: factor, y: factor))
        let fits = whole.insetBy(dx: -2, dy: -2).contains(pixels)
        let fills = abs(pixels.width - buffer.width) <= 2 || abs(pixels.height - buffer.height) <= 2
        if fits && fills { return pixels.intersection(whole) }
    }
    return nil
}
