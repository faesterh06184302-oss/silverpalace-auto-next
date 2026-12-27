package io.github.silverpalace.auto.core.model

import kotlin.math.roundToInt

class LayoutNotCalibratedException(val fieldName: String) :
    IllegalStateException("Layout anchor '$fieldName' is not calibrated yet. Supply mobile screenshots to populate LayoutProfile.")

/**
 * Relative offsets around a shop offer buy button center (x, y).
 */
data class ShopSlotLayout(
    val buyButtons: List<Point>,
    val titleOffsetX: Int,
    val titleOffsetY: Int,
    val titleTolX: Int,
    val titleTolY: Int,
    val rereadRectOffset: Rect,
    val descRectOffset: Rect,
    val emptyRectOffset: Rect,
    val priceCropOffset: Rect,
    val displayedPriceTolY: Int,
    val displayedPriceMergedTolX: Int,
    val displayedPriceSeparateOffsetX: Int,
    val displayedPriceSeparateTolX: Int,
)

/**
 * Left-side held knower list and its sell popup geometry.
 */
data class KnowerListLayout(
    val slotX: Int,
    val labelMaxX: Int,
    val labelMaxY: Int,
    val firstSlotOffsetFromLabelY: Int,
    val validFirstSlotMinY: Int,
    val validFirstSlotMaxY: Int,
    val pitchUpToFive: Int,
    val pitchAboveFive: Int,
    val popupMinX: Int,
    val popupMaxX: Int,
    val popupOffsetYTop: Int,
    val popupOffsetYBottom: Int,
    val sellBtnExpectedX: Int,
    val sellBtnTolX: Int,
    val sellBtnTolY: Int,
    val sellTitleExpectedX: Int,
    val sellTitleTolX: Int,
    val sellTitleOffsetY: Int,
    val sellTitleTolY: Int,
    val sellPriceExpectedX: Int,
    val sellPriceTolX: Int,
    val sellPriceTolY: Int,
    val sellPriceCropOffset: Rect,
    val sellRereadOffset: Rect,
    val sellDescMinX: Int,
    val sellDescMaxX: Int,
    val sellDescLeftEdgeMaxX: Int,
    val sellDescCharWidthPx: Int,
    val sellDescOffsetYTop: Int,
    val sellDescOffsetYBottom: Int,
    val popupDismissPoint: Point,
)

/**
 * Anchor region for matching the `n/m` hand size counter below cards.
 */
data class HandCounterLayout(
    val centerX: Int,
    val tolX: Int,
    val minY: Int,
    val maxY: Int,
)

/**
 * All fixed screen coordinates, ROIs, and UI anchor offsets for Scarlet Gambit (`红藤秘弈`).
 *
 * Production builds start with [UNCONFIGURED] until real mobile screenshots are calibrated.
 * [PC_1080P_REFERENCE] mirrors upstream 1920x1080 PC constants strictly for parity unit tests.
 */
