package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaidShare
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.RequestCardState
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * A card whose request isn't held yet draws the placeholder, then fills in where it stands. The
 * placeholder must measure as the filled split card it most often becomes, one title line, at the
 * transcript's width: the same height and the same number of text lines, so filling in moves no
 * row of the transcript.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w402dp-h800dp-xhdpi")
class RequestCardPlaceholderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val now = Instant.fromEpochSeconds(1_000)
    private val alice = List<Byte>(16) { 2 }

    private fun split(
        title: String = "Dinner",
        status: PaymentRequestStatus = PaymentRequestStatus.Open,
        endsAt: Instant = Instant.fromEpochSeconds(200_000),
        paid: PaidShare? = null,
    ) = PaymentRequest(
        id = List(16) { 9 },
        creator = List(16) { 1 },
        createdAt = Instant.fromEpochSeconds(0),
        status = status,
        closedAt = null,
        version = 1,
        kind = PaymentRequest.Kind.GroupSplit(
            chatId = ChatId(ByteArray(32) { 3 }),
            split = Split(
                text = PaymentRequestText.Plain(title, ""),
                currency = CurrencyCode.USD,
                endsAt = endsAt,
                shares = listOf(Share(alice, Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD), paid)),
            ),
        ),
    )

    private class Measured(val height: Dp, val lines: Int)

    // Each card as the transcript draws it: the card body inside the bubble's padding, at the
    // split's width.
    private fun measure(vararg states: RequestCardState): List<Measured> {
        composeRule.setContent {
            DesignSystem {
                CompositionLocalProvider(LocalExchange provides ExchangeStub()) {
                    androidx.compose.foundation.layout.Column {
                        states.forEachIndexed { i, state ->
                            Box(
                                Modifier
                                    .testTag("card$i")
                                    .width(PaymentRequestBubbleDefaults.WIDTH)
                                    .padding(CodeTheme.dimens.grid.x3),
                            ) {
                                PaymentRequestCardBody(state, now)
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        return states.indices.map { i ->
            val bounds = composeRule.onNodeWithTag("card$i").getBoundsInRoot()
            val texts = composeRule.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag("card$i")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes()
            val lines = texts.sumOf { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                results.single().lineCount
            }
            Measured(bounds.bottom - bounds.top, lines)
        }
    }

    private fun assertMeasuresAsPlaceholder(filled: RequestCardState.Ready) {
        val (placeholder, card) = measure(RequestCardState.Loading, filled)
        assertEquals(placeholder.height, card.height, "height of the placeholder and the filled card")
        assertEquals(placeholder.lines, card.lines, "text lines of the placeholder and the filled card")
    }

    @Test
    fun `the placeholder measures as an open split with a one-line title`() {
        assertMeasuresAsPlaceholder(RequestCardState.Ready(split(), "Dinner"))
    }

    @Test
    fun `the placeholder measures as an ended split with a one-line title`() {
        assertMeasuresAsPlaceholder(
            RequestCardState.Ready(split(status = PaymentRequestStatus.Closed, endsAt = Instant.fromEpochSeconds(500)), "Dinner"),
        )
    }

    @Test
    fun `the placeholder measures as a split paid in full`() {
        val paid = PaidShare(Instant.fromEpochSeconds(900), PaidShare.How.Payment)
        assertMeasuresAsPlaceholder(RequestCardState.Ready(split(paid = paid), "Dinner"))
    }
}
