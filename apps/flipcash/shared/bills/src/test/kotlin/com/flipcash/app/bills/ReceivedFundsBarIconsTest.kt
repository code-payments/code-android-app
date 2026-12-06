package com.flipcash.app.bills

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.app.bills.modals.ReceivedFundsConfirmation
import com.flipcash.app.core.bill.Scannable
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The received-cash modal stays dark and runs under the navigation bar, so over a light page it
 * asks for light navigation icons and leaves the status bar to the page.
 */
@RunWith(RobolectricTestRunner::class)
class ReceivedFundsBarIconsTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `asks for light navigation icons over a light page while it is up`() {
        val bars = SystemBarIconsState(appIsDark = false)
        compose.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides bars) {
                FlipcashTheme(darkTheme = false) {
                    ReceivedFundsConfirmation(bill = bill, onClaim = {})
                }
            }
        }
        compose.waitForIdle()

        assertTrue(bars.lightNavigationBarIcons, "dark icons on the dark modal")
        assertFalse(bars.lightStatusBarIcons, "the status bar left the light page")
    }

    private val bill = Scannable.Payable.forToken(
        token = MintMetadata(
            address = Mint.usdf,
            decimals = 6,
            name = "Test",
            symbol = "TST",
            createdAt = null,
            description = "",
            imageUrl = "",
            vmMetadata = VmMetadata(
                vm = PublicKey.fromBase58("11111111111111111111111111111111"),
                authority = PublicKey.fromBase58("11111111111111111111111111111111"),
                lockDurationInDays = 21,
            ),
            launchpadMetadata = null,
            billCustomizations = null,
            socialLinks = emptyList(),
            holderMetrics = HolderMetrics.None,
        ),
        amount = LocalFiat(
            underlyingTokenAmount = Fiat(5.0),
            nativeAmount = Fiat(5.0),
            rate = Rate.oneToOne,
            mint = Mint.usdf,
        ),
        didReceive = true,
    )
}
