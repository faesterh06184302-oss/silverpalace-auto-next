package io.github.silverpalace.auto.driver.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.github.silverpalace.auto.core.flow.ScreenOcrPort
import io.github.silverpalace.auto.core.model.OcrLine
import io.github.silverpalace.auto.core.model.Point
import io.github.silverpalace.auto.core.model.Rect
import io.github.silverpalace.auto.vision.ImageOps
import io.github.silverpalace.auto.vision.RgbImage
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lazy-loaded ONNX Runtime (`1.27.0+`) PP-OCRv6 small inference engine implementing [ScreenOcrPort].
 *
 * Models are auto-extracted from bundled APK assets via [PpOcrV6ModelStore] into
 * `filesDir/models/ppocrv6/` and loaded on demand:
 * - `det.onnx` (DBNet text detector)
 * - `rec.onnx` (SVTR_LCNet + CTC recognizer)
 * - `ppocrv6_dict.txt` (character dictionary)
 *
 * Preprocessing matches upstream `onnxocr-ppocrv6` (BGR channel order, DBNet unclip expansion,
 * and right-padded width >= 320 for recognition). Uses direct off-heap [FloatBuffer] reuse and skips
 * DBNet on small numeric/price crops via [recognizeCropOnly] for fast mobile inference and low GC churn.
 */
