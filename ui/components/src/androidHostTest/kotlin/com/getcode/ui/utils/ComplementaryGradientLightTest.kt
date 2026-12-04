package com.getcode.ui.utils

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The light name rule against iOS's vectors (`ComplementaryPaletteTests.lightNameVectors` on
 * code-ios-app's handoff/12-light-mode), computed there independently of either implementation.
 */
class ComplementaryGradientLightTest {

    private val lightNameVectors = listOf(
        "00000000-0000-0000-0000-000000000001" to "#9D2D5A",
        "6f1c2a9e-3b7d-4e21-9a55-0c4d8e7f1b23" to "#1C6054",
        "a3e5b8c1-77d2-4f90-8b1e-2d6c9f0a4e57" to "#60581C",
        "deadbeef-0000-4000-8000-000000000000" to "#265985",
        "6513270e-269e-4d37-b2a7-4de452e6b438" to "#802685",
        "73ab4876-7734-47c1-87fd-e805ec99108d" to "#4935B8",
    )

    @Test
    fun `a person's light name matches iOS's vectors`() {
        for ((id, expected) in lightNameVectors) {
            val actual = generateLightNameColor(uuidBytes(id))!!
            val diff = channels(actual).zip(channels(expected)).maxOf { (a, e) -> abs(a - e) }
            assertTrue("$id: ${hex(actual)} vs $expected", diff <= 1)
        }
    }

    @Test
    fun `every hue's light name reads at 4_5 to 1 on the light reference ground`() {
        val ground = relativeLuminance(0xCF / 255.0, 0xCF / 255.0, 0xCF / 255.0)
        for (hue in 0 until 360) {
            // The palette's middle stop: saturation 0.75 x 0.95, value 0.85.
            // Checked before rounding to 8 bits, as iOS checks it: rounding can cost a hair of contrast.
            val middle = Color.hsv(hue.toFloat(), 0.75f * 0.95f, 0.85f)
            val (r, g, b) = darkenedForLightGround(
                middle.red.toDouble(), middle.green.toDouble(), middle.blue.toDouble(),
            )
            val ratio = contrast(relativeLuminance(r, g, b), ground)
            assertTrue("hue $hue is $ratio:1", ratio >= 4.5)
        }
    }

    @Test
    fun `darkening keeps the colour's proportions`() {
        val middle = Color.hsv(200f, 0.75f * 0.95f, 0.85f)
        val light = middle.readableOnLightGround()
        assertEquals(middle.red / middle.blue, light.red / light.blue, 0.02f)
        assertEquals(middle.green / middle.blue, light.green / light.blue, 0.02f)
        assertEquals(middle.alpha, light.alpha, 0f)
    }

    @Test
    fun `a colour that already reads is left alone`() {
        val dark = Color(0xFF1C6054)
        assertEquals(hex(dark), hex(dark.readableOnLightGround()))
    }

    private fun uuidBytes(id: String): List<Byte> {
        val uuid = UUID.fromString(id)
        return ByteBuffer.allocate(16)
            .putLong(uuid.mostSignificantBits)
            .putLong(uuid.leastSignificantBits)
            .array()
            .toList()
    }

    private fun channels(color: Color): List<Int> =
        listOf(color.red, color.green, color.blue).map { (it * 255).roundToInt() }

    private fun channels(hex: String): List<Int> {
        val value = hex.removePrefix("#").toInt(16)
        return listOf((value shr 16) and 0xFF, (value shr 8) and 0xFF, value and 0xFF)
    }

    private fun hex(color: Color): String =
        channels(color).joinToString("", prefix = "#") { it.toString(16).padStart(2, '0').uppercase() }
}
