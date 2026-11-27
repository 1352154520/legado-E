package io.legado.app.help.manga

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.math.abs
import io.legado.app.help.manga.SuperResolutionTiles.INPUT
import io.legado.app.help.manga.SuperResolutionTiles.OUTPUT
import io.legado.app.help.manga.SuperResolutionTiles.CORE
import io.legado.app.help.manga.SuperResolutionTiles.BORDER
import io.legado.app.help.manga.SuperResolutionTiles.SCALE

class SuperResolutionTest {
    @Test fun unevenTilesCoverEveryPixelOnce() {
        val width = CORE * 2 + 1
        val height = CORE + 3
        val tiles = SuperResolutionTiles.tiles(width, height).toList()
        assertEquals(6, tiles.size)
        for (scale in listOf(2f, 1.5f, 1.25f)) {
            val outWidth = (width * scale).toInt()
            val outHeight = (height * scale).toInt()
            val coverage = IntArray(outWidth * outHeight)
            tiles.forEach { tile ->
                val left = (tile.x * scale).toInt()
                val top = (tile.y * scale).toInt()
                for (y in top until top + (tile.height * scale).toInt())
                    for (x in left until left + (tile.width * scale).toInt()) coverage[y * outWidth + x]++
            }
            assertTrue(coverage.all { it == 1 })
        }
    }

    @Test fun paddingWorksForSinglePixelImage() {
        val tile = SuperResolutionTiles.tiles(1, 1).single()
        val pixels = SuperResolutionTiles.pixels(tile, 1, 1) { x, y, count, row ->
            assertEquals(0, x)
            assertEquals(0, y)
            assertEquals(1, count)
            row[0] = 0xffff0000.toInt()
        }
        assertTrue(pixels.all { it == 0xffff0000.toInt() })
        val rgb = SuperResolutionTiles.rgb(pixels)
        assertEquals(1f, rgb[0], 0.00001f)
        assertEquals(0f, rgb[INPUT * INPUT], 0.00001f)
        assertEquals(0f, rgb[2 * INPUT * INPUT], 0.00001f)
    }

    @Test fun budgetRejectsHugeImagesWithoutOverflow() {
        assertTrue(SuperResolutionTiles.fits(640, 960, 64L * 1024 * 1024))
        assertFalse(SuperResolutionTiles.fits(640, 960, 1024))
        assertFalse(SuperResolutionTiles.fits(Int.MAX_VALUE, Int.MAX_VALUE, Long.MAX_VALUE))
        assertFalse(SuperResolutionTiles.fits(640, 10000, Long.MAX_VALUE))
        assertFalse(SuperResolutionTiles.fits(0, 100, Long.MAX_VALUE))
    }

    @Test fun enhancementUsesExactlyDoubleResolutionWithinBudget() {
        val budget = 64L * 1024 * 1024
        assertEquals(2f, SuperResolutionTiles.outputScale(1440, 2400, budget))
        assertEquals(2f, SuperResolutionTiles.outputScale(720, 1800, budget))
        assertNull(SuperResolutionTiles.outputScale(480, 1000, 5L * 1024 * 1024))
        assertNull(SuperResolutionTiles.outputScale(720, 6000, budget))
    }
    @Test fun restoringSameLuminancePreservesColorAndAlpha() {
        val color = 0x7f9a5020
        val pixels = IntArray(INPUT * INPUT) { color }
        val prediction = FloatArray(OUTPUT * OUTPUT) { (0.299f * 154 + 0.587f * 80 + 0.114f * 32) / 255f }
        val result = SuperResolutionTiles.render(SuperResolutionTiles.Tile(0, 0, 1, 1), pixels, prediction)
        assertEquals(SCALE * SCALE, result.size)
        assertTrue(result.all { it == color })
    }

