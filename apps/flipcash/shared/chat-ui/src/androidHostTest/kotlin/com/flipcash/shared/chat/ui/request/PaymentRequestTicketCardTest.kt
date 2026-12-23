package com.flipcash.shared.chat.ui.request

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ticket card reads as one button to a screen reader, with Pay as a named action and the
 * Pay button findable by its tag, as iOS `PaymentRequestTicketView` does. The render tests write
 * PNGs to `build/screenshots/` for comparison with the iOS card and the design (Android node 16439:19240);
 * they assert nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "en-w402dp-h900dp-xhdpi")
class PaymentRequestTicketCardTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val payable = PaymentRequestTicket(
        audience = PaymentRequestTicket.Audience.Group,
        headline = PaymentRequestTicket.Headline.Amount("$46.60 each"),
        title = "Lift tickets",
        from = "From Sam · anyone in the group",
        status = PaymentRequestTicket.Status.Group(paidCount = 0, paidPayers = emptyList()),
        action = PaymentRequestTicket.Action.Pay("Pay $46.60"),
    )

    private fun show(dark: Boolean = true, content: @Composable () -> Unit) {
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                CompositionLocalProvider(LocalExchange provides ExchangeStub()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(CodeTheme.colors.backgroundMain)
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) { content() }
                }
            }
        }
    }

    @Test
    fun `the ticket is one button that speaks its lines and offers Pay`() {
        var paid = 0
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = { paid++ }) }

        val ticket = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
        assertEquals(
            listOf("Request, $46.60 each, Lift tickets, From Sam · anyone in the group, Nobody's paid yet, Pay $46.60"),
            ticket.getOrNull(SemanticsProperties.ContentDescription),
        )
        assertEquals(Role.Button, ticket.getOrNull(SemanticsProperties.Role))
        val pay = ticket.getOrNull(SemanticsActions.CustomActions).orEmpty().single()
        assertEquals("Pay $46.60", pay.label)
        assertTrue(pay.action())
        assertEquals(1, paid)

        val payButton = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_PAY_TAG, useUnmergedTree = true)
        assertEquals(Role.Button, payButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        payButton.performClick()
        assertEquals(2, paid)
    }

    @Test
    fun `a ticket with nothing to pay has no Pay action`() {
        val paidTicket = payable.copy(action = PaymentRequestTicket.Action.Paid("$46.60", paidOn = null))
        show { PaymentRequestTicketCard(paidTicket, Modifier.width(300.dp), onPay = {}) }

        val ticket = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
        assertNull(ticket.getOrNull(SemanticsActions.CustomActions))
        val spoken = ticket.getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertTrue(spoken.endsWith("You paid $46.60"), spoken)
    }

    @Test
    fun `a sealed title is drawn redacted and never spoken`() {
        val sealed = payable.copy(title = null)
        show {
            PaymentRequestTicketCard(sealed, Modifier.width(300.dp), sealedTitle = "Sealed placeholder", onPay = {})
        }
        val spoken = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertFalse("Sealed placeholder" in spoken, spoken)
    }

    @Test
    fun `Request and the amount share one row with the amount trailing`() {
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}) }
        val label = bounds("Request")
        val amount = bounds("$46.60 each")
        assertTrue(kotlin.math.abs(label.center.y - amount.center.y) < 4f, "label $label amount $amount")
        assertTrue(label.left < amount.left, "label $label amount $amount")
        assertTrue(amount.right > label.right, "label $label amount $amount")
    }

    @Test
    fun `the title is 24 SemiBold on a 29 line below the top row`() {
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}) }
        val style = styleOf("Lift tickets")
        assertEquals(24.sp, style.fontSize)
        assertEquals(FontWeight.SemiBold, style.fontWeight)
        assertEquals(29.sp, style.lineHeight)
        assertTrue(bounds("Lift tickets").top >= bounds("Request").bottom)
    }

    @Test
    fun `Collected and its total share one row with the total trailing`() {
        val collected = payable.copy(action = PaymentRequestTicket.Action.Collected("$93.20"))
        show { PaymentRequestTicketCard(collected, Modifier.width(300.dp), onPay = {}) }
        val label = bounds("Collected")
        val total = bounds("$93.20")
        assertTrue(kotlin.math.abs(label.center.y - total.center.y) < 4f, "label $label total $total")
        assertTrue(total.left >= label.right, "label $label total $total")
        assertEquals(FontWeight.Normal, styleOf("Collected").fontWeight)
        assertEquals(14.sp, styleOf("$93.20").fontSize)
        assertEquals(FontWeight.SemiBold, styleOf("$93.20").fontWeight)
    }

    @Test
    fun `a draft with no byline draws and speaks no From line`() {
        val draft = payable.copy(from = null, action = PaymentRequestTicket.Action.Collected("$0.00"))
        show { PaymentRequestTicketCard(draft, Modifier.width(300.dp), onPay = {}) }
        composeRule.onAllNodesWithText("From", substring = true, useUnmergedTree = true).assertCountEquals(0)
        val spoken = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription).orEmpty().single()
        assertEquals("Request, $46.60 each, Lift tickets, Nobody's paid yet, Collected $0.00", spoken)
    }

    @Test
    fun `a thread ticket's From line is 13 Regular under the title`() {
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}) }
        val style = styleOf("From Sam · anyone in the group")
        assertEquals(13.sp, style.fontSize)
        assertEquals(FontWeight.Normal, style.fontWeight)
        assertTrue(bounds("From Sam · anyone in the group").top >= bounds("Lift tickets").bottom)
    }

    /** The draft beside the same ticket with its byline [reveal]ed, as the send flight draws them. */
    private fun showReveal(reveal: () -> Float) =
        show {
            PaymentRequestTicketCard(payable.copy(from = null), Modifier.width(300.dp), onPay = {})
            PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}, bylineReveal = reveal())
        }

    private fun heights(): Pair<Int, Int> {
        composeRule.waitForIdle()
        val cards = composeRule.onAllNodesWithTag(PAYMENT_REQUEST_TICKET_TAG)
        return cards[0].fetchSemanticsNode().size.height to cards[1].fetchSemanticsNode().size.height
    }

    @Test
    fun `a byline opened none of the way leaves the ticket as tall as the draft and full as the sent one`() {
        var reveal by mutableFloatStateOf(0f)
        showReveal { reveal }
        val (draft, closed) = heights()
        assertEquals(draft, closed, "closed byline must take no space, gap included")
        reveal = 1f
        val (_, open) = heights()
        assertTrue(open > draft, "open $open draft $draft")
        var last = closed
        for (step in listOf(0.25f, 0.5f, 0.75f, 1f)) {
            reveal = step
            val (_, now) = heights()
            assertTrue(now >= last, "height must only grow: $last then $now at $step")
            last = now
        }
        assertEquals(open, last)
    }

    @Test
    fun `opening the byline moves no text above it and puts none of its own sideways`() {
        var reveal by mutableFloatStateOf(0f)
        showReveal { reveal }
        composeRule.waitForIdle()
        val title = composeRule.onAllNodesWithText("Lift tickets", useUnmergedTree = true)[1]
        val byline = composeRule.onAllNodesWithText("From Sam · anyone in the group", useUnmergedTree = true)[0]
        val top = title.fetchSemanticsNode().boundsInRoot
        val line = byline.fetchSemanticsNode().boundsInRoot
        for (step in listOf(0.2f, 0.4f, 0.6f, 0.8f, 1f)) {
            reveal = step
            composeRule.waitForIdle()
            val title = composeRule.onAllNodesWithText("Lift tickets", useUnmergedTree = true)[1]
                .fetchSemanticsNode().boundsInRoot
            val now = composeRule.onAllNodesWithText("From Sam · anyone in the group", useUnmergedTree = true)[0]
                .fetchSemanticsNode().boundsInRoot
            assertEquals(top.top, title.top, "title moved at $step")
            assertEquals(top.left, title.left, "title slid at $step")
            assertEquals(line.left, now.left, "byline slid at $step")
            assertEquals(line.top, now.top, "byline dropped at $step")
            assertEquals(line.width, now.width, "byline re-wrapped at $step")
        }
    }

    @Test
    fun `the foot keeps its distance from the bottom while the byline opens`() {
        var reveal by mutableFloatStateOf(0f)
        showReveal { reveal }
        fun footGap(): Float {
            composeRule.waitForIdle()
            val card = composeRule.onAllNodesWithTag(PAYMENT_REQUEST_TICKET_TAG)[1].fetchSemanticsNode().boundsInRoot
            val foot = composeRule.onAllNodesWithText("Nobody's paid yet", useUnmergedTree = true)[1]
                .fetchSemanticsNode().boundsInRoot
            return card.bottom - foot.top
        }
        val closed = footGap()
        for (step in listOf(0.3f, 0.6f, 1f)) {
            reveal = step
            assertEquals(closed, footGap(), "the foot slid against the card's bottom at $step")
        }
    }

    @Test
    fun `default type rounds an odd height difference like the original centered Row`() {
        show {
            CompositionLocalProvider(LocalDensity provides Density(1.5f, 1f)) {
                PaymentRequestTicketCard(payable, Modifier.width(264.dp))
            }
        }
        val label = bounds("Request")
        val amount = bounds("$46.60 each")
        val difference = (amount.height - label.height).toInt()
        assertEquals(1, difference % 2, "fixture needs odd heights $label and $amount")
        assertEquals(amount.top + (difference + 1) / 2, label.top)
    }

    @Test
    fun `at largest type the group byline wraps without losing any text`() {
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                PaymentRequestTicketCard(payable, Modifier.width(264.dp))
            }
        }
        val byline = requireNotNull(payable.from)
        val layout = layoutOf(byline)
        assertTrue(layout.lineCount > 1, "Expected the group byline to wrap, got ${layout.lineCount} line(s)")
        assertFalse(layout.hasVisualOverflow)
        assertEquals(byline.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Test
    fun `at largest type Request stacks above a complete amount`() {
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                PaymentRequestTicketCard(payable, Modifier.width(264.dp))
            }
        }
        assertTrue(bounds("Request").bottom <= bounds("$46.60 each").top)
        assertEquals(bounds("Request").left, bounds("$46.60 each").left)
        for (text in listOf("Request", "$46.60 each")) {
            val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val result = layouts.single()
            assertEquals(1, result.lineCount)
            assertFalse(result.isLineEllipsized(0))
            assertEquals(text.length, result.getLineEnd(0, visibleEnd = true))
            assertTrue(result.getLineRight(0) <= result.size.width + 0.5f)
            assertTrue(result.getLineBottom(0) <= result.size.height + 0.5f)
        }
    }

    private fun showPayers(count: Int, loaded: Int = count, width: Int = 264, scale: Float = 1f) {
        val status = PaymentRequestTicket.Status.Group(count, List(loaded) { i -> List(16) { i.toByte() } })
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                PaymentRequestTicketCard(
                    payable.copy(status = status),
                    Modifier.width(width.dp),
                    profileOf = { id -> UserProfile.Empty.copy(displayName = ('A' + id.first().toInt()).toString()) },
                )
            }
        }
    }

    private fun assertFaces(initials: String) {
        val centers = initials.map { bounds(it.toString()).center.x }
        for ((left, right) in centers.zipWithNext()) {
            assertEquals(with(composeRule.density) { 30.dp.toPx() }, right - left, 1f)
        }
        composeRule.onAllNodesWithText((initials.last() + 1).toString(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `below the cap every payer has a face`() {
        showPayers(3)
        assertFaces("ABC")
        composeRule.onAllNodesWithText("+", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `five payers still show five faces`() {
        showPayers(5)
        assertFaces("ABCDE")
        composeRule.onAllNodesWithText("+", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun `eight payers show four faces and four more in the fifth slot`() {
        showPayers(8)
        assertFaces("ABCD")
        assertEquals(with(composeRule.density) { 30.dp.toPx() }, bounds("+4").center.x - bounds("D").center.x, 1f)
        assertEquals(bounds("D").center.y, bounds("+4").center.y, 1f)
        assertFalse(layoutOf("+4").hasVisualOverflow)
    }

    @Test
    fun `overflow counts everyone beyond the loaded faces`() {
        showPayers(17, loaded = 2)
        assertFaces("AB")
        assertFalse(layoutOf("+15").hasVisualOverflow)
    }

    @Test
    fun `a three digit overflow leaves room on both sides of the circle`() {
        showPayers(104, loaded = 4)
        val overflow = layoutOf("+100")
        assertFalse(overflow.hasVisualOverflow)
        assertEquals(with(composeRule.density) { 20.dp.roundToPx() }, overflow.layoutInput.constraints.maxWidth)
    }

    private fun assertFullPaidLabel() {
        val label = layoutOf("8 paid")
        assertEquals(1, label.lineCount)
        assertEquals("8 paid".length, label.getLineEnd(0, visibleEnd = true))
        assertTrue(label.getLineRight(0) <= label.size.width)
    }

    @Test
    fun `one slot shows just the overflow alongside the full paid label`() {
        showPayers(8, width = 118)
        composeRule.onAllNodesWithText("A", useUnmergedTree = true).assertCountEquals(0)
        assertFalse(layoutOf("+8").hasVisualOverflow)
        assertTrue(bounds("+8").right < bounds("8 paid").left)
        assertFullPaidLabel()
    }

    @Test
    fun `no slots leave the full paid label without faces or overflow`() {
        showPayers(8, width = 92)
        composeRule.onAllNodesWithText("A", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("+", substring = true, useUnmergedTree = true).assertCountEquals(0)
        assertFullPaidLabel()
    }

    @Test
    fun `missing payers keep just the paid label even above the cap`() {
        showPayers(8, loaded = 0)
        composeRule.onAllNodesWithText("+", substring = true, useUnmergedTree = true).assertCountEquals(0)
        assertEquals(bounds("$46.60 each").right, bounds("8 paid").right, 1f)
    }

    @Test
    fun `large type on a narrow ticket leaves the count intact and reduces the face limit`() {
        showPayers(8, width = 206, scale = 2f)
        assertFaces("AB")
        assertFalse(layoutOf("+6").hasVisualOverflow)
        assertEquals(1, layoutOf("8 paid").lineCount)
        assertTrue(bounds("+6").right < bounds("8 paid").left)
    }

    @Test
    fun `a long amount keeps one line and the label yields`() {
        val long = payable.copy(headline = PaymentRequestTicket.Headline.Amount("$1,234,567,890.12 each"))
        show { PaymentRequestTicketCard(long, Modifier.width(300.dp), onPay = {}) }
        val amount = bounds("$1,234,567,890.12 each")
        val card = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().boundsInRoot
        assertTrue(amount.right <= card.right, "amount $amount card $card")
        assertTrue(amount.bottom - amount.top < 40f * composeRule.density.density, "amount wrapped: $amount")
    }

    @Test
    fun `a positive count still trails after the payer list fails to load`() {
        val ticket = payable.copy(
            status = PaymentRequestTicket.Status.Group(paidCount = 1, paidPayers = emptyList()),
            action = PaymentRequestTicket.Action.None,
        )
        show { PaymentRequestTicketCard(ticket, Modifier.width(300.dp)) }

        val count = bounds("1 paid")
        val lineRight = count.left + layoutOf("1 paid").getLineRight(0)
        assertEquals(bounds("$46.60 each").right, lineRight, 1f)
    }

    @Test
    fun `a closed group ticket without faces keeps its count trailing`() {
        val ticket = payable.copy(
            headline = PaymentRequestTicket.Headline.Closed,
            status = PaymentRequestTicket.Status.Group(paidCount = 1, paidPayers = emptyList()),
            action = PaymentRequestTicket.Action.None,
        )
        show { PaymentRequestTicketCard(ticket, Modifier.width(300.dp)) }

        val count = bounds("1 paid")
        val lineRight = count.left + layoutOf("1 paid").getLineRight(0)
        assertEquals(bounds("Closed").right, lineRight, 1f)
    }

    @Test
    fun `the paid count trails the faces`() {
        val withFaces = payable.copy(
            status = PaymentRequestTicket.Status.Group(paidCount = 2, paidPayers = listOf(List(16) { 2 }, List(16) { 3 })),
        )
        show { PaymentRequestTicketCard(withFaces, Modifier.width(300.dp), onPay = {}) }
        val card = composeRule.onNodeWithTag(PAYMENT_REQUEST_TICKET_TAG).fetchSemanticsNode().boundsInRoot
        val count = bounds("2 paid")
        val pad = 16f * composeRule.density.density
        assertTrue(count.right >= card.right - pad - 1f, "count $count card $card")
    }

    @Test
    fun `nobody paid yet leads the foot`() {
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}) }
        val status = bounds("Nobody's paid yet")
        val lineLeft = status.left + layoutOf("Nobody's paid yet").getLineLeft(0)
        assertEquals(bounds("Request").left, lineLeft, 1f)
    }

    @Test
    fun `the status line is 13 Regular`() {
        show { PaymentRequestTicketCard(payable, Modifier.width(300.dp), onPay = {}) }
        val status = styleOf("Nobody's paid yet")
        assertEquals(13.sp, status.fontSize)
        assertEquals(FontWeight.Normal, status.fontWeight)
    }

    private fun bounds(text: String): androidx.compose.ui.geometry.Rect =
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun styleOf(text: String) = layoutOf(text).layoutInput.style

    private fun layoutOf(text: String): androidx.compose.ui.text.TextLayoutResult {
        composeRule.waitForIdle()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
        return layouts.single()
    }

    @Test
    fun rendersTickets() = render(dark = true, fileName = "payment_request_ticket.png")

    @Test
    fun rendersTicketsLight() = render(dark = false, fileName = "payment_request_ticket_light.png")

    private fun render(dark: Boolean, fileName: String) {
        composeRule.mainClock.autoAdvance = false
        show(dark) {
            val width = Modifier.width(300.dp)
            PaymentRequestTicketCard(payable, width, onPay = {})
            PaymentRequestTicketCard(
                payable.copy(
                    title = null,
                    status = PaymentRequestTicket.Status.Group(paidCount = 2, paidPayers = listOf(List(16) { 2 }, List(16) { 3 })),
                    action = PaymentRequestTicket.Action.Paid("$46.60", paidOn = null),
                ),
                width,
            )
            PaymentRequestTicketCard(
                payable.copy(
                    from = "From you · anyone in the group",
                    status = PaymentRequestTicket.Status.Group(paidCount = 1, paidPayers = listOf(List(16) { 2 })),
                    action = PaymentRequestTicket.Action.Collected("$46.60"),
                ),
                width,
            )
            PaymentRequestTicketCard(
                payable.copy(
                    audience = PaymentRequestTicket.Audience.Dm,
                    headline = PaymentRequestTicket.Headline.Closed,
                    title = null,
                    from = "From Sam",
                    status = PaymentRequestTicket.Status.Dm(isPaid = false),
                    action = PaymentRequestTicket.Action.None,
                ),
                width,
            )
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, fileName)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
