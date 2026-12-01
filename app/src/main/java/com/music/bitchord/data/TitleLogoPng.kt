package com.music.bitchord.data

import java.io.DataInputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Inflater

private val pngSignature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

internal fun validTitleLogoSize(width: Int, height: Int): Boolean =
    width in 1..16_384 && height in 1..16_384 && width.toLong() * height <= 64L * 1024 * 1024

/** Some Android decoders return a partial bitmap. Validate the bounded PNG stream before asking Android to decode it. */
internal fun hasCompleteTitleLogoPng(file: File): Boolean {
    val inflater = Inflater()
    try {
        DataInputStream(file.inputStream().buffered()).use { input ->
            val signature = ByteArray(pngSignature.size).also { input.readFully(it) }
            if (!signature.contentEquals(pngSignature)) return false
            val type = ByteArray(4)
            val compressed = ByteArray(DEFAULT_BUFFER_SIZE)
            val decoded = ByteArray(DEFAULT_BUFFER_SIZE)
            val crc = CRC32()
            var rows: PngRows? = null
            var sawData = false
            var dataEnded = false
            var paddedData = false
            var remaining = file.length() - signature.size
            while (remaining >= 12) {
                val length = input.readInt()
                if (length < 0 || length > remaining - 12) return false
                remaining -= 12L + length
                input.readFully(type)
                val kind = type.decodeToString()
                if (rows == null && kind != "IHDR") return false
                crc.reset()
                crc.update(type)
                when (kind) {
                    "IHDR" -> {
                        if (rows != null || length != 13) return false
                        val header = ByteArray(13).also { input.readFully(it) }
                        rows = pngRows(header) ?: return false
                        crc.update(header)
                    }
                    "IEND" -> return length == 0 && remaining == 0L && sawData &&
                        inflater.finished() && rows?.complete == true && input.readInt() == crc.value.toInt()
                    else -> {
                        val imageData = kind == "IDAT"
                        if (imageData && (dataEnded || paddedData || (length > 0 && inflater.finished()))) return false
                        if (imageData) sawData = true else if (sawData) dataEnded = true
                        var unread = length
                        while (unread > 0) {
                            val count = minOf(unread, compressed.size)
                            input.readFully(compressed, 0, count)
                            crc.update(compressed, 0, count)
                            unread -= count
                            if (!imageData) continue
                            // The last IDAT may contain unused bytes after zlib.
                            // They still contribute to this chunk's CRC.
                            if (inflater.finished()) {
                                paddedData = true
                                continue
                            }
                            inflater.setInput(compressed, 0, count)
                            while (!inflater.finished()) {
                                val produced = inflater.inflate(decoded)
                                if (!checkNotNull(rows).consume(decoded, produced)) return false
                                if (produced == 0) {
                                    if (!inflater.finished() && !inflater.needsInput()) return false
                                    break
                                }
                            }
                            if (inflater.finished() && inflater.remaining != 0) paddedData = true
                        }
                    }
                }
                if (input.readInt() != crc.value.toInt()) return false
            }
            return false
        }
    } finally {
        inflater.end()
    }
}

/** PNG stores a filter byte before each scanline, including each non-empty Adam7 pass. */
private fun pngRows(header: ByteArray): PngRows? {
    val fields = DataInputStream(header.inputStream())
    val width = fields.readInt()
    val height = fields.readInt()
    if (!validTitleLogoSize(width, height)) return null
    val depth = fields.readUnsignedByte()
    val channels = when (fields.readUnsignedByte()) {
        0 -> 1.takeIf { depth in setOf(1, 2, 4, 8, 16) }
        2 -> 3.takeIf { depth == 8 || depth == 16 }
        3 -> 1.takeIf { depth in setOf(1, 2, 4, 8) }
        4 -> 2.takeIf { depth == 8 || depth == 16 }
        6 -> 4.takeIf { depth == 8 || depth == 16 }
        else -> null
    } ?: return null
    if (fields.readUnsignedByte() != 0 || fields.readUnsignedByte() != 0) return null
    fun pass(x: Int, y: Int, dx: Int, dy: Int): PngPass? {
        val w = (width - x + dx - 1) / dx
        val h = (height - y + dy - 1) / dy
        return if (w <= 0 || h <= 0) null else PngPass((w * channels * depth + 7) / 8, h)
    }
    return when (fields.readUnsignedByte()) {
        0 -> PngRows(listOfNotNull(pass(0, 0, 1, 1)))
        1 -> PngRows(listOfNotNull(pass(0, 0, 8, 8), pass(4, 0, 8, 8), pass(0, 4, 4, 8),
            pass(2, 0, 4, 4), pass(0, 2, 2, 4), pass(1, 0, 2, 2), pass(0, 1, 1, 2)))
        else -> null
    }
}

private data class PngPass(val rowBytes: Int, val rows: Int)

private class PngRows(private val passes: List<PngPass>) {
    private var passIndex = 0
    private var row = 0
    private var remainingInRow = 0
    val complete: Boolean get() = passIndex == passes.size

    fun consume(buffer: ByteArray, count: Int): Boolean {
        var offset = 0
        while (offset < count) {
            val pass = passes.getOrNull(passIndex) ?: return false
            if (remainingInRow == 0) {
                if (buffer[offset++].toInt() !in 0..4) return false
                remainingInRow = pass.rowBytes
            }
            val take = minOf(count - offset, remainingInRow)
            offset += take
            remainingInRow -= take
            if (remainingInRow == 0 && ++row == pass.rows) {
                passIndex++
                row = 0
            }
        }
        return true
    }
}
