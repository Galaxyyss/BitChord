package com.music.bitchord.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TitleLogoPngTest {
    @Test fun importKeepsAlphaAndRejectsAnUndecodablePng() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "title-logo-test-${System.nanoTime()}")
        try {
            val store = TitleLogoStore(directory, ::isDecodableTitleLogo)
            val bytes = ByteArrayOutputStream().use { output ->
                val bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.setPixel(0, 0, Color.RED)
                    bitmap.setPixel(1, 0, Color.TRANSPARENT)
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                } finally {
                    bitmap.recycle()
                }
                output.toByteArray()
            }
            val logo = store.setLogo("album:test") { bytes.inputStream() }.getOrThrow()
            assertArrayEquals(bytes, logo.file.readBytes())
            val decoded = checkNotNull(BitmapFactory.decodeFile(logo.file.path))
            try {
                assertEquals(2, decoded.width)
                assertEquals(1, decoded.height)
                assertEquals(0, Color.alpha(decoded.getPixel(1, 0)))
            } finally {
                decoded.recycle()
            }

            // Valid signature and IEND framing, but no IHDR or image data.
            val invalid = bytes.take(8).toByteArray() + bytes.takeLast(12).toByteArray()
            assertTrue(store.setLogo("album:test") { invalid.inputStream() }.isFailure)
            assertArrayEquals(bytes, logo.file.readBytes())
        } finally {
            directory.deleteRecursively()
        }
    }
}
