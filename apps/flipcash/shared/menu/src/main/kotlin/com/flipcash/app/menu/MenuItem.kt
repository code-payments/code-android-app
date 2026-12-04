package com.flipcash.app.menu

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import com.flipcash.app.featureflags.FeatureFlag
import java.util.UUID

sealed interface MenuItem<T> {
    val id: Any

    @get:Composable
    val icon: Painter

    @get:Composable
    val name: String

    val action: T

    val isStaffOnly: Boolean

    val showBetaIndicator: Boolean get() = isStaffOnly

    /** Whether a tap pushes a screen, and so the row draws a chevron. Off for a row that acts in place. */
    val showsChevron: Boolean get() = true

    /** Whether the row's action destroys something, and so draws its title and icon in the error colour. */
    val isDestructive: Boolean get() = false

    val featureFlag: FeatureFlag<*>?
}

abstract class FullMenuItem<T>(
    override val id: Any = UUID.randomUUID().toString(),
    override val isStaffOnly: Boolean = false,
    override val featureFlag: FeatureFlag<*>? = null
) : MenuItem<T>


abstract class StaffMenuItem<T>(
    override val id: Any = UUID.randomUUID().toString(),
    override val isStaffOnly: Boolean = true,
    override val featureFlag: FeatureFlag<*>? = null
) : MenuItem<T>

