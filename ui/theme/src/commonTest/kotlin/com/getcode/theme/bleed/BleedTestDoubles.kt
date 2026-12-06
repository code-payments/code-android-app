package com.getcode.theme.bleed

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** A cache whose extraction is [extract], run on a background dispatcher, and whose first-frame read is [extractNow]. */
internal fun testCache(
    extractNow: (ImageBitmap) -> BleedRgb? = { error("not read now") },
    extract: suspend (ImageBitmap) -> BleedRgb?,
) = BleedColorCache(CoroutineScope(SupervisorJob() + Dispatchers.Default), extract, extractNow)

/** An image for a faked extraction, which never reads it. */
internal object FakeImage : ImageBitmap {
    override val width = 1
    override val height = 1
    override val config = ImageBitmapConfig.Argb8888
    override val colorSpace: ColorSpace = ColorSpaces.Srgb
    override val hasAlpha = false
    override fun prepareToDraw() = Unit
    override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) =
        error("not read")
}
