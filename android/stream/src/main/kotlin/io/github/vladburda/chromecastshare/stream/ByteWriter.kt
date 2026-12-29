package io.github.vladburda.chromecastshare.stream

/** A growing big-endian buffer that knows how to nest MP4 boxes. */
internal class ByteWriter(capacity: Int = 1024) {
    private var data = ByteArray(capacity)
    var size = 0
        private set

    private fun reserve(count: Int) {
        if (size + count > data.size) data = data.copyOf(maxOf(data.size * 2, size + count))
    }

    fun u8(value: Int) {
        reserve(1)
        data[size++] = value.toByte()
    }

    fun u16(value: Int) {
        u8(value shr 8)
        u8(value)
    }

    fun u32(value: Int) {
        u16(value ushr 16)
        u16(value)
    }

    fun u64(value: Long) {
        u32((value ushr 32).toInt())
        u32(value.toInt())
    }

    fun bytes(value: ByteArray) {
        reserve(value.size)
        value.copyInto(data, size)
        size += value.size
    }

    fun text(value: String) = bytes(value.toByteArray(Charsets.US_ASCII))

    fun zeros(count: Int) = bytes(ByteArray(count))

    fun box(type: String, content: ByteWriter.() -> Unit) {
        val start = size
        u32(0)
        text(type)
        content()
        patch(start, size - start)
    }

    fun fullBox(type: String, version: Int, flags: Int, content: ByteWriter.() -> Unit) =
        box(type) {
            u32((version shl 24) or flags)
            content()
        }

    /** Overwrites a 32-bit value that was not known when it was written. */
    fun patch(position: Int, value: Int) {
        for (i in 0..3) data[position + i] = (value ushr (24 - 8 * i)).toByte()
    }

    fun toByteArray(): ByteArray = data.copyOf(size)
}
