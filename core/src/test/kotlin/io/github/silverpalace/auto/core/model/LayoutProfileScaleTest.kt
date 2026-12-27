package io.github.silverpalace.auto.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.math.roundToInt

class LayoutProfileScaleTest {
    private val src = LayoutProfile.ANDROID_2688x1216
    private val dst = LayoutProfile.ANDROID_2340x1080

    private fun sx(v: Int): Int = (v * 2340.0 / 2688.0).roundToInt()
    private fun sy(v: Int): Int = (v * 1080.0 / 1216.0).roundToInt()

    @Test
    fun derivedProfileTargetsHonorResolution() {
        assertEquals(2340, dst.referenceWidth)
        assertEquals(1080, dst.referenceHeight)
        assertEquals("android-2340x1080", dst.name)
    }

    @Test
    fun anchorsAndTolerancesScalePerAxis() {
        val srcPlay = src.playButton!!
        assertEquals(Point(sx(srcPlay.x), sy(srcPlay.y)), dst.playButton)
        val srcDiscard = src.discardButton!!
        assertEquals(Point(sx(srcDiscard.x), sy(srcDiscard.y)), dst.discardButton)
        val sr = src.myScoreRect!!
        assertEquals(Rect(sx(sr.left), sy(sr.top), sx(sr.right), sy(sr.bottom)), dst.myScoreRect)
        assertEquals(sx(src.shopNextRoundTolX!!), dst.shopNextRoundTolX)
        assertEquals(sy(src.resetButtonTolY!!), dst.resetButtonTolY)
        assertEquals(src.shopTitleRowYs.map(::sy), dst.shopTitleRowYs)
        assertEquals(sx(src.uidCornerMaxX), dst.uidCornerMaxX)
        assertEquals(sy(src.uidCornerMinY), dst.uidCornerMinY)
        assertEquals(sy(src.raisedCardTapOffsetY), dst.raisedCardTapOffsetY)
        assertEquals(sx(src.staminaMinX!!), dst.staminaMinX)
        assertEquals(sy(src.staminaMaxY!!), dst.staminaMaxY)
        assertNull(dst.menuCancelButton)
    }

    @Test
    fun nestedOffsetLayoutsScaleWithTheirSlots() {
        val hs = src.shopSlots!!
        val hd = dst.shopSlots!!
        assertEquals(hs.buyButtons.map { Point(sx(it.x), sy(it.y)) }, hd.buyButtons)
        assertEquals(sx(hs.titleOffsetX), hd.titleOffsetX)
        assertEquals(sy(hs.titleOffsetY), hd.titleOffsetY)
        val price = hs.priceCropOffset
        assertEquals(
            Rect(sx(price.left), sy(price.top), sx(price.right), sy(price.bottom)),
            hd.priceCropOffset,
        )
        assertEquals(sx(hs.displayedPriceSeparateOffsetX), hd.displayedPriceSeparateOffsetX)
        assertEquals(sy(hs.displayedPriceTolY), hd.displayedPriceTolY)

        val ks = src.knowerList!!
        val kd = dst.knowerList!!
        assertEquals(sx(ks.sellBtnExpectedX), kd.sellBtnExpectedX)
        assertEquals(sy(ks.sellBtnTolY), kd.sellBtnTolY)
        assertEquals(sx(ks.sellDescCharWidthPx), kd.sellDescCharWidthPx)
        assertEquals(sy(ks.sellDescOffsetYBottom), kd.sellDescOffsetYBottom)
        assertEquals(sx(ks.popupDismissPoint.x), kd.popupDismissPoint.x)
        assertEquals(sy(ks.popupDismissPoint.y), kd.popupDismissPoint.y)

        val cs = src.handCounter!!
        val cd = dst.handCounter!!
        assertEquals(sx(cs.centerX), cd.centerX)
        assertEquals(sx(cs.tolX), cd.tolX)
        assertEquals(sy(cs.minY), cd.minY)
        assertEquals(sy(cs.maxY), cd.maxY)
    }

    @Test
    fun anchorsStayInsideTheScaledFrame() {
        val w = dst.referenceWidth!!
        val h = dst.referenceHeight!!
        for (p in listOfNotNull(
            dst.playButton, dst.discardButton, dst.menuChallengeButton, dst.menuStartButton,
            dst.rewardPlusButton, dst.roundBannerDismiss, dst.popupDismiss()
        )) {
            assert(p.x in 0 until w && p.y in 0 until h) { "Anchor $p outside ${w}x$h" }
        }
        assert(dst.uidCornerMaxX in 0..w)
        assert(dst.uidCornerMinY in 0..h)
    }

    private fun LayoutProfile.popupDismiss(): Point? = knowerList?.popupDismissPoint
}