class PpOcrV6Engine(
    private val modelDir: File,
    private val frameProvider: () -> RgbImage?,
    private val detLimitSideLen: Int = 1280,
    private val detThreshold: Float = 0.3f,
    private val boxScoreThreshold: Float = 0.5f,
    private val detUnclipRatio: Float = 1.6f,
    private val dropScore: Float = 0.5f,
    private val intraOpThreads: Int = 2,
) : ScreenOcrPort, Closeable {
    private var env: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var dictionary: List<String> = emptyList()
    private var detInputName: String = "x"
    private var recInputName: String = "x"

    private var detBuffer: FloatBuffer? = null
    private var recBuffer: FloatBuffer? = null
    private var recBatchBuffer: FloatBuffer? = null

    fun hasModels(): Boolean =
        File(modelDir, DET_FILE).isFile &&
            File(modelDir, REC_FILE).isFile &&
            File(modelDir, DICT_FILE).isFile

    @Synchronized
    private fun ensureLoaded(): Boolean {
        if (detSession != null && recSession != null && dictionary.isNotEmpty()) return true
        if (!hasModels()) return false
        val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(intraOpThreads)
            setInterOpNumThreads(1)
        }
        opts.use {
            val det = ortEnv.createSession(File(modelDir, DET_FILE).absolutePath, it)
            val rec = ortEnv.createSession(File(modelDir, REC_FILE).absolutePath, it)
            val dictLines = File(modelDir, DICT_FILE).readLines(Charsets.UTF_8)
            // PaddleOCR CTC layout: index 0 = blank, 1..N = dict lines, N+1 = space.
            dictionary = buildList(dictLines.size + 2) {
                add("")
                addAll(dictLines)
                add(" ")
            }
            detInputName = det.inputNames.first()
            recInputName = rec.inputNames.first()
            detSession = det
            recSession = rec
        }
        return true
    }

    @Synchronized
    override fun readFullScreen(): List<OcrLine> {
        val frame = frameProvider() ?: return emptyList()
        if (!ensureLoaded()) return emptyList()
        return detectAndRecognize(frame)
    }

    @Synchronized
    override fun readRegion(region: Rect, upscale: Int): List<OcrLine> {
        val frame = frameProvider() ?: return emptyList()
        if (!ensureLoaded()) return emptyList()
        val crop = frame.crop(region.left, region.top, region.width, region.height)
        if (crop.width <= 0 || crop.height <= 0) return emptyList()
        val input = if (upscale > 1) {
            ImageOps.resizeBilinear(crop, crop.width * upscale, crop.height * upscale)
        } else {
            crop
        }
        val (text, score) = recognizeCropOnly(input)
        return if (text.isNotBlank() && score >= dropScore) {
            listOf(OcrLine(text, (region.left + region.right) / 2, (region.top + region.bottom) / 2, region))
        } else {
            emptyList()
        }
    }

    @Synchronized
    override fun readNumber(region: Rect, freshFrame: Boolean): Int? {
        val frame = frameProvider() ?: return null
        if (!ensureLoaded()) return null
        val crop = frame.crop(region.left, region.top, region.width, region.height)
        if (crop.width <= 0 || crop.height <= 0) return null
        val (text, score) = recognizeCropOnly(crop)
        if (score < dropScore) return null
        val digits = text.filter { it.isDigit() }
        return digits.toIntOrNull()
    }

    override fun readMoney(freshFrame: Boolean): Int? = null

    override fun readShopPrice(slotCenter: Point): Int? = null

    override fun readSellPrice(sellBtnCenter: Point): Int? = null

    fun readMoneyInRect(rect: Rect): Int? = readNumber(rect, freshFrame = true)

    fun readPriceInRect(rect: Rect): Int? {
        val frame = frameProvider() ?: return null
        if (!ensureLoaded()) return null
        val crop = frame.crop(rect.left, rect.top, rect.width, rect.height)
        if (crop.width <= 0 || crop.height <= 0) return null
        val scaled = ImageOps.resizeBilinear(crop, crop.width * 3, crop.height * 3)
        val (text, score) = recognizeCropOnly(scaled)
        if (score < dropScore) return null
        val trimmed = text.trim().filter { it.isDigit() }
        return trimmed.toIntOrNull()?.takeIf { it in 0..19 }
    }

    @Synchronized
    fun detectAndRecognize(frame: RgbImage): List<OcrLine> {
        val boxes = detectBoxes(frame)
        val crops = boxes.map { frame.crop(it.left, it.top, it.width, it.height) }
        val recognized = recognizeBatch(crops)
        val results = ArrayList<OcrLine>(boxes.size)
        for (i in boxes.indices) {
            val box = boxes[i]
            val (rawText, conf) = recognized[i]
            if (conf >= dropScore) {
                val cleaned = cleanCjkSpaces(rawText)
                if (cleaned.isNotBlank() && "UID" !in cleaned.uppercase()) {
                    results.add(
                        OcrLine(
                            text = cleaned,
                            cx = (box.left + box.right) / 2,
                            cy = (box.top + box.bottom) / 2,
                            bounds = box,
                        ),
                    )
                }
            }
        }
        return results
    }

    /**
     * Recognizes all text lines in batches sorted by aspect ratio so a batch's padded width stays
     * close to every member's natural width. A runtime that rejects batched input falls back to
     * per-line recognition, so correctness does not depend on the model's batch dimension.
     */
    private fun recognizeBatch(crops: List<RgbImage>): List<Pair<String, Float>> {
        if (crops.isEmpty()) return emptyList()
        val results = arrayOfNulls<Pair<String, Float>>(crops.size)
        val usable = crops.indices.filter { crops[it].width >= 2 && crops[it].height >= 2 }
        val sorted = usable.sortedBy { crops[it].width.toFloat() / crops[it].height.coerceAtLeast(1) }
        var start = 0
        while (start < sorted.size) {
            val end = minOf(start + REC_BATCH_SIZE, sorted.size)
            val chunk = sorted.subList(start, end)
            try {
                val decoded = runRecBatch(crops, chunk)
                for (k in chunk.indices) results[chunk[k]] = decoded[k]
            } catch (_: Throwable) {
                for (idx in chunk) results[idx] = recognizeCropOnly(crops[idx])
            }
            start = end
        }
        return crops.indices.map { results[it] ?: ("" to 0f) }
    }

    private fun runRecBatch(crops: List<RgbImage>, indices: List<Int>): List<Pair<String, Float>> {
        val ortEnv = env ?: return indices.map { "" to 0f }
        val session = recSession ?: return indices.map { "" to 0f }
        val targetH = 48
        val prepared = indices.map { idx ->
            val crop = crops[idx]
            val aspect = crop.width.toFloat() / crop.height.coerceAtLeast(1)
            val w = max(1, ceil(targetH * aspect).toInt()).coerceAtMost(1280)
            val tw = max(320, w)
            val img = if (crop.width == w && crop.height == targetH) crop else ImageOps.resizeBilinear(crop, w, targetH)
            Triple(img, w, tw)
        }
        val maxW = prepared.maxOf { it.third }
        val plane = targetH * maxW
        val totalFloats = prepared.size * 3 * plane
        val buf = acquireBuffer(recBatchBuffer, totalFloats).also { recBatchBuffer = it }
        buf.clear()
        buf.limit(totalFloats)
        for ((n, item) in prepared.withIndex()) {
            val (img, w, _) = item
            val base = n * 3 * plane
            for (y in 0 until targetH) {
                val srcRow = y * w
                val dstRow = y * maxW
                for (x in 0 until w) {
                    val px = img.argb[srcRow + x]
                    buf.put(base + dstRow + x, ((px and 0xFF) / 127.5f) - 1f)
                    buf.put(base + plane + dstRow + x, (((px ushr 8) and 0xFF) / 127.5f) - 1f)
                    buf.put(base + 2 * plane + dstRow + x, (((px ushr 16) and 0xFF) / 127.5f) - 1f)
                }
                for (x in w until maxW) {
                    buf.put(base + dstRow + x, 0f)
                    buf.put(base + plane + dstRow + x, 0f)
                    buf.put(base + 2 * plane + dstRow + x, 0f)
                }
            }
        }
        buf.rewind()
        val tensor = OnnxTensor.createTensor(
            ortEnv,
            buf,
            longArrayOf(prepared.size.toLong(), 3, targetH.toLong(), maxW.toLong()),
        )
        tensor.use {
            session.run(mapOf(recInputName to it)).use { output ->
                @Suppress("UNCHECKED_CAST")
                val probs = output[0].value as? Array<Array<FloatArray>> ?: return indices.map { "" to 0f }
                require(probs.size >= prepared.size) { "rec batch returned ${probs.size} rows for ${prepared.size} inputs" }
                return prepared.indices.map { n -> decodeCtc(probs[n]) }
            }
        }
    }

    private fun decodeCtc(steps: Array<FloatArray>): Pair<String, Float> {
        val sb = StringBuilder()
        var prevIdx = 0
        var scoreSum = 0f
        var charCount = 0
        for (step in steps) {
            var bestIdx = 0
            var bestProb = step[0]
            for (c in 1 until step.size) {
                if (step[c] > bestProb) {
                    bestProb = step[c]
                    bestIdx = c
                }
            }
            if (bestIdx != 0 && bestIdx != prevIdx && bestIdx < dictionary.size) {
                sb.append(dictionary[bestIdx])
                scoreSum += bestProb
                charCount++
            }
            prevIdx = bestIdx
        }
        val avg = if (charCount == 0) 0f else scoreSum / charCount
        return sb.toString() to avg
    }

    private fun detectBoxes(frame: RgbImage): List<Rect> {
        val ortEnv = env ?: return emptyList()
        val session = detSession ?: return emptyList()
        val maxSide = max(frame.width, frame.height).coerceAtLeast(1)
        val ratio = if (maxSide > detLimitSideLen) detLimitSideLen.toFloat() / maxSide else 1f
        val resizeW = max(32, (ceil((frame.width * ratio) / 32.0) * 32).toInt())
        val resizeH = max(32, (ceil((frame.height * ratio) / 32.0) * 32).toInt())
        val resized = if (resizeW == frame.width && resizeH == frame.height) {
            frame
        } else {
            ImageOps.resizeBilinear(frame, resizeW, resizeH)
        }

        val planeSize = resizeW * resizeH
        val totalFloats = 3 * planeSize
        val buf = acquireBuffer(detBuffer, totalFloats).also { detBuffer = it }
        buf.clear()
        buf.limit(totalFloats)
        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        // Upstream onnxocr-ppocrv6 feeds OpenCV BGR planes directly without swapping to RGB.
        for (i in 0 until planeSize) {
            val px = resized.argb[i]
            val b = ((px and 0xFF) / 255f - mean[0]) / std[0]
            val g = (((px ushr 8) and 0xFF) / 255f - mean[1]) / std[1]
            val r = (((px ushr 16) and 0xFF) / 255f - mean[2]) / std[2]
            buf.put(i, b)
            buf.put(planeSize + i, g)
            buf.put(planeSize * 2 + i, r)
        }
        buf.rewind()

        val tensor = OnnxTensor.createTensor(ortEnv, buf, longArrayOf(1, 3, resizeH.toLong(), resizeW.toLong()))
        tensor.use {
            session.run(mapOf(detInputName to it)).use { output ->
                val raw = extractFloatPlane(output[0].value, resizeH, resizeW) ?: return emptyList()
                return extractConnectedBoxes(raw, resizeW, resizeH, frame.width, frame.height)
            }
        }
    }

    /** Fast SVTR_LCNet + CTC recognition on a cropped text line (skips DBNet). */
    @Synchronized
    fun recognizeCropOnly(crop: RgbImage): Pair<String, Float> {
        val ortEnv = env ?: return "" to 0f
        val session = recSession ?: return "" to 0f
        val targetH = 48
        val aspect = crop.width.toFloat() / crop.height.coerceAtLeast(1)
        val resizedW = max(1, ceil(targetH * aspect).toInt()).coerceAtMost(1280)
        val tensorW = max(320, resizedW)
        val resized = if (crop.width == resizedW && crop.height == targetH) {
            crop
        } else {
            ImageOps.resizeBilinear(crop, resizedW, targetH)
        }
        val planeSize = targetH * tensorW
        val totalFloats = 3 * planeSize
        val buf = acquireBuffer(recBuffer, totalFloats).also { recBuffer = it }
        buf.clear()
        buf.limit(totalFloats)
        // Match predict_rec.py: BGR planes normalized to [-1, 1], right-padded with 0f to width >= 320.
        for (y in 0 until targetH) {
            val srcRow = y * resizedW
            val dstRow = y * tensorW
            for (x in 0 until resizedW) {
                val px = resized.argb[srcRow + x]
                buf.put(dstRow + x, ((px and 0xFF) / 127.5f) - 1f)
                buf.put(planeSize + dstRow + x, (((px ushr 8) and 0xFF) / 127.5f) - 1f)
                buf.put(planeSize * 2 + dstRow + x, (((px ushr 16) and 0xFF) / 127.5f) - 1f)
            }
            for (x in resizedW until tensorW) {
                buf.put(dstRow + x, 0f)
                buf.put(planeSize + dstRow + x, 0f)
                buf.put(planeSize * 2 + dstRow + x, 0f)
            }
        }
        buf.rewind()

        val tensor = OnnxTensor.createTensor(ortEnv, buf, longArrayOf(1, 3, targetH.toLong(), tensorW.toLong()))
        tensor.use {
            session.run(mapOf(recInputName to it)).use { output ->
                @Suppress("UNCHECKED_CAST")
                val probs = output[0].value as? Array<Array<FloatArray>> ?: return "" to 0f
                return decodeCtc(probs[0])
            }
        }
    }

    private fun extractFloatPlane(value: Any?, h: Int, w: Int): FloatArray? {
        val out = FloatArray(h * w)
        @Suppress("UNCHECKED_CAST")
        val arr4 = value as? Array<Array<Array<FloatArray>>> ?: return null
        val plane = arr4[0][0]
        for (y in 0 until h) {
            plane[y].copyInto(out, y * w, 0, min(w, plane[y].size))
        }
        return out
    }

    private fun extractConnectedBoxes(
        prob: FloatArray,
        w: Int,
        h: Int,
        origW: Int,
        origH: Int,
    ): List<Rect> {
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val scaleX = origW.toFloat() / w
        val scaleY = origH.toFloat() / h
        val boxes = ArrayList<Rect>()
        for (y in 0 until h) {
            for (x in 0 until w) {
                val start = y * w + x
                if (visited[start] || prob[start] <= detThreshold) continue
                var head = 0
                var tail = 0
                queue[tail++] = start
                visited[start] = true
                var minX = x
                var maxX = x
                var minY = y
                var maxY = y
                var sumScore = 0f
                var count = 0
                while (head < tail) {
                    val idx = queue[head++]
                    val cy = idx / w
                    val cx = idx - cy * w
                    sumScore += prob[idx]
                    count++
                    if (cx < minX) minX = cx
                    if (cx > maxX) maxX = cx
                    if (cy < minY) minY = cy
                    if (cy > maxY) maxY = cy
                    if (cx > 0 && !visited[idx - 1] && prob[idx - 1] > detThreshold) {
                        visited[idx - 1] = true; queue[tail++] = idx - 1
                    }
                    if (cx + 1 < w && !visited[idx + 1] && prob[idx + 1] > detThreshold) {
                        visited[idx + 1] = true; queue[tail++] = idx + 1
                    }
                    if (cy > 0 && !visited[idx - w] && prob[idx - w] > detThreshold) {
                        visited[idx - w] = true; queue[tail++] = idx - w
                    }
                    if (cy + 1 < h && !visited[idx + w] && prob[idx + w] > detThreshold) {
                        visited[idx + w] = true; queue[tail++] = idx + w
                    }
                }
                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bw < 3 || bh < 3 || (sumScore / count) < boxScoreThreshold) continue
                val pad = unclipPadding(bw, bh, detUnclipRatio)
                val left = ((minX - pad) * scaleX).roundToInt().coerceIn(0, origW - 1)
                val top = ((minY - pad) * scaleY).roundToInt().coerceIn(0, origH - 1)
                val right = ((maxX + pad + 1) * scaleX).roundToInt().coerceIn(left + 1, origW)
                val bottom = ((maxY + pad + 1) * scaleY).roundToInt().coerceIn(top + 1, origH)
                boxes.add(Rect(left, top, right, bottom))
            }
        }
        boxes.sortWith(compareBy<Rect> { it.top / 16 }.thenBy { it.left })
        return boxes
    }

    private fun acquireBuffer(existing: FloatBuffer?, floatCount: Int): FloatBuffer =
        if (existing != null && existing.capacity() >= floatCount) {
            existing
        } else {
            ByteBuffer.allocateDirect(floatCount * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }

    @Synchronized
    override fun close() {
        runCatching { detSession?.close() }
        runCatching { recSession?.close() }
        detSession = null
        recSession = null
        detBuffer = null
        recBuffer = null
        recBatchBuffer = null
        dictionary = emptyList()
    }

    companion object {
        const val DET_FILE = "det.onnx"
        const val REC_FILE = "rec.onnx"
        const val DICT_FILE = "ppocrv6_dict.txt"
        private val CJK_GAP = Regex("(?<=[^\\x00-\\x7f]) (?=[^\\x00-\\x7f])")
        private const val REC_BATCH_SIZE = 8

        fun unclipPadding(bw: Int, bh: Int, unclipRatio: Float = 1.6f): Int {
            val denom = 2f * (bw + bh)
            if (denom <= 0f) return 2
            val dist = (bw.toFloat() * bh.toFloat() * unclipRatio) / denom
            return max(2, dist.roundToInt())
        }

        fun cleanCjkSpaces(text: String): String = CJK_GAP.replace(text, "")
    }
}
