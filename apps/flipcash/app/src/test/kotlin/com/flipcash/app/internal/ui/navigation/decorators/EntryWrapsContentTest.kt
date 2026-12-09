package com.flipcash.app.internal.ui.navigation.decorators

import com.getcode.navigation.NavMetadataKeys
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which entries the bill-overlay decorator lets size themselves.
 *
 * A tray left out of this fills the sheet instead, and its card hangs from the sheet's top edge
 * with the dimmed screen showing between it and the nav bar.
 */
class EntryWrapsContentTest {

    @Test
    fun `a tray wraps its content`() {
        assertTrue(wrapsContent(mapOf(NavMetadataKeys.IsTraySheet.key to true)))
    }

    @Test
    fun `a wrap-content sheet wraps its content`() {
        assertTrue(wrapsContent(mapOf(NavMetadataKeys.IsWrapContentSheet.key to true)))
    }

    @Test
    fun `any other entry fills`() {
        assertFalse(wrapsContent(emptyMap()))
        assertFalse(
            wrapsContent(
                mapOf(
                    NavMetadataKeys.IsSheet.key to true,
                    NavMetadataKeys.IsTraySheet.key to false,
                    NavMetadataKeys.IsWrapContentSheet.key to false,
                )
            )
        )
    }
}
