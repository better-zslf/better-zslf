package io.github.betterzslf.feature.content

/** Seed a bounded raster header; transport fixtures do not run a native decoder. */
internal fun png(size: Int = 64, width: Int = 1, height: Int = 1): ByteArray = ByteArray(size.coerceAtLeast(33)).apply {
    val header = intArrayOf(137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82)
    for (i in header.indices) this[i] = header[i].toByte()
    for (i in 0..3) {
        this[16 + i] = (width ushr (24 - 8 * i)).toByte()
        this[20 + i] = (height ushr (24 - 8 * i)).toByte()
    }
    this[24] = 8
    this[25] = 6
}
