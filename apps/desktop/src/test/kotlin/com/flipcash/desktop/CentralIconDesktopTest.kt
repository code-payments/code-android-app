package com.flipcash.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Draws every Central icon through the desktop vector parser, which reads the `ic_central_*` XML
 * itself, and fails for any glyph that paints nothing. Writes the sheet to
 * `build/screenshots/central_icons_desktop.png` to set beside the Android capture.
 */
class CentralIconDesktopTest {

    @Test
    fun `every Central icon paints on desktop`() {
        val icons = CentralIcon.entries
        val rows = (icons.size + COLUMNS - 1) / COLUMNS
        val image = ImageComposeScene(
            width = COLUMNS * CELL_PX,
            height = rows * CELL_PX,
            density = Density(DENSITY),
        ) {
            icons.forEachIndexed { index, icon ->
                Box(
                    Modifier.offset(x = (index % COLUMNS * CELL_DP).dp, y = (index / COLUMNS * CELL_DP).dp)
                        .size(CELL_DP.dp),
                ) {
                    Image(
                        painter = painterResource(icon.res),
                        contentDescription = null,
                        modifier = Modifier.offset(GLYPH_INSET_DP.dp, GLYPH_INSET_DP.dp).size(24.dp),
                    )
                }
            }
        }.use { scene -> scene.render() }

        File(File("build/screenshots").apply { mkdirs() }, "central_icons_desktop.png")
            .writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)

        val bitmap = Bitmap.makeFromImage(image)
        val blank = icons.filterIndexed { index, _ -> inkIn(bitmap, index % COLUMNS, index / COLUMNS) == 0 }
        assertTrue(blank.isEmpty(), "painted nothing on desktop: $blank")
    }

    private fun inkIn(bitmap: Bitmap, column: Int, row: Int): Int {
        var ink = 0
        for (y in row * CELL_PX until (row + 1) * CELL_PX) {
            for (x in column * CELL_PX until (column + 1) * CELL_PX) {
                if (bitmap.getColor(x, y) ushr 24 != 0) ink++
            }
        }
        return ink
    }

    private companion object {
        const val COLUMNS = 9
        const val CELL_DP = 32
        const val GLYPH_INSET_DP = 4
        const val DENSITY = 2f
        const val CELL_PX = (CELL_DP * DENSITY).toInt()
    }
}
