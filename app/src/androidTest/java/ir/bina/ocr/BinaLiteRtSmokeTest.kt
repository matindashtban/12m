package ir.bina.ocr

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BinaLiteRtSmokeTest {
    @Test
    fun loadsAllModelsAndRunsBothDetectorsOffline() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BinaLiteRtEngine(context).use { engine ->
            val blankPage = Bitmap.createBitmap(1024, 1024, Bitmap.Config.ARGB_8888)
            try {
                blankPage.eraseColor(android.graphics.Color.WHITE)
                assertEquals("", engine.recognize(blankPage))
            } finally {
                blankPage.recycle()
            }
        }
    }
}
