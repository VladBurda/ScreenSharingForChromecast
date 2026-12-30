import Foundation

/// A growing big-endian buffer that knows how to nest MP4 boxes.
struct ByteWriter {
    private(set) var data = Data()

    var size: Int { data.count }

    init(capacity: Int = 1024) {
        data.reserveCapacity(capacity)
    }

    mutating func u8(_ value: Int) {
        data.append(UInt8(truncatingIfNeeded: value))
    }

    mutating func u16(_ value: Int) {
        u8(value >> 8)
        u8(value)
    }

    mutating func u32(_ value: Int) {
        u16(value >> 16)
        u16(value)
    }

    mutating func u64(_ value: Int64) {
        u32(Int(value >> 32))
        u32(Int(truncatingIfNeeded: value))
    }

    mutating func bytes(_ value: Data) {
        data.append(value)
    }

    mutating func text(_ value: String) {
        data.append(contentsOf: value.utf8)
    }

    mutating func zeros(_ count: Int) {
        data.append(Data(count: count))
    }

    mutating func box(_ type: String, _ content: (inout ByteWriter) -> Void) {
        let start = size
        u32(0)
        text(type)
        content(&self)
        patch(start, size - start)
    }

    mutating func fullBox(
        _ type: String, version: Int = 0, flags: Int = 0, _ content: (inout ByteWriter) -> Void
    ) {
        box(type) {
            $0.u32(version << 24 | flags)
            content(&$0)
        }
    }

    /// Overwrites a 32-bit value that was not known when it was written.
    mutating func patch(_ position: Int, _ value: Int) {
        for i in 0..<4 {
            data[position + i] = UInt8(truncatingIfNeeded: value >> (24 - 8 * i))
        }
    }
}
