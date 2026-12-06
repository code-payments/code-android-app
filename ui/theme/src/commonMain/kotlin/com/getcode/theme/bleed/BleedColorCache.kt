package com.getcode.theme.bleed

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * The Bleed colour of each image, extracted once per blob id and kept for the process, plus the
 * palettes built from those colours. Reading [color] in composition recomposes when it resolves.
 */
@Stable
class BleedColorCache internal constructor(
    private val scope: CoroutineScope,
    private val extract: suspend (ImageBitmap) -> BleedRgb?,
    private val extractNow: (ImageBitmap) -> BleedRgb? = BleedColorExtractor::extractBlocking,
) {
    /** An empty cache that extracts on a background dispatcher. */
    constructor() : this(CoroutineScope(SupervisorJob() + Dispatchers.Default), BleedColorExtractor::extract)

    private data class PaletteKey(val base: BleedRgb, val settings: BleedSettings, val isDark: Boolean)

    private val colors = mutableStateMapOf<String, BleedRgb>()
    private val inFlight = HashMap<String, Deferred<BleedRgb?>>()
    private val inFlightLock = Mutex()

    // A palette is a pure function of its key, but building one runs OKLab conversions, a gamut
    // search and contrast loops, so each is built once.
    private val palettes = ConcurrentHashMap<PaletteKey, BleedPalette>()

    /** The cached colour for [id], or `null` before it resolves. */
    internal fun color(id: String): BleedRgb? = colors[id]

    /** The palette for an extracted colour, memoized. */
    internal fun palette(base: BleedRgb, settings: BleedSettings, isDark: Boolean): BleedPalette =
        palettes.getOrPut(PaletteKey(base, settings, isDark)) { BleedPalette.of(base, settings, isDark) }

    /**
     * Extracts the colour of [image] once under [id] and caches it; safe to call on every
     * appearance. Concurrent calls for one id share one extraction, which finishes and caches even
     * if the caller is cancelled. [id] must change whenever the image's pixels do.
     */
    internal suspend fun resolve(id: String, image: ImageBitmap): BleedRgb? {
        colors[id]?.let { return it }
        val task = inFlightLock.withLock {
            colors[id]?.let { return it }
            inFlight.getOrPut(id) {
                scope.async {
                    try {
                        extract(image)?.also { colors[id] = it }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // An image that can't be read keeps the placeholder; a later call retries.
                        null
                    } catch (e: OutOfMemoryError) {
                        // So does one there's no memory to read; the page must never take the app down.
                        null
                    } finally {
                        withContext(NonCancellable) { inFlightLock.withLock { inFlight.remove(id) } }
                    }
                }
            }
        }
        return task.await()
    }

    /**
     * Extracts the colour of [image] on the calling thread and caches it under [id], unless [id] is
     * cached already, and returns it. For a tiny image, such as a decoded BlurHash, whose colour a
     * page wants on its first frame; anything larger goes through [resolve], off the main thread.
     */
    internal fun seed(id: String, image: ImageBitmap): BleedRgb? {
        colors[id]?.let { return it }
        val color = try {
            extractNow(image)
        } catch (e: Exception) {
            // As in [resolve]: an image that can't be read keeps the placeholder.
            null
        }
        return color?.also { colors[id] = it }
    }

    companion object {
        /** The process-wide cache [ProvideBleedPalette] uses by default. */
        val Shared = BleedColorCache()
    }
}
