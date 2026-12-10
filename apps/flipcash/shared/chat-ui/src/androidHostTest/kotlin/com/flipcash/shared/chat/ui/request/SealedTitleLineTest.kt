package com.flipcash.shared.chat.ui.request

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Share
import com.flipcash.services.models.paymentrequest.Split
import com.flipcash.shared.chat.RequestCardState
import com.flipcash.shared.chat.SealedTitle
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A request whose seal hasn't loaded draws its real amounts and status with only the title
 * redacted, at the size the title will take. These pin the thresholds [SealedTitle] sizes the
 * placeholder by against the card's measured title width, and check the card reads without the
 * title.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w402dp-h800dp-xhdpi")
class SealedTitleLineTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val now = Instant.fromEpochSeconds(1_000)

    private fun split(text: PaymentRequestText) = PaymentRequest(
        id = List(16) { 9 },
        creator = List(16) { 1 },
        createdAt = Instant.fromEpochSeconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = 1,
        kind = PaymentRequest.Kind.GroupSplit(
            chatId = ChatId(ByteArray(32) { 3 }),
            split = Split(
                text = text,
                currency = CurrencyCode.USD,
                endsAt = Instant.fromEpochSeconds(200_000),
                shares = listOf(Share(List(16) { 2 }, Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD), null)),
            ),
        ),
    )

    private fun ready(title: String) = RequestCardState.Ready(split(PaymentRequestText.Plain(title, "")), title)

    // The seal a title of [title]'s UTF-8 length makes: a length prefix, the text, the tag.
    private fun sealedAs(title: String): RequestCardState.AwaitingSeal {
        val request = split(PaymentRequestText.Encrypted(1, ByteArray(24), ByteArray(2 + title.encodeToByteArray().size + 16)))
        return RequestCardState.AwaitingSeal(request, SealedTitle.placeholderFor(request)!!)
    }

    private class Measured(val height: Dp, val titleLines: Int)

    // Each card as the transcript draws it, stacked in a scrolling column so none is squeezed.
    private fun measure(vararg states: RequestCardState): List<Measured> {
        composeRule.setContent {
            DesignSystem {
                CompositionLocalProvider(LocalExchange provides ExchangeStub()) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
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
            // The title is the card's widest text style: the most lines of any text in the card.
            val lines = composeRule.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(hasTestTag("card$i")),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().maxOf { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
                results.single().lineCount
            }
            Measured(bounds.bottom - bounds.top, lines)
        }
    }

    @Test
    fun `the longest one-line placeholder fits one line and one more character wraps`() {
        val (longest, over) = measure(
            ready(SealedTitle.placeholder(SealedTitle.ONE_LINE_PLACEHOLDER_LENGTH)),
            ready(SealedTitle.placeholder(SealedTitle.ONE_LINE_PLACEHOLDER_LENGTH + 1)),
        )
        assertEquals(1, longest.titleLines)
        assertEquals(2, over.titleLines)
    }

    @Test
    fun `a two-byte title of exactly the one-line byte limit fits one line and two bytes more wraps`() {
        val fits = "Ужин в кафе у реки"
        val wraps = "Ужин в кафе у речки"
        assertEquals(SealedTitle.ONE_LINE_TEXT_BYTES, fits.encodeToByteArray().size)
        assertEquals(SealedTitle.ONE_LINE_TEXT_BYTES + 2, wraps.encodeToByteArray().size)
        val (one, two) = measure(ready(fits), ready(wraps))
        assertEquals(1, one.titleLines)
        assertEquals(2, two.titleLines)
    }

    // The limit is set by ordinary words, not the widest letters: a run of the script's widest
    // capitals wraps at 22 bytes, and sizing for that would give every 11-16 letter title in a
    // two-byte script a two-line placeholder though most fit one line. Such a title's card grows
    // a line when it opens.
    @Test
    fun `a run of the widest two-byte capitals fits ten letters`() {
        val wide = "ШЖЩЮМ".repeat(3)
        val (ten, eleven) = measure(ready(wide.take(10)), ready(wide.take(11)))
        assertEquals(1, ten.titleLines)
        assertEquals(2, eleven.titleLines)
    }

    @Test
    fun `a sealed card measures as the card it opens to`() {
        val oneLine = "Dinner"
        val twoLines = "Saturday dinner at the place by the river"
        val (sealedOne, readyOne, sealedTwo, readyTwo) = measure(
            sealedAs(oneLine), ready(oneLine), sealedAs(twoLines), ready(twoLines),
        )
        // The redacted title clears its semantics, so its lines show only as the card's height.
        assertEquals(1, readyOne.titleLines)
        assertEquals(readyOne.height, sealedOne.height, "one-line title")
        assertEquals(2, readyTwo.titleLines)
        assertEquals(readyTwo.height, sealedTwo.height, "two-line title")
    }

    @Test
    fun `a sealed card reads as one element without its title`() {
        val sealed = sealedAs("Dinner")
        val (_, _) = measure(sealed, ready("Dinner"))
        val heard = { i: Int ->
            composeRule.onAllNodes(hasAnyAncestor(hasTestTag("card$i")), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
        }
        // What TalkBack hears from the sealed card is the open card's words, its title left out.
        val open = heard(1)
        assertEquals(open - "Dinner", heard(0))
        val words = heard(0)
        assertEquals("Request", words.first())
        assertFalse(words.any { it == sealed.placeholderTitle || it.contains("title", ignoreCase = true) }, "$words")

        // And it hears them as one element, as it hears a card it can tap.
        val merged = composeRule.onAllNodes(hasAnyAncestor(hasTestTag("card0")))
            .fetchSemanticsNodes()
            .map { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }
            .filter { it.isNotEmpty() }
        assertEquals(listOf(words), merged)
    }
}
