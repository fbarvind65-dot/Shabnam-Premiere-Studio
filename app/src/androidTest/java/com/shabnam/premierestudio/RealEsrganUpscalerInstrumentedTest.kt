package com.shabnam.premierestudio

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealEsrganUpscalerInstrumentedTest {
    @Test
    fun bundledModelRunsAndProducesFourTimesImage() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val source = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 140, 210))
        }
        var progress = 0f
        val result = RealEsrganUpscaler(context).use { engine ->
            engine.upscale(source) { progress = it }
        }

        assertEquals(64, result.width)
        assertEquals(48, result.height)
        assertEquals(1f, progress, 0.0001f)
        assertFalse(result.isRecycled)
        assertTrue(result.getPixel(24, 24) != Color.TRANSPARENT)
        result.recycle()
        source.recycle()
    }
}
