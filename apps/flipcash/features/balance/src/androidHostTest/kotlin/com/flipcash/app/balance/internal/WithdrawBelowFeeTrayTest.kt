package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.balance.WithdrawBelowFeeTray
import com.flipcash.core.R
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The 1.1b tray, driven by the screen's own collector: the Withdraw tap that cannot clear the fee raises the
 * event, and the tray it draws names the fee and offers Add Money and Not Now.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WithdrawBelowFeeTrayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val resources = ApplicationProvider.getApplicationContext<android.app.Application>().resources
    private val events = MutableSharedFlow<WalletViewModel.Event>(extraBufferCapacity = 8)
    private val dispatched = mutableListOf<WalletViewModel.Event>()
    private val rate = Rate(1.4, CurrencyCode.CAD)

    @After
    fun tearDown() = BottomBarManager.clear()

    private fun collecting() {
        BottomBarManager.clear()
        composeRule.setContent { WithdrawBelowFeeTray(events, dispatched::add) }
        composeRule.waitForIdle()
    }

    private fun tap(fee: String) {
        val before = BottomBarManager.messages.value.size
        assertTrue(events.tryEmit(WalletViewModel.Event.PresentWithdrawBelowFee(fee, rate)))
        composeRule.waitUntil(timeoutMillis = 5_000) { BottomBarManager.messages.value.size > before }
    }

    @Test
    fun `the tray names the fee and offers Add Money and Not Now`() {
        collecting()
        tap("$0.25")

        val tray = BottomBarManager.messages.value.single()
        assertEquals(resources.getString(R.string.title_withdrawBelowFee), tray.title)
        assertEquals(resources.getString(R.string.subtitle_withdrawBelowFee, "$0.25"), tray.subtitle)
        assertTrue("$0.25" in tray.subtitle, "the fee is in the sentence")
        assertEquals(
            listOf(resources.getString(R.string.action_addMoney), resources.getString(R.string.action_notNow)),
            tray.actions.map { it.text.text },
        )
        assertEquals(
            listOf("withdraw-below-fee-add-money", "withdraw-below-fee-not-now"),
            tray.actions.map { it.testTag },
        )
    }

    @Test
    fun `Add Money starts Money's own deposit at the tapped rate and Not Now starts nothing`() {
        collecting()
        tap("$0.25")
        val (addMoney, notNow) = BottomBarManager.messages.value.single().actions

        notNow.onClick()
        assertEquals(emptyList(), dispatched)

        addMoney.onClick()
        assertEquals(listOf<WalletViewModel.Event>(WalletViewModel.Event.PresentMoneyDeposit(rate)), dispatched)
    }

    @Test
    fun `a second tap after Not Now shows the tray again with its actions intact`() {
        collecting()
        tap("$0.25")
        BottomBarManager.messages.value.single().actions.last().onClick()
        BottomBarManager.clear()

        tap("$0.25")

        val again = BottomBarManager.messages.value.single()
        assertEquals(resources.getString(R.string.subtitle_withdrawBelowFee, "$0.25"), again.subtitle)
        again.actions.first().onClick()
        assertEquals(listOf<WalletViewModel.Event>(WalletViewModel.Event.PresentMoneyDeposit(rate)), dispatched)
    }

    @Test
    fun `other wallet events draw no tray`() {
        collecting()
        assertTrue(events.tryEmit(WalletViewModel.Event.PresentMoneyDeposit(rate)))
        composeRule.waitForIdle()
        assertEquals(emptyList(), BottomBarManager.messages.value)
    }
}
