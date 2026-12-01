package ir.bina.ocr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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

class MainActivity : ComponentActivity() {
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var choose: Button
    private lateinit var progress: ProgressBar
    private lateinit var progressLabel: TextView
    private lateinit var copyButton: TextView
    private lateinit var shareButton: TextView
    private lateinit var markdownButton: TextView
    private val worker = Executors.newSingleThreadExecutor()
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
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(35, 115, 190))
        }
        progressLabel = TextView(this).apply {
            text = "۰٪"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 4, 0, 8)
        }
        choose = Button(this).apply {
            text = "انتخاب تصویر یا PDF"
            setOnClickListener { picker.launch(arrayOf("image/*", "application/pdf")) }
        }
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
        root.addView(progress, LinearLayout.LayoutParams(-1, 8))
        root.addView(progressLabel, LinearLayout.LayoutParams(-1, -2))
        root.addView(choose, LinearLayout.LayoutParams(-1, -2))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2))
        root.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        setActionsEnabled(false)
    }

    private var currentText: String = ""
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

    private fun updateProgress(done: Int, total: Int, message: String) {
        val percent = if (total <= 0) 0 else (done * 100 / total).coerceIn(0, 100)
        runOnUiThread {
            progress.progress = percent
            progressLabel.text = "$percent٪"
            status.text = message
        }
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
        progress.progress = 0
        progressLabel.text = "۰٪"
        setActionsEnabled(false)
        status.text = "در حال آماده‌سازی موتور OCR آفلاین…"
        worker.execute {
            try {
                BinaLiteRtEngine(this).use { engine ->
                    val mime = contentResolver.getType(uri) ?: ""
                    if (mime == "application/pdf" || uri.toString().lowercase().endsWith(".pdf")) {
                        recognizePdf(uri, engine)
                    } else {
                        updateProgress(0, 1, "در حال استخراج متن تصویر…")
                        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                            ?: throw IllegalArgumentException("خواندن تصویر ناموفق بود.")
                        try {
                            val text = engine.recognize(bitmap) { stage ->
                                runOnUiThread { status.text = stage }
                            }
                            appendResult(text.ifBlank { "متنی شناسایی نشد." })
                        } finally { bitmap.recycle() }
                        updateProgress(1, 1, "پردازش تصویر تمام شد")
                    }
                    runOnUiThread {
                        if (currentText.isBlank()) output.text = "متنی شناسایی نشد."
                        status.text = "پردازش تمام شد"
                        choose.isEnabled = true
                    }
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
                for (i in 0 until total) {
                    updateProgress(i, total, "در حال استخراج صفحه ${i + 1} از $total…")
                    pdf.openPage(i).use { page ->
                        val scale = 200f / 72f
                        val width = (page.width * scale).toInt().coerceAtLeast(1)
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        try {
                            val text = engine.recognize(bitmap) { stage ->
                                runOnUiThread { status.text = "صفحه ${i + 1} از $total — $stage" }
                            }
                            appendResult("## صفحه ${i + 1}\n" + (text.ifBlank { "متنی شناسایی نشد." }))
                        } finally { bitmap.recycle() }
                    }
                    updateProgress(i + 1, total, "صفحه ${i + 1} از $total پردازش شد")
                }
            }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
