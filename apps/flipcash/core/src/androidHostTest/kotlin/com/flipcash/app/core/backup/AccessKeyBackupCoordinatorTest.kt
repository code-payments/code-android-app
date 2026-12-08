package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyBackupRecord.BackedUp
import com.flipcash.app.core.backup.AccessKeyBackupRecord.Required
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Spec A1–A3 and B2/B5, and the Access Key gate's payment rows (3, 3a–3i), as the coordinator
 * applies them to a running session. The pure gate itself is covered by [AccessKeyFundingVectorsTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccessKeyBackupCoordinatorTest {

    private class MemoryStore(private val startedInGroupMoney: Boolean) : AccessKeyBackupStore {
        val records = mutableMapOf<String, AccessKeyBackupRecord>()
        var writes = 0
        var failReads = false

        /** Per-owner gates that hold a read open, to check what happens while it is in flight. */
        val readGates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun read(owner: String): AccessKeyBackupRecord? {
            readGates[owner]?.await()
            if (failReads) throw IllegalStateException("unreadable")
            val stored = records[owner]
            val migrated = AccessKeyBackupPolicy.migrated(stored, startedInGroupMoney)
            if (migrated != null && migrated != stored) {
                records[owner] = migrated
                writes++
            }
            return migrated
        }

        /** Held open by a test to check what moves before the write completes. */
        var gate: CompletableDeferred<Unit>? = null
        var failWrites = false

        override suspend fun write(owner: String, record: AccessKeyBackupRecord) {
            gate?.await()
            if (failWrites) throw IllegalStateException("disk full")
            if (records[owner] == AccessKeyBackupRecord.BackedUp) return
            writes++
            records[owner] = record
        }

        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) {
            records[owner] = record
        }
    }

    /** The pending top-up record, as the payments module's store reports it. */
    private class FakePendingTopUps : AccessKeyPendingTopUps {
        var pending = false

        /** What the launch read answers when its request has ended; null reads as [pending]. */
        var pendingForOpenRequest: Boolean? = null
        var fails = false
        var gate: CompletableDeferred<Unit>? = null
        var reads = 0

        override suspend fun hasPending(owner: String): Boolean {
            reads++
            gate?.await()
            if (fails) throw IllegalStateException("unreadable")
            return pending
        }

        override suspend fun hasPendingForOpenRequest(owner: String): Boolean =
            pendingForOpenRequest?.also { hasPending(owner) } ?: hasPending(owner)
    }

    /** The server balance fetch that follows a payment's result. */
    private class FakeRefresher : AccessKeyBalanceRefresher {
        var result: List<Holding>? = emptyList()
        var gate: CompletableDeferred<Unit>? = null
        var calls = 0

        override suspend fun refresh(): List<Holding>? {
            calls++
            gate?.await()
            return result
        }
    }

    private val usdfMint = Mint.usdf.base58()
    private val otherMint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val owner = "owner"

    private val pending = FakePendingTopUps()
    private val refresher = FakeRefresher()

    private fun usdf(quarks: Long) = Holding(usdfMint, quarks.toULong())
    private fun other(quarks: Long) = Holding(otherMint, quarks.toULong())

    /** One cent of Dollars: the least that funds the account. */
    private val oneCent = listOf(usdf(10_000))
    private val subCent = listOf(usdf(9_999))

    private fun TestScope.coordinator(
        stored: AccessKeyBackupRecord?,
        startedInGroupMoney: Boolean = true,
        store: MemoryStore = MemoryStore(startedInGroupMoney),
    ): Pair<AccessKeyBackupCoordinator, MemoryStore> {
        if (stored != null) store.records[owner] = stored
        val coordinator = AccessKeyBackupCoordinator(
            store = store,
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
            pendingTopUps = pending,
        )
        coordinator.setBalanceRefresher(refresher)
        return coordinator to store
    }

    private suspend fun AccessKeyBackupCoordinator.openOwner() = open("owner")

    private val AccessKeyBackupCoordinator.isPresenting get() = state.value.isPresenting
    private val AccessKeyBackupCoordinator.record get() = state.value.record
    private val AccessKeyBackupCoordinator.allowsPushAsk get() = state.value.allowsPushAsk

    private fun AccessKeyBackupCoordinator.atGroupsRoot() =
        updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)

    private fun AccessKeyBackupCoordinator.inChat() =
        updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

    /** A balance update from the server. */
    private fun AccessKeyBackupCoordinator.serverBalance(holdings: List<Holding>) =
        balanceDidChange(holdings, isServerLoaded = true)

    private fun TestScope.pass(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }


    /** A coordinator for [stored] with the account open. */
    private suspend fun TestScope.opened(
        stored: AccessKeyBackupRecord? = Required,
        startedInGroupMoney: Boolean = true,
    ) = coordinator(stored, startedInGroupMoney).first.also { it.openOwner() }

    /** Open, with the server reporting no money yet. */
    private suspend fun TestScope.unfunded() = opened().also { it.serverBalance(emptyList()) }

    /** The request is open: a presentation covers the Groups root. */
    private fun AccessKeyBackupCoordinator.atOpenRequest() =
        updateSurface(isGroupsRootIdle = false, hasOpenPresentation = true)

    /** A payment whose top-up lands in the wallet, then ends with the server reporting [after]. */
    private fun TestScope.topUpPayment(coordinator: AccessKeyBackupCoordinator, after: List<Holding>?) {
        coordinator.paymentDidBegin()
        coordinator.serverBalance(listOf(usdf(500_000)))
        refresher.result = after
        coordinator.paymentDidEnd()
        runCurrent()
    }

    private fun AccessKeyBackupCoordinator.assertPresenting(expected: Boolean, message: String? = null) =
        assertEquals(expected, isPresenting, message)

    // A1

    @Test
    fun `A1 row 17a - the upgrade migration writes required for an account that started in Group Money`() = runTest {
        val (coordinator, store) = coordinator(stored = null)
        coordinator.openOwner()
        assertEquals(Required, coordinator.record)
        assertEquals(Required, store.records[owner])
    }

    @Test
    fun `A1 rows 17 and 18 - an account made through the old onboarding writes nothing and is never prompted`() = runTest {
        val (coordinator, store) = coordinator(stored = null, startedInGroupMoney = false)
        coordinator.openOwner()
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()
        coordinator.serverBalance(oneCent)
        assertNull(coordinator.record)
        assertEquals(0, store.writes)
        coordinator.assertPresenting(false)
        assertTrue(coordinator.allowsPushAsk)
        assertTrue(coordinator.state.value.allowsAddMoneyPushAsk)
    }

    @Test
    fun `A1 - a signed-out session holds no record and never prompts`() = runTest {
        val (coordinator, _) = coordinator(stored = Required)
        coordinator.open(null)
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()
        coordinator.serverBalance(oneCent)
        assertNull(coordinator.record)
        coordinator.assertPresenting(false)
    }

    // A2

    @Test
    fun `A2 row 1 - money arriving on the Groups root presents the prompt, and nothing is stored for it`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(emptyList())
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent)

        coordinator.assertPresenting(true)
        assertEquals(Required, store.records[owner])
        assertEquals(0, store.writes)
    }

    @Test
    fun `A2 row 1 - money arriving during a settling payment presents after it ends`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()
        coordinator.beginSettling()

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.endSettling()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 row 2 - money arriving in a chat waits for the Groups root`() = runTest {
        val coordinator = unfunded()
        coordinator.appDidBecomeActive()
        coordinator.inChat()

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 row 2 - money arriving in a chat presents on the next foreground`() = runTest {
        val coordinator = opened()
        coordinator.inChat()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.appDidBecomeActive()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 - a foreground before the first server balance arms the launch check`() = runTest {
        val coordinator = opened()
        coordinator.appDidBecomeActive()
        coordinator.inChat()
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent)

        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 - a launch check that finds the account unfunded is spent, whether the foreground came before or after the load`() = runTest {
        for (foregroundBeforeLoad in listOf(false, true)) {
            val (coordinator, _) = coordinator(stored = Required)
            if (foregroundBeforeLoad) coordinator.appDidBecomeActive()
            coordinator.openOwner()
            if (!foregroundBeforeLoad) coordinator.appDidBecomeActive()
            coordinator.inChat()
            coordinator.serverBalance(emptyList())

            coordinator.serverBalance(oneCent)
            coordinator.assertPresenting(false, "foregroundBeforeLoad=$foregroundBeforeLoad: later money presented over the chat")

            coordinator.atGroupsRoot()
            coordinator.assertPresenting(true, "foregroundBeforeLoad=$foregroundBeforeLoad")
        }
    }

    @Test
    fun `A2 - a foreground that beats the first account load still arms the launch check`() = runTest {
        val (coordinator, _) = coordinator(stored = Required)
        coordinator.appDidBecomeActive()

        coordinator.openOwner()
        coordinator.inChat()
        coordinator.serverBalance(oneCent)

        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 - a cached balance never presents, and is not read at the launch check`() = runTest {
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()

        coordinator.balanceDidChange(oneCent, isServerLoaded = false)
        coordinator.assertPresenting(false)

        coordinator.serverBalance(emptyList())
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 row 4 - an account funded at upgrade presents at the next safe screen`() = runTest {
        val coordinator = opened(stored = null)
        coordinator.atOpenRequest()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A2 row 15 - an account backed up in Settings is never prompted`() = runTest {
        val coordinator = opened(stored = BackedUp)
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)
    }

    // Minimum funded amount and no latch (rows 3b-3e)

    @Test
    fun `row 3b - money received while a request or payment flow is open waits for the Groups root`() = runTest {
        val coordinator = unfunded()
        coordinator.atOpenRequest()

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3c - money spent before leaving the chat never prompts, and money received later does`() = runTest {
        val coordinator = unfunded()
        coordinator.inChat()

        coordinator.serverBalance(oneCent)
        coordinator.serverBalance(emptyList())
        coordinator.atGroupsRoot()
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3d - less than a cent of Dollars never prompts, at the safe screen or on later updates`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.serverBalance(subCent)
        coordinator.assertPresenting(false)
        coordinator.serverBalance(listOf(usdf(1)))
        coordinator.appDidBecomeActive()
        coordinator.atGroupsRoot()
        coordinator.assertPresenting(false)
    }

    @Test
    fun `row 3e - one cent of Dollars prompts`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(subCent)
        coordinator.atGroupsRoot()
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3e - one quark of any other token prompts, and zero quarks do not`() = runTest {
        val coordinator = opened()
        coordinator.atGroupsRoot()

        coordinator.serverBalance(listOf(other(0)))
        coordinator.assertPresenting(false)

        coordinator.serverBalance(listOf(other(1)))
        coordinator.assertPresenting(true)
    }

    // Direct request payments (rows 3, 3a, 3f-3i)

    @Test
    fun `row 3 - a request paid with the wallet that spends the top-up never prompts, and a leftover under a cent does not either`() = runTest {
        for ((after, prompts) in listOf(emptyList<Holding>() to false, subCent to false, oneCent to true)) {
            refresher.calls = 0
            val coordinator = unfunded()
            coordinator.atGroupsRoot()

            coordinator.paymentDidBegin()
            coordinator.serverBalance(listOf(usdf(500_000))) // the top-up lands
            coordinator.assertPresenting(false, "the top-up prompted while the payment was in flight")
            refresher.result = after
            coordinator.paymentDidEnd()
            runCurrent()

            coordinator.assertPresenting(prompts, "wallet left at $after")
            assertEquals(1, refresher.calls)
            assertEquals(0, coordinator.state.value.paymentsInFlight)
        }
    }

    @Test
    fun `row 3a - a failed payment leaves the top-up, and the prompt waits for the Groups root or the next foreground`() = runTest {
        // Surface the user is on when the payment fails -> how the prompt then arrives.
        for (viaForeground in listOf(false, true)) {
            val coordinator = unfunded()
            if (viaForeground) coordinator.inChat() else coordinator.atOpenRequest()

            topUpPayment(coordinator, after = oneCent) // the payment failed
            coordinator.assertPresenting(false, "viaForeground=$viaForeground: prompted while the request was open")

            if (viaForeground) coordinator.appDidBecomeActive() else coordinator.atGroupsRoot()
            coordinator.assertPresenting(true, "viaForeground=$viaForeground")
        }
    }

    @Test
    fun `row 3f - at launch a record blocks the prompt unless its request has ended`() = runTest {
        // pendingForOpenRequest: null reads as the plain record, so the request is not known to have ended.
        for ((forOpenRequest, blocks) in listOf(null to true, false to false, true to true)) {
            pending.pending = true
            pending.pendingForOpenRequest = forOpenRequest
            val coordinator = opened()
            coordinator.atGroupsRoot()
            coordinator.appDidBecomeActive()

            coordinator.serverBalance(oneCent)

            assertEquals(blocks, coordinator.state.value.hasPendingTopUp, "request open=$forOpenRequest")
            coordinator.assertPresenting(!blocks, "request open=$forOpenRequest")
            if (blocks) {
                coordinator.appDidBecomeActive()
                coordinator.assertPresenting(false, "request open=$forOpenRequest: a foreground released the record")
            }
        }
    }

    @Test
    fun `row 3f - after a payment a record blocks the prompt only while its request is open`() = runTest {
        for (requestOpen in listOf(false, true)) {
            pending.pending = false
            val coordinator = unfunded()
            coordinator.inChat()
            coordinator.paymentDidBegin()
            coordinator.serverBalance(oneCent)
            pending.pending = true // a leftover record is there
            pending.pendingForOpenRequest = requestOpen
            refresher.result = oneCent
            coordinator.paymentDidEnd()
            runCurrent()

            assertEquals(requestOpen, coordinator.state.value.hasPendingTopUp, "request open=$requestOpen after the payment")
            coordinator.appDidBecomeActive() // row 3a: the prompt presents at the next foreground
            runCurrent()
            assertEquals(requestOpen, coordinator.state.value.hasPendingTopUp, "request open=$requestOpen after a foreground")
            coordinator.assertPresenting(!requestOpen, "request open=$requestOpen")
        }
    }

    @Test
    fun `row 3f - a foreground re-reads the record, so one whose request has since ended stops blocking`() = runTest {
        pending.pending = true
        pending.pendingForOpenRequest = true
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.appDidBecomeActive()
        coordinator.assertPresenting(false, "a record whose request is still open stopped blocking")

        pending.pendingForOpenRequest = false // connectivity is back, or the request ended
        coordinator.appDidBecomeActive()
        runCurrent()

        assertFalse(coordinator.state.value.hasPendingTopUp)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3f - a read of the record that fails leaves it counting, at launch or at a foreground, and the next foreground retries`() = runTest {
        for (failsAtLaunch in listOf(true, false)) {
            pending.pending = true
            pending.fails = failsAtLaunch
            val coordinator = opened()
            coordinator.atGroupsRoot()
            coordinator.serverBalance(oneCent)
            assertTrue(coordinator.state.value.isLoaded)
            assertTrue(coordinator.state.value.hasPendingTopUp, "failsAtLaunch=$failsAtLaunch")
            coordinator.assertPresenting(false, "prompted on a record the read could not rule out")

            pending.fails = true // a failing foreground keeps it counting
            coordinator.appDidBecomeActive()
            runCurrent()
            assertTrue(coordinator.state.value.hasPendingTopUp, "failsAtLaunch=$failsAtLaunch after a failed foreground")
            coordinator.assertPresenting(false)

            pending.fails = false
            pending.pending = false // the retry finds no record
            coordinator.appDidBecomeActive()
            runCurrent()
            assertFalse(coordinator.state.value.hasPendingTopUp)
            coordinator.assertPresenting(true, "failsAtLaunch=$failsAtLaunch")
        }
    }

    @Test
    fun `row 3f - a foreground re-read that never answers ends at the fetch bound and leaves the record counting`() = runTest {
        pending.pending = true
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        pending.pendingForOpenRequest = false

        pending.gate = CompletableDeferred() // the read never answers
        coordinator.appDidBecomeActive()
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)

        assertTrue(coordinator.state.value.hasPendingTopUp)
        coordinator.assertPresenting(false)

        pending.gate = null // the next foreground reads it
        coordinator.appDidBecomeActive()
        runCurrent()
        assertFalse(coordinator.state.value.hasPendingTopUp)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3f - a foreground does not re-read when there is no record, or while a payment is in flight`() = runTest {
        for (paymentInFlight in listOf(false, true)) {
            pending.pending = paymentInFlight
            val coordinator = opened()
            if (paymentInFlight) coordinator.paymentDidBegin() else coordinator.appDidBecomeActive()
            val afterOpen = pending.reads

            coordinator.appDidBecomeActive()
            runCurrent()

            assertEquals(afterOpen, pending.reads, "paymentInFlight=$paymentInFlight")
        }
    }

    @Test
    fun `row 3f - a pending top-up record that resolves through a payment is read again after its result`() = runTest {
        pending.pending = true
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.paymentDidBegin()
        pending.pending = false // the retry sent the payment and cleared the record
        refresher.result = emptyList()
        coordinator.paymentDidEnd()
        runCurrent()

        assertFalse(coordinator.state.value.hasPendingTopUp)
        coordinator.assertPresenting(false)
    }

    @Test
    fun `row 3f - with no pending record the balance is read at once and prompts when the top-up is in the wallet`() = runTest {
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()

        coordinator.serverBalance(oneCent)

        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3f - a launch read of the pending record that never answers leaves it counting within one timeout`() = runTest {
        val gate = CompletableDeferred<Unit>().also { pending.gate = it }
        val (coordinator, _) = coordinator(stored = Required)

        val opening = async { coordinator.openOwner() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)

        assertTrue(opening.isCompleted, "open waited on a pending record read that never answers")
        assertTrue(coordinator.state.value.isLoaded)
        assertTrue(coordinator.state.value.hasPendingTopUp)
        gate.complete(Unit)
    }

    @Test
    fun `row 3g - backgrounding during a payment never prompts while it is in flight, nor once it completes`() = runTest {
        for (atRoot in listOf(false, true)) {
            val coordinator = unfunded()
            if (atRoot) coordinator.atGroupsRoot() else coordinator.inChat()

            coordinator.paymentDidBegin()
            coordinator.serverBalance(listOf(usdf(500_000))) // the top-up lands
            coordinator.appDidBecomeActive() // the app is reopened before the payment finishes
            coordinator.assertPresenting(false, "atRoot=$atRoot: prompted at a foreground with a payment in flight")

            refresher.result = emptyList()
            coordinator.paymentDidEnd()
            runCurrent()
            coordinator.assertPresenting(false, "atRoot=$atRoot: prompted once the payment completed")
        }
    }

    @Test
    fun `row 3g then 3a - a foreground in flight keeps its arm, so a failed payment presents at the next presentation point`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin() // Pay tapped
        coordinator.serverBalance(oneCent) // the top-up lands
        coordinator.inChat() // the user is in the request's chat
        coordinator.appDidBecomeActive() // backgrounded and reopened mid-payment
        coordinator.assertPresenting(false, "prompted at a foreground with a payment in flight")

        refresher.result = oneCent // the payment failed; the top-up stays in the wallet
        coordinator.paymentDidEnd()
        runCurrent()

        coordinator.assertPresenting(true, "the foreground's arm was spent while the payment was in flight")
    }

    @Test
    fun `row 3g then 3 - a foreground in flight whose payment completes spends its arm, so later money waits for the Groups root`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin()
        coordinator.serverBalance(oneCent)
        coordinator.inChat()
        coordinator.appDidBecomeActive()

        refresher.result = emptyList() // the payment completed and spent the top-up
        coordinator.paymentDidEnd()
        runCurrent()
        coordinator.assertPresenting(false)

        coordinator.serverBalance(oneCent) // money arrives later, in the chat
        coordinator.assertPresenting(false, "a spent foreground arm presented over the chat")
        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3h - the Groups root during a payment prompts neither in flight nor before the refresh arrives`() = runTest {
        val coordinator = unfunded()
        coordinator.inChat()

        coordinator.paymentDidBegin()
        coordinator.serverBalance(oneCent)
        coordinator.atGroupsRoot() // the user reaches the Groups root while the payment is in flight
        coordinator.assertPresenting(false, "prompted at the Groups root with a payment in flight")

        val gate = CompletableDeferred<Unit>().also { refresher.gate = it }
        refresher.result = oneCent
        coordinator.paymentDidEnd()
        runCurrent()
        assertTrue(coordinator.state.value.isBalanceRefreshOwed)
        coordinator.assertPresenting(false, "prompted before the balance refresh arrived")

        // A server balance push in the gap does not stand in for the refresh.
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        gate.complete(Unit)
        runCurrent()

        assertFalse(coordinator.state.value.isBalanceRefreshOwed)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `row 3h - the refresh that follows a payment reads the current balance, so spent money never prompts`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin()
        coordinator.serverBalance(oneCent)
        val gate = CompletableDeferred<Unit>().also { refresher.gate = it }
        refresher.result = emptyList()
        coordinator.paymentDidEnd()
        gate.complete(Unit)
        runCurrent()

        coordinator.assertPresenting(false)
        assertEquals(emptyList(), coordinator.state.value.holdings)
    }

    @Test
    fun `row 3i - a cancelled wallet sheet clears the flag with nothing moved and no prompt`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin()
        assertEquals(1, coordinator.state.value.paymentsInFlight)
        refresher.result = emptyList()
        coordinator.paymentDidEnd()
        runCurrent()

        assertEquals(0, coordinator.state.value.paymentsInFlight)
        assertFalse(coordinator.state.value.isBalanceRefreshOwed)
        coordinator.assertPresenting(false)
    }

    @Test
    fun `row 3i - a cancelled sheet on an account that already holds a cent prompts once the refresh arrives`() = runTest {
        val coordinator = opened()
        coordinator.atOpenRequest()
        coordinator.serverBalance(oneCent)

        coordinator.paymentDidBegin()
        refresher.result = oneCent
        coordinator.paymentDidEnd()
        runCurrent()
        coordinator.assertPresenting(false)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    @Test
    fun `a refresh that fails stays owed, and the next foreground tries it again`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin()
        coordinator.serverBalance(oneCent)
        refresher.result = null
        coordinator.paymentDidEnd()
        runCurrent()
        assertTrue(coordinator.state.value.isBalanceRefreshOwed)
        coordinator.assertPresenting(false)

        refresher.result = oneCent
        coordinator.appDidBecomeActive()
        runCurrent()

        assertFalse(coordinator.state.value.isBalanceRefreshOwed)
        assertEquals(2, refresher.calls)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `a refresh that never answers gives up within one timeout and stays owed`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()
        val gate = CompletableDeferred<Unit>().also { refresher.gate = it }

        coordinator.paymentDidBegin()
        coordinator.serverBalance(oneCent)
        coordinator.paymentDidEnd()
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)

        assertTrue(coordinator.state.value.isBalanceRefreshOwed)
        coordinator.assertPresenting(false)
        gate.complete(Unit)
    }

    @Test
    fun `a refresh that began before another payment is dropped`() = runTest {
        val coordinator = unfunded()
        coordinator.atGroupsRoot()

        coordinator.paymentDidBegin()
        val gate = CompletableDeferred<Unit>().also { refresher.gate = it }
        refresher.result = oneCent
        coordinator.paymentDidEnd()
        coordinator.paymentDidBegin() // a second payment starts before the first refresh answers
        gate.complete(Unit)
        runCurrent()

        assertEquals(1, coordinator.state.value.paymentsInFlight)
        assertEquals(emptyList(), coordinator.state.value.holdings, "a stale refresh was applied")
        coordinator.assertPresenting(false)
    }

    @Test
    fun `two payments in flight hold the prompt until the last ends`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = true)
        coordinator.paymentDidBegin()
        coordinator.paymentDidBegin()

        refresher.result = oneCent
        coordinator.paymentDidEnd()
        runCurrent()
        coordinator.atGroupsRoot()
        coordinator.assertPresenting(false)
        assertEquals(0, refresher.calls)

        coordinator.paymentDidEnd()
        runCurrent()
        assertEquals(1, refresher.calls)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `a payment end with nothing in flight changes nothing`() = runTest {
        val coordinator = unfunded()

        coordinator.paymentDidEnd()
        runCurrent()

        assertEquals(0, coordinator.state.value.paymentsInFlight)
        assertFalse(coordinator.state.value.isBalanceRefreshOwed)
        assertEquals(0, refresher.calls)
    }

    @Test
    fun `switching accounts drops the payment in flight`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.serverBalance(oneCent)
        coordinator.paymentDidBegin()
        store.records["other"] = Required

        coordinator.open("other")

        assertEquals(0, coordinator.state.value.paymentsInFlight)
        assertFalse(coordinator.state.value.isBalanceRefreshOwed)
        assertFalse(coordinator.state.value.isBalanceLoaded)
    }

    @Test
    fun `a refresh that returns after an account switch is dropped`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.serverBalance(emptyList())
        coordinator.paymentDidBegin()
        val gate = CompletableDeferred<Unit>().also { refresher.gate = it }
        refresher.result = oneCent
        coordinator.paymentDidEnd()
        store.records["other"] = Required

        coordinator.open("other")
        coordinator.atGroupsRoot()
        gate.complete(Unit)
        runCurrent()

        assertEquals(emptyList(), coordinator.state.value.holdings)
        coordinator.assertPresenting(false)
    }

    // A3

    @Test
    fun `A3 row 6 - a prompt killed mid-way presents again at the next launch`() = runTest {
        val store = MemoryStore(startedInGroupMoney = true)
        val (first, _) = coordinator(stored = Required, store = store)
        first.openOwner()
        first.atGroupsRoot()
        first.serverBalance(oneCent)
        first.assertPresenting(true)

        val (relaunched, _) = coordinator(stored = null, store = store)
        relaunched.openOwner()
        relaunched.appDidBecomeActive()
        relaunched.inChat()
        relaunched.serverBalance(oneCent)
        relaunched.assertPresenting(true)
    }

    @Test
    fun `A3 - the prompt keeps showing when the balance drops below the minimum, and cannot finish before the backup`() = runTest {
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)

        coordinator.serverBalance(emptyList())
        coordinator.assertPresenting(true)
        assertFalse(coordinator.allowsPushAsk)
        coordinator.promptDidFinish()
        coordinator.assertPresenting(true)

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        coordinator.assertPresenting(false)
    }

    @Test
    fun `A6 - the backup is stored before the success state ends`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)

        assertEquals(BackedUp, store.records[owner])
        coordinator.assertPresenting(true)
    }

    @Test
    fun `A3 - an open sheet holds the prompt until it closes`() = runTest {
        val coordinator = opened()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = true)
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(false)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
    }

    // B5

    @Test
    fun `B5 row 28 - push asks wait while the prompt is pending`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        assertFalse(coordinator.allowsPushAsk)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
        assertFalse(coordinator.allowsPushAsk)
    }

    @Test
    fun `B5 - push asks wait until the next foreground after the prompt completes, but the notifications card does not`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        assertFalse(coordinator.state.value.allowsNotificationsCard)

        coordinator.atGroupsRoot()
        coordinator.assertPresenting(true)
        assertFalse(coordinator.state.value.allowsNotificationsCard)

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        assertFalse(coordinator.allowsPushAsk)
        assertTrue(coordinator.state.value.allowsNotificationsCard)

        coordinator.appDidBecomeActive()
        assertTrue(coordinator.allowsPushAsk)
        coordinator.assertPresenting(false)
    }

    @Test
    fun `B5 - a payment in flight does not release the push ask or the card for a funded account that owes a backup`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        assertFalse(coordinator.allowsPushAsk)

        coordinator.paymentDidBegin()

        assertFalse(coordinator.allowsPushAsk, "a payment in flight released the push ask")
        assertFalse(coordinator.state.value.allowsNotificationsCard, "a payment in flight released the card")
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `B5 - a counting top-up record does not release the push ask or the card for a funded account that owes a backup`() = runTest {
        pending.pending = true
        val coordinator = opened()
        coordinator.serverBalance(oneCent)

        assertTrue(coordinator.state.value.hasPendingTopUp)
        assertFalse(coordinator.allowsPushAsk, "a counting record released the push ask")
        assertFalse(coordinator.state.value.allowsNotificationsCard, "a counting record released the card")
    }

    @Test
    fun `B5 - a refresh still owed after a payment does not release the push ask`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        coordinator.paymentDidBegin()
        refresher.gate = CompletableDeferred()
        coordinator.paymentDidEnd()

        assertTrue(coordinator.state.value.isBalanceRefreshOwed)
        assertFalse(coordinator.allowsPushAsk)
    }

    @Test
    fun `B5 - the push ask is released once the payment spends the top-up`() = runTest {
        val coordinator = opened()
        coordinator.serverBalance(oneCent)
        coordinator.paymentDidBegin()
        refresher.result = emptyList()
        coordinator.paymentDidEnd()
        runCurrent()

        assertTrue(coordinator.allowsPushAsk)
    }

    @Test
    fun `B5 - an account that owes nothing, or is unfunded, allows push asks`() = runTest {
        assertTrue(opened(stored = BackedUp).allowsPushAsk)

        val unfunded = opened()
        unfunded.serverBalance(subCent)
        assertTrue(unfunded.allowsPushAsk)
    }

    // B2

    @Test
    fun `B2 row 21 - the origin picks the rule, so Add Money is held by an owed backup and a transaction ask is not`() = runTest {
        val coordinator = opened()
        assertTrue(coordinator.allowsPushAsk)
        assertTrue(coordinator.state.value.allowsPushAsk(PushAskOrigin.Transaction))
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
        assertFalse(coordinator.state.value.allowsAddMoneyPushAsk)
    }

    @Test
    fun `B2 row 21 - Add Money stays held for a funded account that owes a backup, then follows the gate`() = runTest {
        val coordinator = opened()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.Transaction))
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        // Backed up, but the gate waits for the next foreground (B5).
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))

        coordinator.appDidBecomeActive()
        assertTrue(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `reset for testing puts the account back to owing a backup`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()

        coordinator.resetForTesting()

        assertEquals(Required, coordinator.record)
        assertEquals(Required, store.records[owner])
        coordinator.assertPresenting(false)
    }

    // A1 (write-then-transition)

    @Test
    fun `a backup on a store that never answers shows success at once and is stored at the next foreground`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.atGroupsRoot()
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        val gate = CompletableDeferred<Unit>().also { store.gate = it }

        val result = async(UnconfinedTestDispatcher(testScheduler)) { coordinator.recordBackup(AccessKeyBackupMethod.Photos) }

        assertTrue(result.isCompleted, "recordBackup waited on a write that never answers")
        assertTrue(result.await())
        assertEquals(BackedUp, coordinator.record)
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        assertEquals(Required, store.records[owner])

        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        store.gate = null
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(BackedUp, store.records[owner])
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        gate.complete(Unit)
        collector.cancel()
    }

    @Test
    fun `a backup whose write fails still shows success and is stored at the next foreground`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        store.failWrites = true

        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        assertEquals(BackedUp, coordinator.record)
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        assertEquals(Required, store.records[owner])

        store.failWrites = false
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(BackedUp, store.records[owner])
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        collector.cancel()
    }

    @Test
    fun `an unsaved backup stands when the account is opened again before the store takes it`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        store.failWrites = true
        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        coordinator.open("other")
        store.failWrites = false
        coordinator.openOwner()
        runCurrent()

        assertEquals(BackedUp, coordinator.record)
        assertEquals(BackedUp, store.records[owner])
    }

    @Test
    fun `an account that is already backed up reports success without a second event`() = runTest {
        val coordinator = opened(stored = BackedUp)
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }

        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        assertTrue(events.isEmpty())
        collector.cancel()
    }

    // A2 (account switch) and A3 (cold launch)

    @Test
    fun `switching accounts ends the previous prompt before the new record is read`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)
        store.records["other"] = BackedUp
        val gate = CompletableDeferred<Unit>().also { store.readGates["other"] = it }

        val opening = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.open("other") }

        assertEquals("other", coordinator.state.value.owner)
        coordinator.assertPresenting(false)
        assertNull(coordinator.record)
        assertEquals(emptyList(), coordinator.state.value.holdings)
        // The record is not known yet, so push asks keep waiting rather than reading as backed up.
        assertFalse(coordinator.allowsPushAsk)

        gate.complete(Unit)
        opening.join()

        assertEquals(BackedUp, coordinator.record)
        assertTrue(coordinator.allowsPushAsk)
    }

    @Test
    fun `a read that returns after another switch is dropped`() = runTest {
        val (coordinator, store) = coordinator(stored = null)
        store.records["first"] = Required
        store.records["second"] = BackedUp
        val gate = CompletableDeferred<Unit>().also { store.readGates["first"] = it }
        val late = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.open("first") }

        coordinator.open("second")
        gate.complete(Unit)
        late.join()

        assertEquals("second", coordinator.state.value.owner)
        assertEquals(BackedUp, coordinator.record)
    }

    @Test
    fun `switching to another account drops the foreground arm`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        coordinator.openOwner()
        coordinator.atOpenRequest()
        coordinator.appDidBecomeActive()
        store.records["other"] = Required

        coordinator.open("other")
        coordinator.inChat()
        coordinator.serverBalance(oneCent)

        coordinator.assertPresenting(false)
    }

    @Test
    fun `a record read that never answers leaves the account unloaded until a foreground reads it`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        val gate = CompletableDeferred<Unit>().also { store.readGates[owner] = it }

        val opening = async { coordinator.openOwner() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(opening.isCompleted, "open waited on a read that never answers")
        val state = coordinator.state.value
        assertFalse(state.isLoaded)
        assertFalse(state.isPresenting)
        assertFalse(state.allowsPushAsk, "a failed read is not read as backed up")

        gate.complete(Unit)
        coordinator.atGroupsRoot()
        coordinator.appDidBecomeActive()
        runCurrent()
        assertTrue(coordinator.state.value.isLoaded)
        assertEquals(Required, coordinator.record)

        coordinator.serverBalance(oneCent)
        coordinator.assertPresenting(true)
    }

    @Test
    fun `a record read that fails leaves the account unloaded until a foreground reads it`() = runTest {
        val (coordinator, store) = coordinator(stored = Required)
        store.failReads = true

        coordinator.openOwner()
        coordinator.atGroupsRoot()
        coordinator.serverBalance(oneCent)
        assertFalse(coordinator.state.value.isLoaded)
        coordinator.assertPresenting(false)
        assertFalse(coordinator.allowsPushAsk)

        store.failReads = false
        coordinator.appDidBecomeActive()
        runCurrent()

        assertTrue(coordinator.state.value.isLoaded)
        coordinator.assertPresenting(true)
    }
}
