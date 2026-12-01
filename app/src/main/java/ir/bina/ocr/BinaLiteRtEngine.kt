package ir.bina.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.*

/**
 * Native Kotlin port of the official Bina 0.4 Microscopy LiteRT page pipeline.
 * The detector geometry uses axis-aligned connected-component bounds as a
 * conservative first Android implementation; upstream uses minAreaRect.
 */
class BinaLiteRtEngine(context: Context) : AutoCloseable {
    private val app = context.applicationContext
    private val reader: Interpreter
    private val mainDetector: Interpreter
    private val printDetector: Interpreter
    private val alphabet: List<String>
    private val buckets = intArrayOf(256, 512, 1024, 2048, 4096)

    private val cpuThreads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)

    private fun createInterpreter(asset: String): Interpreter {
        val model = loadAsset(asset)
        // NNAPI is built into LiteRT on supported Android versions. If delegate
        // initialization is unavailable, retry with the CPU interpreter.
        if (Build.VERSION.SDK_INT >= 27) {
            try {
                return Interpreter(
                    model,
                    Interpreter.Options().setNumThreads(cpuThreads).setUseNNAPI(true)
                )
            } catch (_: Exception) {
                // Fall back to CPU below.
            }
        }
        return Interpreter(model, Interpreter.Options().setNumThreads(cpuThreads))
    }

    init {
        reader = createInterpreter("models/reader.tflite")
        mainDetector = createInterpreter("models/det_main.tflite")
        printDetector = createInterpreter("models/det_print.tflite")
        val vocab = app.assets.open("models/vocab.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val chars = JSONObject(vocab).getJSONArray("chars")
        alphabet = (0 until chars.length()).map { chars.getString(it) }
        require(alphabet.isNotEmpty()) { "واژگان مدل خالی است." }
        for (w in buckets) {
            require(reader.signatureKeys.contains("w$w")) { "امضای w$w در مدل خوانش پیدا نشد." }
        }
    }

    private fun loadAsset(path: String): ByteBuffer {
        val afd = app.assets.openFd(path)
        FileInputStream(afd.fileDescriptor).channel.use { channel ->
            return channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
        }
    }

    fun recognize(bitmap: Bitmap, progress: (String) -> Unit = {}): String {
        val rgb = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val gray = IntArray(rgb.width * rgb.height)
        val px = IntArray(gray.size)
        rgb.getPixels(px, 0, rgb.width, 0, 0, rgb.width, rgb.height)
        for (i in px.indices) gray[i] = (Color.red(px[i]) * 299 + Color.green(px[i]) * 587 + Color.blue(px[i]) * 114) / 1000

        progress("تشخیص خطوط دست‌نویس…")
        val a = runBranch(rgb, gray, mainDetector, 0.3f, 1.6f)
        progress("تشخیص متن چاپی و جدول‌ها…")
        val b = runBranch(rgb, gray, printDetector, 0.2f, 1.9f)
        val sa = a.sumOf { it.text.length * it.confidence.toDouble() }
        val sb = b.sumOf { it.text.length * it.confidence.toDouble() }
        val best = if (sb > sa) b else a
        return best.map { it.text }.filter { it.isNotBlank() }.joinToString("\n")
    }

    private data class Line(val box: FloatArray, val text: String, val confidence: Float)

    private fun runBranch(bitmap: Bitmap, gray: IntArray, detector: Interpreter, threshold: Float, heightFactor: Float): List<Line> {
        val ow = bitmap.width; val oh = bitmap.height
        val scale = min(1f, 1024f / max(ow, oh))
        val h = max(32, (oh * scale / 32f).roundToInt() * 32)
        val w = max(32, (ow * scale / 32f).roundToInt() * 32)
        val resized = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        resized.getPixels(pixels, 0, w, 0, 0, w, h)
        val input = ByteBuffer.allocateDirect(4 * w * h * 3).order(ByteOrder.nativeOrder())
        for (p in pixels) {
            input.putFloat(Color.red(p) / 127.5f - 1f)
            input.putFloat(Color.green(p) / 127.5f - 1f)
            input.putFloat(Color.blue(p) / 127.5f - 1f)
        }
        input.rewind()
        detector.resizeInput(0, intArrayOf(1, h, w, 3))
        detector.allocateTensors()
        // The detector has a dynamic output tensor. On Android LiteRT its
        // pre-invocation numBytes() can incorrectly report only 4 bytes, while
        // the actual output for this input is much larger. Reserve a safe upper
        // bound based on the input image, then read the resolved tensor shape.
        val outputCapacity = 4L * h.toLong() * w.toLong() * 4L
        require(outputCapacity <= Int.MAX_VALUE) { "تصویر برای پردازش بیش از حد بزرگ است." }
        val out = ByteBuffer.allocateDirect(outputCapacity.toInt()).order(ByteOrder.nativeOrder())
        detector.run(input, out)
        out.rewind()
        val outShape = detector.getOutputTensor(0).shape()
        require(outShape.size >= 3) {
            "ساختار خروجی آشکارساز پشتیبانی نمی‌شود: ${outShape.contentToString()}"
        }
        val mapH = outShape[1]
        val mapW = outShape[2]
        val outputBytes = mapH.toLong() * mapW.toLong() * 4L
        require(mapH > 0 && mapW > 0 && outputBytes <= out.capacity().toLong()) {
            "ابعاد نقشه خروجی با اندازه بافر سازگار نیست: ${outShape.contentToString()}, ${out.capacity()} bytes"
        }
        val prob = FloatArray(mapH * mapW) { out.float }
        if (resized !== bitmap) resized.recycle()
        val components = components(prob, mapW, mapH, threshold)
        val fx = ow.toFloat() / mapW; val fy = oh.toFloat() / mapH
        val boxes = components.mapNotNull { c ->
            if (c.area < 4) return@mapNotNull null
            val ch = (c.bottom - c.top + 1).toFloat()
            val cw = (c.right - c.left + 1).toFloat()
            val lineH = ch * heightFactor
            val lineW = cw + 0.6f * lineH
            floatArrayOf(
                max(0f, (c.cx - lineW / 2f) * fx),
                max(0f, (c.cy - lineH / 2f) * fy),
                min(ow.toFloat(), (c.cx + lineW / 2f) * fx),
                min(oh.toFloat(), (c.cy + lineH / 2f) * fy)
            )
        }.filter { it[2] - it[0] >= 2 && it[3] - it[1] >= 2 }
        val ordered = orderBoxes(boxes)
        val recognized = ordered.mapNotNull { box ->
            val crop = cropLine(gray, ow, oh, box) ?: return@mapNotNull null
            val (text, confidence) = readLine(crop)
            if (text.isBlank() || confidence < 0.5f) null else Line(box, text, confidence)
        }
        if (recognized.isEmpty()) return recognized
        val weighted = recognized.sortedBy { it.box[3] - it.box[1] }
        val totalWeight = weighted.sumOf { max(1, it.text.replace(" ", "").length) }
        var accumulated = 0
        var referenceHeight = weighted.last().box[3] - weighted.last().box[1]
        for (line in weighted) {
            accumulated += max(1, line.text.replace(" ", "").length)
            if (accumulated >= totalWeight / 2) {
                referenceHeight = line.box[3] - line.box[1]
                break
            }
        }
        return recognized.filter { it.box[3] - it.box[1] >= 0.4f * referenceHeight }
    }

    private data class Component(val left: Int, val top: Int, val right: Int, val bottom: Int, val area: Int, val cx: Float, val cy: Float)

    private fun components(p: FloatArray, w: Int, h: Int, threshold: Float): List<Component> {
        val seen = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val result = ArrayList<Component>()
        for (start in p.indices) {
            if (seen[start] || p[start] <= threshold) continue
            var head = 0; var tail = 0
            queue[tail++] = start; seen[start] = true
            var minX = w; var minY = h; var maxX = -1; var maxY = -1
            while (head < tail) {
                val idx = queue[head++]; val x = idx % w; val y = idx / w
                minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val ni = ny * w + nx
                    if (!seen[ni] && p[ni] > threshold) { seen[ni] = true; queue[tail++] = ni }
                }
            }
            if (tail >= 4) result.add(Component(minX, minY, maxX, maxY, tail, (minX + maxX) / 2f, (minY + maxY) / 2f))
        }
        return result
    }

    private fun orderBoxes(boxes: List<FloatArray>): List<FloatArray> {
        fun median(values: List<Float>): Float {
            val sorted = values.sorted()
            return sorted[sorted.size / 2]
        }
        fun cut(items: List<FloatArray>): List<FloatArray> {
            if (items.size <= 1) return items
            val referenceHeight = median(items.map { it[3] - it[1] })
            val intervals = items.map { floatArrayOf(it[0], it[2]) }.sortedBy { it[0] }
            val merged = mutableListOf<FloatArray>()
            for (interval in intervals) {
                val last = merged.lastOrNull()
                if (last != null && interval[0] <= last[1] + 0.4f * referenceHeight) {
                    last[1] = max(last[1], interval[1])
                } else merged.add(interval.copyOf())
            }
            if (merged.size > 1) {
                return merged.sortedByDescending { it[0] }.flatMap { span ->
                    cut(items.filter { it[0] >= span[0] - 1f && it[2] <= span[1] + 1f })
                }
            }
            val rows = mutableListOf<MutableList<FloatArray>>()
            for (box in items.sortedBy { (it[1] + it[3]) / 2f }) {
                val centerY = (box[1] + box[3]) / 2f
                val row = rows.lastOrNull()
                val rowCenter = row?.map { (it[1] + it[3]) / 2f }?.average()?.toFloat()
                if (row != null && rowCenter != null && centerY - rowCenter < 0.55f * referenceHeight) row.add(box)
                else rows.add(mutableListOf(box))
            }
            return rows.flatMap { row -> row.sortedByDescending { it[2] } }
        }
        return if (boxes.isEmpty()) emptyList() else cut(boxes)
    }

    private fun cropLine(gray: IntArray, width: Int, height: Int, box: FloatArray): FloatArray? {
        val lineH = box[3] - box[1]
        val x0 = floor(box[0] - 0.3f * lineH).toInt(); val x1 = ceil(box[2] + 0.3f * lineH).toInt()
        val y0 = floor(box[1] - 0.2f * lineH).toInt(); val y1 = ceil(box[3] + 0.2f * lineH).toInt()
        val cw = x1 - x0; val ch = y1 - y0
        if (cw <= 0 || ch <= 0) return null
        val sx0 = max(0, x0); val sx1 = min(width, x1); val sy0 = max(0, y0); val sy1 = min(height, y1)
        if (sx1 <= sx0 || sy1 <= sy0) return null
        val values = ArrayList<Int>((sx1 - sx0) * (sy1 - sy0))
        for (y in sy0 until sy1) for (x in sx0 until sx1) values.add(gray[y * width + x])
        values.sort()
        val lo = values[(values.size * 0.02f).toInt().coerceIn(0, values.lastIndex)]
        val med = values[(values.size * 0.5f).toInt().coerceIn(0, values.lastIndex)]
        val hi = values[(values.size * 0.98f).toInt().coerceIn(0, values.lastIndex)]
        val dark = hi - med > 2 * (med - lo) + 8
        val canvas = IntArray(cw * ch) { if (dark) 0 else 255 }
        for (y in sy0 until sy1) for (x in sx0 until sx1) canvas[(y - y0) * cw + (x - x0)] = gray[y * width + x]
        val outW = max(1, (cw * 64f / ch).roundToInt())
        val result = FloatArray(64 * outW)
        for (y in 0 until 64) for (x in 0 until outW) {
            val srcX = ((x + 0.5f) * cw / outW).toInt().coerceIn(0, cw - 1)
            val srcY = ((y + 0.5f) * ch / 64f).toInt().coerceIn(0, ch - 1)
            val v = canvas[srcY * cw + srcX] / 255f
            result[y * outW + x] = if (dark) v else 1f - v
        }
        return result
    }

    private fun readLine(crop: FloatArray): Pair<String, Float> {
        val width = crop.size / 64
        if (width <= 0) return "" to 0f
        val actual = min(width, 4096)
        val bucket = buckets.first { it >= actual }
        val input = Array(1) { Array(1) { Array(64) { FloatArray(bucket) } } }
        for (y in 0 until 64) for (x in 0 until actual) input[0][0][y][x] = crop[y * width + x]
        val outName = reader.getSignatureOutputs("w$bucket").first()
        val shape = reader.getOutputTensorFromSignature(outName, "w$bucket").shape()
        val output = Array(shape[0]) { Array(shape[1]) { FloatArray(shape[2]) } }
        val inputs = hashMapOf<String, Any>("args_0" to input, "args_1" to intArrayOf(actual))
        val outputs = hashMapOf<String, Any>(outName to output)
        reader.runSignature(inputs, outputs, "w$bucket")
        val time = (actual + 3) / 4
        val tokens = ArrayList<Int>()
        val confidences = ArrayList<Float>()
        var previous = -1
        for (t in 0 until min(time, output[0].size)) {
            val row = output[0][t]
            var best = 0; var maxLog = Float.NEGATIVE_INFINITY
            for (i in row.indices) if (row[i] > maxLog) { maxLog = row[i]; best = i }
            if (best != 0 && best != previous && best - 1 in alphabet.indices) {
                tokens.add(best - 1); confidences.add(exp(maxLog))
            }
            previous = best
        }
        val visual = tokens.joinToString("") { alphabet[it] }
        return rtlFlip(visual) to (if (confidences.isEmpty()) 0f else confidences.average().toFloat())
    }

    private fun rtlFlip(text: String): String {
        if (text.none { Character.getDirectionality(it) == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                    Character.getDirectionality(it) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }) return text
        val chars = text.toList()
        fun isR(c: Char) = Character.getDirectionality(c) == Character.DIRECTIONALITY_RIGHT_TO_LEFT ||
                Character.getDirectionality(c) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC
        fun isL(c: Char) = Character.getDirectionality(c) == Character.DIRECTIONALITY_LEFT_TO_RIGHT ||
                Character.getDirectionality(c) == Character.DIRECTIONALITY_EUROPEAN_NUMBER ||
                Character.getDirectionality(c) == Character.DIRECTIONALITY_ARABIC_NUMBER
        val clusters = mutableListOf<String>()
        for (c in chars) {
            if (clusters.isNotEmpty() && (Character.getType(c) == Character.NON_SPACING_MARK.toInt() ||
                        Character.getType(c) == Character.COMBINING_SPACING_MARK.toInt())) clusters[clusters.lastIndex] += c
            else clusters.add(c.toString())
        }
        // The upstream decoder explicitly calls flip(..., base_rtl=true).
        val units = mutableListOf<String>(); var i = 0
        while (i < clusters.size) {
            if (isL(clusters[i][0])) {
                val start = i
                while (i < clusters.size && isL(clusters[i][0])) i++
                units.add(clusters.subList(start, i).joinToString(""))
            } else {
                val c = clusters[i]
                units.add(c.replace("(", "\\u0000").replace(")", "(").replace("\\u0000", ")")
                    .replace("[", "\\u0001").replace("]", "[").replace("\\u0001", "]"))
                i++
            }
        }
        return units.asReversed().joinToString("")
    }

    override fun close() {
        reader.close(); mainDetector.close(); printDetector.close()
    }
}
