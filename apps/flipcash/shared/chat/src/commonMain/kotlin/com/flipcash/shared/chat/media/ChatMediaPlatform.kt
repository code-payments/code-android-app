package com.flipcash.shared.chat.media

import java.io.File

/** Where staged chat photos are written: the app's own files, so they survive the chat screen and a restart. */
interface ChatMediaLocation {
    /** The directory the encoded `<id>.jpg` files go in. */
    val directory: File
}

/**
 * The image loader's caches, where chat photos are kept opened. The loader is the platform's (it
 * needs a context to find), hence the seam.
 */
interface SentImageCache {
    /**
     * Hands a just-uploaded photo to the disk cache under [key], where [ChatPhotoFetcher] looks
     * first, so the sent message draws without downloading what was just uploaded.
     */
    fun keep(key: String, file: File)

    /**
     * Empties the loader's memory and disk caches. A sealed chat's photo is cached after it is
     * opened, so the disk cache holds plaintext, and unlike the chat database it is shared by
     * every account on the device. Blocks on disk, so call it off the main thread.
     */
    fun clear()

    companion object {
        val None: SentImageCache = object : SentImageCache {
            override fun keep(key: String, file: File) = Unit
            override fun clear() = Unit
        }
    }
}
