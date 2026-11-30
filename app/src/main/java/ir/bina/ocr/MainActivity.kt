package ir.bina.ocr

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
    private val worker = Executors.newSingleThreadExecutor()
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) processSelected(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(19, 37, 66)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 28, 22, 22)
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
            setPadding(0, 16, 0, 16)
        }
        choose = Button(this).apply {
            text = "انتخاب تصویر یا PDF"
            setOnClickListener { picker.launch(arrayOf("image/*", "application/pdf")) }
        }
        output = TextView(this).apply {
            text = "فایل خود را انتخاب کنید."
            textSize = 17f
            setTextColor(Color.DKGRAY)
            setPadding(8, 18, 8, 18)
            textDirection = TextView.TEXT_DIRECTION_FIRST_STRONG
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        root.addView(choose, LinearLayout.LayoutParams(-1, -2))
        root.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun processSelected(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
        choose.isEnabled = false
        status.text = "در حال آماده‌سازی موتور OCR آفلاین…"
        output.text = ""
        worker.execute {
            try {
                BinaLiteRtEngine(this).use { engine ->
                    val mime = contentResolver.getType(uri) ?: ""
                    val result = if (mime == "application/pdf" || uri.toString().lowercase().endsWith(".pdf")) {
                        recognizePdf(uri, engine)
                    } else {
                        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                            ?: throw IllegalArgumentException("خواندن تصویر ناموفق بود.")
                        try { engine.recognize(bitmap) } finally { bitmap.recycle() }
                    }
                    runOnUiThread {
                        status.text = "پردازش تمام شد"
                        output.text = result.ifBlank { "متنی شناسایی نشد." }
                        choose.isEnabled = true
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "خطا در پردازش"
                    output.text = "پردازش انجام نشد: ${e.message ?: "خطای نامشخص"}"
                    choose.isEnabled = true
                }
            }
        }
    }

    private fun recognizePdf(uri: Uri, engine: BinaLiteRtEngine): String {
        val descriptor: ParcelFileDescriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("بازکردن PDF ناموفق بود.")
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { pdf ->
                val pages = ArrayList<String>()
                for (i in 0 until pdf.pageCount) {
                    runOnUiThread { status.text = "در حال پردازش صفحه ${i + 1} از ${pdf.pageCount}…" }
                    pdf.openPage(i).use { page ->
                        val scale = 200f / 72f
                        val width = (page.width * scale).toInt().coerceAtLeast(1)
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        try {
                            val text = engine.recognize(bitmap)
                            pages.add("صفحه ${i + 1}\n$text")
                        } finally { bitmap.recycle() }
                    }
                }
                return pages.joinToString("\n\n")
            }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}
