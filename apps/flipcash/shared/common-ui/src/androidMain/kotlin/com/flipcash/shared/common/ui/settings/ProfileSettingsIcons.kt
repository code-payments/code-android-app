package com.flipcash.shared.common.ui.settings

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/**
 * Glyphs the You and Settings pages need that the Central set in `ui:resources` doesn't have.
 * Draw them through `ListRowIcon(rememberVectorPainter(...))`, which tints them in the row's title
 * colour, so the fill here is only a placeholder.
 *
 * The path data is generated from the iOS assets, not drawn by hand: [ShieldCheck] from
 * `central/ShieldCheck.imageset/ShieldCheck.svg` (24 viewport) and [Help] from
 * `icons/faq.imageset/faq.pdf` (26 viewport, its y axis flipped from PDF to SVG order).
 */
object ProfileSettingsIcons {
    // colour-literal: replaced by ListRowIcon's tint at draw time.
    private val Fill = SolidColor(Color.Black)

    /** The Privacy row's shield with a check mark. */
    val ShieldCheck: ImageVector by lazy {
        ImageVector.Builder(
            name = "ShieldCheck",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            pathData = addPathNodes(
                "M19 7.041C19 6.6141 18.7289 6.2346 18.3252 6.0957L12.3252 4.0332" +
                "C12.1144 3.9608 11.8856 3.9608 11.6748 4.0332L5.6748 6.0957" +
                "C5.2711 6.2346 5 6.6141 5 7.041V11.7764" +
                "C5.0001 13.9419 5.8512 15.4634 7.1875 16.7285" +
                "C8.4633 17.9363 10.1528 18.8825 12 19.8819" +
                "C13.8472 18.8825 15.5367 17.9363 16.8125 16.7285" +
                "C18.1488 15.4634 18.9999 13.9419 19 11.7764V7.041ZM13.793 8.9063" +
                "C14.1834 8.516 14.8166 8.516 15.207 8.9063" +
                "C15.5975 9.2967 15.5974 9.9298 15.207 10.3203L11.707 13.8203" +
                "C11.3165 14.2109 10.6835 14.2109 10.293 13.8203L8.793 12.3203" +
                "C8.4026 11.9298 8.4025 11.2967 8.793 10.9063" +
                "C9.1835 10.516 9.8165 10.516 10.207 10.9063L11 11.6992L13.793 8.9063ZM21 11.7764" +
                "C20.9999 14.5829 19.851 16.6058 18.1875 18.1807" +
                "C16.5722 19.7099 14.4422 20.8399 12.4746 21.9014" +
                "C12.1783 22.0612 11.8217 22.0612 11.5254 21.9014" +
                "C9.5578 20.8399 7.4278 19.7099 5.8125 18.1807" +
                "C4.149 16.6058 3.0001 14.5829 3 11.7764V7.041" +
                "C3 5.7602 3.8132 4.6206 5.0244 4.2041L11.0244 2.1416" +
                "C11.6564 1.9244 12.3435 1.9244 12.9756 2.1416L18.9756 4.2041" +
                "C20.1868 4.6206 21 5.7602 21 7.041V11.7764Z",
            ),
            fill = Fill,
        ).build()
    }

    /** The Help row's question mark in a circle (iOS `faq`). */
    val Help: ImageVector by lazy {
        ImageVector.Builder(
            name = "Help",
            defaultWidth = 26.dp,
            defaultHeight = 26.dp,
            viewportWidth = 26f,
            viewportHeight = 26f,
        ).addPath(
            // The ring is two circles; even-odd leaves the space between them filled whatever
            // their winding.
            pathData = addPathNodes(
                "M13 1.625C10.7502 1.625 8.551 2.2921 6.6804 3.542" +
                "C4.8098 4.7919 3.3518 6.5685 2.4909 8.647" +
                "C1.6299 10.7255 1.4047 13.0126 1.8436 15.2192" +
                "C2.2825 17.4257 3.3658 19.4525 4.9567 21.0433" +
                "C6.5475 22.6342 8.5743 23.7175 10.7809 24.1564" +
                "C12.9874 24.5953 15.2745 24.3701 17.353 23.5091" +
                "C19.4315 22.6482 21.2081 21.1902 22.458 19.3196" +
                "C23.7079 17.449 24.375 15.2498 24.375 13" +
                "C24.375 9.9832 23.1766 7.0899 21.0433 4.9567" +
                "C18.9101 2.8234 16.0168 1.625 13 1.625ZM13 22.75" +
                "C11.0716 22.75 9.1866 22.1782 7.5832 21.1068" +
                "C5.9798 20.0355 4.7301 18.5127 3.9922 16.7312" +
                "C3.2542 14.9496 3.0611 12.9892 3.4373 11.0979" +
                "C3.8136 9.2066 4.7421 7.4693 6.1057 6.1057" +
                "C7.4693 4.7421 9.2066 3.8135 11.0979 3.4373" +
                "C12.9892 3.0611 14.9496 3.2542 16.7312 3.9922" +
                "C18.5127 4.7301 20.0355 5.9798 21.1068 7.5832" +
                "C22.1782 9.1866 22.75 11.0716 22.75 13" +
                "C22.75 15.5859 21.7228 18.0658 19.8943 19.8943" +
                "C18.0658 21.7228 15.5859 22.75 13 22.75Z",
            ),
            fill = Fill,
            pathFillType = PathFillType.EvenOdd,
        ).addPath(
            pathData = addPathNodes(
                "M13 20.3125C13.6731 20.3125 14.2188 19.7669 14.2188 19.0938" +
                "C14.2188 18.4207 13.6731 17.875 13 17.875" +
                "C12.3269 17.875 11.7813 18.4207 11.7813 19.0938" +
                "C11.7813 19.7669 12.3269 20.3125 13 20.3125Z",
            ),
            fill = Fill,
        ).addPath(
            pathData = addPathNodes(
                "M13.8125 6.5L12.5938 6.5C12.1133 6.4989 11.6374 6.5928 11.1933 6.7761" +
                "C10.7492 6.9595 10.3457 7.2288 10.006 7.5685" +
                "C9.6663 7.9082 9.397 8.3117 9.2136 8.7558" +
                "C9.0303 9.1999 8.9364 9.6758 8.9375 10.1563L8.9375 10.5625L10.5625 10.5625" +
                "L10.5625 10.1563C10.5625 9.6175 10.7765 9.1009 11.1574 8.7199" +
                "C11.5384 8.339 12.055 8.125 12.5938 8.125L13.8125 8.125" +
                "C14.3512 8.125 14.8679 8.339 15.2488 8.7199" +
                "C15.6297 9.1009 15.8438 9.6175 15.8438 10.1563" +
                "C15.8438 10.695 15.6297 11.2116 15.2488 11.5926" +
                "C14.8679 11.9735 14.3512 12.1875 13.8125 12.1875L12.1875 12.1875L12.1875 15.8438" +
                "L13.8125 15.8438L13.8125 13.8125C14.7822 13.8125 15.7122 13.4273 16.3979 12.7416" +
                "C17.0835 12.0559 17.4688 11.126 17.4688 10.1563" +
                "C17.4688 9.1866 17.0835 8.2566 16.3979 7.5709" +
                "C15.7122 6.8852 14.7822 6.5 13.8125 6.5Z",
            ),
            fill = Fill,
        ).build()
    }
}