    @Test fun clipsModelOvershootWithoutWrappingChannels() {
        val pixels = IntArray(INPUT * INPUT) { 0xff808080.toInt() }
        val tile = SuperResolutionTiles.Tile(0, 0, 1, 1)
        assertTrue(SuperResolutionTiles.render(tile, pixels, FloatArray(OUTPUT * OUTPUT) { 2f })
            .all { it == 0xffffffff.toInt() })
        assertTrue(SuperResolutionTiles.render(tile, pixels, FloatArray(OUTPUT * OUTPUT) { -1f })
            .all { it == 0xff000000.toInt() })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidPrediction() {
        SuperResolutionTiles.render(SuperResolutionTiles.Tile(0, 0, 1, 1),
            IntArray(INPUT * INPUT), FloatArray(OUTPUT * OUTPUT) { Float.NaN })
    }

    @Test fun realBundledModelRunsAndProducesLearnedDetail() {
        SuperResolutionModel(modelBytes()).use { model ->
            val input = FloatArray(3 * INPUT * INPUT) { i ->
                if ((i % INPUT / 4 + i / INPUT % INPUT / 4) % 2 == 0) 0.2f else 0.8f
            }
            val output = model.predict(input)
            assertEquals(OUTPUT * OUTPUT, output.size)
            assertTrue(output.all { it.isFinite() })
            val mean = output.average()
            assertTrue("Unexpected luminance $mean", mean in 0.35..0.65)
            // A learned convolution result must differ from simple nearest-neighbor enlargement.
            assertTrue((30 until OUTPUT - 30).any { x -> abs(output[100 * SCALE * OUTPUT + x] - input[100 * INPUT + x / SCALE]) > 0.02f })
        }
    }

    @Test fun reusingTileBuffersDoesNotCarryPixelsIntoTheNextTile() {
        val pixels = IntArray(INPUT * INPUT)
        val row = IntArray(INPUT)
        val rgb = FloatArray(INPUT * INPUT * 3)
        val prediction = FloatArray(OUTPUT * OUTPUT)
        val output = IntArray(OUTPUT * OUTPUT)
        val tile = SuperResolutionTiles.Tile(0, 0, 7, 5)
        SuperResolutionModel(modelBytes()).use { model ->
            for (value in listOf(0xff252525.toInt(), 0xffcecece.toInt())) {
                SuperResolutionTiles.pixels(tile, 7, 5, pixels, row) { _, _, count, dest ->
                    dest.fill(value, 0, count)
                }
                SuperResolutionTiles.rgb(pixels, rgb)
                model.predict(rgb, prediction)
                SuperResolutionTiles.render(tile, pixels, prediction, 1.5f, output)

                val fresh = IntArray(INPUT * INPUT) { value }
                val expected = SuperResolutionTiles.render(
                    tile, fresh, model.predict(SuperResolutionTiles.rgb(fresh)), 1.5f
                )
                assertArrayEquals(expected, output.copyOf(expected.size))
            }
        }
    }

    @Test fun overlappingContextMatchesAcrossInternalTileSeam() {
        val width = CORE + 92
        val height = 48
        val source = IntArray(width * height) { i ->
            val v = if ((i % width / 3 + i / width / 5) % 2 == 0) 45 else 215
            0xff000000.toInt() or (v shl 16) or (v shl 8) or v
        }
        fun input(tile: SuperResolutionTiles.Tile) = SuperResolutionTiles.rgb(
            SuperResolutionTiles.pixels(tile, width, height) { x, y, count, row ->
                source.copyInto(row, 0, y * width + x, y * width + x + count)
            })
        SuperResolutionModel(modelBytes()).use { model ->
            val first = model.predict(input(SuperResolutionTiles.Tile(0, 0, CORE, 48)))
            val second = model.predict(input(SuperResolutionTiles.Tile(CORE, 0, 92, 48)))
            val reference = model.predict(input(SuperResolutionTiles.Tile(CORE / 2, 0, CORE, 48)))
            val outputY = (20 + BORDER) * SCALE
            for (x in (CORE - 6) * SCALE until (CORE + 7) * SCALE) {
                val actual = if (x < CORE * SCALE) first[outputY * OUTPUT + x + BORDER * SCALE]
                    else second[outputY * OUTPUT + x - CORE * SCALE + BORDER * SCALE]
                val expected = reference[outputY * OUTPUT + x - CORE / 2 * SCALE + BORDER * SCALE]
                assertEquals("Seam at output x=$x", expected, actual, 0.00001f)
            }
            for (scale in listOf(1.5f, 1.25f)) {
                val left = SuperResolutionTiles.Tile(0, 0, CORE, height)
                val right = SuperResolutionTiles.Tile(CORE, 0, width - CORE, height)
                val center = SuperResolutionTiles.Tile(CORE / 2, 0, CORE, height)
                fun render(tile: SuperResolutionTiles.Tile, prediction: FloatArray): IntArray {
                    val pixels = SuperResolutionTiles.pixels(tile, width, height) { x, y, count, row ->
                        source.copyInto(row, 0, y * width + x, y * width + x + count)
                    }
                    return SuperResolutionTiles.render(tile, pixels, prediction, scale)
                }
                val leftImage = render(left, first)
                val rightImage = render(right, second)
                val referenceImage = render(center, reference)
                val seam = (CORE * scale).toInt()
                val rightWidth = (right.width * scale).toInt()
                val centerOffset = (center.x * scale).toInt()
                val y = (20 * scale).toInt()
                for (x in seam - 8..seam + 8) {
                    val actual = if (x < seam) leftImage[y * seam + x] else rightImage[y * rightWidth + x - seam]
                    assertEquals("Seam at scale $scale, output x=$x", referenceImage[y * seam + x - centerOffset], actual)
                }
            }
        }
    }

    private fun modelBytes(): ByteArray = File(System.getProperty("sr.model")
        ?: "src/main/assets/super_resolution/realesr-animevideov3-x2.onnx").readBytes()
}
