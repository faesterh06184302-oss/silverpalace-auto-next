package io.github.silverpalace.auto.vision

import io.github.silverpalace.auto.core.model.Card
import io.github.silverpalace.auto.core.model.LayoutNotCalibratedException
import io.github.silverpalace.auto.core.model.Rank
import io.github.silverpalace.auto.core.model.RecognizedCard
import io.github.silverpalace.auto.core.model.Suit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.min
import kotlin.math.roundToInt

class HandCardRecognizerTest {
    private val pcGeo = HandGeometryProfile.PC_1080P_REFERENCE

    private fun makeSyntheticTemplates(): Map<Rank, List<BinaryGlyph>> {
        val map = LinkedHashMap<Rank, List<BinaryGlyph>>()
        val w = pcGeo.glyphWidth
        val h = pcGeo.glyphHeight
        for ((idx, rank) in Rank.RECOG_ORDER.withIndex()) {
            val pixels = IntArray(w * h)
            // Deterministic orthogonal-ish 4x5 block bitmap uniquely identifying each rank.
            val pattern = (idx + 1) * 2654435761L
            for (by in 0 until 5) {
                for (bx in 0 until 4) {
                    val bit = by * 4 + bx
                    val on = ((pattern ushr bit) and 1L) == 1L
                    if (on) {
                        for (y in (4 + by * 6) until (4 + by * 6 + 5)) {
                            for (x in (4 + bx * 7) until (4 + bx * 7 + 6)) {
                                pixels[y * w + x] = 255
                            }
                        }
                    }
                }
            }
            map[rank] = listOf(BinaryGlyph(w, h, pixels))
        }
        return map
    }

    private fun makeFrame(
        templates: Map<Rank, List<BinaryGlyph>>,
        n: Int,
        raised: Set<Int> = emptySet(),
    ): Pair<RgbImage, List<Rank>> {
        val w = 1920
        val h = 1080
        val argb = IntArray(w * h)
        val ranks = Rank.RECOG_ORDER.let {
            listOf(
                Rank.KING, Rank.QUEEN, Rank.JACK, Rank.TEN, Rank.NINE, Rank.EIGHT,
                Rank.SIX, Rank.FIVE, Rank.FOUR, Rank.THREE, Rank.TWO, Rank.ACE,
            )
        }.take(n)
        val pitch = min(110.0, 792.0 / (n - 1))
        val white = RgbImage.packRgb(245, 245, 245)
        val black = RgbImage.packRgb(0, 0, 0)
        val red = RgbImage.packRgb(180, 20, 20)

        for ((i, rank) in ranks.withIndex()) {
            val x = 518 + (i * pitch).roundToInt()
            val y = 809 - if (i in raised) 60 else 0
            for (cy in y until y + 170) {
                val off = cy * w
                for (cx in x until x + 110) argb[off + cx] = white
            }
            val glyph = templates.getValue(rank)[0]
            for (gy in 0 until glyph.height) {
                val off = (y + 6 + gy) * w + (x + 6)
                for (gx in 0 until glyph.width) {
                    if (glyph.pixels[gy * glyph.width + gx] > 127) argb[off + gx] = black
                }
            }
            for (sy in y + 60 until y + 95) {
                val off = sy * w
                for (sx in x + 35 until x + 65) argb[off + sx] = red
            }
        }
        return RgbImage(w, h, argb) to ranks
    }

    private fun fillRect(img: RgbImage, x0: Int, y0: Int, x1: Int, y1: Int, rgb: Int) {
        for (y in y0 until y1) {
            val off = y * img.width
            for (x in x0 until x1) img.argb[off + x] = rgb
        }
    }

    private fun loadPngAsRgbImage(file: File): RgbImage {
        val buffered = ImageIO.read(file)
        val argb = IntArray(buffered.width * buffered.height)
        buffered.getRGB(0, 0, buffered.width, buffered.height, argb, 0, buffered.width)
        return RgbImage(buffered.width, buffered.height, argb)
    }

