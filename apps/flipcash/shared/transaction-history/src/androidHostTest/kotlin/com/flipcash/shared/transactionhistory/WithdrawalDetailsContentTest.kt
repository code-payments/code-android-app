package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.transactionhistory.internal.TransactionDetailsMapper
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.FakeResourceHelper
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.TimeZone
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * A withdrawal's Details, fed through the real mapper as a *completed* outer notification: the
 * titled screen, the rows it carries and the ones it never shows, for each swap state the feed can
 * hold, and the same open screen taking the confirmation in place.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WithdrawalDetailsContentTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mapper = TransactionDetailsMapper(FakeResourceHelper())
    private val at = Instant.fromEpochSeconds(1_700_000_000L) // Nov 14, 2023 10:13 PM UTC
    private lateinit var zone: TimeZone

    @Before
    fun pinZone() {
        zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private fun fiat(v: Double) =
        LocalFiat(usdf = Fiat(v, CurrencyCode.USD), nativeAmount = Fiat(v, CurrencyCode.USD))

    private fun swap(
        state: SwapState,
        to: LocalFiat? = null,
        fee: Fiat = Fiat(0.5, CurrencyCode.USD),
    ) = SwappedCryptoMetadata(
        from = fiat(20.0),
        toMint = Mint.usdc,
        toAmount = to,
        fee = fee,
        swapState = state,
    )

    private fun details(
        metadata: MessageMetadata,
        state: MessageState = MessageState.COMPLETED,
    ): TransactionDetails = mapper.map(
        ActivityFeedMessageWithToken(
            ActivityFeedMessage(
                id = listOf<Byte>(1, 2, 3),
                text = "Withdrew",
                amount = fiat(20.0),
                timestamp = at,
                state = state,
                metadata = metadata,
            ),
            token = null,
        ) to emptyMap<String, UserProfile>(),
    )

    private fun show(details: TransactionDetails) = composeRule.setContent {
        FlipcashPreview { TransactionDetailsContent(details = details) }
    }

    private fun assertNeverShown() {
        for (text in listOf(
            "Exchange Rate",
            "ID",
            "Transaction ID",
            "To Solana address",
            "Conversion fees",
            "Conversion price change",
            "View Transaction",
        )) {
            composeRule.onNodeWithText(text).assertDoesNotExist()
        }
    }

    @Test
    fun `a confirmed withdrawal is titled and carries status, date, amount, fee and amount sent`() {
        show(details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = fiat(19.5)))))

        composeRule.onNodeWithText("Withdrawal Details").assertExists()
        composeRule.onNodeWithText("Completed").assertExists()
        composeRule.onNodeWithText("Nov 14, 2023 · 10:13 PM").assertExists()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
        composeRule.onNodeWithText("Fee").assertExists()
        composeRule.onNodeWithText("Amount sent").assertExists()
        composeRule.onNodeWithText("Received").assertDoesNotExist()
        assertNeverShown()
    }

    @Test
    fun `a pending swap reads Processing with no amount sent, though the outer entry completed`() {
        show(details(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING))))

        composeRule.onNodeWithText("Withdrawal Details").assertExists()
        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onNodeWithText("Completed").assertDoesNotExist()
        composeRule.onNodeWithText("Pending").assertDoesNotExist()
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
    }

    @Test
    fun `a failed swap reads Failed on the same layout, with no amount sent`() {
        show(details(MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED))))

        composeRule.onNodeWithText("Withdrawal Details").assertExists()
        composeRule.onNodeWithText("Failed").assertExists()
        composeRule.onNodeWithText("Completed").assertDoesNotExist()
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
        assertNeverShown()
    }

    @Test
    fun `an unknown swap is never Completed and shows no amount sent`() {
        show(details(MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN))))

        composeRule.onNodeWithText("Withdrawal Details").assertExists()
        composeRule.onNodeWithText("Unknown").assertExists()
        composeRule.onNodeWithText("Completed").assertDoesNotExist()
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
    }

    @Test
    fun `a legacy withdrawal opens with the same rows, and no fee or amount sent it never carried`() {
        show(details(MessageMetadata.WithdrewCrypto()))

        composeRule.onNodeWithText("Withdrawal Details").assertExists()
        composeRule.onNodeWithText("Completed").assertExists()
        composeRule.onNodeWithText("Nov 14, 2023 · 10:13 PM").assertExists()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
        composeRule.onNodeWithText("Fee").assertDoesNotExist()
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
    }

    @Test
    fun `the open screen takes the confirmation in place`() {
        val shown = mutableStateOf(details(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING))))
        composeRule.setContent {
            FlipcashPreview { TransactionDetailsContent(details = shown.value) }
        }

        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()

        shown.value = details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = fiat(19.5))))
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Completed").assertExists()
        composeRule.onNodeWithText("Amount sent").assertExists()
        composeRule.onNodeWithText("Processing").assertDoesNotExist()
        assertNeverShown()
    }

    @Test
    fun `an entry that is not a withdrawal keeps the generic title, exchange rate and id`() {
        show(details(MessageMetadata.DepositedCrypto))

        composeRule.onNodeWithText("Details").assertExists()
        composeRule.onNodeWithText("Withdrawal Details").assertDoesNotExist()
        composeRule.onNodeWithText("Exchange Rate").assertExists()
        composeRule.onNodeWithText("ID").assertExists()
    }

    // --- "Amount sent" needs a confirmed swap, even when the payout is on the entry ---
    //
    // Every case below carries the destination amount (`to`), so the guard is what keeps the row
    // out, not an absent payout.

    private val payout = fiat(19.5)

    private fun assertAmountSentOut(details: TransactionDetails) {
        assertNull(details.received)
        show(details)
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
    }

    private fun assertAmountSentIn(details: TransactionDetails) {
        assertNotNull(details.received)
        show(details)
        composeRule.onNodeWithText("Amount sent").assertExists()
    }

    @Test
    fun `a pending swap with its payout on the entry shows no amount sent`() =
        assertAmountSentOut(details(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING, to = payout))))

    @Test
    fun `a failed swap with its payout on the entry shows no amount sent`() =
        assertAmountSentOut(details(MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED, to = payout))))

    @Test
    fun `an unknown or unrecognized swap with its payout on the entry shows no amount sent`() =
        // The wire's UNRECOGNIZED reads as UNKNOWN (see ActivityFeedMessageMapper).
        assertAmountSentOut(details(MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN, to = payout))))

    @Test
    fun `a confirmed swap under a pending outer entry shows no amount sent`() =
        assertAmountSentOut(
            details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = payout)), MessageState.PENDING),
        )

    @Test
    fun `a confirmed swap under an unknown outer entry shows no amount sent`() =
        assertAmountSentOut(
            details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = payout)), MessageState.UNKNOWN),
        )

    @Test
    fun `a deprecated pending state shows no amount sent when the swap's own state is unreadable`() =
        assertAmountSentOut(
            details(
                MessageMetadata.WithdrewCrypto(
                    swapMetadata = swap(SwapState.UNKNOWN, to = payout),
                    swapState = SwapState.PENDING,
                ),
            ),
        )

    @Test
    fun `a deprecated failed state shows no amount sent when the swap's own state is unreadable`() =
        assertAmountSentOut(
            details(
                MessageMetadata.WithdrewCrypto(
                    swapMetadata = swap(SwapState.UNKNOWN, to = payout),
                    swapState = SwapState.FAILED,
                ),
            ),
        )

    @Test
    fun `a confirmed swap shows the amount sent it carried`() =
        assertAmountSentIn(details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = payout))))

    @Test
    fun `a swap the server marked NONE under a completed entry shows the amount sent it carried`() =
        assertAmountSentIn(details(MessageMetadata.WithdrewCrypto(swap(SwapState.NONE, to = payout))))

    // --- Fee and Amount sent show only when the entry carries the value (Q49) ---

    @Test
    fun `an uncarried fee shows no Fee row beside a confirmed payout`() {
        show(
            details(
                MessageMetadata.WithdrewCrypto(
                    swap(SwapState.SUCCEEDED, to = payout, fee = Fiat(0.0, CurrencyCode.USD)),
                    feeCarried = false,
                ),
            ),
        )

        composeRule.onNodeWithText("Fee").assertDoesNotExist()
        composeRule.onNodeWithText("Amount sent").assertExists()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
        composeRule.onNodeWithText("Completed").assertExists()
    }

    @Test
    fun `an explicit zero fee shows a Fee row reading zero`() {
        show(
            details(
                MessageMetadata.WithdrewCrypto(
                    swap(SwapState.SUCCEEDED, to = payout, fee = Fiat(0.0, CurrencyCode.USD)),
                    feeCarried = true,
                ),
            ),
        )

        composeRule.onNodeWithText("Fee").assertExists()
        composeRule.onNodeWithText("\$0.00").assertExists()
    }

    @Test
    fun `a confirmed swap with no executed amount shows no Amount sent and no zero row`() {
        val shown = details(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, to = null)))

        assertNull(shown.received)
        show(shown)
        composeRule.onNodeWithText("Amount sent").assertDoesNotExist()
        composeRule.onNodeWithText("Completed").assertExists()
        composeRule.onNodeWithText("Withdrawal amount").assertExists()
        composeRule.onNodeWithText("Fee").assertExists()
    }
}
