package ir.bina.ocr

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : Activity() {
    private lateinit var output: TextView
    private lateinit var status: TextView
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) processSelected(uri) }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(19,37,66)
        val root = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL; setPadding(22,28,22,22); setBackgroundColor(Color.rgb(246,248,252)); layoutDirection=LinearLayout.RTL }
        val title = TextView(this).apply { text="بینا | استخراج متن فارسی"; textSize=24f; setTextColor(Color.rgb(19,37,66)); gravity=Gravity.CENTER }
        status = TextView(this).apply { text="پردازش کاملاً آفلاین"; textSize=14f; gravity=Gravity.CENTER; setPadding(0,16,0,16) }
        val choose = Button(this).apply { text="انتخاب تصویر یا PDF"; setOnClickListener { picker.launch(arrayOf("image/*","application/pdf")) } }
        output = TextView(this).apply { text="فایل خود را انتخاب کنید."; textSize=17f; setTextColor(Color.DKGRAY); setPadding(8,18,8,18) }
        root.addView(title,LinearLayout.LayoutParams(-1,-2)); root.addView(status,LinearLayout.LayoutParams(-1,-2)); root.addView(choose,LinearLayout.LayoutParams(-1,-2)); root.addView(ScrollView(this).apply { addView(output) },LinearLayout.LayoutParams(-1,0,1f))
        setContentView(root)
    }
    private fun processSelected(uri: Uri) {
        status.text="فایل انتخاب شد"
        output.text="فایل دریافت شد. موتور تشخیص متن آفلاین در حال یکپارچه‌سازی است."
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }
}
