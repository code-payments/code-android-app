package com.flipcash.app.messenger.internal.invites.mention

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.IdempotencyKey
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The spec's unit cases for the offers a sent mention raises; numbers are the spec's. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class MentionInviteOffersTest {

    private val services = FakeServices()
    private val ledger = MentionInviteLedger()

    private fun TestScope.offers() = MentionInviteOffers(services, ledger, this, EmptyCoroutineContext)

    /** A message that the server took, with its pass run as far as it can go. */
    private fun TestScope.send(offers: MentionInviteOffers, text: String, chat: MentionInviteChat = group) {
        offers.messageSending(text, chat)(true)
        runCurrent()
    }

    private val fee = Fiat(fiat = 1.0, currencyCode = CurrencyCode.USD)

    @Test
    fun `1 an existing DM gets the link and the strip leaves after the check`() = runTest {
        services.dms[BOB] = dm(BOB)
        val offers = offers()

        send(offers, "hey @bob")
        val offer = offers.strip.value!!
        assertEquals(MentionInviteRules.Route.Existing(dm(BOB)), offer.route)
        assertEquals("bob", offer.typedName)

        offers.sendFree(offer)
        runCurrent()
        assertEquals(listOf(dm(BOB) to LINK), services.posted)
        assertEquals(MentionInviteOffer.Phase.Sent, offer.state.value.phase)
        assertEquals(offer, offers.strip.value)

        advanceTimeBy(501)
        assertNull(offers.strip.value)
        assertTrue(services.started.isEmpty())
    }

    @Test
    fun `2 and 3 members, self, unknown, blocked and DM chats raise nothing`() = runTest {
        services.memberships[BOB] = Membership.Member
        services.people["me"] = services.people.getValue("bob").copy(userId = ME, isOwn = true)
        services.blocked += CAROL
        val offers = offers()

        send(offers, "@bob @me @nobody @carol")
        assertNull(offers.strip.value)

        services.memberships.clear()
        send(offers, "@bob", group.copy(isGroup = false))
        assertNull(offers.strip.value)
    }

    @Test
    fun `4 a shared group opens the DM free with that group as proof`() = runTest {
        services.shared[BOB] = G
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        assertEquals(MentionInviteRules.Route.FreeStart(G), offer.route)

        offers.sendFree(offer)
        runCurrent()
        assertEquals(listOf(BOB to G), services.started)
        assertEquals(listOf(dm(BOB) to LINK), services.posted)
        assertEquals(0, services.payments)
    }

    @Test
    fun `5 no shared group pays the fee, waits for the DM and sends the link`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        assertTrue(offer.isPaid)
        offers.openTray(offer)
        assertEquals(offer, offers.tray.value)

        services.dmAfterPayment = dm(BOB)
        assertEquals(PaidSendOutcome.Sent, offers.sendPaid(offer, fee, MINT))
        assertEquals(1, services.payments)
        assertEquals(listOf(dm(BOB) to LINK), services.posted)

        offers.finish(offer)
        assertNull(offers.tray.value)
        assertNull(offers.strip.value)
    }

    @Test
    fun `6 and 14 closing an offer sends nothing and it is not raised again`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        offers.finish(offers.strip.value!!)
        send(offers, "@bob")

        assertNull(offers.strip.value)
        assertTrue(services.posted.isEmpty())
        assertEquals(0, services.payments)
    }

    @Test
    fun `7 a paid DM that never appears ends Payment Sent and blocks the person everywhere`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(MentionInviteOffer.Phase.PaymentSent, offer.state.value.phase)
        assertTrue(services.posted.isEmpty())

        offers.finish(offer)
        send(offers, "@bob", group.copy(id = G1))
        assertNull(offers.strip.value)
    }

    @Test
    fun `11 a failed search raises nothing and leaves the person open to a later mention`() = runTest {
        services.searchFails = true
        val offers = offers()

        send(offers, "@bob")
        assertNull(offers.strip.value)

        services.searchFails = false
        send(offers, "@bob")
        assertTrue(offers.strip.value!!.isPaid)
    }

    @Test
    fun `12 a refused free start is a known failure that never pays`() = runTest {
        services.shared[BOB] = G
        services.startRefused = true
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()

        assertEquals(MentionInviteOffer.State(failureId = 1), offer.state.value)
        assertTrue(services.posted.isEmpty())

        services.startRefused = false
        offers.sendFree(offer)
        runCurrent()
        assertEquals(listOf(dm(BOB) to LINK), services.posted)
        assertEquals(0, services.payments)
    }

    @Test
    fun `13 the next offer takes the strip when the first is done`() = runTest {
        val offers = offers()

        send(offers, "@bob @carol")
        val bob = offers.strip.value!!
        assertEquals("bob", bob.typedName)

        offers.finish(bob)
        assertEquals("carol", offers.strip.value?.typedName)
    }

    @Test
    fun `15 and 16 the link follows whether the sender can invite`() = runTest {
        services.dms[BOB] = dm(BOB)
        services.dms[CAROL] = dm(CAROL)
        val offers = offers()

        send(offers, "@bob", group.copy(canInvite = false))
        offers.sendFree(offers.strip.value!!)
        advanceTimeBy(501)
        send(offers, "@carol", group.copy(canInvite = true))
        offers.sendFree(offers.strip.value!!)
        advanceTimeBy(501)

        assertEquals(listOf(false, true), services.linkRequests)
    }

    @Test
    fun `17 a link that cannot be made sends nothing and pays nothing`() = runTest {
        services.link = null
        services.shared[BOB] = G
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()
        assertEquals(1, offer.state.value.failureId)

        send(offers, "@carol")
        offers.finish(offer)
        val paid = offers.strip.value!!
        offers.openTray(paid)
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(paid, fee, MINT))

        assertTrue(services.started.isEmpty())
        assertTrue(services.posted.isEmpty())
        assertEquals(0, services.payments)
    }

    @Test
    fun `18 a failed DM send is a known failure and closing it does not reprompt`() = runTest {
        services.dms[BOB] = dm(BOB)
        services.postFails = true
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()
        assertEquals(1, offer.state.value.failureId)

        offers.finish(offer)
        send(offers, "@bob")
        assertNull(offers.strip.value)
    }

    @Test
    fun `19 a member set that cannot be read raises nothing`() = runTest {
        services.memberships[BOB] = Membership.Unknown
        val offers = offers()

        send(offers, "@bob")
        assertNull(offers.strip.value)
    }

    @Test
    fun `20 a double tap sends once`() = runTest {
        services.dms[BOB] = dm(BOB)
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        offers.sendFree(offer)
        runCurrent()

        assertEquals(1, services.posted.size)
    }

    @Test
    fun `21 a payment with no answer ends unknown and blocks the person`() = runTest {
        services.payResult = Result.failure(IllegalStateException("stream closed"))
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(MentionInviteOffer.Phase.PaymentUnknown, offer.state.value.phase)
        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(1, services.payments)
        assertTrue(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `a payment cancelled mid-flight stays blocked`() = runTest {
        services.payGate = CompletableDeferred()
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = launch { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        swipe.cancelAndJoin()

        assertEquals(MentionInviteOffer.Phase.PaymentUnknown, offer.state.value.phase)
        assertTrue(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `22 a payment stopped before it was sent rests on the same tray`() = runTest {
        services.payResult = Result.failure(StartChattingPayer.PaymentBlocked())
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(MentionInviteOffer.State(), offer.state.value)
        assertEquals(offer, offers.tray.value)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `a refused payment can be swiped again`() = runTest {
        services.payResult = Result.failure(SubmitIntentError.Signature())
        services.dmAfterPayment = dm(BOB)
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(offer, fee, MINT))
        assertFalse(ledger.isPaidBlocked(offer.key.payee))

        services.payResult = Result.success(null)
        assertEquals(PaidSendOutcome.Sent, offers.sendPaid(offer, fee, MINT))
        assertEquals(2, services.payments)
    }

    @Test
    fun `25 a link send that fails after payment retries without paying again`() = runTest {
        services.dmAfterPayment = dm(BOB)
        services.postFails = true
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(offer, fee, MINT))

        services.postFails = false
        assertEquals(PaidSendOutcome.Sent, offers.sendPaid(offer, fee, MINT))
        assertEquals(1, services.payments)
        assertEquals(listOf(dm(BOB) to LINK), services.posted)
    }

    @Test
    fun `26 a second tray for the same person refuses to pay while the first is in flight`() = runTest {
        services.payGate = CompletableDeferred()
        services.dmAfterPayment = dm(BOB)
        val first = offers()
        val second = offers()

        send(first, "@bob")
        send(second, "@bob", group.copy(id = G1))
        val one = first.strip.value!!
        val two = second.strip.value!!
        first.openTray(one)
        second.openTray(two)

        val swipe = launch { first.sendPaid(one, fee, MINT) }
        runCurrent()
        assertEquals(PaidSendOutcome.Silent, second.sendPaid(two, fee, MINT))
        assertEquals(MentionInviteOffer.Phase.PaymentUnknown, two.state.value.phase)
        assertEquals(1, services.payments)

        services.payGate!!.complete(Unit)
        swipe.join()
    }

    @Test
    fun `a queued paid offer is dropped once the person is blocked`() = runTest {
        services.payResult = Result.failure(IllegalStateException("stream closed"))
        val other = offers()
        val offers = offers()

        send(offers, "@carol @bob")
        send(other, "@bob", group.copy(id = G1))
        other.openTray(other.strip.value!!)
        other.sendPaid(other.strip.value!!, fee, MINT)

        offers.finish(offers.strip.value!!)
        assertNull(offers.strip.value)
    }

    @Test
    fun `27 leaving mid-lookup raises nothing and a later mention may`() = runTest {
        val lookup = CompletableDeferred<Unit>()
        services.searchGates[BOB] = lookup
        val offers = offers()

        send(offers, "@bob")
        offers.leave()
        lookup.complete(Unit)
        runCurrent()
        assertNull(offers.strip.value)

        services.searchGates.clear()
        send(offers, "@bob")
        assertEquals("bob", offers.strip.value?.typedName)
    }

    @Test
    fun `27 leaving keeps the shown offer and withdraws the queued one`() = runTest {
        val offers = offers()

        send(offers, "@bob @carol")
        offers.presented(offers.strip.value!!)
        offers.leave()
        send(offers, "@bob @carol")

        assertEquals("carol", offers.strip.value?.typedName)
    }

    @Test
    fun `27 an offer the strip never showed may be raised again`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        offers.leave()
        send(offers, "@bob")

        assertEquals("bob", offers.strip.value?.typedName)
    }

    @Test
    fun `an offer the strip showed is not raised again`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        offers.presented(offers.strip.value!!)
        offers.leave()
        send(offers, "@bob")

        assertNull(offers.strip.value)
    }

    @Test
    fun `an offer that already left the strip cannot be marked seen`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        val gone = offers.strip.value!!
        offers.leave()
        offers.presented(gone)
        send(offers, "@bob")

        assertEquals("bob", offers.strip.value?.typedName)
    }

    @Test
    fun `27 coming back does not wait on the lookup left behind`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.searchGates[BOB] = gate
        val offers = offers()

        send(offers, "@bob")
        assertTrue(services.held)
        offers.leave()
        assertFalse(services.held)

        services.searchGates.clear()
        send(offers, "@bob")
        val offer = offers.strip.value!!
        assertEquals("bob", offer.typedName)

        gate.complete(Unit)
        runCurrent()
        assertEquals(offer, offers.strip.value)
        assertFalse(services.held)
    }

    @Test
    fun `a row closed with its X does not send`() = runTest {
        services.dms[BOB] = dm(BOB)
        services.dms[CAROL] = dm(CAROL)
        val offers = offers()

        send(offers, "@bob @carol")
        val closed = offers.strip.value!!
        offers.finish(closed)
        offers.sendFree(closed)
        runCurrent()

        assertTrue(services.posted.isEmpty())
        assertEquals(MentionInviteOffer.Phase.Ready, closed.state.value.phase)
        assertEquals("carol", offers.strip.value?.typedName)
    }

    @Test
    fun `a message with no mention takes no push hold`() = runTest {
        val offers = offers()

        offers.messageSending("hello", group)

        assertFalse(services.held)
    }

    @Test
    fun `the message is scanned on the worker`() = runTest {
        val worker = RecordingDispatcher()
        val offers = MentionInviteOffers(services, ledger, this, worker)

        send(offers, "@bob")

        assertTrue(worker.dispatched > 0)
        assertEquals("bob", offers.strip.value?.typedName)
    }

    @Test
    fun `27 a lookup cut off with its screen does not hold the person`() = runTest {
        services.searchGates[BOB] = CompletableDeferred()
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val offers = MentionInviteOffers(services, ledger, screen, EmptyCoroutineContext)

        offers.messageSending("@bob", group)(true)
        runCurrent()
        offers.close()
        screen.cancel()
        runCurrent()

        services.searchGates.clear()
        val next = offers()
        send(next, "@bob")
        assertEquals("bob", next.strip.value?.typedName)
    }

    @Test
    fun `28 a second send never overtakes the first one's lookups`() = runTest {
        val slow = CompletableDeferred<Unit>()
        services.searchGates[BOB] = slow
        val offers = offers()

        val first = offers.messageSending("@bob", group)
        val second = offers.messageSending("@carol", group)
        second(true)
        first(true)
        runCurrent()
        assertNull(offers.strip.value)

        slow.complete(Unit)
        runCurrent()
        assertEquals("bob", offers.strip.value?.typedName)
        offers.finish(offers.strip.value!!)
        assertEquals("carol", offers.strip.value?.typedName)
    }

    @Test
    fun `a message the server refused raises nothing and does not stall the next`() = runTest {
        val offers = offers()

        offers.messageSending("@bob", group)(false)
        send(offers, "@carol")

        assertEquals("carol", offers.strip.value?.typedName)
    }

    @Test
    fun `a DM lookup that fails raises nothing and pays nothing`() = runTest {
        val offers = offers()

        services.dmLookupFails = true
        send(offers, "@bob")
        assertNull(offers.strip.value)

        services.dmLookupFails = false
        services.dmLookupThrows = true
        send(offers, "@bob")
        assertNull(offers.strip.value)

        services.dmLookupThrows = false
        send(offers, "@bob")
        assertTrue(offers.strip.value!!.isPaid)
    }

    @Test
    fun `a DM lookup that fails at the swipe is a known failure that never pays`() = runTest {
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        services.dmLookupFails = true
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(offer, fee, MINT))
        services.dmLookupFails = false
        services.dmLookupThrows = true
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(offer, fee, MINT))

        assertEquals(0, services.payments)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `the swipe pays with the token, fee and account it showed`() = runTest {
        services.dmAfterPayment = dm(BOB)
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        offers.sendPaid(offer, fee, MINT)

        assertEquals(listOf(PaymentQuote(ME, MINT, fee)), services.quotes)
    }

    @Test
    fun `a payment stopped because the confirmation is stale asks for a fresh swipe`() = runTest {
        services.payResult = Result.failure(StartChattingPayer.ConsentChanged())
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(MentionInviteOffer.State(), offer.state.value)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `a failure before submission can be swiped again`() = runTest {
        services.payResult = Result.failure(StartChattingPayer.NotSubmitted())
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)

        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(offer, fee, MINT))
        assertFalse(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `an intent the server already has stays blocked, the other stale state does not`() = runTest {
        services.payResult = Result.failure(SubmitIntentError.StaleState(listOf("intent already exists")))
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        assertEquals(PaidSendOutcome.Silent, offers.sendPaid(offer, fee, MINT))
        assertEquals(MentionInviteOffer.Phase.PaymentUnknown, offer.state.value.phase)
        assertTrue(ledger.isPaidBlocked(offer.key.payee))

        offers.finish(offer)
        services.payResult = Result.failure(SubmitIntentError.StaleState(listOf("balance changed")))
        send(offers, "@carol")
        val next = offers.strip.value!!
        offers.openTray(next)
        assertEquals(PaidSendOutcome.Failed, offers.sendPaid(next, fee, MINT))
        assertFalse(ledger.isPaidBlocked(next.key.payee))
    }

    @Test
    fun `leaving while the link is made pays nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = launch { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        offers.leave()
        gate.complete(Unit)
        swipe.join()

        assertEquals(0, services.payments)
    }

    @Test
    fun `a tray closed while the link is made pays nothing when the link arrives`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = launch { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        offers.finish(offer)
        // Inside the wait: only the closed tray stands between this link and the payment.
        gate.complete(Unit)
        swipe.join()

        assertEquals(0, services.payments)
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
    }

    @Test
    fun `a link that never comes hands the swipe back and pays nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = async { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        assertEquals(MentionInviteOffer.Phase.Sending, offer.state.value.phase)

        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(swipe.isCompleted)
        assertEquals(PaidSendOutcome.Failed, swipe.await())
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
        assertEquals(1, offer.state.value.failureId)
        assertEquals(0, services.payments)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))

        // The link arriving now is nobody's go-ahead: the tray is still up and nothing was swiped.
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, services.payments)
        assertTrue(services.posted.isEmpty())
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
    }

    @Test
    fun `a link made after the wait ran out pays nothing until the next swipe`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        // The call does not stop when it is cancelled, so it returns its link late.
        services.linkIgnoresCancel = true
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = async { offers.sendPaid(offer, fee, MINT) }
        runCurrent()

        try {
            advanceTimeBy(10_001)
            runCurrent()
            assertTrue(swipe.isCompleted)
            assertEquals(PaidSendOutcome.Failed, swipe.await())
            assertEquals(0, services.payments)
        } finally {
            // Released on a failure too: a call that ignores cancellation would hold the test open.
            gate.complete(Unit)
        }
        runCurrent()
        assertEquals(0, services.payments)
        assertTrue(services.posted.isEmpty())
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
        assertEquals(1, offer.state.value.failureId)

        services.linkGate = null
        offers.sendPaid(offer, fee, MINT)
        assertEquals(1, services.payments)
    }

    @Test
    fun `a swipe whose screen went away while the link was made pays nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
        val offers = MentionInviteOffers(services, ledger, screen, EmptyCoroutineContext)

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        // As the swipe control runs it: not cancelled with its caller.
        val swipe = async { withContext(NonCancellable) { offers.sendPaid(offer, fee, MINT) } }
        runCurrent()
        screen.cancel()
        runCurrent()

        assertTrue(swipe.isCompleted)
        assertEquals(PaidSendOutcome.Failed, swipe.await())
        gate.complete(Unit)
        runCurrent()
        assertEquals(0, services.payments)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))
    }

    @Test
    fun `a stored DM read that never answers hands the swipe back and pays nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        // Held from the swipe on; the lookup that raised the offer has already answered.
        services.dmLookupGate = gate
        val swipe = async { offers.sendPaid(offer, fee, MINT) }
        runCurrent()

        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(swipe.isCompleted)
        assertEquals(PaidSendOutcome.Failed, swipe.await())
        assertEquals(0, services.payments)
        assertFalse(ledger.isPaidBlocked(offer.key.payee))

        gate.complete(Unit)
        runCurrent()
        assertEquals(0, services.payments)
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
    }

    @Test
    fun `a link made inside the wait pays once and waits the full time for the DM`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = async { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        advanceTimeBy(9_000)
        runCurrent()
        assertFalse(swipe.isCompleted)
        gate.complete(Unit)
        swipe.await()

        assertEquals(1, services.payments)
        assertEquals(listOf(10.seconds), services.dmWaits)
    }

    @Test
    fun `a payment that is never answered stays blocked however long it takes`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.payGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = async { offers.sendPaid(offer, fee, MINT) }
        runCurrent()

        advanceTimeBy(60_000)
        runCurrent()
        assertFalse(swipe.isCompleted)
        assertEquals(1, services.payments)
        assertTrue(ledger.isPaidBlocked(offer.key.payee))
        assertEquals(MentionInviteOffer.Phase.Sending, offer.state.value.phase)

        gate.complete(Unit)
        swipe.await()
        assertEquals(1, services.payments)
    }

    @Test
    fun `a free invite whose link never comes fails and posts nothing`() = runTest {
        services.dms[BOB] = dm(BOB)
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()
        assertEquals(MentionInviteOffer.Phase.Sending, offer.state.value.phase)

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
        assertEquals(1, offer.state.value.failureId)

        gate.complete(Unit)
        runCurrent()
        assertTrue(services.posted.isEmpty())
    }

    @Test
    fun `a free DM that never opens fails the invite and posts nothing`() = runTest {
        services.shared[BOB] = G
        val gate = CompletableDeferred<Unit>()
        services.startGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()

        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(MentionInviteOffer.Phase.Ready, offer.state.value.phase)
        assertEquals(1, offer.state.value.failureId)

        gate.complete(Unit)
        runCurrent()
        assertTrue(services.posted.isEmpty())
    }

    @Test
    fun `an account that changed gets nothing posted`() = runTest {
        services.dms[BOB] = dm(BOB)
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        services.owner = CAROL
        offers.sendFree(offer)
        runCurrent()

        assertTrue(services.posted.isEmpty())
        assertEquals(1, offer.state.value.failureId)
    }

    @Test
    fun `an account that changed starts no DM`() = runTest {
        services.shared[BOB] = G
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()
        services.owner = CAROL
        gate.complete(Unit)
        runCurrent()

        assertTrue(services.started.isEmpty())
        assertEquals(1, offer.state.value.failureId)
    }

    @Test
    fun `an account that changed while the link was made pays nothing`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.linkGate = gate
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = launch { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        services.owner = CAROL
        gate.complete(Unit)
        swipe.join()

        assertEquals(0, services.payments)
        assertTrue(services.posted.isEmpty())
    }

    @Test
    fun `an account that changed while paying posts nothing from the new one`() = runTest {
        val gate = CompletableDeferred<Unit>()
        services.payGate = gate
        services.dmAfterPayment = dm(BOB)
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.openTray(offer)
        val swipe = launch { offers.sendPaid(offer, fee, MINT) }
        runCurrent()
        services.owner = CAROL
        gate.complete(Unit)
        swipe.join()

        assertTrue(services.posted.isEmpty())
        assertEquals(MentionInviteOffer.Phase.PaymentSent, offer.state.value.phase)
    }

    @Test
    fun `try again sends the same message rather than a second one`() = runTest {
        services.dms[BOB] = dm(BOB)
        services.postFails = true
        val offers = offers()

        send(offers, "@bob")
        val offer = offers.strip.value!!
        offers.sendFree(offer)
        runCurrent()
        services.postFails = false
        offers.sendFree(offer)
        runCurrent()

        assertEquals(2, services.messageIds.size)
        assertEquals(services.messageIds[0], services.messageIds[1])
    }

    @Test
    fun `the push ask is held while looking up and while the paid tray is up`() = runTest {
        val offers = offers()

        val delivered = offers.messageSending("@bob", group)
        assertTrue(services.held)
        delivered(true)
        runCurrent()
        assertFalse(services.held)

        val offer = offers.strip.value!!
        offers.openTray(offer)
        assertTrue(services.held)
        offers.finish(offer)
        assertTrue(services.held)
        offers.trayGone()
        assertFalse(services.held)
    }

    private val group = MentionInviteChat(id = HERE, isGroup = true, isPrivate = true, canInvite = true)

    internal class FakeServices : MentionInviteServices {
        override var owner: ID? = ME

        val people = mutableMapOf("bob" to person(BOB, "bob"), "carol" to person(CAROL, "carol"))
        val memberships = mutableMapOf<ID, Membership>()
        val blocked = mutableSetOf<ID>()
        val dms = mutableMapOf<ID, ChatId>()
        val shared = mutableMapOf<ID, ChatId>()
        val searchGates = mutableMapOf<ID, CompletableDeferred<Unit>>()
        var searchFails = false
        var link: String? = LINK
        val linkRequests = mutableListOf<Boolean>()
        var startRefused = false
        val started = mutableListOf<Pair<ID, ChatId>>()
        var postFails = false
        val posted = mutableListOf<Pair<ChatId, String>>()
        var payments = 0
        var payResult: Result<ChatId?> = Result.success(null)
        var payGate: CompletableDeferred<Unit>? = null
        var dmAfterPayment: ChatId? = null
        var held = false
        var dmLookupFails = false
        var dmLookupThrows = false
        val quotes = mutableListOf<PaymentQuote>()
        val messageIds = mutableListOf<List<Byte>>()
        var linkGate: CompletableDeferred<Unit>? = null
        var linkIgnoresCancel = false
        var dmLookupGate: CompletableDeferred<Unit>? = null
        var startGate: CompletableDeferred<Unit>? = null
        val dmWaits = mutableListOf<Duration>()

        override suspend fun person(username: String) = people[username]

        override suspend fun membership(user: ID, chat: MentionInviteChat) =
            memberships[user] ?: Membership.NotMember

        override suspend fun isBlocked(user: ID) = user in blocked

        override suspend fun existingDm(user: ID): DmLookup {
            dmLookupGate?.await()
            if (dmLookupThrows) error("the store is gone")
            if (dmLookupFails) return DmLookup.Unavailable
            return dms[user]?.let { DmLookup.Found(it) } ?: DmLookup.Absent
        }

        override suspend fun sharedGroup(user: ID, excluding: ChatId): ChatId? {
            searchGates[user]?.await()
            if (searchFails) throw MentionInviteRules.SearchTimedOut()
            return shared[user]
        }

        override suspend fun inviteLink(group: ChatId, canInvite: Boolean): String? {
            linkRequests += canInvite
            if (linkIgnoresCancel) withContext(NonCancellable) { linkGate?.await() } else linkGate?.await()
            return link
        }

        override suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): ChatId? {
            startGate?.await()
            if (startRefused) return null
            started += recipient to rosterProof
            return dm(recipient)
        }

        override suspend fun post(text: String, to: ChatId, messageId: ClientMessageId): Boolean {
            messageIds += messageId.bytes.toList()
            if (postFails) return false
            posted += to to text
            return true
        }

        override suspend fun waitForDm(user: ID, timeout: Duration): ChatId? {
            dmWaits += timeout
            return dmAfterPayment
        }

        override fun fee(person: MentionInvitePerson) =
            flowOf(Fiat(fiat = 1.0, currencyCode = CurrencyCode.USD))

        /** Null while the wallet holds nothing to pay with. */
        var token: Token? = Token.usdf

        override fun paymentToken(): Flow<Token> = token?.let { flowOf(it) } ?: emptyFlow()

        override suspend fun pay(
            person: MentionInvitePerson,
            quote: PaymentQuote,
            stillOffered: () -> Boolean,
        ): Result<ChatId?> {
            quotes += quote
            payments++
            payGate?.await()
            return payResult
        }

        override fun holdPushAsk(owner: Any, held: Boolean) {
            this.held = held
        }
    }

    internal companion object {
        const val LINK = "https://app.flipcash.com/chat/invite#s=secret"

        val ME: ID = List(16) { 1 }
        val BOB: ID = List(16) { 2 }
        val CAROL: ID = List(16) { 3 }

        val MINT = Mint(List(32) { 9 })

        val HERE = ChatId(List(32) { 10 })
        val G = ChatId(List(32) { 11 })
        val G1 = ChatId(List(32) { 12 })

        fun dm(user: ID) = ChatId(List(32) { (user.first() + 100).toByte() })

        fun person(id: ID, username: String) = MentionInvitePerson(
            userId = id,
            profile = UserProfile(
                displayName = username,
                socialAccounts = emptyList(),
                phoneNumber = null,
                email = null,
                userId = id,
                username = username,
            ),
            isOwn = false,
        )
    }
}