data class LayoutProfile(
    val name: String,
    val referenceWidth: Int? = null,
    val referenceHeight: Int? = null,
    val playButton: Point? = null,
    val discardButton: Point? = null,
    val myScoreRect: Rect? = null,
    val oppScoreRect: Rect? = null,
    val moneyRect: Rect? = null,
    val moneyFallbackRect: Rect? = null,
    val shopNextRoundButton: Point? = null,
    val shopNextRoundTolX: Int? = null,
    val shopNextRoundTolY: Int? = null,
    val shopRerollButton: Point? = null,
    val shopRerollTolX: Int? = null,
    val shopRerollTolY: Int? = null,
    val shopTitleRowYs: List<Int> = emptyList(),
    val shopTitleRowTolY: Int? = null,
    val roundBannerDismiss: Point? = null,
    val victoryDismiss: Point? = null,
    val resetButtonAnchor: Point? = null,
    val resetButtonTolX: Int? = null,
    val resetButtonTolY: Int? = null,
    val menuChallengeButton: Point? = null,
    val menuStartButton: Point? = null,
    val menuRightArrow: Point? = null,
    val menuSettleButton: Point? = null,
    val menuSkipButton: Point? = null,
    val menuCancelButton: Point? = null,
    val menuContinuePoint: Point? = null,
    val rewardMinusButton: Point? = null,
    val rewardPlusButton: Point? = null,
    val rewardCountRect: Rect? = null,
    val staminaMinX: Int? = null,
    val staminaMaxY: Int? = null,
    val handCounter: HandCounterLayout? = null,
    val shopSlots: ShopSlotLayout? = null,
    val knowerList: KnowerListLayout? = null,
    val myScoreAnchorMaxX: Int = 1700,
    val myScoreAnchorMaxY: Int = 200,
    val myScoreAnchorDeltaMaxX: Int = 200,
    val raisedCardTapOffsetY: Int = 60,
    val uidCornerMaxX: Int = 420,
    val uidCornerMinY: Int = 1035,
) {
    fun requirePoint(value: Point?, fieldName: String): Point =
        value ?: throw LayoutNotCalibratedException(fieldName)

    fun requireRect(value: Rect?, fieldName: String): Rect =
        value ?: throw LayoutNotCalibratedException(fieldName)

    fun <T> requireValue(value: T?, fieldName: String): T =
        value ?: throw LayoutNotCalibratedException(fieldName)

    /**
     * Resamples every pixel anchor, offset and tolerance from this profile's reference frame to
     * [width]x[height]. X quantities scale by width and Y quantities by height, so the derived
     * profile fills the target screen exactly at the corners while keeping proportional tolerances.
     */
    fun scaledTo(width: Int, height: Int, name: String = "android-${width}x$height"): LayoutProfile {
        val refW = requireNotNull(referenceWidth) { "LayoutProfile '$name' has no referenceWidth" }
        val refH = requireNotNull(referenceHeight) { "LayoutProfile '$name' has no referenceHeight" }
        require(refW > 0 && refH > 0) { "LayoutProfile '$name' has invalid reference ${refW}x$refH" }
        val sx = width.toDouble() / refW
        val sy = height.toDouble() / refH
        fun ix(v: Int?): Int? = v?.let { (it * sx).toIntRounded() }
        fun iy(v: Int?): Int? = v?.let { (it * sy).toIntRounded() }
        fun pt(p: Point?): Point? = p?.let { Point(ix(it.x)!!, iy(it.y)!!) }
        fun rt(r: Rect?): Rect? = r?.let { Rect(ix(it.left)!!, iy(it.top)!!, ix(it.right)!!, iy(it.bottom)!!) }
        fun slotLayout(s: ShopSlotLayout?) = s?.let {
            ShopSlotLayout(
                buyButtons = it.buyButtons.map { p -> Point(ix(p.x)!!, iy(p.y)!!) },
                titleOffsetX = ix(it.titleOffsetX)!!,
                titleOffsetY = iy(it.titleOffsetY)!!,
                titleTolX = ix(it.titleTolX)!!,
                titleTolY = iy(it.titleTolY)!!,
                rereadRectOffset = rt(it.rereadRectOffset)!!,
                descRectOffset = rt(it.descRectOffset)!!,
                emptyRectOffset = rt(it.emptyRectOffset)!!,
                priceCropOffset = rt(it.priceCropOffset)!!,
                displayedPriceTolY = iy(it.displayedPriceTolY)!!,
                displayedPriceMergedTolX = ix(it.displayedPriceMergedTolX)!!,
                displayedPriceSeparateOffsetX = ix(it.displayedPriceSeparateOffsetX)!!,
                displayedPriceSeparateTolX = ix(it.displayedPriceSeparateTolX)!!,
            )
        }
        fun knowerLayout(k: KnowerListLayout?) = k?.let {
            KnowerListLayout(
                slotX = ix(it.slotX)!!,
                labelMaxX = ix(it.labelMaxX)!!,
                labelMaxY = iy(it.labelMaxY)!!,
                firstSlotOffsetFromLabelY = iy(it.firstSlotOffsetFromLabelY)!!,
                validFirstSlotMinY = iy(it.validFirstSlotMinY)!!,
                validFirstSlotMaxY = iy(it.validFirstSlotMaxY)!!,
                pitchUpToFive = iy(it.pitchUpToFive)!!,
                pitchAboveFive = iy(it.pitchAboveFive)!!,
                popupMinX = ix(it.popupMinX)!!,
                popupMaxX = ix(it.popupMaxX)!!,
                popupOffsetYTop = iy(it.popupOffsetYTop)!!,
                popupOffsetYBottom = iy(it.popupOffsetYBottom)!!,
                sellBtnExpectedX = ix(it.sellBtnExpectedX)!!,
                sellBtnTolX = ix(it.sellBtnTolX)!!,
                sellBtnTolY = iy(it.sellBtnTolY)!!,
                sellTitleExpectedX = ix(it.sellTitleExpectedX)!!,
                sellTitleTolX = ix(it.sellTitleTolX)!!,
                sellTitleOffsetY = iy(it.sellTitleOffsetY)!!,
                sellTitleTolY = iy(it.sellTitleTolY)!!,
                sellPriceExpectedX = ix(it.sellPriceExpectedX)!!,
                sellPriceTolX = ix(it.sellPriceTolX)!!,
                sellPriceTolY = iy(it.sellPriceTolY)!!,
                sellPriceCropOffset = rt(it.sellPriceCropOffset)!!,
                sellRereadOffset = rt(it.sellRereadOffset)!!,
                sellDescMinX = ix(it.sellDescMinX)!!,
                sellDescMaxX = ix(it.sellDescMaxX)!!,
                sellDescLeftEdgeMaxX = ix(it.sellDescLeftEdgeMaxX)!!,
                sellDescCharWidthPx = ix(it.sellDescCharWidthPx)!!,
                sellDescOffsetYTop = iy(it.sellDescOffsetYTop)!!,
                sellDescOffsetYBottom = iy(it.sellDescOffsetYBottom)!!,
                popupDismissPoint = pt(it.popupDismissPoint)!!,
            )
        }
        fun handCounterLayout(h: HandCounterLayout?) = h?.let {
            HandCounterLayout(
                centerX = ix(it.centerX)!!,
                tolX = ix(it.tolX)!!,
                minY = iy(it.minY)!!,
                maxY = iy(it.maxY)!!,
            )
        }
        return LayoutProfile(
            name = name,
            referenceWidth = width,
            referenceHeight = height,
            playButton = pt(playButton),
            discardButton = pt(discardButton),
            myScoreRect = rt(myScoreRect),
            oppScoreRect = rt(oppScoreRect),
            moneyRect = rt(moneyRect),
            moneyFallbackRect = rt(moneyFallbackRect),
            shopNextRoundButton = pt(shopNextRoundButton),
            shopNextRoundTolX = ix(shopNextRoundTolX),
            shopNextRoundTolY = iy(shopNextRoundTolY),
            shopRerollButton = pt(shopRerollButton),
            shopRerollTolX = ix(shopRerollTolX),
            shopRerollTolY = iy(shopRerollTolY),
            shopTitleRowYs = shopTitleRowYs.map { iy(it)!! },
            shopTitleRowTolY = iy(shopTitleRowTolY),
            roundBannerDismiss = pt(roundBannerDismiss),
            victoryDismiss = pt(victoryDismiss),
            resetButtonAnchor = pt(resetButtonAnchor),
            resetButtonTolX = ix(resetButtonTolX),
            resetButtonTolY = iy(resetButtonTolY),
            menuChallengeButton = pt(menuChallengeButton),
            menuStartButton = pt(menuStartButton),
            menuRightArrow = pt(menuRightArrow),
            menuSettleButton = pt(menuSettleButton),
            menuSkipButton = pt(menuSkipButton),
            menuCancelButton = pt(menuCancelButton),
            menuContinuePoint = pt(menuContinuePoint),
            rewardMinusButton = pt(rewardMinusButton),
            rewardPlusButton = pt(rewardPlusButton),
            rewardCountRect = rt(rewardCountRect),
            staminaMinX = ix(staminaMinX),
            staminaMaxY = iy(staminaMaxY),
            handCounter = handCounterLayout(handCounter),
            shopSlots = slotLayout(shopSlots),
            knowerList = knowerLayout(knowerList),
            myScoreAnchorMaxX = ix(myScoreAnchorMaxX)!!,
            myScoreAnchorMaxY = iy(myScoreAnchorMaxY)!!,
            myScoreAnchorDeltaMaxX = ix(myScoreAnchorDeltaMaxX)!!,
            raisedCardTapOffsetY = iy(raisedCardTapOffsetY)!!,
            uidCornerMaxX = ix(uidCornerMaxX)!!,
            uidCornerMinY = iy(uidCornerMinY)!!,
        )
    }

    private fun Double.toIntRounded(): Int = roundToInt()

    companion object {
        /** Default mobile profile with every fixed coordinate intentionally left blank. */
        val UNCONFIGURED = LayoutProfile(name = "android-unconfigured")

        /** Upstream 1920x1080 PC reference layout for unit-test parity only. */
        val PC_1080P_REFERENCE = LayoutProfile(
            name = "pc-1920x1080-reference",
            referenceWidth = 1920,
            referenceHeight = 1080,
            playButton = Point(1227, 692),
            discardButton = Point(692, 692),
            myScoreRect = Rect(1576, 137, 1656, 177),
            oppScoreRect = Rect(1803, 137, 1900, 177),
            moneyRect = Rect(330, 38, 430, 92),
            moneyFallbackRect = Rect(342, 38, 420, 88),
            shopNextRoundButton = Point(1203, 967),
            shopNextRoundTolX = 25,
            shopNextRoundTolY = 20,
            shopRerollButton = Point(748, 967),
            shopRerollTolX = 25,
            shopRerollTolY = 25,
            shopTitleRowYs = listOf(309, 531),
            shopTitleRowTolY = 10,
            roundBannerDismiss = Point(960, 300),
            victoryDismiss = Point(960, 250),
            resetButtonAnchor = Point(350, 810),
            resetButtonTolX = 65,
            resetButtonTolY = 40,
            menuChallengeButton = Point(1680, 950),
            menuStartButton = Point(1666, 986),
            menuRightArrow = Point(1844, 530),
            menuSettleButton = Point(699, 969),
            menuSkipButton = Point(706, 989),
            menuCancelButton = Point(788, 763),
            menuContinuePoint = Point(960, 900),
            staminaMinX = 1480,
            staminaMaxY = 130,
            handCounter = HandCounterLayout(
                centerX = 965,
                tolX = 80,
                minY = 980,
                maxY = 1030,
            ),
            shopSlots = ShopSlotLayout(
                buyButtons = listOf(
                    Point(857, 476),
                    Point(1397, 476),
                    Point(857, 698),
                    Point(1397, 698),
                ),
                titleOffsetX = -211,
                titleOffsetY = -167,
                titleTolX = 55,
                titleTolY = 12,
                rereadRectOffset = Rect(-290, -182, -130, -152),
                descRectOffset = Rect(-294, -150, 80, -42),
                emptyRectOffset = Rect(-340, -205, 95, 25),
                priceCropOffset = Rect(-36, -12, -5, 12),
                displayedPriceTolY = 12,
                displayedPriceMergedTolX = 20,
                displayedPriceSeparateOffsetX = -22,
                displayedPriceSeparateTolX = 14,
            ),
            knowerList = KnowerListLayout(
                slotX = 340,
                labelMaxX = 500,
                labelMaxY = 400,
                firstSlotOffsetFromLabelY = 48,
                validFirstSlotMinY = 245,
                validFirstSlotMaxY = 310,
                pitchUpToFive = 63,
                pitchAboveFive = 55,
                popupMinX = 400,
                popupMaxX = 610,
                popupOffsetYTop = -75,
                popupOffsetYBottom = 230,
                sellBtnExpectedX = 511,
                sellBtnTolX = 24,
                sellBtnTolY = 26,
                sellTitleExpectedX = 548,
                sellTitleTolX = 40,
                sellTitleOffsetY = 43,
                sellTitleTolY = 13,
                sellPriceExpectedX = 442,
                sellPriceTolX = 20,
                sellPriceTolY = 18,
                sellPriceCropOffset = Rect(-84, -14, -52, 14),
                sellRereadOffset = Rect(-20, 26, 90, 60),
                sellDescMinX = 430,
                sellDescMaxX = 630,
                sellDescLeftEdgeMaxX = 500,
                sellDescCharWidthPx = 9,
                sellDescOffsetYTop = 75,
                sellDescOffsetYBottom = 200,
                popupDismissPoint = Point(1700, 160),
            ),
        )

        /**
         * Calibrated mobile layout for nubia NX741J (2688x1216 landscape, zero display cutout).
         * Refined directly against real PP-OCRv6 bounding boxes from captured screenshots.
         */
        val ANDROID_2688x1216 = LayoutProfile(
            name = "android-2688x1216",
            referenceWidth = 2688,
            referenceHeight = 1216,
            playButton = Point(1720, 675),
            discardButton = Point(985, 675),
            myScoreRect = Rect(2080, 175, 2280, 230),
            oppScoreRect = Rect(2390, 175, 2595, 230),
            moneyRect = Rect(532, 42, 650, 92),
            moneyFallbackRect = Rect(535, 42, 640, 90),
            shopNextRoundButton = Point(1689, 1090),
            shopNextRoundTolX = 60,
            shopNextRoundTolY = 35,
            shopRerollButton = Point(1047, 1092),
            shopRerollTolX = 60,
            shopRerollTolY = 35,
            shopTitleRowYs = listOf(280, 590),
            shopTitleRowTolY = 25,
            roundBannerDismiss = Point(1344, 300),
            victoryDismiss = Point(1344, 300),
            resetButtonAnchor = Point(490, 870),
            resetButtonTolX = 95,
            resetButtonTolY = 50,
            menuChallengeButton = Point(2285, 1065),
            menuStartButton = Point(2285, 1118),
            menuRightArrow = Point(2535, 608),
            menuSettleButton = Point(995, 1118),
            menuSkipButton = Point(865, 1118),
            menuCancelButton = null, // Refill popup screenshot pending; CampaignEngine finds "取消" via OCR.
            menuContinuePoint = Point(1344, 600),
            rewardMinusButton = Point(1116, 594),
            rewardPlusButton = Point(1585, 595),
            rewardCountRect = Rect(1220, 660, 1470, 750),
            staminaMinX = 2150,
            staminaMaxY = 140,
            myScoreAnchorMaxX = 2350,
            myScoreAnchorMaxY = 260,
            myScoreAnchorDeltaMaxX = 220,
            raisedCardTapOffsetY = 93,
            uidCornerMaxX = 480,
            uidCornerMinY = 1140,
            handCounter = HandCounterLayout(
                centerX = 1344,
                tolX = 120,
                minY = 1115,
                maxY = 1185,
            ),
            shopSlots = ShopSlotLayout(
                buyButtons = listOf(
                    Point(1210, 526),
                    Point(1971, 526),
                    Point(1210, 840),
                    Point(1971, 840),
                ),
                titleOffsetX = -310,
                titleOffsetY = -236,
                titleTolX = 110,
                titleTolY = 25,
                rereadRectOffset = Rect(-400, -265, -190, -210),
                descRectOffset = Rect(-405, -215, 120, -60),
                emptyRectOffset = Rect(-480, -300, 130, 35),
                priceCropOffset = Rect(-68, -18, -20, 20),
                displayedPriceTolY = 20,
                displayedPriceMergedTolX = 55,
                displayedPriceSeparateOffsetX = -55,
                displayedPriceSeparateTolX = 35,
            ),
            knowerList = KnowerListLayout(
                slotX = 480,
                labelMaxX = 680,
                labelMaxY = 240,
                firstSlotOffsetFromLabelY = 85,
                validFirstSlotMinY = 200,
                validFirstSlotMaxY = 300,
                pitchUpToFive = 90,
                pitchAboveFive = 76,
                popupMinX = 550,
                popupMaxX = 960,
                popupOffsetYTop = -70,
                popupOffsetYBottom = 290,
                sellBtnExpectedX = 713,
                sellBtnTolX = 60,
                sellBtnTolY = 40,
                sellTitleExpectedX = 764,
                sellTitleTolX = 80,
                sellTitleOffsetY = 60,
                sellTitleTolY = 22,
                sellPriceExpectedX = 601,
                sellPriceTolX = 45,
                sellPriceTolY = 30,
                sellPriceCropOffset = Rect(-145, -22, -75, 22),
                sellRereadOffset = Rect(-50, 35, 150, 82),
                sellDescMinX = 560,
                sellDescMaxX = 950,
                sellDescLeftEdgeMaxX = 700,
                sellDescCharWidthPx = 14,
                sellDescOffsetYTop = 100,
                sellDescOffsetYBottom = 260,
                popupDismissPoint = Point(2300, 200),
            ),
        )

        /**
         * HONOR NTH-AN00 (2340x1080 landscape: 1080x2340 portrait @ 480dpi), derived from the
         * calibrated [ANDROID_2688x1216] anchors by proportional resampling.
         */
        val ANDROID_2340x1080 = ANDROID_2688x1216.scaledTo(2340, 1080).copy(
            // Measured on 2340x1080 screenshots: the wallet digits sit at x 549..577 (shop) and
            // 597..621 (hand), so the proportionally scaled (463..566) rect clipped the second
            // digit (79 -> 7) and produced "交易待核实" on every purchase.
            moneyRect = Rect(530, 25, 670, 95),
            moneyFallbackRect = Rect(540, 35, 640, 85),
        )
    }
}
