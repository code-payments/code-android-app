package com.flipcash.app.core.internal.extensions

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A write that did not finish never counts as a saved Access Key image. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class BitmapSaveTest {

    private val uri: Uri = Uri.parse("content://media/external/images/media/1")
    private val resolver = mockk<ContentResolver>(relaxed = true)
    private val bitmap = mockk<Bitmap>()

    private fun inserted() {
        every { resolver.insert(any(), any<ContentValues>()) } returns uri
        every { resolver.openOutputStream(uri) } returns ByteArrayOutputStream()
    }

    @Test
    fun `a written and published image is saved`() {
        inserted()
        every { bitmap.compress(any(), any(), any()) } returns true
        every { resolver.update(uri, any(), null, null) } returns 1

        assertTrue(bitmap.save(resolver) { "key.png" })
        verify(exactly = 0) { resolver.delete(any(), any(), any()) }
    }

    @Test
    fun `a compress that fails is a failure and removes the entry`() {
        inserted()
        every { bitmap.compress(any(), any(), any()) } returns false

        assertFalse(bitmap.save(resolver) { "key.png" })
        verify { resolver.delete(uri, null, null) }
        verify(exactly = 0) { resolver.update(any(), any(), any(), any()) }
    }

    @Test
    fun `an update that touches no row is a failure and removes the entry`() {
        inserted()
        every { bitmap.compress(any(), any(), any()) } returns true
        every { resolver.update(uri, any(), null, null) } returns 0

        assertFalse(bitmap.save(resolver) { "key.png" })
        verify { resolver.delete(uri, null, null) }
    }

    @Test
    fun `a failure after the insert removes the entry`() {
        inserted()
        every { bitmap.compress(any(), any(), any()) } throws IOException("disk full")

        assertFalse(bitmap.save(resolver) { "key.png" })
        verify { resolver.delete(uri, null, null) }
    }

    @Test
    fun `a missing output stream removes the entry`() {
        every { resolver.insert(any(), any<ContentValues>()) } returns uri
        every { resolver.openOutputStream(uri) } returns null

        assertFalse(bitmap.save(resolver) { "key.png" })
        verify { resolver.delete(uri, null, null) }
    }

    @Test
    fun `an insert that returns no entry is a failure with nothing to remove`() {
        every { resolver.insert(any(), any<ContentValues>()) } returns null

        assertFalse(bitmap.save(resolver) { "key.png" })
        verify(exactly = 0) { resolver.delete(any(), any(), any()) }
    }
}
