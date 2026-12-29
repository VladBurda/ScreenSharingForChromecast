package io.github.vladburda.chromecastshare.stream

/** What a player has to know about the picture before the first frame. */
class VideoFormat(val width: Int, val height: Int, val sps: ByteArray, val pps: ByteArray) {
    /** For example `avc1.64002a`: profile, constraints and level, copied from the SPS. */
    val codec: String = "avc1." + (1..3).joinToString("") { "%02x".format(sps[it]) }
}

/** `config` is the AudioSpecificConfig that the AAC encoder reports. */
class AudioFormat(val sampleRate: Int, val channels: Int, val config: ByteArray) {
    val codec: String = "mp4a.40.2"
}

object AnnexB {
    private const val NAL_SPS = 7
    private const val NAL_PPS = 8
    private const val NAL_DELIMITER = 9

    /** Splits an H.264 byte stream at its start codes. */
    fun split(data: ByteArray): List<ByteArray> {
        val units = mutableListOf<ByteArray>()
        var begin = -1
        var i = 0
        while (i + 2 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                if (begin >= 0) units += unit(data, begin, i)
                begin = i + 3
                i += 3
            } else {
                i++
            }
        }
        if (begin >= 0) units += unit(data, begin, data.size)
        return units.filter { it.isNotEmpty() }
    }

    /** Zeros before a start code belong to the start code, not to the unit. */
    private fun unit(data: ByteArray, from: Int, to: Int): ByteArray {
        var end = to
        while (end > from && data[end - 1] == 0.toByte()) end--
        return data.copyOfRange(from, end)
    }

    fun type(unit: ByteArray): Int = unit[0].toInt() and 0x1f

    fun parameterSets(data: ByteArray): Pair<ByteArray, ByteArray>? {
        val units = split(data)
        val sps = units.firstOrNull { type(it) == NAL_SPS } ?: return null
        val pps = units.firstOrNull { type(it) == NAL_PPS } ?: return null
        return sps to pps
    }

    /** MP4 stores a length before each unit, and the parameter sets only in the init segment. */
    fun toMp4Sample(data: ByteArray): ByteArray {
        val units = split(data).filter { type(it) !in setOf(NAL_SPS, NAL_PPS, NAL_DELIMITER) }
        val out = ByteWriter(data.size + 16)
        for (unit in units) {
            out.u32(unit.size)
            out.bytes(unit)
        }
        return out.toByteArray()
    }
}
