package io.github.betterzslf.feature.content

/** Header-only admission before handing encoded bytes to a native image decoder. */
internal class DocumentRaster private constructor(val mime: String, val pixels: Long) {
    companion object {
        private const val MAX_EDGE = 4096L
        private const val MAX_PIXELS = 4_194_304L
        private val pngMagic = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10)
        private val jpegFrames = setOf(0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf)

        fun inspect(bytes: ByteArray): DocumentRaster? = with(bytes) {
            when {
                size >= 33 && pngMagic.indices.all { u8(it) == pngMagic[it] } &&
                    big32(8) == 13L && ascii(12, "IHDR") -> bounded("image/png", big32(16), big32(20))
                size >= 13 && (ascii(0, "GIF87a") || ascii(0, "GIF89a")) ->
                    bounded("image/gif", little(6, 2), little(8, 2))
                size >= 4 && u8(0) == 0xff && u8(1) == 0xd8 -> jpeg()
                ascii(0, "RIFF") && ascii(8, "WEBP") -> webp()
                else -> null
            }
        }

        private fun bounded(mime: String, width: Long, height: Long): DocumentRaster? =
            if (width in 1..MAX_EDGE && height in 1..MAX_EDGE && width * height <= MAX_PIXELS)
                DocumentRaster(mime, width * height) else null

        private fun ByteArray.jpeg(): DocumentRaster? {
            var cursor = 2
            while (cursor < size && u8(cursor) == 0xff) {
                while (cursor < size && u8(cursor) == 0xff) cursor++
                if (cursor + 2 >= size) return null
                val marker = u8(cursor++)
                if (marker == 0 || marker in 0xd8..0xda) return null
                if (marker == 1 || marker in 0xd0..0xd7) continue
                val length = big16(cursor)
                if (length < 2 || length > size - cursor) return null
                if (marker in jpegFrames) {
                    if (length < 11 || u8(cursor + 7) !in 1..4 || length != 8 + 3 * u8(cursor + 7)) return null
                    return bounded("image/jpeg", big16(cursor + 5).toLong(), big16(cursor + 3).toLong())
                }
                cursor += length
            }
            return null
        }

        private fun ByteArray.webp(): DocumentRaster? {
            if (size < 25 || little(4, 4) != (size - 8).toLong()) return null
            val length = little(16, 4)
            if (length + (length and 1) > size - 20L) return null
            return when {
                ascii(12, "VP8 ") && length >= 10 && u8(20) and 1 == 0 &&
                    u8(23) == 0x9d && u8(24) == 1 && u8(25) == 0x2a ->
                    bounded("image/webp", little(26, 2) and 0x3fff, little(28, 2) and 0x3fff)
                ascii(12, "VP8L") && length >= 5 && u8(20) == 0x2f -> {
                    val bits = little(21, 4)
                    bounded("image/webp", 1 + (bits and 0x3fff), 1 + ((bits shr 14) and 0x3fff))
                }
                ascii(12, "VP8X") && length == 10L && u8(20) and 2 == 0 ->
                    bounded("image/webp", 1 + little(24, 3), 1 + little(27, 3))
                else -> null
            }
        }

        private fun ByteArray.u8(index: Int) = this[index].toInt() and 255
        private fun ByteArray.big16(index: Int) = (u8(index) shl 8) or u8(index + 1)
        private fun ByteArray.big32(index: Int) = (0..3).fold(0L) { value, offset -> (value shl 8) or u8(index + offset).toLong() }
        private fun ByteArray.little(index: Int, count: Int) = (0 until count).fold(0L) { value, offset ->
            value or (u8(index + offset).toLong() shl (8 * offset))
        }
        private fun ByteArray.ascii(index: Int, value: String) = size - index >= value.length &&
            value.indices.all { u8(index + it) == value[it].code }
    }
}
