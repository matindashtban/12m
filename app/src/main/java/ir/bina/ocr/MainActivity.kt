package ir.bina.ocr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors
import java.util.concurrent.Future

class MainActivity : ComponentActivity() {
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var choose: Button
    private lateinit var qualityButton: Button
    private lateinit var copyButton: TextView
    private lateinit var shareButton: TextView
    private lateinit var markdownButton: TextView
    private val worker = Executors.newSingleThreadExecutor()
    // Render one PDF page ahead while OCR processes the current page.
    private val prefetchWorker = Executors.newSingleThreadExecutor()
    private var cachedEngine: BinaLiteRtEngine? = null
    private enum class Quality(val label: String, val maxImageEdge: Int, val pdfDpi: Float) {
        FAST("سریع", 1600, 120f),
        BALANCED("متعادل", 2400, 160f),
        ACCURATE("دقیق", 3200, 220f)
    }
    private var quality = Quality.BALANCED
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) processSelected(uri)
    }
    private val markdownSaver = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) saveMarkdown(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(19, 37, 66)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 18)
            setBackgroundColor(Color.rgb(246, 248, 252))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = TextView(this).apply {
            text = "بینا | استخراج متن فارسی"
            textSize = 24f
            setTextColor(Color.rgb(19, 37, 66))
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "پردازش کاملاً آفلاین"
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 8)
        }
        quality = Quality.values().firstOrNull {
            it.name == getSharedPreferences("bina_settings", MODE_PRIVATE).getString("quality", "BALANCED")
        } ?: Quality.BALANCED
        choose = Button(this).apply {
            text = "انتخاب تصویر یا PDF"
            setOnClickListener { picker.launch(arrayOf("image/*", "application/pdf")) }
        }
        qualityButton = Button(this).apply {
            text = "کیفیت: ${quality.label}"
            setOnClickListener { showQualityDialog() }
        }
        val fileControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        fileControls.addView(choose, LinearLayout.LayoutParams(0, -2, 1f))
        fileControls.addView(qualityButton, LinearLayout.LayoutParams(0, -2, 1f))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(0, 8, 0, 8)
        }
        copyButton = iconButton("⧉", "کپی متن") { copyText() }
        shareButton = iconButton("↗", "اشتراک‌گذاری متن") { shareText() }
        markdownButton = iconButton("MD", "ذخیره خروجی Markdown") {
            if (currentText.isNotBlank()) markdownSaver.launch("bina-output.md")
            else Toast.makeText(this@MainActivity, "هنوز متنی استخراج نشده است.", Toast.LENGTH_SHORT).show()
        }
        actions.addView(copyButton)
        actions.addView(shareButton)
        actions.addView(markdownButton)
        output = TextView(this).apply {
            text = "فایل خود را انتخاب کنید."
            textSize = 17f
            setTextColor(Color.DKGRAY)
            setPadding(10, 18, 10, 18)
            textDirection = TextView.TEXT_DIRECTION_FIRST_STRONG
            setTextIsSelectable(true)
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        root.addView(fileControls, LinearLayout.LayoutParams(-1, -2))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2))
        root.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        setActionsEnabled(false)
    }

    private var currentText: String = ""

    private fun showQualityDialog() {
        val options = Quality.values()
        AlertDialog.Builder(this)
            .setTitle("کیفیت و سرعت پردازش")
            .setSingleChoiceItems(options.map { it.label }.toTypedArray(), quality.ordinal) { dialog, which ->
                quality = options[which]
                getSharedPreferences("bina_settings", MODE_PRIVATE).edit()
                    .putString("quality", quality.name).apply()
                qualityButton.text = "کیفیت: ${quality.label}"
                dialog.dismiss()
            }
            .setNegativeButton("بستن", null)
            .show()
    }

    private fun decodeOptimizedImage(uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IllegalArgumentException("خواندن مشخصات تصویر ناموفق بود.")
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "فرمت تصویر پشتیبانی نمی‌شود." }

        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > quality.maxImageEdge * 2) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = false
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IllegalArgumentException("خواندن تصویر ناموفق بود.")
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= quality.maxImageEdge) return decoded
        val scale = quality.maxImageEdge.toFloat() / longest
        val resized = Bitmap.createScaledBitmap(
            decoded,
            (decoded.width * scale).toInt().coerceAtLeast(1),
            (decoded.height * scale).toInt().coerceAtLeast(1),
            true
        )
        if (resized !== decoded) decoded.recycle()
        return resized
    }

    private fun isAlmostBlank(bitmap: Bitmap): Boolean {
        val stepX = (bitmap.width / 64).coerceAtLeast(1)
        val stepY = (bitmap.height / 64).coerceAtLeast(1)
        var sampled = 0
        var ink = 0
        var y = stepY / 2
        while (y < bitmap.height) {
            var x = stepX / 2
            while (x < bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val luminance = (Color.red(pixel) * 299 + Color.green(pixel) * 587 + Color.blue(pixel) * 114) / 1000
                if (luminance < 245) ink++
                sampled++
                x += stepX
            }
            y += stepY
        }
        // Conservative threshold: only virtually pure-white pages are skipped.
        return sampled > 0 && ink.toFloat() / sampled < 0.0008f
    }

    private fun renderPdfPage(uri: Uri, pageIndex: Int, dpi: Float): Bitmap {
        val pfd = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("بازکردن PDF برای آماده‌سازی صفحه ناموفق بود.")
        pfd.use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(pageIndex).use { page ->
                    val scale = dpi / 72f
                    val width = (page.width * scale).toInt().coerceAtLeast(1)
                    val height = (page.height * scale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }
    private fun iconButton(icon: String, description: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = icon
            contentDescription = description
            textSize = if (icon == "MD") 16f else 27f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(19, 65, 110))
            setPadding(18, 8, 18, 8)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun setActionsEnabled(enabled: Boolean) {
        copyButton.isEnabled = enabled
        shareButton.isEnabled = enabled
        markdownButton.isEnabled = enabled
        val alpha = if (enabled) 1f else 0.35f
        copyButton.alpha = alpha; shareButton.alpha = alpha; markdownButton.alpha = alpha
    }

    private fun copyText() {
        if (currentText.isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Bina OCR", currentText))
        Toast.makeText(this, "متن کپی شد.", Toast.LENGTH_SHORT).show()
    }

    private fun shareText() {
        if (currentText.isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, currentText)
        }
        startActivity(Intent.createChooser(intent, "اشتراک‌گذاری متن استخراج‌شده"))
    }

    private fun saveMarkdown(uri: Uri) {
        try {
            val markdown = buildString {
                append("# خروجی بینا OCR\n\n")
                append(currentText.trim())
                append("\n")
            }
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(markdown) }
                ?: throw IllegalStateException("ذخیره فایل انجام نشد.")
            Toast.makeText(this, "فایل Markdown ذخیره شد.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "خطا در ذخیره: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateStatus(message: String) {
        runOnUiThread { status.text = message }
    }

    private fun appendResult(chunk: String) {
        if (chunk.isBlank()) return
        runOnUiThread {
            currentText = if (currentText.isBlank()) chunk else currentText.trimEnd() + "\n\n" + chunk
            output.text = currentText
            setActionsEnabled(true)
        }
    }

    private fun processSelected(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        choose.isEnabled = false
        currentText = ""
        output.text = ""
        setActionsEnabled(false)
        status.text = "در حال آماده‌سازی موتور OCR آفلاین…"
        worker.execute {
            try {
                val engine = cachedEngine ?: BinaLiteRtEngine(this).also { cachedEngine = it }
                val mime = contentResolver.getType(uri) ?: ""
                if (mime == "application/pdf" || uri.toString().lowercase().endsWith(".pdf")) {
                    recognizePdf(uri, engine)
                } else {
                    updateStatus("در حال آماده‌سازی تصویر با کیفیت ${quality.label}…")
                    val bitmap = decodeOptimizedImage(uri)
                    try {
                        updateStatus("در حال استخراج متن تصویر…")
                        val text = engine.recognize(bitmap) { stage ->
                            runOnUiThread { status.text = stage }
                        }
                        appendResult(text.ifBlank { "متنی شناسایی نشد." })
                    } finally { bitmap.recycle() }
                    updateStatus("پردازش تصویر تمام شد")
                }
                runOnUiThread {
                    if (currentText.isBlank()) output.text = "متنی شناسایی نشد."
                    status.text = "پردازش تمام شد"
                    choose.isEnabled = true
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "خطا در پردازش"
                    val error = "خطا در پردازش: ${e.message ?: "خطای نامشخص"}"
                    if (currentText.isBlank()) output.text = error else {
                        currentText += "\n\n$error"
                        output.text = currentText
                    }
                    choose.isEnabled = true
                    setActionsEnabled(currentText.isNotBlank())
                }
            }
        }
    }

    private fun recognizePdf(uri: Uri, engine: BinaLiteRtEngine) {
        val descriptor: ParcelFileDescriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("بازکردن PDF ناموفق بود.")
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { pdf ->
                val total = pdf.pageCount
                val dpi = quality.pdfDpi
                var prefetched: Future<Bitmap>? = null

                for (i in 0 until total) {
                    updateStatus("در حال آماده‌سازی صفحه ${i + 1} از $total…")
                    val bitmap = prefetched?.get() ?: renderPdfPage(uri, i, dpi)
                    prefetched = null

                    // Render the following page concurrently with current-page OCR.
                    if (i + 1 < total) {
                        val nextIndex = i + 1
                        prefetched = prefetchWorker.submit<Bitmap> { renderPdfPage(uri, nextIndex, dpi) }
                    }

                    try {
                        if (isAlmostBlank(bitmap)) {
                            updateStatus("صفحه ${i + 1} از $total سفید تشخیص داده شد؛ رد شد")
                            appendResult("## صفحه ${i + 1}\nصفحه تقریباً خالی بود و از پردازش آن صرف‌نظر شد.")
                        } else {
                            updateStatus("در حال استخراج صفحه ${i + 1} از $total…")
                            val text = engine.recognize(bitmap) { stage ->
                                runOnUiThread { status.text = "صفحه ${i + 1} از $total — $stage" }
                            }
                            appendResult("## صفحه ${i + 1}\n" + (text.ifBlank { "متنی شناسایی نشد." }))
                        }
                    } finally {
                        bitmap.recycle()
                    }
                    updateStatus("صفحه ${i + 1} از $total پردازش شد")
                }
            }
        }
    }

    override fun onDestroy() {
        // Close cached interpreters after queued OCR work completes.
        try {
            worker.execute {
                cachedEngine?.close()
                cachedEngine = null
            }
        } catch (_: Exception) { }
        worker.shutdown()
        prefetchWorker.shutdownNow()
        super.onDestroy()
    }
}
