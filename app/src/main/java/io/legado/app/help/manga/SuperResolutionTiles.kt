package io.legado.app.help.manga

import kotlin.math.roundToInt

/** Fixed-size ACNet input, with context cropped away at tile boundaries. */
object SuperResolutionTiles {
    const val INPUT = 160
    const val SCALE = 2
    // Ten 3x3 convolutions require ten pixels of context. Keep the core aligned to four.
    const val BORDER = 12
    const val CORE = INPUT - BORDER * 2
    const val OUTPUT = INPUT * SCALE
    const val MODEL_VERSION = "acnet-f8b8-hdn-x2-v1"
    const val MAX_OUTPUT_PIXELS = 16_777_216L
    const val MAX_OUTPUT_EDGE = 8192

    fun outputScale(width: Int, height: Int, availableBytes: Long): Float? =
        if (fits(width, height, availableBytes)) SCALE.toFloat() else null

    data class Tile(val x: Int, val y: Int, val width: Int, val height: Int)

    fun fits(width: Int, height: Int, availableBytes: Long, scale: Float = SCALE.toFloat()): Boolean {
        if (width !in 1..MAX_OUTPUT_EDGE || height !in 1..MAX_OUTPUT_EDGE) return false
        val outWidth = (width * scale).toInt()
        val outHeight = (height * scale).toInt()
        val pixels = outWidth.toLong() * outHeight
        return outWidth <= MAX_OUTPUT_EDGE && outHeight <= MAX_OUTPUT_EDGE &&
            pixels <= MAX_OUTPUT_PIXELS && pixels * 4 <= availableBytes
    }

    fun tiles(width: Int, height: Int): Sequence<Tile> = sequence {
        require(width > 0 && height > 0)
        for (y in 0 until height step CORE) {
            for (x in 0 until width step CORE) {
                yield(Tile(x, y, minOf(CORE, width - x), minOf(CORE, height - y)))
            }
        }
    }

    /** readRow reads only the requested valid source pixels; edge padding is replicated. */
    fun pixels(tile: Tile, width: Int, height: Int,
               pixels: IntArray = IntArray(INPUT * INPUT), row: IntArray = IntArray(INPUT),
               readRow: (x: Int, y: Int, count: Int, destination: IntArray) -> Unit): IntArray {
        val left = (tile.x - BORDER).coerceAtLeast(0)
        val right = (tile.x - BORDER + INPUT).coerceAtMost(width)
        val count = right - left
        for (y in 0 until INPUT) {
            readRow(left, (tile.y + y - BORDER).coerceIn(0, height - 1), count, row)
            for (x in 0 until INPUT) {
                pixels[y * INPUT + x] = row[(tile.x + x - BORDER - left).coerceIn(0, count - 1)]
            }
        }
        return pixels
    }

    fun rgb(pixels: IntArray, input: FloatArray = FloatArray(pixels.size * 3)): FloatArray {
        val plane = pixels.size
        pixels.forEachIndexed { index, pixel ->
            input[index] = (pixel ushr 16 and 255) / 255f
            input[plane + index] = (pixel ushr 8 and 255) / 255f
            input[2 * plane + index] = (pixel and 255) / 255f
        }
        return input
    }

    /** Replace Y with the network prediction; interpolate chroma and preserve alpha. */
    fun render(
        tile: Tile,
        pixels: IntArray,
        prediction: FloatArray,
        scale: Float = SCALE.toFloat(),
        result: IntArray = IntArray((tile.width * scale).toInt() * (tile.height * scale).toInt()),
    ): IntArray {
        require(prediction.size == OUTPUT * OUTPUT)
        require(pixels.size == INPUT * INPUT)
        val width = (tile.width * scale).toInt()
        val height = (tile.height * scale).toInt()
        for (y in 0 until height) {
            val sy = BORDER + (y + 0.5f) / scale - 0.5f
            val y0 = sy.toInt().coerceIn(0, INPUT - 2)
            val fy = sy - y0
            for (x in 0 until width) {
                val sx = BORDER + (x + 0.5f) / scale - 0.5f
                val x0 = sx.toInt().coerceIn(0, INPUT - 2)
                val fx = sx - x0
                val a = pixels[y0 * INPUT + x0]
                val b = pixels[y0 * INPUT + x0 + 1]
                val c = pixels[(y0 + 1) * INPUT + x0]
                val d = pixels[(y0 + 1) * INPUT + x0 + 1]
                fun channel(shift: Int): Float {
                    val top = (a ushr shift and 255) * (1 - fx) + (b ushr shift and 255) * fx
                    val bottom = (c ushr shift and 255) * (1 - fx) + (d ushr shift and 255) * fx
                    return top * (1 - fy) + bottom * fy
                }
                val r = channel(16)
                val g = channel(8)
                val blue = channel(0)
                val predicted = if (scale == SCALE.toFloat()) {
                    prediction[(y + BORDER * SCALE) * OUTPUT + x + BORDER * SCALE]
                } else {
                    samplePrediction(prediction, sx, sy)
                }
                require(predicted.isFinite()) { "Invalid model output" }
                val delta = predicted.coerceIn(0f, 1f) * 255 - (0.299f * r + 0.587f * g + 0.114f * blue)
                fun pack(value: Float) = value.roundToInt().coerceIn(0, 255)
                result[y * width + x] = (pack(channel(24)) shl 24) or
                    (pack(r + delta) shl 16) or (pack(g + delta) shl 8) or pack(blue + delta)
            }
        }
        return result
    }

    private fun samplePrediction(prediction: FloatArray, sourceX: Float, sourceY: Float): Float {
        val x = (sourceX + 0.5f) * SCALE - 0.5f
        val y = (sourceY + 0.5f) * SCALE - 0.5f
        val left = x.toInt()
        val top = y.toInt()
        val fx = x - left
        val fy = y - top
        val index = top * OUTPUT + left
        val upper = prediction[index] * (1 - fx) + prediction[index + 1] * fx
        val lower = prediction[index + OUTPUT] * (1 - fx) + prediction[index + OUTPUT + 1] * fx
        return upper * (1 - fy) + lower * fy
    }
}
