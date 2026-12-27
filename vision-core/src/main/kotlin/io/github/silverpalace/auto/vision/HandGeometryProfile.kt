package io.github.silverpalace.auto.vision

import io.github.silverpalace.auto.core.model.LayoutNotCalibratedException
import kotlin.math.roundToInt

/**
 * Hand-card tray geometry parameters for [HandCardRecognizer].
 *
 * Production builds start with [UNCONFIGURED] until real mobile screenshots are measured.
 * [PC_1080P_REFERENCE] matches upstream `recog.py` 1920x1080 constants for parity tests only.
 */
data class HandGeometryProfile(
    val name: String,
    val calibrated: Boolean,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val bandStartY: Int = 0,
    val bandSearchHeight: Int = 0,
    val searchLeftX: Int = 0,
    val searchRightX: Int = 0,
    val whiteThreshold: Int = 215,
    val bodyWhiteThreshold: Int = 200,
    val colWhiteMinPixels: Int = 60,
    val cardWidth: Int = 0,
    val spanSlackPx: Int = 10,
    val topMarginOffsetXStart: Int = 0,
    val topMarginOffsetXEnd: Int = 0,
    val topMarginRowRatio: Double = 0.8,
    val topMarginRunRows: Int = 4,
    val bodyCheckHeight: Int = 0,
    val bodyCheckOffsetXStart: Int = 0,
    val bodyCheckOffsetXEnd: Int = 0,
    val bodyCheckRatio: Double = 0.5,
    val defaultTopY: Int = 0,
    val cardCenterOffsetY: Int = 0,
    val glyphOffsetX: Int = 0,
    val glyphOffsetY: Int = 0,
    val glyphHeight: Int = 0,
    val glyphWidth: Int = 0,
    val glyphInkThreshold: Int = 110,
    val glyphPadPx: Int = 4,
    val suitOffsetX: Int = 0,
    val suitOffsetY: Int = 0,
    val suitWidth: Int = 0,
    val suitHeight: Int = 0,
    val suitMinSaturation: Int = 90,
    val suitMinValue: Int = 60,
    val raisedDeltaPx: Int = 15,
    val raisedRowTopY: Int = 790,
    val flatRowMinY: Int = 803,
    val flatRowMaxY: Int = 814,
    val raisedCornerWidth: Int = 0,
    val raisedCornerHeight: Int = 0,
    val resizedCornerWidth: Int = 0,
    val resizedCornerHeight: Int = 0,
    val raisedCenterShiftX: Int = 8,
    val raisedCenterMaxShiftX: Int = 12,
    val raisedFallbackOffsetY: Int = 67,
    val raisedActionButtonGap: Int = 90,
    val edgeStripOffsetYStart: Int = 56,
    val edgeStripOffsetYEnd: Int = 64,
    val edgeStripOffsetXStart: Int = -10,
    val edgeStripOffsetXEnd: Int = 20,
    val edgeStripWidth: Int = 30,
    val edgeStripHeight: Int = 8,
    val stationaryEdgeOffsetYStart: Int = -48,
    val stationaryEdgeOffsetYEnd: Int = 35,
    val stationaryEdgeOffsetXStart: Int = -10,
    val stationaryEdgeOffsetXEnd: Int = 18,
    val whiteTopCheckOffsetX: Int = 8,
    val whiteTopCheckWidth: Int = 75,
    val whiteTopCheckHeight: Int = 40,
    val tightPitchThreshold: Int = 100,
) {
    fun requireCalibrated() {
        if (!calibrated) {
            throw LayoutNotCalibratedException("HandGeometryProfile ($name)")
        }
    }

    /**
     * Resamples this profile from its calibrated frame to [width]x[height]. Pixel offsets and
     * sizes scale per axis; colour and ratio thresholds are kept as measured on the source frame.
     * Rank glyph templates must be resampled to the resulting `glyphWidth` x `glyphHeight`.
     */
    fun scaledTo(width: Int, height: Int, name: String = "android-${width}x$height"): HandGeometryProfile {
        require(frameWidth > 0 && frameHeight > 0) { "HandGeometryProfile '$name' has no reference frame" }
        val sx = width.toDouble() / frameWidth
        val sy = height.toDouble() / frameHeight
        fun ix(v: Int): Int = (v * sx).toIntRounded()
        fun iy(v: Int): Int = (v * sy).toIntRounded()
        return HandGeometryProfile(
            name = name,
            calibrated = calibrated,
            frameWidth = width,
            frameHeight = height,
            bandStartY = iy(bandStartY),
            bandSearchHeight = iy(bandSearchHeight),
            searchLeftX = ix(searchLeftX),
            searchRightX = ix(searchRightX),
            whiteThreshold = whiteThreshold,
            bodyWhiteThreshold = bodyWhiteThreshold,
            colWhiteMinPixels = iy(colWhiteMinPixels),
            cardWidth = ix(cardWidth),
            spanSlackPx = ix(spanSlackPx),
            topMarginOffsetXStart = ix(topMarginOffsetXStart),
            topMarginOffsetXEnd = ix(topMarginOffsetXEnd),
            topMarginRowRatio = topMarginRowRatio,
            topMarginRunRows = iy(topMarginRunRows),
            bodyCheckHeight = iy(bodyCheckHeight),
            bodyCheckOffsetXStart = ix(bodyCheckOffsetXStart),
            bodyCheckOffsetXEnd = ix(bodyCheckOffsetXEnd),
            bodyCheckRatio = bodyCheckRatio,
            defaultTopY = iy(defaultTopY),
            cardCenterOffsetY = iy(cardCenterOffsetY),
            glyphOffsetX = ix(glyphOffsetX),
            glyphOffsetY = iy(glyphOffsetY),
            glyphHeight = iy(glyphHeight),
            glyphWidth = ix(glyphWidth),
            glyphInkThreshold = glyphInkThreshold,
            glyphPadPx = iy(glyphPadPx),
            suitOffsetX = ix(suitOffsetX),
            suitOffsetY = iy(suitOffsetY),
            suitWidth = ix(suitWidth),
            suitHeight = iy(suitHeight),
            suitMinSaturation = suitMinSaturation,
            suitMinValue = suitMinValue,
            raisedDeltaPx = iy(raisedDeltaPx),
            raisedRowTopY = iy(raisedRowTopY),
            flatRowMinY = iy(flatRowMinY),
            flatRowMaxY = iy(flatRowMaxY),
            raisedCornerWidth = ix(raisedCornerWidth),
            raisedCornerHeight = iy(raisedCornerHeight),
            resizedCornerWidth = ix(resizedCornerWidth),
            resizedCornerHeight = iy(resizedCornerHeight),
            raisedCenterShiftX = ix(raisedCenterShiftX),
            raisedCenterMaxShiftX = ix(raisedCenterMaxShiftX),
            raisedFallbackOffsetY = iy(raisedFallbackOffsetY),
            raisedActionButtonGap = iy(raisedActionButtonGap),
            edgeStripOffsetYStart = iy(edgeStripOffsetYStart),
            edgeStripOffsetYEnd = iy(edgeStripOffsetYEnd),
            edgeStripOffsetXStart = ix(edgeStripOffsetXStart),
            edgeStripOffsetXEnd = ix(edgeStripOffsetXEnd),
            edgeStripWidth = ix(edgeStripWidth),
            edgeStripHeight = iy(edgeStripHeight),
            stationaryEdgeOffsetYStart = iy(stationaryEdgeOffsetYStart),
            stationaryEdgeOffsetYEnd = iy(stationaryEdgeOffsetYEnd),
            stationaryEdgeOffsetXStart = ix(stationaryEdgeOffsetXStart),
            stationaryEdgeOffsetXEnd = ix(stationaryEdgeOffsetXEnd),
            whiteTopCheckOffsetX = ix(whiteTopCheckOffsetX),
            whiteTopCheckWidth = ix(whiteTopCheckWidth),
            whiteTopCheckHeight = iy(whiteTopCheckHeight),
            tightPitchThreshold = ix(tightPitchThreshold),
        )
    }

    private fun Double.toIntRounded(): Int = roundToInt()

    companion object {
        val UNCONFIGURED = HandGeometryProfile(name = "android-unconfigured", calibrated = false)

        val PC_1080P_REFERENCE = HandGeometryProfile(
            name = "pc-1920x1080-reference",
            calibrated = true,
            frameWidth = 1920,
            frameHeight = 1080,
            bandStartY = 650,
            bandSearchHeight = 350,
            searchLeftX = 300,
            searchRightX = 1700,
            whiteThreshold = 215,
            bodyWhiteThreshold = 200,
            colWhiteMinPixels = 60,
            cardWidth = 110,
            spanSlackPx = 10,
            topMarginOffsetXStart = 52,
            topMarginOffsetXEnd = 83,
            topMarginRowRatio = 0.8,
            topMarginRunRows = 4,
            bodyCheckHeight = 150,
            bodyCheckOffsetXStart = 8,
            bodyCheckOffsetXEnd = 100,
            bodyCheckRatio = 0.5,
            defaultTopY = 808,
            cardCenterOffsetY = 90,
            glyphOffsetX = 6,
            glyphOffsetY = 6,
            glyphHeight = 40,
            glyphWidth = 36,
            glyphInkThreshold = 110,
            glyphPadPx = 4,
            suitOffsetX = 12,
            suitOffsetY = 50,
            suitWidth = 86,
            suitHeight = 85,
            raisedDeltaPx = 15,
            raisedRowTopY = 790,
            flatRowMinY = 803,
            flatRowMaxY = 814,
            raisedCornerWidth = 52,
            raisedCornerHeight = 55,
            resizedCornerWidth = 46,
            resizedCornerHeight = 48,
            raisedCenterShiftX = 8,
            raisedFallbackOffsetY = 67,
            raisedActionButtonGap = 90,
            edgeStripOffsetYStart = 56,
            edgeStripOffsetYEnd = 64,
            edgeStripOffsetXStart = -10,
            edgeStripOffsetXEnd = 20,
            stationaryEdgeOffsetYStart = -48,
            stationaryEdgeOffsetYEnd = 35,
            stationaryEdgeOffsetXStart = -10,
            stationaryEdgeOffsetXEnd = 18,
            tightPitchThreshold = 100,
        )

        /** Calibrated mobile profile for nubia NX741J (2688x1216 landscape, zero display cutout). */
        val ANDROID_2688x1216 = HandGeometryProfile(
            name = "android-2688x1216",
            calibrated = true,
            frameWidth = 2688,
            frameHeight = 1216,
            bandStartY = 700,
            bandSearchHeight = 430,
            searchLeftX = 550,
            searchRightX = 2150,
            whiteThreshold = 215,
            bodyWhiteThreshold = 200,
            colWhiteMinPixels = 70,
            cardWidth = 155,
            spanSlackPx = 14,
            topMarginOffsetXStart = 55,
            topMarginOffsetXEnd = 100,
            topMarginRowRatio = 0.8,
            topMarginRunRows = 4,
            bodyCheckHeight = 180,
            bodyCheckOffsetXStart = 10,
            bodyCheckOffsetXEnd = 135,
            bodyCheckRatio = 0.5,
            defaultTopY = 867,
            cardCenterOffsetY = 120,
            glyphOffsetX = 6,
            glyphOffsetY = 6,
            glyphHeight = 44,
            glyphWidth = 44,
            glyphInkThreshold = 110,
            glyphPadPx = 5,
            suitOffsetX = 16,
            suitOffsetY = 68,
            suitWidth = 96,
            suitHeight = 114,
            suitMinSaturation = 60,
            suitMinValue = 50,
            raisedDeltaPx = 25,
            raisedRowTopY = 820,
            flatRowMinY = 860,
            flatRowMaxY = 875,
            raisedCornerWidth = 63,
            raisedCornerHeight = 63,
            resizedCornerWidth = 56,
            resizedCornerHeight = 56,
            raisedCenterShiftX = 9,
            raisedCenterMaxShiftX = 15,
            raisedFallbackOffsetY = 93,
            raisedActionButtonGap = 120,
            edgeStripOffsetYStart = 78,
            edgeStripOffsetYEnd = 90,
            edgeStripOffsetXStart = -15,
            edgeStripOffsetXEnd = 15,
            edgeStripWidth = 30,
            edgeStripHeight = 12,
            stationaryEdgeOffsetYStart = -60,
            stationaryEdgeOffsetYEnd = 45,
            stationaryEdgeOffsetXStart = -15,
            stationaryEdgeOffsetXEnd = 15,
            whiteTopCheckOffsetX = 10,
            whiteTopCheckWidth = 100,
            whiteTopCheckHeight = 50,
            tightPitchThreshold = 140,
        )

        /**
         * HONOR NTH-AN00 (2340x1080 landscape), derived from [ANDROID_2688x1216] by proportional
         * resampling. Glyph templates for this profile are resampled to `glyphWidth` x `glyphHeight`.
         *
         * `cardWidth` is set to the measured flat-hand pitch (139 px) instead of the visual card
         * width (135 px): at 2340 px the 8-card hand is laid out edge-to-edge with ~4 px gaps, so
         * span/cardWidth must round to 8. With 135 the slack check would add a 9th card and every
         * anchor after the first would land between cards.
         */
        val ANDROID_2340x1080 = ANDROID_2688x1216.scaledTo(2340, 1080).copy(cardWidth = 139)
    }
}