    private fun loadTemplatesFromDir(dir: File): Map<Rank, List<BinaryGlyph>> {
        val map = LinkedHashMap<Rank, MutableList<BinaryGlyph>>()
        dir.listFiles { f -> f.isFile && f.extension.equals("png", ignoreCase = true) }
            .orEmpty()
            .sortedBy { it.name }
            .forEach { file ->
                val rank = Rank.fromCode(file.name.substringBefore('_')[0])
                val buffered = ImageIO.read(file)
                val w = buffered.width
                val h = buffered.height
                val pixels = IntArray(w * h)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val px = buffered.getRGB(x, y)
                        pixels[y * w + x] = ImageOps.rgbToGrayU8((px ushr 16) and 0xFF, (px ushr 8) and 0xFF, px and 0xFF)
                    }
                }
                map.getOrPut(rank) { ArrayList() }.add(BinaryGlyph(w, h, pixels))
            }
        return map
    }

    @Test
    fun unconfiguredGeometryFailsFast() {
        assertThrows(LayoutNotCalibratedException::class.java) {
            HandCardRecognizer(HandGeometryProfile.UNCONFIGURED, makeSyntheticTemplates())
        }
    }

    @Test
    fun hsvBucketsAndTemplateMatchPeak() {
        val redHsv = ImageOps.rgbToOpenCvHsv(180, 20, 20)
        assertTrue((redHsv[0] < 8 || redHsv[0] > 165) && redHsv[1] > 90 && redHsv[2] > 60)
        val moonHsv = ImageOps.rgbToOpenCvHsv(220, 180, 40)
        assertTrue(moonHsv[0] in 12..32 && moonHsv[1] > 90 && moonHsv[2] > 60)
        val featherHsv = ImageOps.rgbToOpenCvHsv(40, 180, 70)
        assertTrue(featherHsv[0] in 40..90 && featherHsv[1] > 90 && featherHsv[2] > 60)
        val snowHsv = ImageOps.rgbToOpenCvHsv(40, 120, 220)
        assertTrue(snowHsv[0] in 95..130 && snowHsv[1] > 90 && snowHsv[2] > 60)

        val tpls = makeSyntheticTemplates()
        val aTpl = tpls.getValue(Rank.ACE)[0]
        val padded = ImageOps.padZeroBorder(aTpl.pixels, aTpl.width, aTpl.height, 4)
        val scoreSelf = ImageOps.matchTemplateCcoeffNormedMax(
            padded, aTpl.width + 8, aTpl.height + 8, aTpl.zeroMean, aTpl.norm, aTpl.width, aTpl.height,
        )
        assertTrue(scoreSelf > 0.9999)
    }

    @Test
    fun syntheticLayoutsSelectionAndFalseTopRejection() {
        val tpls = makeSyntheticTemplates()
        val recognizer = HandCardRecognizer(pcGeo, tpls)

        for (n in listOf(8, 9, 10, 11, 12)) {
            recognizer.resetHistory()
            val (flatImg, flatRanks) = makeFrame(tpls, n)
            val before = recognizer.readHand(flatImg)
            assertEquals(flatRanks.map { Card(it, Suit.ROSE) }, before.map { it.card }, "n=$n flat")
            assertFalse(before.any { it.selected })

            for (raised in listOf(emptySet(), setOf(2), setOf(0, 2, n - 1))) {
                val (selImg, selRanks) = makeFrame(tpls, n, raised)
                val after = recognizer.readHand(selImg)
                assertEquals(selRanks.map { Card(it, Suit.ROSE) }, after.map { it.card }, "n=$n raised=$raised")
                assertEquals(raised, after.mapIndexedNotNull { i, c -> if (c.selected) i else null }.toSet())
                assertEquals(raised.map { it + 1 }.toSet(), recognizer.checkedSelection(selImg, after, before))
            }
        }

        // Bright scenery / sleeve above card 4 should be rejected as a false top.
        recognizer.resetHistory()
        val (sleeveImg, sleeveRanks) = makeFrame(tpls, 8)
        val anchors = recognizer.detectCards(sleeveImg)
        fillRect(sleeveImg, anchors[4].left + 52, anchors[4].top - 60, anchors[4].left + 83, anchors[4].top - 40, RgbImage.packRgb(245, 245, 245))
        assertEquals(anchors[4].top - 60, recognizer.detectCards(sleeveImg)[4].top)
        val cleaned = recognizer.readHand(sleeveImg)
        assertEquals(sleeveRanks.map { Card(it, Suit.ROSE) }, cleaned.map { it.card })
        assertFalse(cleaned.any { it.selected })
    }

    @Test
    fun realScreenshotHand11ParityWhenInnerFixturesExist() {
        val repoRoot = listOf(
            File(".inner/silverpalace-auto"),
            File("../.inner/silverpalace-auto"),
        ).firstOrNull { it.isDirectory }
        assumeTrue(repoRoot != null, "Local upstream fixture directory .inner/silverpalace-auto not present")

        val tplDir = File(repoRoot, "templates")
        val beforeFile = File(repoRoot, "tests_data/hand11_before.png")
        val raisedFile = File(repoRoot, "tests_data/hand11_raised.png")
        assumeTrue(tplDir.isDirectory && beforeFile.isFile && raisedFile.isFile, "Missing real test fixtures")

        val templates = loadTemplatesFromDir(tplDir)
        val recognizer = HandCardRecognizer(pcGeo, templates)
        val beforeImg = loadPngAsRgbImage(beforeFile)
        val raisedImg = loadPngAsRgbImage(raisedFile)

        val expectedBefore = listOf(
            "KM" to 569, "JR" to 649, "JF" to 729, "TR" to 809, "TS" to 889, "9M" to 969,
            "9R" to 1050, "7M" to 1130, "7F" to 1210, "4M" to 1290, "3F" to 1370,
        ).map { (code, x) ->
            RecognizedCard(Card.parse(code), 1.0, 1.0, x, 899, false)
        }

        val readBefore = recognizer.readHand(beforeImg)
        assertEquals(expectedBefore.map { it.card }, readBefore.map { it.card })
        assertTrue(readBefore.all { it.rankConf >= 0.8 && it.suitConf >= 0.6 })
        assertEquals(emptySet<Int>(), recognizer.checkedSelection(beforeImg, readBefore, expectedBefore))

        val readRaised = recognizer.readHand(raisedImg)
        assertEquals(setOf(7, 8, 9, 10, 11), recognizer.checkedSelection(raisedImg, readRaised, expectedBefore))
    }

    @Test
    fun mobile2688TemplatesLoadAll13Ranks() {
        val templates = MobileRankTemplates.load2688x1216()
        assertEquals(Rank.RECOG_ORDER.toSet(), templates.keys)
        for ((_, list) in templates) {
            assertTrue(list.isNotEmpty())
            assertEquals(44, list[0].width)
            assertEquals(44, list[0].height)
            assertTrue(list[0].isUsable)
        }
        val recognizer = HandCardRecognizer(HandGeometryProfile.ANDROID_2688x1216, templates)
        assertTrue(recognizer.geometry.calibrated)
    }

    @Test
    fun mobile2688RealScreenshotsRecognizePerfectly() {
        val shotsDir = listOf(
            File(".inner/screenshots"),
            File("../.inner/screenshots"),
        ).firstOrNull { it.isDirectory }
        assumeTrue(shotsDir != null, "Local .inner/screenshots directory not present")

        val recognizer = HandCardRecognizer(HandGeometryProfile.ANDROID_2688x1216, MobileRankTemplates.load2688x1216())
        val flatCases = listOf(
            "05_hand_flat_01.png" to "9M 7F 6R 5F 4S 4F 3R 2F",
            "05_hand_flat_02.png" to "AF KM QS 8S 7M 7F 6R 5F",
            "05_hand_flat_03.png" to "AF KM QR QS JM 5M 4R 2S",
            "05_hand_flat_04.png" to "AF KM KR QR QS JM 3F 2R",
            "05_hand_flat_rank10.png" to "KF QF TM TR 5F 4S 3F 2S",
            "05_hand_10cards_flat.png" to "JS JF TF 9R 8M 8S 8F 6F 5F 3F",
            "r2_hand_01.png" to "AF JS 8M 7R 6R 5M 4R 2S",
            "r2_hand_02.png" to "AS JM 9F 8M 7R 6R 5M 4R",
            "r4_hand.png" to "AF KM QR JS 8F 7F 3F 2S",
            "r4_hand_02.png" to "AF 9R 8F 7F 5S 4M 4F 3F",
            "r5_hand.png" to "AM KF JM JF 8S 6M 6R 5R",
            "r6_hand.png" to "TM 9M 8R 7M 7R 7F 5F 4F",
        )
        for ((name, expectedStr) in flatCases) {
            val file = File(shotsDir, name)
            assumeTrue(file.isFile, "Missing $name")
            recognizer.resetHistory()
            val expected = expectedStr.split(" ").map { Card.parse(it) }
            val actual = recognizer.readHand(loadPngAsRgbImage(file))
            assertEquals(expected, actual.map { it.card }, "Mismatch on $name")
            assertTrue(actual.all { it.rankConf >= 0.80 && it.suitConf >= 0.60 }, "Low conf on $name: $actual")
            assertFalse(actual.any { it.selected }, "Unexpected selection on $name")
        }

        val raisedCases = listOf(
            Triple("05_hand_flat_01.png", "06_hand_raised_1to2.png", setOf(2, 3)),
            Triple("05_hand_flat_01.png", "07_hand_raised_multi.png", setOf(2, 3, 4, 5, 6)),
            Triple("05_hand_10cards_flat.png", "07b_hand_10cards_raised.png", setOf(3, 4, 5, 6)),
        )
        for ((flatName, raisedName, expectedSel) in raisedCases) {
            recognizer.resetHistory()
            val flatImg = loadPngAsRgbImage(File(shotsDir, flatName))
            val raisedImg = loadPngAsRgbImage(File(shotsDir, raisedName))
            val before = recognizer.readHand(flatImg)
            val after = recognizer.readHand(raisedImg)
            assertEquals(expectedSel, after.mapIndexedNotNull { i, c -> if (c.selected) i + 1 else null }.toSet(), "Flag mismatch on $raisedName")
            assertEquals(expectedSel, recognizer.checkedSelection(raisedImg, after, before), "checkedSelection mismatch on $raisedName")
        }
    }

    @Test
    fun handStabilityPollerExitsEarlyOnConsecutiveEmptyFrames() {
        var callsFromEmptySeed = 0
        val seededResult = HandStabilityPoller.poll(
            waitStable = true,
            initialCards = emptyList(),
            maxAttempts = 8,
            sleep = {},
            captureAndRead = {
                callsFromEmptySeed++
                emptyList()
            },
        )
        assertTrue(seededResult.isEmpty())
        assertEquals(1, callsFromEmptySeed)

        var callsWithoutSeed = 0
        val unseededResult = HandStabilityPoller.poll(
            waitStable = true,
            initialCards = null,
            maxAttempts = 8,
            sleep = {},
            captureAndRead = {
                callsWithoutSeed++
                emptyList()
            },
        )
        assertTrue(unseededResult.isEmpty())
        assertEquals(2, callsWithoutSeed)
    }

    @Test
    fun handStabilityPollerWaitsThroughPartialDealUntilStable() {
        val partial = listOf(
            RecognizedCard(Card.parse("9M"), 0.99, 0.99, 500, 900, false),
        )
        val full = listOf(
            RecognizedCard(Card.parse("9M"), 0.99, 0.99, 500, 900, false),
            RecognizedCard(Card.parse("7F"), 0.99, 0.99, 650, 900, false),
        )
        val frames = listOf(emptyList(), partial, full, full)
        var idx = 0
        val result = HandStabilityPoller.poll(
            waitStable = true,
            initialCards = null,
            maxAttempts = 8,
            sleep = {},
            captureAndRead = { frames[idx++] },
        )
        assertEquals(full, result)
        assertEquals(4, idx)
    }

    @Test
    fun mobile2340ProfileUsesResampledTemplates() {
        val geo = HandGeometryProfile.ANDROID_2340x1080
        assertEquals("android-2340x1080", geo.name)
        assertTrue(geo.calibrated)
        assertEquals(2340, geo.frameWidth)
        assertEquals(1080, geo.frameHeight)
        assertEquals(38, geo.glyphWidth)
        assertEquals(39, geo.glyphHeight)

        val templates = MobileRankTemplates.loadScaled(geo.glyphWidth, geo.glyphHeight)
        assertEquals(Rank.RECOG_ORDER.toSet(), templates.keys)
        for ((_, list) in templates) {
            assertEquals(38, list[0].width)
            assertEquals(39, list[0].height)
            assertTrue(list[0].isUsable)
        }
        val recognizer = HandCardRecognizer(geo, templates)
        assertTrue(recognizer.geometry.calibrated)
    }

    @Test
    fun mobile2340ScaledTemplatesStayDistinct() {
        val geo = HandGeometryProfile.ANDROID_2340x1080
        val templates = MobileRankTemplates.loadScaled(geo.glyphWidth, geo.glyphHeight)
        assertEquals(Rank.RECOG_ORDER.size, templates.values.map { it[0].pixels.toList() }.toSet().size)
    }
}
