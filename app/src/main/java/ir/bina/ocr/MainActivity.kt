package ir.bina.ocr

import android.app.AlertDialog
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private data class PageText(val number: Int, var text: String)
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var choose: Button
    private lateinit var resumeButton: Button
    private lateinit var copyButton: TextView
    private lateinit var shareButton: TextView
    private lateinit var markdownButton: TextView
    private val worker = Executors.newSingleThreadExecutor()
    private val pages = mutableListOf<PageText>()
    private val queue = ArrayDeque<Uri>()
    private var activeUri: Uri? = null
    private var activeIsPdf = false
    private var requestedStart = 1
    private var requestedEnd = Int.MAX_VALUE
    private var lastCompletedPage = 0
    private var processing = false
    private val prefs by lazy { getSharedPreferences("bina_session", MODE_PRIVATE) }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (!uris.isNullOrEmpty()) {
            uris.forEach { uri ->
                try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
                queue.addLast(uri)
            }
            if (!processing) startNextFile()
        }
    }
    private val markdownSaver = registerForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) saveMarkdown(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(19, 37, 66)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 18, 18, 14)
            setBackgroundColor(Color.rgb(246, 248, 252))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val title = TextView(this).apply {
            text = "بینا | استخراج متن فارسی"
            textSize = 23f
            setTextColor(Color.rgb(19, 37, 66))
            gravity = Gravity.CENTER
        }
        status = TextView(this).apply {
            text = "پردازش کاملاً آفلاین"
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 8, 0, 6)
        }
        choose = Button(this).apply {
            text = "انتخاب چند تصویر یا PDF"
            setOnClickListener { picker.launch(arrayOf("image/*", "application/pdf")) }
        }
        resumeButton = Button(this).apply {
            text = "ادامه پردازش قبلی"
            visibility = if (prefs.getString("uri", null) != null) View.VISIBLE else View.GONE
            setOnClickListener { resumeSavedSession() }
        }
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val manage = Button(this).apply {
            text = "مدیریت متن"
            setOnClickListener { showTextTools() }
        }
        val search = Button(this).apply {
            text = "جست‌وجو"
            setOnClickListener { searchInText() }
        }
        tools.addView(manage); tools.addView(search)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(0, 3, 0, 3)
        }
        copyButton = iconButton("⧉", "کپی متن") { copyText() }
        shareButton = iconButton("↗", "اشتراک‌گذاری متن") { shareText() }
        markdownButton = iconButton("MD", "ذخیره خروجی Markdown") {
            if (currentText().isNotBlank()) markdownSaver.launch("bina-output.md")
            else Toast.makeText(this@MainActivity, "هنوز متنی استخراج نشده است.", Toast.LENGTH_SHORT).show()
        }
        actions.addView(copyButton); actions.addView(shareButton); actions.addView(markdownButton)
        output = TextView(this).apply {
            text = "فایل خود را انتخاب کنید."
            textSize = 16f
            setTextColor(Color.DKGRAY)
            setPadding(10, 14, 10, 14)
            textDirection = TextView.TEXT_DIRECTION_FIRST_STRONG
            setTextIsSelectable(true)
        }
        root.addView(title, LinearLayout.LayoutParams(-1, -2))
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        root.addView(choose, LinearLayout.LayoutParams(-1, -2))
        root.addView(resumeButton, LinearLayout.LayoutParams(-1, -2))
        root.addView(tools, LinearLayout.LayoutParams(-1, -2))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2))
        root.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshOutput()
        setActionsEnabled(pages.isNotEmpty())
    }

    private var currentText: String
        get() = pages.joinToString("\n\n") { "## صفحه ${it.number}\n${it.text}" }
        set(value) {
            pages.clear()
            if (value.isNotBlank()) pages.add(PageText(1, value))
        }

    private fun currentText(): String = pages.joinToString("\n\n") { it.text }

    private fun iconButton(icon: String, description: String, action: () -> Unit): TextView =
        TextView(this).apply {
            text = icon
            contentDescription = description
            textSize = if (icon == "MD") 16f else 27f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(19, 65, 110))
            setPadding(18, 7, 18, 7)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun setActionsEnabled(enabled: Boolean) {
        copyButton.isEnabled = enabled; shareButton.isEnabled = enabled; markdownButton.isEnabled = enabled
        val alpha = if (enabled) 1f else 0.35f
        copyButton.alpha = alpha; shareButton.alpha = alpha; markdownButton.alpha = alpha
    }

    private fun refreshOutput() {
        output.text = if (pages.isEmpty()) "فایل خود را انتخاب کنید." else currentText
        setActionsEnabled(pages.isNotEmpty())
    }

    private fun persistSession() {
        val arr = JSONArray()
        pages.forEach { arr.put(JSONObject().put("number", it.number).put("text", it.text)) }
        prefs.edit().putString("pages", arr.toString())
            .putString("uri", activeUri?.toString())
            .putInt("last", lastCompletedPage)
            .putInt("start", requestedStart).putInt("end", requestedEnd).apply()
        runOnUiThread { resumeButton.visibility = if (activeUri != null && lastCompletedPage > 0) View.VISIBLE else View.GONE }
    }

    private fun restorePages() {
        pages.clear()
        try {
            val arr = JSONArray(prefs.getString("pages", "[]"))
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                pages.add(PageText(item.getInt("number"), item.getString("text")))
            }
        } catch (_: Exception) {}
    }

    private fun resumeSavedSession() {
        val uriText = prefs.getString("uri", null) ?: return
        val uri = Uri.parse(uriText)
        restorePages()
        activeUri = uri
        lastCompletedPage = prefs.getInt("last", 0)
        requestedStart = prefs.getInt("start", 1)
        requestedEnd = prefs.getInt("end", Int.MAX_VALUE)
        refreshOutput()
        queue.addFirst(uri)
        startNextFile(resume = true)
    }

    private fun startNextFile(resume: Boolean = false) {
        if (processing || queue.isEmpty()) return
        val uri = queue.removeFirst()
        activeUri = uri
        activeIsPdf = (contentResolver.getType(uri) ?: "").contains("pdf") || uri.toString().lowercase().endsWith(".pdf")
        if (!resume) {
            requestedStart = 1; requestedEnd = Int.MAX_VALUE; lastCompletedPage = 0
            pages.clear(); persistSession(); refreshOutput()
        }
        if (activeIsPdf && !resume) askPageRange(uri) else runFile(uri, resume)
    }

    private fun askPageRange(uri: Uri) {
        val input = EditText(this).apply {
            hint = "مثلاً 2-8 یا 4"
            setSingleLine()
        }
        AlertDialog.Builder(this).setTitle("محدوده صفحات PDF")
            .setMessage("شماره صفحه‌ها را وارد کنید؛ خالی = همه صفحات")
            .setView(input)
            .setNegativeButton("لغو") { _, _ -> activeUri = null; startNextFile() }
            .setPositiveButton("پردازش") { _, _ ->
                val value = input.text.toString().trim()
                try {
                    if (value.isNotEmpty()) {
                        val parts = value.split("-")
                        requestedStart = parts[0].trim().toInt().coerceAtLeast(1)
                        requestedEnd = if (parts.size > 1) parts[1].trim().toInt().coerceAtLeast(requestedStart) else requestedStart
                    }
                } catch (_: Exception) {
                    Toast.makeText(this, "محدوده نامعتبر است؛ همه صفحات پردازش می‌شوند.", Toast.LENGTH_SHORT).show()
                    requestedStart = 1; requestedEnd = Int.MAX_VALUE
                }
                runFile(uri, false)
            }.show()
    }

    private fun runFile(uri: Uri, resume: Boolean) {
        processing = true
        choose.isEnabled = false
        status.text = "در حال آماده‌سازی موتور OCR آفلاین…"
        worker.execute {
            try {
                BinaLiteRtEngine(this).use { engine ->
                    if (activeIsPdf) recognizePdf(uri, engine, resume) else recognizeImage(uri, engine)
                }
                runOnUiThread { status.text = "پردازش فایل تمام شد"; choose.isEnabled = true }
            } catch (e: Exception) {
                runOnUiThread { status.text = "خطا: ${e.message ?: "نامشخص"}"; choose.isEnabled = true }
            } finally {
                processing = false
                if (queue.isNotEmpty()) runOnUiThread { startNextFile() }
            }
        }
    }

    private fun recognizeImage(uri: Uri, engine: BinaLiteRtEngine) {
        updateStatus("در حال استخراج متن تصویر…")
        val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalArgumentException("خواندن تصویر ناموفق بود.")
        try {
            val text = engine.recognize(bitmap) { stage -> updateStatus(stage) }
            val page = PageText(1, text.ifBlank { "متنی شناسایی نشد." })
            synchronized(pages) { pages.removeAll { it.number == 1 }; pages.add(page); pages.sortBy { it.number } }
            lastCompletedPage = 1; persistSession(); refreshOnUi()
        } finally { bitmap.recycle() }
    }

    private fun recognizePdf(uri: Uri, engine: BinaLiteRtEngine, resume: Boolean) {
        val descriptor: ParcelFileDescriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalArgumentException("بازکردن PDF ناموفق بود.")
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { pdf ->
                val total = pdf.pageCount
                val from = if (resume) maxOf(requestedStart, lastCompletedPage + 1) else requestedStart
                val to = minOf(requestedEnd, total)
                if (from > total || from > to) throw IllegalArgumentException("محدوده صفحات خارج از تعداد صفحات PDF است.")
                for (pageNo in from..to) {
                    updateStatus("در حال استخراج صفحه $pageNo از $total…")
                    pdf.openPage(pageNo - 1).use { page ->
                        val scale = 200f / 72f
                        val width = (page.width * scale).toInt().coerceAtLeast(1)
                        val height = (page.height * scale).toInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        try {
                            val text = engine.recognize(bitmap) { stage -> updateStatus("صفحه $pageNo از $total — $stage") }
                            synchronized(pages) {
                                pages.removeAll { it.number == pageNo }
                                pages.add(PageText(pageNo, text.ifBlank { "متنی شناسایی نشد." }))
                                pages.sortBy { it.number }
                            }
                            lastCompletedPage = pageNo
                            persistSession()
                            refreshOnUi()
                        } finally { bitmap.recycle() }
                    }
                }
            }
        }
    }

    private fun refreshOnUi() = runOnUiThread { refreshOutput() }
    private fun updateStatus(message: String) { runOnUiThread { status.text = message } }

    private fun copyText() {
        if (currentText().isBlank()) return
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Bina OCR", currentText()))
        Toast.makeText(this, "متن کپی شد.", Toast.LENGTH_SHORT).show()
    }

    private fun shareText() {
        if (currentText().isBlank()) return
        val intent = Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, currentText) }
        startActivity(Intent.createChooser(intent, "اشتراک‌گذاری متن استخراج‌شده"))
    }

    private fun saveMarkdown(uri: Uri) {
        try {
            val markdown = buildString {
                append("# خروجی بینا OCR\n\n")
                pages.forEach { append("## صفحه ${it.number}\n\n"); append(it.text.trim()); append("\n\n") }
            }
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(markdown) }
                ?: throw IllegalStateException("ذخیره فایل انجام نشد.")
            Toast.makeText(this, "فایل Markdown ذخیره شد.", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) { Toast.makeText(this, "خطا در ذخیره: ${e.message}", Toast.LENGTH_LONG).show() }
    }

    private fun showTextTools() {
        val options = arrayOf("نمایش و ویرایش صفحه‌ها", "جایگزینی کلمه یا عبارت", "حذف صفحه", "استخراج مجدد صفحه PDF")
        AlertDialog.Builder(this).setTitle("مدیریت متن استخراج‌شده").setItems(options) { _, which ->
            when (which) { 0 -> showPageList(); 1 -> replaceText(); 2 -> deletePage(); 3 -> choosePageToReprocess() }
        }.show()
    }

    private fun showPageList() {
        if (pages.isEmpty()) return
        val labels = pages.map { "صفحه ${it.number}: ${it.text.take(55).replace("\n", " ")}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("انتخاب صفحه برای ویرایش").setItems(labels) { _, index -> editPage(index) }.show()
    }

    private fun editPage(index: Int) {
        val page = pages.getOrNull(index) ?: return
        val editor = EditText(this).apply {
            setText(page.text); minLines = 8; gravity = Gravity.TOP
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle("ویرایش صفحه ${page.number}").setView(ScrollView(this).apply { addView(editor) })
            .setNegativeButton("انصراف", null).setPositiveButton("ذخیره") { _, _ ->
                page.text = editor.text.toString()
                persistSession(); refreshOutput()
            }.show()
    }

    private fun searchInText() {
        val input = EditText(this).apply { hint = "عبارت مورد جست‌وجو" }
        AlertDialog.Builder(this).setTitle("جست‌وجو در متن").setView(input)
            .setNegativeButton("بستن", null).setPositiveButton("جست‌وجو") { _, _ ->
                val q = input.text.toString()
                if (q.isNotBlank()) {
                    val matches = pages.filter { it.text.contains(q, true) }
                    val message = if (matches.isEmpty()) "موردی پیدا نشد." else matches.joinToString("\n") { p ->
                        "صفحه ${p.number}: ${Regex(Regex.escape(q), RegexOption.IGNORE_CASE).findAll(p.text).count()} مورد"
                    }
                    AlertDialog.Builder(this).setTitle("نتایج جست‌وجو").setMessage(message).setPositiveButton("باشه", null).show()
                }
            }.show()
    }

    private fun replaceText() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 8, 20, 0) }
        val find = EditText(this).apply { hint = "عبارت فعلی" }
        val replacement = EditText(this).apply { hint = "جایگزین با" }
        box.addView(find); box.addView(replacement)
        AlertDialog.Builder(this).setTitle("جایگزینی در همه صفحات").setView(box)
            .setNegativeButton("انصراف", null).setPositiveButton("جایگزینی") { _, _ ->
                val old = find.text.toString()
                if (old.isNotEmpty()) {
                    var count = 0
                    pages.forEach { p ->
                        val regex = Regex(Regex.escape(old), RegexOption.IGNORE_CASE)
                        count += regex.findAll(p.text).count()
                        p.text = regex.replace(p.text) { replacement.text.toString() }
                    }
                    persistSession(); refreshOutput()
                    Toast.makeText(this, "$count مورد جایگزین شد.", Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private fun deletePage() {
        if (pages.isEmpty()) return
        val labels = pages.map { "صفحه ${it.number}" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("حذف کدام صفحه؟").setItems(labels) { _, index ->
            pages.removeAt(index); persistSession(); refreshOutput()
        }.show()
    }

    private fun choosePageToReprocess() {
        val uri = activeUri ?: prefs.getString("uri", null)?.let { Uri.parse(it) }
        if (uri == null) {
            Toast.makeText(this, "ابتدا یک PDF را پردازش کنید.", Toast.LENGTH_SHORT).show()
            return
        }
        val isPdf = (contentResolver.getType(uri) ?: "").contains("pdf") || uri.toString().lowercase().endsWith(".pdf")
        if (!isPdf) {
            Toast.makeText(this, "استخراج مجدد صفحه برای فایل PDF است.", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply { hint = "شماره صفحه"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        AlertDialog.Builder(this).setTitle("استخراج مجدد صفحه")
            .setView(input).setNegativeButton("انصراف", null)
            .setPositiveButton("شروع") { _, _ ->
                val n = input.text.toString().toIntOrNull()
                if (n == null || n < 1) Toast.makeText(this, "شماره صفحه نامعتبر است.", Toast.LENGTH_SHORT).show()
                else { activeUri = uri; activeIsPdf = true; reprocessPage(n) }
            }.show()
    }

    private fun reprocessPage(pageNumber: Int) {
        val uri = activeUri ?: prefs.getString("uri", null)?.let { Uri.parse(it) } ?: return
        if (!activeIsPdf) { Toast.makeText(this, "استخراج مجدد برای PDF چندصفحه‌ای در دسترس است.", Toast.LENGTH_SHORT).show(); return }
        worker.execute {
            try {
                BinaLiteRtEngine(this).use { engine ->
                    contentResolver.openFileDescriptor(uri, "r")!!.use { pfd ->
                        PdfRenderer(pfd).use { pdf ->
                            if (pageNumber !in 1..pdf.pageCount) throw IllegalArgumentException("شماره صفحه نامعتبر است.")
                            pdf.openPage(pageNumber - 1).use { page ->
                                val scale = 200f / 72f
                                val w = (page.width * scale).toInt().coerceAtLeast(1)
                                val h = (page.height * scale).toInt().coerceAtLeast(1)
                                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                bitmap.eraseColor(Color.WHITE)
                                page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                try {
                                    val text = engine.recognize(bitmap) { updateStatus("استخراج مجدد صفحه $pageNumber — $it") }
                                    synchronized(pages) {
                                        pages.removeAll { it.number == pageNumber }
                                        pages.add(PageText(pageNumber, text.ifBlank { "متنی شناسایی نشد." }))
                                        pages.sortBy { it.number }
                                    }
                                    persistSession(); refreshOnUi()
                                    updateStatus("استخراج مجدد صفحه $pageNumber تمام شد")
                                } finally { bitmap.recycle() }
                            }
                        }
                    }
                }
            } catch (e: Exception) { updateStatus("خطا در استخراج مجدد: ${e.message}") }
        }
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }
}