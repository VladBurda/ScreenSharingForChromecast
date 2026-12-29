package io.github.vladburda.chromecastshare.stream

internal class Sample(val data: ByteArray, val duration: Int, val key: Boolean)

/** The samples of one track in one segment. `start` counts in the timescale of the track. */
internal class TrackRun(val start: Long, val samples: List<Sample>)

/** Writes fragmented MP4 (ISO/IEC 14496-12), the segment format that a Mi Box 4 plays best. */
internal object Fmp4 {
    const val VIDEO_TIMESCALE = 90_000
    private const val VIDEO_ID = 1
    private const val AUDIO_ID = 2

    private const val KEY_SAMPLE = 0x02000000
    private const val DELTA_SAMPLE = 0x01010000

    private val MATRIX = intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)

    fun initSegment(video: VideoFormat, audio: AudioFormat?): ByteArray {
        val out = ByteWriter()
        out.box("ftyp") {
            text("iso5")
            u32(512)
            text("iso5iso6mp41")
        }
        out.box("moov") {
            fullBox("mvhd", 0, 0) {
                u32(0)
                u32(0)
                u32(1000)
                u32(0) // duration: unknown, the stream is live
                u32(0x10000)
                u16(0x100)
                zeros(10)
                MATRIX.forEach(::u32)
                zeros(24)
                u32(AUDIO_ID + 1)
            }
            videoTrack(video)
            audio?.let { audioTrack(it) }
            box("mvex") {
                trackDefaults(VIDEO_ID)
                if (audio != null) trackDefaults(AUDIO_ID)
            }
        }
        return out.toByteArray()
    }

    fun segment(sequence: Int, video: TrackRun, audio: TrackRun?): ByteArray {
        val runs = listOfNotNull(VIDEO_ID to video, audio?.let { AUDIO_ID to it })
            .filter { it.second.samples.isNotEmpty() }
        val out = ByteWriter(runs.sumOf { run -> run.second.samples.sumOf { it.data.size + 12 } } + 512)
        out.box("styp") {
            text("msdh")
            u32(0)
            text("msdhmsix")
        }
        val fragmentStart = out.size
        val offsets = mutableListOf<Int>()
        out.box("moof") {
            fullBox("mfhd", 0, 0) { u32(sequence) }
            for ((id, run) in runs) {
                box("traf") {
                    fullBox("tfhd", 0, 0x020000) { u32(id) } // offsets count from the moof box
                    fullBox("tfdt", 1, 0) { u64(run.start) }
                    // Data offset, and duration, size and flags of each sample.
                    fullBox("trun", 0, 0x000701) {
                        u32(run.samples.size)
                        offsets += size
                        u32(0)
                        for (sample in run.samples) {
                            u32(sample.duration)
                            u32(sample.data.size)
                            u32(if (sample.key) KEY_SAMPLE else DELTA_SAMPLE)
                        }
                    }
                }
            }
        }
        out.box("mdat") {
            runs.forEachIndexed { index, (_, run) ->
                patch(offsets[index], size - fragmentStart)
                run.samples.forEach { bytes(it.data) }
            }
        }
        return out.toByteArray()
    }

    private fun ByteWriter.trackDefaults(id: Int) = fullBox("trex", 0, 0) {
        u32(id)
        u32(1)
        u32(0)
        u32(0)
        u32(0)
    }

    private fun ByteWriter.track(
        id: Int,
        timescale: Int,
        handler: String,
        width: Int,
        height: Int,
        mediaHeader: ByteWriter.() -> Unit,
        sampleEntry: ByteWriter.() -> Unit,
    ) = box("trak") {
        fullBox("tkhd", 0, 3) {
            u32(0)
            u32(0)
            u32(id)
            u32(0)
            u32(0)
            zeros(8)
            u16(0)
            u16(0)
            u16(if (handler == "soun") 0x100 else 0)
            u16(0)
            MATRIX.forEach(::u32)
            u32(width shl 16)
            u32(height shl 16)
        }
        box("mdia") {
            fullBox("mdhd", 0, 0) {
                u32(0)
                u32(0)
                u32(timescale)
                u32(0)
                u16(0x55c4) // language: undetermined
                u16(0)
            }
            fullBox("hdlr", 0, 0) {
                u32(0)
                text(handler)
                zeros(12)
                u8(0)
            }
            box("minf") {
                mediaHeader()
                box("dinf") {
                    fullBox("dref", 0, 0) {
                        u32(1)
                        fullBox("url ", 0, 1) {}
                    }
                }
                box("stbl") {
                    fullBox("stsd", 0, 0) {
                        u32(1)
                        sampleEntry()
                    }
                    fullBox("stts", 0, 0) { u32(0) }
                    fullBox("stsc", 0, 0) { u32(0) }
                    fullBox("stsz", 0, 0) {
                        u32(0)
                        u32(0)
                    }
                    fullBox("stco", 0, 0) { u32(0) }
                }
            }
        }
    }

    private fun ByteWriter.videoTrack(format: VideoFormat) = track(
        VIDEO_ID, VIDEO_TIMESCALE, "vide", format.width, format.height,
        mediaHeader = { fullBox("vmhd", 0, 1) { zeros(8) } },
        sampleEntry = {
            box("avc1") {
                zeros(6)
                u16(1)
                zeros(16)
                u16(format.width)
                u16(format.height)
                u32(0x480000)
                u32(0x480000)
                u32(0)
                u16(1)
                zeros(32)
                u16(24)
                u16(0xffff)
                box("avcC") {
                    u8(1)
                    bytes(format.sps.copyOfRange(1, 4))
                    u8(0xff) // a unit length takes four bytes
                    u8(0xe1)
                    u16(format.sps.size)
                    bytes(format.sps)
                    u8(1)
                    u16(format.pps.size)
                    bytes(format.pps)
                    // The High profiles add the chroma format and bit depths: 4:2:0, 8 bits.
                    if ((format.sps[1].toInt() and 0xff) >= 100) {
                        bytes(byteArrayOf(0xfd.toByte(), 0xf8.toByte(), 0xf8.toByte(), 0))
                    }
                }
            }
        },
    )

    private fun ByteWriter.audioTrack(format: AudioFormat) = track(
        AUDIO_ID, format.sampleRate, "soun", 0, 0,
        mediaHeader = { fullBox("smhd", 0, 0) { zeros(4) } },
        sampleEntry = {
            box("mp4a") {
                zeros(6)
                u16(1)
                zeros(8)
                u16(format.channels)
                u16(16)
                u32(0)
                u32(format.sampleRate shl 16)
                fullBox("esds", 0, 0) {
                    descriptor(3, 3 + 2 + 13 + 2 + format.config.size + 3) {
                        u16(AUDIO_ID)
                        u8(0)
                        descriptor(4, 13 + 2 + format.config.size) {
                            u8(0x40) // MPEG-4 audio
                            u8(0x15)
                            zeros(3)
                            u32(0)
                            u32(0)
                            descriptor(5, format.config.size) { bytes(format.config) }
                        }
                        descriptor(6, 1) { u8(2) }
                    }
                }
            }
        },
    )

    private fun ByteWriter.descriptor(tag: Int, length: Int, content: ByteWriter.() -> Unit) {
        u8(tag)
        u8(length)
        content()
    }
}
