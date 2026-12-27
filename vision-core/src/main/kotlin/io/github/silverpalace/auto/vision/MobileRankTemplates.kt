package io.github.silverpalace.auto.vision

import io.github.silverpalace.auto.core.model.Rank

/**
 * Pure-Kotlin loader for bundled binary PGM (`P5`) mobile rank glyph templates.
 */
object MobileRankTemplates {
    private const val DIR_2688x1216 = "silverpalace/templates_2688x1216"
    private const val SRC_SIZE = 44

    fun parsePgm(bytes: ByteArray): BinaryGlyph {
        var pos = 0
        fun nextToken(): String {
            while (pos < bytes.size) {
                val b = bytes[pos].toInt() and 0xFF
                if (b == '#'.code) {
                    while (pos < bytes.size && bytes[pos].toInt() != '\n'.code) pos++
                } else if (b <= 32) {
                    pos++
                } else {
                    break
                }
            }
            val start = pos
            while (pos < bytes.size && (bytes[pos].toInt() and 0xFF) > 32) pos++
            return String(bytes, start, pos - start, Charsets.US_ASCII)
        }

        val magic = nextToken()
        require(magic == "P5") { "Unsupported PGM format: $magic" }
        val width = nextToken().toInt()
        val height = nextToken().toInt()
        val maxVal = nextToken().toInt()
        require(maxVal == 255) { "Unsupported PGM maxVal: $maxVal" }
        // Exactly one whitespace byte separates maxVal from binary pixel payload.
        if (pos < bytes.size && (bytes[pos].toInt() and 0xFF) <= 32) pos++
        val count = width * height
        require(bytes.size - pos >= count) { "Truncated PGM payload: ${bytes.size - pos} < $count" }
        val pixels = IntArray(count) { i -> bytes[pos + i].toInt() and 0xFF }
        return BinaryGlyph(width, height, pixels)
    }

    fun load2688x1216(): Map<Rank, List<BinaryGlyph>> = loadScaled(SRC_SIZE, SRC_SIZE)

    /**
     * Loads the bundled 44x44 (2688x1216) rank glyphs resampled to [width]x[height] with the same
     * bilinear pixel-center interpolation used for cards, then re-thresholded to {0, 255}.
     * Profiles whose `glyphWidth`/`glyphHeight` differ from 44 (e.g. 2340x1080) need this.
     */
    fun loadScaled(width: Int, height: Int): Map<Rank, List<BinaryGlyph>> {
        require(width > 0 && height > 0) { "Glyph size must be positive: ${width}x$height" }
        val loader = MobileRankTemplates::class.java.classLoader
        val out = LinkedHashMap<Rank, List<BinaryGlyph>>(Rank.RECOG_ORDER.size)
        for (rank in Rank.RECOG_ORDER) {
            val path = "$DIR_2688x1216/${rank.code}.pgm"
            val stream = loader.getResourceAsStream(path)
                ?: throw IllegalStateException("Missing mobile rank template resource: $path")
            val glyph = stream.use { parsePgm(it.readBytes()) }
            out[rank] = listOf(if (glyph.width == width && glyph.height == height) glyph else resample(glyph, width, height))
        }
        return out
    }

    private fun resample(src: BinaryGlyph, dstW: Int, dstH: Int): BinaryGlyph {
        val scaleX = src.width.toDouble() / dstW
        val scaleY = src.height.toDouble() / dstH
        val out = IntArray(dstW * dstH)
        for (dy in 0 until dstH) {
            val fy = ((dy + 0.5) * scaleY - 0.5).coerceIn(0.0, (src.height - 1).toDouble())
            val y0 = kotlin.math.floor(fy).toInt()
            val y1 = minOf(y0 + 1, src.height - 1)
            val wy = fy - y0
            for (dx in 0 until dstW) {
                val fx = ((dx + 0.5) * scaleX - 0.5).coerceIn(0.0, (src.width - 1).toDouble())
                val x0 = kotlin.math.floor(fx).toInt()
                val x1 = minOf(x0 + 1, src.width - 1)
                val wx = fx - x0
                val top = src.pixels[y0 * src.width + x0] * (1 - wx) + src.pixels[y0 * src.width + x1] * wx
                val bottom = src.pixels[y1 * src.width + x0] * (1 - wx) + src.pixels[y1 * src.width + x1] * wx
                val value = top * (1 - wy) + bottom * wy
                out[dy * dstW + dx] = if (value >= 127.5) 255 else 0
            }
        }
        return BinaryGlyph(dstW, dstH, out)
    }
}
