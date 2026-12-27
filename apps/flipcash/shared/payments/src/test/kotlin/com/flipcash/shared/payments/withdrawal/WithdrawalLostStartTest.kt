package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.flipcash.shared.payments.withdrawal.FakeWithdrawalTransport.Submit
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.GetSwapError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import java.io.File
import java.io.IOException
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A StartSwap that never reached the server ends its swipe, and nothing pays for that swap afterwards. The real
 * executor runs over the file-backed store the app uses, and every funding goes through that store's gate. Only the
 * server is faked.
 */
class WithdrawalLostStartTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val account = accountKey.base58()
    private val owner = mockk<AccountCluster>(relaxed = true) { every { authorityPublicKey } returns accountKey }
    private val moony = Mint(List(32) { 7 })
    private val bits = Mint(List(32) { 9 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val dir: File = createTempDirectory("withdrawal-lost-start").toFile()
    private val file = File(dir, "attempts.preferences_pb")
    private var syncFolder: (File) -> Unit = {}
    private val clock = WithdrawalClock { SWIPE }
    private val fake = FakeWithdrawalTransport(account)
    private val transport = GateSpy(fake)

    private var process: Job = SupervisorJob()
    private var store = openStore()
    private var executor = newExecutor()

    /** Runs [beforeGate] as a funding is about to ask whether it may be signed. */
    private class GateSpy(private val fake: FakeWithdrawalTransport) : WithdrawalTransport by fake {
        var beforeGate: suspend () -> Unit = {}

        /** The session the swipe came from ended, and the same account has signed in again. */
        var signedInAgain = false

        override fun isSignedIn(owner: AccountCluster) = !signedInAgain && fake.isSignedIn(owner)

        private fun asked(mayFund: suspend () -> Boolean): suspend () -> Boolean = {
            beforeGate()
            mayFund()
        }

        override suspend fun sell(
            owner: AccountCluster, sell: ApprovedSell, swapId: SwapId,
            fundingIntentId: List<Byte>, mayFund: suspend () -> Boolean, willSign: suspend (PricedSell) -> Boolean,
        ) = fake.sell(owner, sell, swapId, fundingIntentId, asked(mayFund), willSign)

        override suspend fun withdraw(
            owner: AccountCluster, send: ApprovedSend, destination: PublicKey, destinationOwner: PublicKey,
            swapId: SwapId, fundingIntentId: List<Byte>,
            mayFund: suspend () -> Boolean,
        ) = fake.withdraw(owner, send, destination, destinationOwner, swapId, fundingIntentId, asked(mayFund))

        override suspend fun fund(
            owner: AccountCluster, debit: ApprovedDebit, fundingIntentId: List<Byte>, mayFund: suspend () -> Boolean,
            willSign: suspend (PricedSell) -> Boolean,
        ) = fake.fund(owner, debit, fundingIntentId, asked(mayFund), willSign)
    }

    /** The swap whose start is lost, and how many sales are final by then. */
    private enum class Leg(val completedSells: Int) {
        Send(0), FirstSale(0), SecondSale(1), SendAfterSale(1);

        val isSale get() = this == FirstSale || this == SecondSale
    }

    private class Killed : Error("the app was killed")

    private fun openStore(): WithdrawalStore = DataStoreWithdrawalStore(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + process), produceFile = { file }),
        file = { file },
        syncFolder = { syncFolder(it) },
    )

    private fun newExecutor() = WithdrawalExecutor(transport, store, trust = { true }, pause = {}, clock = clock)

    /** Ends the process and starts another on the same file, once [whileDead] has run. */
    private suspend fun recreateProcess(whileDead: () -> Unit = {}) {
        process.cancelAndJoin()
        whileDead()
        process = SupervisorJob()
        store = openStore()
        executor = newExecutor()
    }

    @AfterTest
    fun cleanUp() {
        dir.setWritable(true)
        runBlocking { process.cancelAndJoin() }
        dir.deleteRecursively()
    }

    private suspend fun review(amount: Long): WithdrawalAuthorization {
        val authorizer = WithdrawalAuthorizer(fake, store, clock)
        val card = authorizer.review(owner, fake.verifiedRate!!.currency).getOrThrow()
        return authorizer.authorize(owner, card, amount, destination, destinationOwner).getOrThrow()
    }

    /** A review whose [leg] the server answers with [script]. */
    private suspend fun review(leg: Leg, script: Submit): WithdrawalAuthorization = when (leg) {
        Leg.Send -> {
            fake.serverDollars = 10_000_000
            fake.withdrawScripts += script
            review(5_000_000)
        }

        Leg.FirstSale, Leg.SecondSale -> {
            fake.serverDollars = 2_000_000
            fake.hold(moony, 3_000_000)
            fake.hold(bits, 10_000_000)
            repeat(leg.completedSells) { fake.sellScripts += Submit.Accept() }
            fake.sellScripts += script
            review(8_000_000).also { assertEquals(2, it.sells.size) }
        }

        Leg.SendAfterSale -> {
            fake.serverDollars = 1_000_000
            fake.hold(moony, 9_000_000)
            fake.withdrawScripts += script
            review(5_000_000).also { assertEquals(1, it.sells.size) }
        }
    }

    private suspend fun submit(authorization: WithdrawalAuthorization, at: Long = SWIPE) =
        executor.submit(authorization, owner, at)

    private suspend fun stored() = assertIs<StoredWithdrawal.Available>(store.read(account))

    private suspend fun kept() = assertNotNull(stored().attempt)

    private fun hidden(missing: Boolean) {
        fake.getSwapMissing = missing
        fake.pendingMissing = missing
    }

    private fun starts() = fake.sells.map { it.swapId } + fake.withdrawals.map { it.swapId }

    private fun fundingIds() = fake.sells.map { it.fundingIntentId } + fake.withdrawals.map { it.fundingIntentId }

    /** The swaps the server was paid for. */
    private fun paid() = fake.swaps.values.count { it.view.state != SwapState.CREATED }

    /** The swipe ended as a failure that counts its final sales, and Withdraw is open again. */
    private suspend fun assertLetGo(outcome: WithdrawalOutcome, leg: Leg) {
        val failed = assertIs<WithdrawalOutcome.Failed>(outcome, leg.name)
        assertEquals(leg.completedSells, failed.completedSells, leg.name)
        assertEquals(WithdrawalFailure.PostSend, failed.failure, leg.name)
        assertRoute(WithdrawalScreen.SendFailed, failed, leg)
        assertNull(stored().attempt, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
        assertEquals(leg.completedSells + 1, starts().size, "${leg.name} was started again")
    }

    /** [failed] opens [screen], or 4.3d once a sale is final. */
    private fun assertRoute(screen: WithdrawalScreen, failed: WithdrawalOutcome.Failed, leg: Leg) {
        val expected = if (leg.completedSells > 0) WithdrawalScreen.PartialConversion else screen
        assertEquals(expected, WithdrawalExecutor.route(failed.failure, failed.completedSells), leg.name)
        assertEquals(expected, failed.screen, leg.name)
    }

    /** Nothing changes for as long as it is asked about, by this process or the next. */
    private suspend fun assertStaysKept(authorization: WithdrawalAuthorization, what: String) {
        val before = kept()
        val starts = starts()
        val paid = paid()
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner), what)
        assertIs<WithdrawalOutcome.Pending>(executor.status(owner, authorization.id), what)
        recreateProcess()
        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner), what)
        assertIs<WithdrawalOutcome.Pending>(submit(authorization, SWIPE + 1), what)
        val another = authorization.copy(id = "another review")
        assertIs<WithdrawalOutcome.Pending>(submit(another, SWIPE + 2), what)
        assertEquals(before, kept(), what)
        assertEquals(starts, starts(), what)
        assertEquals(paid, paid(), what)
    }

    /** An attempt whose [leg] never reached the server and is still kept, since no lookup has answered yet. */
    private suspend fun keptUnanswered(leg: Leg): WithdrawalAuthorization {
        val authorization = review(leg, Submit.Unanswered(landed = false))
        transport.beforeGate = {}
        val goOffline: suspend () -> Unit = {
            if (starts().size == leg.completedSells + 1) fake.swapLookupError = GetSwapError.Other(IOException("offline"))
        }
        fake.onSell = goOffline
        fake.onWithdraw = goOffline
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        fake.swapLookupError = null
        assertEquals(WithdrawalSwapFunding(maySign = false, released = false), kept().inFlight?.funding, leg.name)
        return authorization
    }

    /** Puts [attempt] in the file in place of what is there. */
    private suspend fun rewrite(attempt: WithdrawalAttempt) {
        recreateProcess { assertTrue(file.delete()) }
        assertTrue(store.replace(account, expected = null, next = attempt))
        assertEquals(attempt, kept())
    }

    /** Each case on its own server, store and process. */
    private fun eachLeg(case: suspend WithdrawalLostStartTest.(Leg) -> Unit) = runTest {
        for (leg in Leg.entries) {
            val test = WithdrawalLostStartTest()
            try {
                test.case(leg)
            } finally {
                test.cleanUp()
            }
        }
    }

    // region a start that never reached the server

    @Test
    fun `a start that never reached the server ends the swipe`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Unanswered(landed = false))

        assertLetGo(submit(authorization), leg)
    }

    @Test
    fun `a start that never reached the server is let go once the lookups answer`() = eachLeg { leg ->
        keptUnanswered(leg)

        assertLetGo(executor.reconcile(owner), leg)
    }

    @Test
    fun `the same swipe delivered again lets it go`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)

        assertLetGo(submit(authorization), leg)
    }

    @Test
    fun `another swipe over it lets it go and starts nothing itself`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)

        val another = submit(authorization.copy(id = "another review"), SWIPE + 1)

        // The new swipe sold and sent nothing. It only says so when the one before it moved no money either.
        val refused = assertIs<WithdrawalOutcome.Failed>(another, leg.name)
        val (failure, screen) = when (leg.completedSells) {
            0 -> WithdrawalFailure.PreSend to WithdrawalScreen.NothingSent
            else -> WithdrawalFailure.BalanceChanged to WithdrawalScreen.BalanceChanged
        }
        assertEquals(failure, refused.failure, leg.name)
        assertEquals(0, refused.completedSells, leg.name)
        assertEquals(screen, WithdrawalExecutor.route(refused.failure, refused.completedSells), leg.name)
        assertEquals(screen, refused.screen, leg.name)
        assertNull(stored().attempt, leg.name)
        val letGo = assertNotNull(stored().result(authorization.id), leg.name)
        assertEquals(WithdrawalFailure.PostSend, letGo.failure, leg.name)
        assertEquals(leg.completedSells, letGo.completedSells, leg.name)
        assertEquals(leg.completedSells + 1, starts().size, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
    }

    @Test
    fun `a refused start ends the swipe, unless its funding may have been signed`() = eachLeg { leg ->
        val refusal = SwapError.Denied(emptyList())
        val authorization = review(leg, Submit.LeftCreated(refusal))
        val goMissing: suspend () -> Unit = { if (starts().size == leg.completedSells + 1) hidden(true) }
        fake.onSell = goMissing
        fake.onWithdraw = goMissing
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        assertStaysKept(authorization, leg.name)

        val refused = WithdrawalLostStartTest()
        try {
            val ended = refused.submit(refused.review(leg, Submit.Refuse(refusal)))
            assertEquals(leg.completedSells, assertIs<WithdrawalOutcome.Failed>(ended, leg.name).completedSells)
            assertNull(refused.stored().attempt, leg.name)
        } finally {
            refused.cleanUp()
        }
    }

    @Test
    fun `a refused start that is let go keeps the screen of its refusal`() = eachLeg { leg ->
        val fee = when {
            leg.isSale -> WithdrawalFailure.BalanceChanged to WithdrawalScreen.BalanceChanged
            else -> WithdrawalFailure.FeeExceedsAmount to WithdrawalScreen.FeeExceedsAmount
        }
        val sendFailed = WithdrawalFailure.PostSend to WithdrawalScreen.SendFailed
        for ((refusal, expected) in listOf(
            SwapError.Denied(listOf("swap would not generate a sell fee")) to fee,
            SwapError.InvalidSwap(listOf("insufficient balance")) to
                (WithdrawalFailure.BalanceChanged to WithdrawalScreen.BalanceChanged),
            SwapError.Denied(listOf("not today")) to sendFailed,
            SwapError.InvalidSwap(listOf("bad")) to sendFailed,
            SwapError.Signature() to sendFailed,
            SwapError.Unrecognized() to sendFailed,
        )) {
            val (failure, screen) = expected
            val test = WithdrawalLostStartTest()
            try {
                val ended = test.submit(test.review(leg, Submit.Refuse(refusal)))

                val failed = assertIs<WithdrawalOutcome.Failed>(ended, "${leg.name}, $refusal")
                assertEquals(failure, failed.failure, "${leg.name}, $refusal")
                assertEquals(leg.completedSells, failed.completedSells, "${leg.name}, $refusal")
                assertRoute(screen, failed, leg)
                assertEquals<Throwable?>(refusal, failed.cause, leg.name)
                assertNull(test.stored().attempt, leg.name)
            } finally {
                test.cleanUp()
            }
        }
    }

    /** StartSwap has no refusal of its own that says the rate went stale, so this asks the class directly. */
    @Test
    fun `a refusal for a stale rate opens the stale rate screen`() {
        for (refusal in listOf(SubmitIntentError.StaleState(listOf("stale")), ComputeVerifiedFiatError.StaleRate())) {
            for (sell in listOf(true, false)) {
                val failure = WithdrawalExecutor.classifyRefusal(refusal, sell)
                assertEquals(WithdrawalFailure.StaleRate, failure, "$refusal")
                assertEquals(WithdrawalScreen.StaleRate, WithdrawalExecutor.route(failure, completedSells = 0))
                assertEquals(WithdrawalScreen.PartialConversion, WithdrawalExecutor.route(failure, completedSells = 1))
            }
        }
    }

    @Test
    fun `the app killed after the record and before the start lets it go`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Accept())
        var written: ByteArray? = null
        fake.onDispatch = {
            if (starts().size == leg.completedSells) {
                // What is on disk before the request goes out is all the next process has.
                written = file.readBytes()
                throw Killed()
            }
        }
        assertFailsWith<Killed>(leg.name) { submit(authorization) }
        recreateProcess { file.writeBytes(checkNotNull(written)) }

        val finished = List(leg.completedSells) { WithdrawalSwapFunding(maySign = true) }
        assertEquals(finished + WithdrawalSwapFunding(maySign = false), kept().legs.map { it.funding }, leg.name)

        val failed = assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner), leg.name)
        assertEquals(leg.completedSells, failed.completedSells, leg.name)
        assertNull(stored().attempt, leg.name)
        assertEquals(leg.completedSells, starts().size, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
    }

    @Test
    fun `a fresh swipe after it is a new attempt with new ids`() = runTest {
        val lost = review(Leg.Send, Submit.Unanswered(landed = false))
        assertLetGo(submit(lost), Leg.Send)

        val fresh = review(5_000_000)
        assertNotEquals(lost.id, fresh.id)
        assertIs<WithdrawalOutcome.Sent>(submit(fresh, SWIPE + 1))

        assertEquals(2, starts().distinct().size)
        assertEquals(2, fundingIds().distinct().size)
        assertEquals(listOf(starts().last()), fake.swaps.keys.toList())
        assertEquals(1, paid())
    }

    // endregion

    // region a start that did reach the server

    @Test
    fun `a start whose answer was lost is found and paid once`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)

        assertIs<WithdrawalOutcome.Sent>(submit(authorization), leg.name)

        assertEquals(1, fake.funded.size, leg.name)
        assertEquals(starts().distinct(), starts(), leg.name)
        assertEquals(1, fake.withdrawals.size, leg.name)
    }

    @Test
    fun `a start only the pending list shows is kept, not let go`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        // Found by its place in the list, then its funding isn't allowed to go out.
        val goMissing: suspend () -> Unit = {
            if (starts().size == leg.completedSells + 1) {
                fake.getSwapMissing = true
                fake.fundError = IOException("offline")
                dir.setWritable(false)
            }
        }
        fake.onSell = goMissing
        fake.onWithdraw = goMissing

        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        dir.setWritable(true)

        assertIs<WithdrawalOutcome.Pending>(executor.reconcile(owner), leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = false, released = false), kept().inFlight?.funding, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
    }

    @Test
    fun `a funding signed with its answer lost stays kept`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Unanswered(landed = true))
        val goMissing: suspend () -> Unit = { if (starts().size == leg.completedSells + 1) hidden(true) }
        fake.onSell = goMissing
        fake.onWithdraw = goMissing

        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)

        assertEquals(WithdrawalSwapFunding(maySign = true), kept().inFlight?.funding, leg.name)
        assertStaysKept(authorization, leg.name)
        assertEquals(leg.completedSells + 1, paid(), leg.name)
    }

    @Test
    fun `a found swap whose record doesn't say is paid for once, after the record says it may be`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        val goOffline: suspend () -> Unit = {
            if (starts().size == leg.completedSells + 1) {
                fake.swapLookupError = GetSwapError.Other(IOException("offline"))
                fake.pendingLookupError = IOException("offline")
            }
        }
        fake.onSell = goOffline
        fake.onWithdraw = goOffline
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        fake.onSell = {}
        fake.onWithdraw = {}
        fake.swapLookupError = null
        fake.pendingLookupError = null
        // As a build from before the record said anything about paying left it.
        val old = WithdrawalSwapFunding()
        val attempt = kept()
        rewrite(attempt.copy(
            sells = attempt.sells.map { it.copy(funding = old) },
            withdrawal = attempt.withdrawal?.copy(funding = old),
        ))
        val lost = starts().last()
        var paying: WithdrawalSwapFunding? = null
        fake.onAwait = { if (paying == null) paying = kept().legs.single { it.swapId == lost }.funding }

        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1), leg.name)

        assertEquals(WithdrawalSwapFunding(maySign = true), paying, leg.name)
        assertEquals(listOf(fundingIds()[leg.completedSells]), fake.funded, leg.name)
        assertEquals(starts().distinct(), starts(), leg.name)
        assertEquals(1, fake.withdrawals.size, leg.name)
    }

    // endregion

    // region the gate

    @Test
    fun `nothing is paid for while another attempt is kept`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Accept())
        var other: WithdrawalAttempt? = null
        transport.beforeGate = {
            if (starts().size == leg.completedSells + 1) {
                val mine = kept()
                val theirs = mine.copy(startedAtMillis = SWIPE + 9)
                assertTrue(store.replace(account, mine, theirs))
                other = theirs
            }
        }

        val outcome = submit(authorization)

        assertIs<WithdrawalError.NotKept>(assertIs<WithdrawalOutcome.Pending>(outcome, leg.name).cause, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
        assertEquals(assertNotNull(other), kept(), leg.name)
    }

    @Test
    fun `nothing is paid for until the record says it may be, on disk`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Accept())
        transport.beforeGate = { if (starts().size == leg.completedSells + 1) assertTrue(dir.setWritable(false)) }

        val outcome = submit(authorization)

        assertIs<WithdrawalError.NotKept>(assertIs<WithdrawalOutcome.Pending>(outcome, leg.name).cause, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = false), kept().inFlight?.funding, leg.name)

        // The swap it left CREATED is paid for once the record can be written.
        transport.beforeGate = {}
        assertTrue(dir.setWritable(true))
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1), leg.name)
        assertEquals(1, fake.funded.size, leg.name)
        assertEquals(1, fake.withdrawals.size, leg.name)
    }

    @Test
    fun `nothing is paid for until the folder is synced`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Accept())
        syncFolder = { if (starts().size == leg.completedSells + 1) throw IOException("fsync failed") }

        val outcome = submit(authorization)

        assertIs<WithdrawalError.NotKept>(assertIs<WithdrawalOutcome.Pending>(outcome, leg.name).cause, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
        // The write itself went through, so the swap can't be let go.
        assertEquals(WithdrawalSwapFunding(maySign = true), kept().inFlight?.funding, leg.name)

        // Nor on the next look, which writes nothing.
        val again = submit(authorization, SWIPE + 1)
        assertIs<WithdrawalError.NotKept>(assertIs<WithdrawalOutcome.Pending>(again, leg.name).cause, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)

        syncFolder = {}
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 2), leg.name)
        assertEquals(1, fake.funded.size, leg.name)
        assertEquals(1, fake.withdrawals.size, leg.name)
    }

    @Test
    fun `a funding refused after the record allowed it waits when its swap is gone`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Accept())
        syncFolder = { if (starts().size == leg.completedSells + 1) throw IOException("fsync failed") }
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = true), kept().inFlight?.funding, leg.name)

        // Nothing was signed, but the record can't tell that from a funding whose answer was lost.
        syncFolder = {}
        hidden(true)

        assertStaysKept(authorization, leg.name)
        assertEquals(emptyList(), fake.funded, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
    }

    @Test
    fun `a found swap isn't paid for until the record says it may be`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        transport.beforeGate = { if (starts().size == leg.completedSells + 1) assertTrue(dir.setWritable(false)) }

        val outcome = submit(authorization)

        assertIs<WithdrawalError.NotKept>(assertIs<WithdrawalOutcome.Pending>(outcome, leg.name).cause, leg.name)
        assertEquals(emptyList(), fake.funded, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
    }

    @Test
    fun `a found swap that is gone when read again to pay for it is let go`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        var reads = 0
        // Only this swap goes. The sale before it is read again in between, and is still there.
        fake.onSwapRead = { if (starts().size == leg.completedSells + 1 && ++reads == 2) fake.swaps.remove(starts().last()) }

        assertLetGo(submit(authorization), leg)

        assertTrue(reads >= 2, leg.name)
        assertEquals(emptyList(), fake.funded, leg.name)
    }

    @Test
    fun `a stale save by the executor leaves the finished sales as paid for`() = runTest {
        val authorization = review(Leg.SecondSale, Submit.Accept())
        val seen = mutableListOf<List<WithdrawalSwapFunding>>()
        fake.onDispatch = { seen += kept().legs.map { it.funding } }

        assertIs<WithdrawalOutcome.Sent>(submit(authorization))

        val notSigned = WithdrawalSwapFunding(maySign = false)
        val signed = WithdrawalSwapFunding(maySign = true)
        // Each sale is marked final and settled from the copy written before its funding was allowed.
        assertEquals(listOf(listOf(notSigned), listOf(signed, notSigned), listOf(signed, signed, notSigned)), seen)
    }

    @Test
    fun `of the gate and a let go at once, exactly one wins`() = runBlocking {
        val authorization = review(Leg.Send, Submit.Accept())
        val swap = SwapId.generate()
        repeat(100) { round ->
            val name = "account $round"
            val attempt = WithdrawalAttempt(
                startedAtMillis = SWIPE,
                authorization = authorization.copy(account = name),
                withdrawal = WithdrawalSendRecord(swap, List(32) { 5 }, 5_000_000, WithdrawalSwapFunding.NotSigned),
            )
            assertTrue(store.replace(name, null, attempt))

            val allowed = async(Dispatchers.IO) { store.allowFunding(name, attempt) }
            val released = async(Dispatchers.IO) { store.letGo(name, attempt) }

            assertNotEquals(allowed.await(), released.await() != null, name)
            val funding = assertIs<StoredWithdrawal.Available>(store.read(name)).attempt?.withdrawal?.funding
            val expected = if (allowed.await()) WithdrawalSwapFunding(true, false) else WithdrawalSwapFunding(false, true)
            assertEquals(expected, funding, name)
        }
    }

    // endregion

    // region not enough to let go

    @Test
    fun `a lookup that fails keeps it`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)

        fake.swapLookupError = GetSwapError.Other(IOException("offline"))
        assertStaysKept(authorization, "${leg.name}, GetSwap failing over an empty list")

        fake.swapLookupError = null
        fake.pendingLookupError = IOException("offline")
        assertStaysKept(authorization, "${leg.name}, not found with the list failing")
    }

    @Test
    fun `a record that doesn't say, or may have been signed, is kept`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)
        val attempt = kept()
        for (maySign in listOf(null, true)) {
            val funding = WithdrawalSwapFunding(maySign, released = false)
            rewrite(attempt.withFunding(funding))
            assertStaysKept(authorization, "${leg.name}, $funding")
        }
    }

    @Test
    fun `a record that contradicts itself about being let go is kept`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)
        val attempt = kept()
        for (maySign in listOf(null, true)) {
            val funding = WithdrawalSwapFunding(maySign, released = true)
            rewrite(attempt.withFunding(funding))
            assertStaysKept(authorization, "${leg.name}, $funding")
        }
    }

    @Test
    fun `a finished sale marked as let go is kept`() = runTest {
        val authorization = keptUnanswered(Leg.SecondSale)
        val attempt = kept()
        val first = attempt.sells.first().copy(funding = WithdrawalSwapFunding(maySign = false, released = true))
        rewrite(attempt.copy(sells = listOf(first) + attempt.sells.drop(1)))

        assertStaysKept(authorization, "first sale let go")

        // Nor does the swap in flight being let go as well clear it.
        rewrite(kept().withFunding(WithdrawalSwapFunding(maySign = false, released = true)))
        assertStaysKept(authorization, "both sales let go")
    }

    @Test
    fun `a session that ends during the last lookup lets nothing go`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Unanswered(landed = false))
        fake.onPending = { if (starts().size == leg.completedSells + 1) transport.signedInAgain = true }

        val outcome = assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)

        assertIs<WithdrawalError.AccountChanged>(outcome.cause, leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = false, released = false), kept().inFlight?.funding, leg.name)

        // Check Status goes by the account, which is the same one.
        assertLetGo(executor.reconcile(owner), leg)
    }

    @Test
    fun `an account that changes during the last lookup of a status check lets nothing go`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)
        for (check in listOf<suspend () -> WithdrawalOutcome?>(
            { executor.reconcile(owner) },
            { executor.status(owner, authorization.id) },
        )) {
            fake.onPending = { fake.account = "another account" }
            assertIs<WithdrawalOutcome.Pending>(check(), leg.name)
            fake.account = account
            assertEquals(WithdrawalSwapFunding(maySign = false, released = false), kept().inFlight?.funding, leg.name)
        }
        fake.onPending = {}

        assertLetGo(executor.reconcile(owner), leg)
    }

    // endregion

    // region after it was let go

    /** [keptUnanswered], killed once the marker was written and before the record was cleared. */
    private suspend fun killedBeforeClearing(leg: Leg): WithdrawalAuthorization {
        val authorization = keptUnanswered(leg)
        assertNotNull(store.letGo(account, kept()), leg.name)
        recreateProcess()
        assertEquals(WithdrawalSwapFunding(maySign = false, released = true), kept().inFlight?.funding, leg.name)
        fake.events.clear()
        return authorization
    }

    private suspend fun assertFinishedClearing(outcome: WithdrawalOutcome, leg: Leg) {
        assertLetGo(outcome, leg)
        assertEquals(emptyList(), fake.events, "${leg.name} read or sent something")
    }

    @Test
    fun `the app killed before clearing it clears it on the next launch without reading`() = eachLeg { leg ->
        killedBeforeClearing(leg)
        // Whatever the server shows by now changes nothing.
        fake.swapLookupError = IOException("offline")

        assertFinishedClearing(executor.reconcile(owner), leg)
    }

    @Test
    fun `the app killed before clearing it clears it on the next delivery of the swipe`() = eachLeg { leg ->
        val authorization = killedBeforeClearing(leg)

        assertFinishedClearing(submit(authorization), leg)
    }

    @Test
    fun `a caller cancelled after the last lookup still has the marker written`() = eachLeg { leg ->
        val authorization = keptUnanswered(leg)
        val paid = paid()
        coroutineScope {
            val caller = launch(start = CoroutineStart.LAZY) { submit(authorization) }
            fake.onPending = { caller.cancel() }
            caller.join()
            assertTrue(caller.isCancelled, leg.name)
        }
        fake.onPending = {}

        assertEquals(WithdrawalSwapFunding(maySign = false, released = true), kept().inFlight?.funding, leg.name)
        assertEquals(paid, paid(), leg.name)
        assertLetGo(executor.reconcile(owner), leg)
    }

    @Test
    fun `Withdraw opens after a clear that a relaunch finished`() = runTest {
        killedBeforeClearing(Leg.Send)
        assertIs<WithdrawalOutcome.Failed>(executor.reconcile(owner))

        assertIs<WithdrawalOutcome.Sent>(submit(review(5_000_000), SWIPE + 1))
        assertEquals(1, paid())
    }

    @Test
    fun `a start still on its way when it was let go is never paid for`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Late)
        assertLetGo(submit(authorization), leg)

        assertIs<SubmitIntentError.Withheld>(fake.arrives().exceptionOrNull(), leg.name)

        assertEquals(leg.completedSells, paid(), leg.name)
        assertNull(stored().attempt, leg.name)
    }

    @Test
    fun `a late start is refused between the marker and the clear`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Late)
        val goOffline: suspend () -> Unit = {
            if (starts().size == leg.completedSells + 1) fake.swapLookupError = IOException("offline")
        }
        fake.onSell = goOffline
        fake.onWithdraw = goOffline
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        assertNotNull(store.letGo(account, kept()), leg.name)

        assertIs<SubmitIntentError.Withheld>(fake.arrives().exceptionOrNull(), leg.name)

        assertEquals(leg.completedSells, paid(), leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = false, released = true), kept().inFlight?.funding, leg.name)
    }

    @Test
    fun `a late start isn't paid for on the strength of the next swipe`() = runTest {
        assertLetGo(submit(review(Leg.Send, Submit.Late)), Leg.Send)
        var late: Result<Unit>? = null
        fake.onAwait = { if (late == null) late = fake.arrives() }

        assertIs<WithdrawalOutcome.Sent>(submit(review(5_000_000), SWIPE + 1))

        assertIs<SubmitIntentError.Withheld>(assertNotNull(late).exceptionOrNull())
        assertEquals(1, paid())
        assertEquals(SwapState.CREATED, fake.swaps.getValue(starts().first()).view.state)
    }

    @Test
    fun `a start that arrives while it is being looked up is paid once and kept`() = eachLeg { leg ->
        val authorization = review(leg, Submit.Late)
        var arrived: Result<Unit>? = null
        // Behind the server: neither lookup shows what has just arrived.
        fake.onPending = {
            if (starts().size == leg.completedSells + 1 && arrived == null) {
                hidden(true)
                arrived = fake.arrives()
            }
        }

        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        assertTrue(assertNotNull(arrived).isSuccess, leg.name)
        assertEquals(WithdrawalSwapFunding(maySign = true), kept().inFlight?.funding, leg.name)

        hidden(false)
        assertIs<WithdrawalOutcome.Sent>(submit(authorization, SWIPE + 1), leg.name)
        assertEquals(starts().distinct(), starts(), leg.name)
        assertEquals(1, fake.withdrawals.size, leg.name)
        assertEquals(starts().size, paid(), leg.name)
    }

    @Test
    fun `a swap the lookups were behind on is never paid for once it was let go`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        val goMissing: suspend () -> Unit = { if (starts().size == leg.completedSells + 1) hidden(true) }
        fake.onSell = goMissing
        fake.onWithdraw = goMissing
        assertLetGo(submit(authorization), leg)

        hidden(false)
        executor.reconcile(owner)
        executor.status(owner, authorization.id)
        recreateProcess()
        executor.reconcile(owner)

        assertEquals(SwapState.CREATED, fake.swaps.getValue(starts().last()).view.state, leg.name)
        assertEquals(emptyList(), fake.funded, leg.name)
        assertEquals(leg.completedSells, paid(), leg.name)
        assertFalse(store.allowFunding(account, WithdrawalAttempt(SWIPE, authorization)), leg.name)
    }

    @Test
    fun `a swap found CREATED after the marker is neither paid for nor kept`() = eachLeg { leg ->
        val authorization = review(leg, Submit.StartUnanswered)
        val goOffline: suspend () -> Unit = {
            if (starts().size == leg.completedSells + 1) fake.swapLookupError = IOException("offline")
            fake.getSwapMissing = starts().size == leg.completedSells + 1
            fake.pendingMissing = fake.getSwapMissing
        }
        fake.onSell = goOffline
        fake.onWithdraw = goOffline
        assertIs<WithdrawalOutcome.Pending>(submit(authorization), leg.name)
        assertNotNull(store.letGo(account, kept()), leg.name)
        fake.swapLookupError = null
        hidden(false)

        assertLetGo(submit(authorization), leg)
        assertEquals(emptyList(), fake.funded, leg.name)
    }

    // endregion

    private companion object {
        const val SWIPE = 1_700_000_000_000L
    }
}
