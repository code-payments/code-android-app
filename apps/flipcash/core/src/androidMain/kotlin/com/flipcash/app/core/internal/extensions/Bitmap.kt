package com.flipcash.app.core.internal.extensions

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.getcode.utils.ErrorUtils
import com.getcode.utils.timedTrace

/**
 * Writes this bitmap to Photos as a PNG. True only when the image was compressed into the new
 * entry and the entry was published; every other outcome deletes whatever was inserted and returns
 * false, so a half-written file never stays in the user's gallery as a "saved" backup.
 */
fun Bitmap.save(contentResolver: ContentResolver, name: () -> String): Boolean {
    val filename = name()

    return timedTrace("saving bitmap") {
        var uri: Uri? = null
        try {
            val contentValues = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }

            val inserted = contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                contentValues
            ) ?: return@timedTrace false
            uri = inserted

            val written = contentResolver.openOutputStream(inserted)?.use { out ->
                compress(Bitmap.CompressFormat.PNG, 90, out)
            } ?: false
            if (!written) {
                contentResolver.delete(inserted, null, null)
                return@timedTrace false
            }

            contentValues.clear()
            contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
            // No updated row means the entry is still pending and never reaches the gallery.
            if (contentResolver.update(inserted, contentValues, null, null) < 1) {
                contentResolver.delete(inserted, null, null)
                return@timedTrace false
            }

            return@timedTrace true
        } catch (e: Exception) {
            ErrorUtils.handleError(e)
            uri?.let { runCatching { contentResolver.delete(it, null, null) } }
            return@timedTrace false
        }
    }
}
