package com.flipcash.shared.payments

import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.FieldOverride
import com.flipcash.app.userflags.ResolvedFlag
import com.flipcash.app.userflags.ResolvedUserFlags
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.ResolverController
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.models.TipPresets
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.getcode.opencode.exchange.VerifiedFiat
import com.flipcash.services.models.UserProfile
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.coEvery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import io.mockk.coVerify
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.accounts.AccountCluster
import io.mockk.every
import io.mockk.mockk
import com.flipcash.services.models.chat.ChatMember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TipPaymentDelegateTest {

    private val resolverController = mockk<ResolverController>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userFlags = mockk<UserFlagsCoordinator>(relaxed = true)
    private var signedIn = listOf<Byte>(9)
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } answers { signedIn }
        every { accountCluster } answers { signedInAs }
    }

    // Per-transaction send limit of $100 for USD; no limit for any other currency.
    private val limits = mockk<Limits> {
        every { sendLimitFor(any()) } returns null
        every { sendLimitFor(CurrencyCode.USD) } returns
            SendLimit(nextTransaction = 100.0, maxPerTransaction = 500.0, maxPerDay = 1000.0)
    }

    private fun recipient(fee: Fiat?) = UserProfile(
        displayName = "Alice",
        socialAccounts = emptyList(),
        phoneNumber = null,
        email = null,
        minDmChatInitFee = fee,
    )

    /** Presets whose USD region carries a $1 minimum — the floor when a recipient sets none. */
    private fun usdPresets() = MutableStateFlow(
        resolvedFlagsWith(
            listOf(TipPresets(region = "usd", minimum = 1.0, low = 2.0, medium = 5.0, high = 10.0)),
        ),
    )

    private fun resolvedFlagsWith(presets: List<TipPresets>): ResolvedUserFlags =
        mockk {
            every { tipPresets } returns ResolvedFlag(presets, FieldOverride.None)
        }

    private fun buildDelegate() = TipPaymentDelegate(
        resolverController,
        transactionController,
        tokenCoordinator,
        chatCoordinator,
        exchange,
        userManager,
        userFlags,
    )

    /** A price that carries the proof a transfer needs. */
    private fun proven() = mockk<VerifiedFiat> { every { verifiedState } returns mockk(relaxed = true) }

    @Test
    fun `a price with no proof stops payment before it counts as attempted`() = runTest {
        val recipient = List<Byte>(16) { 3 }
        var attempted = false

        val result = buildDelegate().send(
            recipient, mockk<VerifiedFiat> { every { verifiedState } returns null }, mockk(), mockk(),
            TipOrigin.CHAT, TipAction.SEND,
            onTransferStart = { attempted = true },
        )

        assertTrue(result.isFailure)
        assertFalse(attempted)
        coVerify(exactly = 0) { resolverController.resolve(userId = any()) }
        coVerify(exactly = 0) { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a different canonical chat stops payment before destination lookup`() = runTest {
        val recipient = List<Byte>(16) { 3 }
        val expected = ChatId(ByteArray(32) { 4 })
        coEvery { chatCoordinator.generateChatId(recipient) } returns Result.success(ChatId(ByteArray(32) { 5 }))
        var attempted = false

        val result = buildDelegate().send(
            recipient, proven(), mockk(), source, TipOrigin.CHAT, TipAction.SEND,
            expectedChatId = expected,
            onTransferStart = { attempted = true },
        )

        assertTrue(result.isFailure)
        assertFalse(attempted)
        coVerify(exactly = 0) { resolverController.resolve(userId = any()) }
    }

    @Test
    fun `only entry into direct transfer marks a payment attempted even if its response is lost`() = runTest {
        val recipient = List<Byte>(16) { 3 }
        val chat = ChatId(ByteArray(32) { 4 })
        val destination = mockk<PublicKey>()
        val calls = mutableListOf<String>()
        coEvery { chatCoordinator.generateChatId(recipient) } returns Result.success(chat)
        coEvery { resolverController.resolve(userId = recipient) } coAnswers {
            calls += "resolve"
            Result.success(destination)
        }
        coEvery {
            transactionController.directTransfer(any(), any(), any(), destination, any(), any(), any(), any())
        } coAnswers {
            calls += "transfer"
            Result.failure(IllegalStateException("response lost"))
        }

        val result = buildDelegate().send(
            recipient, proven(), mockk(), source, TipOrigin.CHAT, TipAction.SEND,
            expectedChatId = chat,
            beforeTransfer = {
                calls += "guard"
                true
            },
            onTransferStart = { calls += "attempt" },
        )

        assertTrue(result.isFailure)
        assertEquals(listOf("resolve", "guard", "attempt", "transfer"), calls)
    }

    @Test
    fun `exceedsSendLimit is true when the amount is over the per-transaction limit`() {
        every { transactionController.limits } returns MutableStateFlow(limits)

        assertTrue(buildDelegate().exceedsSendLimit(Fiat(150.0, CurrencyCode.USD)))
    }

    @Test
    fun `exceedsSendLimit is false when the amount is within the limit`() {
        every { transactionController.limits } returns MutableStateFlow(limits)

        assertFalse(buildDelegate().exceedsSendLimit(Fiat(100.0, CurrencyCode.USD)))
    }

    @Test
    fun `exceedsSendLimit is false when no limit is known for the currency`() {
        every { transactionController.limits } returns MutableStateFlow(limits)

        // No send limit configured for CAD — nothing to enforce, so it's allowed.
        assertFalse(buildDelegate().exceedsSendLimit(Fiat(999.0, CurrencyCode.CAD)))
    }

    @Test
    fun `maxTipAmount is the smaller of the send limit and the selected token balance`() = runTest {
        every { transactionController.limits } returns MutableStateFlow(limits)
        every { tokenCoordinator.observeSelectedTokenMint() } returns flowOf(Mint(listOf<Byte>(1)))
        every { tokenCoordinator.balanceForToken(any<Mint>()) } returns flowOf(Fiat(40.0, CurrencyCode.USD))
        every { exchange.observePreferredRate() } returns flowOf(Rate.oneToOne)

        val max = buildDelegate().maxTipAmount.first { it != null }

        // Send limit is $100, balance is $40 — the smaller wins.
        assertEquals(40.0, max!!.toDouble())
    }

    @Test
    fun `minTipAmount is the dedicated minimum preset, not the lowest tier`() = runTest {
        every { userFlags.resolvedFlags } returns MutableStateFlow(
            resolvedFlagsWith(
                listOf(TipPresets(region = "usd", minimum = 1.0, low = 2.0, medium = 5.0, high = 10.0)),
            ),
        )
        every { exchange.observePreferredRate() } returns flowOf(Rate.oneToOne)

        val min = buildDelegate().minTipAmount.first { it != null }

        // The dedicated `minimum` (1.0) — not the lowest tier `low` (2.0).
        assertEquals(1.0, min!!.toDouble())
        assertEquals(CurrencyCode.USD, min.currencyCode)
    }

    @Test
    fun `tipPresets are the low medium high tiers, excluding the minimum`() = runTest {
        every { userFlags.resolvedFlags } returns MutableStateFlow(
            resolvedFlagsWith(
                listOf(TipPresets(region = "usd", minimum = 1.0, low = 2.0, medium = 5.0, high = 10.0)),
            ),
        )
        every { exchange.observePreferredRate() } returns flowOf(Rate.oneToOne)

        val presets = buildDelegate().tipPresets.first { it.isNotEmpty() }

        assertEquals(listOf(2.0, 5.0, 10.0), presets.map { it.toDouble() })
    }

    @Test
    fun `falls back to the default minimum when the server provides no presets`() = runTest {
        every { userFlags.resolvedFlags } returns MutableStateFlow(resolvedFlagsWith(emptyList()))
        every { exchange.observePreferredRate() } returns flowOf(Rate.oneToOne)

        val delegate = buildDelegate()
        val min = delegate.minTipAmount.first { it != null }
        val presets = delegate.tipPresets.first { it.isNotEmpty() }

        // Default fallback: $1 minimum, $5/$10/$20 tiers.
        assertEquals(1.0, min!!.toDouble())
        assertEquals(listOf(5.0, 10.0, 20.0), presets.map { it.toDouble() })
    }

    @Test
    fun `startChattingFee is the recipient's own fee, not the regional preset`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))

        val recipient = recipient(Fiat(5.0, CurrencyCode.USD))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        assertEquals(5.0, min!!.toDouble())
        assertEquals(CurrencyCode.USD, min.currencyCode)
    }

    @Test
    fun `startChattingFee converts the recipient's fee into the currency being entered`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 2.0, currency = CurrencyCode.EUR))
        // The fee was set in CAD at half a dollar to the dollar; the sender enters in EUR at two.
        every { exchange.rateToUsd(CurrencyCode.CAD) } returns Rate(fx = 0.5, currency = CurrencyCode.USD)
        every { exchange.rateFor(CurrencyCode.EUR) } returns Rate(fx = 2.0, currency = CurrencyCode.EUR)

        val recipient = recipient(Fiat(10.0, CurrencyCode.CAD))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        // CAD 10 → USD 5 → EUR 10.
        assertEquals(10.0, min!!.toDouble())
        assertEquals(CurrencyCode.EUR, min.currencyCode)
    }

    @Test
    fun `startChattingFee falls back to the preset when the recipient charges nothing`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))

        val delegate = buildDelegate()

        assertEquals(1.0, delegate.startChattingFee(recipient(fee = null)).first { it != null }!!.toDouble())
        assertEquals(1.0, delegate.startChattingFee(null).first { it != null }!!.toDouble())
    }

    @Test
    fun `startChattingFee falls back to the preset rather than state a floor in another currency`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        // No rate for the currency the recipient set their fee in.
        every { exchange.rateToUsd(CurrencyCode.CAD) } returns null

        val recipient = recipient(Fiat(10.0, CurrencyCode.CAD))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        assertEquals(1.0, min!!.toDouble())
        assertEquals(CurrencyCode.USD, min.currencyCode)
    }

    @Test
    fun `minimumTipFor charges the recipient's fee while no chat with them exists`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        val userId = listOf<Byte>(1, 2, 3)
        coEvery { chatCoordinator.getChatId(userId) } returns
            Result.failure(IllegalStateException("no DM yet"))

        val min = buildDelegate()
            .minimumTipFor(userId, recipient(Fiat(5.0, CurrencyCode.USD)))
            .first { it != null }

        assertEquals(5.0, min!!.toDouble())
    }

    @Test
    fun `startChattingFee rounds the converted fee up so it can't be undercut`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        // 600 INR at 95.95 INR/USD is 6.2533... USD — half-up rounding states it as $6.25, which is
        // short of the fee (6.25 * 95.95 = 599.69 < 600). Rounding up to $6.26 keeps the stated floor
        // from ever understating the fee.
        every { exchange.rateToUsd(CurrencyCode.INR) } returns Rate(fx = 1 / 95.95, currency = CurrencyCode.USD)

        val recipient = recipient(Fiat(600.0, CurrencyCode.INR))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        assertEquals(6.26, min!!.toDouble())
        assertTrue(min.toDouble() * 95.95 >= 600.0)
    }

    @Test
    fun `startChattingFee rounds another currency's converted fee up too`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        // 1500 NGN at 1326 NGN/USD is 1.1312... USD, which rounds up to $1.14 (not the half-up $1.13).
        every { exchange.rateToUsd(CurrencyCode.NGN) } returns Rate(fx = 1 / 1326.0, currency = CurrencyCode.USD)

        val recipient = recipient(Fiat(1500.0, CurrencyCode.NGN))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        assertEquals(1.14, min!!.toDouble())
    }

    @Test
    fun `startChattingFee does not bump a fee that converts exactly`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        // 600 INR at an even 100 INR/USD is exactly $6.00 — rounding up must not bump an exact value.
        every { exchange.rateToUsd(CurrencyCode.INR) } returns Rate(fx = 1 / 100.0, currency = CurrencyCode.USD)

        val recipient = recipient(Fiat(600.0, CurrencyCode.INR))
        val min = buildDelegate().startChattingFee(recipient).first { it != null }

        assertEquals(6.00, min!!.toDouble())
    }

    @Test
    fun `startChattingFee falls back to the regional minimum when the recipient set none`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))

        val fee = buildDelegate().startChattingFee(recipient(fee = null)).first { it != null }

        assertEquals(1.0, fee!!.toDouble())
        assertEquals(CurrencyCode.USD, fee.currencyCode)
    }

    @Test
    fun `startChattingFee uses the recipient's fee converted to the preferred currency`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 2.0, currency = CurrencyCode.EUR))
        every { exchange.rateToUsd(CurrencyCode.CAD) } returns Rate(fx = 0.5, currency = CurrencyCode.USD)
        every { exchange.rateFor(CurrencyCode.EUR) } returns Rate(fx = 2.0, currency = CurrencyCode.EUR)

        val fee = buildDelegate()
            .startChattingFee(recipient(Fiat(10.0, CurrencyCode.CAD)))
            .first { it != null }

        // CAD 10 -> USD 5 -> EUR 10.
        assertEquals(10.0, fee!!.toDouble())
        assertEquals(CurrencyCode.EUR, fee.currencyCode)
    }

    @Test
    fun `startChattingFee raises a fee below the regional minimum to the minimum`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))

        val recipient = recipient(Fiat(0.5, CurrencyCode.USD))
        val delegate = buildDelegate()
        // The fee floor emits before the presets resolve; judge it once they have.
        delegate.minTipAmount.first { it != null }
        val min = delegate.startChattingFee(recipient).first { it != null }

        assertEquals(1.0, min!!.toDouble())
        assertEquals(CurrencyCode.USD, min.currencyCode)
    }

    @Test
    fun `startChattingFee judges a fee against the USD fallback minimum`() = runTest {
        // Only a USD row exists, so an NGN sender's regional minimum is the $1 fallback.
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1320.0, currency = CurrencyCode.NGN))
        // 1000 NGN at 1320 NGN/USD is about $0.76, under the $1 minimum.
        every { exchange.rateToUsd(CurrencyCode.NGN) } returns Rate(fx = 1 / 1320.0, currency = CurrencyCode.USD)

        val recipient = recipient(Fiat(1000.0, CurrencyCode.NGN))
        val delegate = buildDelegate()
        // The fee floor emits before the presets resolve; judge it once they have.
        delegate.minTipAmount.first { it != null }
        val min = delegate.startChattingFee(recipient).first { it != null }

        assertEquals(1.0, min!!.toDouble())
        assertEquals(CurrencyCode.USD, min.currencyCode)
    }

    @Test
    fun `minimumTipFor drops to the system minimum once a chat exists`() = runTest {
        every { userFlags.resolvedFlags } returns usdPresets()
        every { exchange.observePreferredRate() } returns flowOf(Rate(fx = 1.0, currency = CurrencyCode.USD))
        val userId = listOf<Byte>(1, 2, 3)
        coEvery { chatCoordinator.getChatId(userId) } returns Result.success(ChatId(byteArrayOf(9)))

        // The fee opened that chat; it isn't charged again.
        val min = buildDelegate()
            .minimumTipFor(userId, recipient(Fiat(5.0, CurrencyCode.USD)))
            .first { it != null }

        assertEquals(1.0, min!!.toDouble())
    }

    private val alice: List<Byte> = List(16) { 1 }
    private val bob: List<Byte> = List(16) { 9 }
    private val sally: List<Byte> = List(16) { 2 }

    @Test
    fun `a start-chat hold admits one claim per account and recipient until released`() {
        val delegate = buildDelegate()
        val hold = TipPaymentDelegate.StartChatHold(owner = alice, recipient = sally)

        assertTrue(delegate.claimStartChat(hold))
        assertFalse(delegate.claimStartChat(hold))
        // Another account on the device holds its own.
        assertTrue(delegate.claimStartChat(TipPaymentDelegate.StartChatHold(owner = bob, recipient = sally)))

        delegate.releaseStartChat(hold)
        assertTrue(delegate.claimStartChat(hold))
    }

    @Test
    fun `start-chat holds are seen only by the account that holds them`() = runTest {
        val delegate = buildDelegate()
        delegate.claimStartChat(TipPaymentDelegate.StartChatHold(owner = alice, recipient = sally))

        assertEquals(setOf(sally), delegate.startChatHolds(alice).first())
        assertEquals(emptySet(), delegate.startChatHolds(bob).first())
        assertEquals(emptySet(), delegate.startChatHolds(null).first())
    }

    @Test
    fun `a settled start-chat hold lifts once the DM has members`() = runTest {
        val chat = ChatIdGenerator().generate(ChatType.TIP_DM, alice, sally)
        val members = MutableStateFlow<List<ChatMember>>(emptyList())
        every { chatCoordinator.observeMembers(chat) } returns members
        val delegate = buildDelegate()
        val hold = TipPaymentDelegate.StartChatHold(owner = alice, recipient = sally)
        delegate.claimStartChat(hold)

        delegate.settleStartChatOnDm(hold)
        withContext(Dispatchers.Default) { delay(200) }
        assertFalse(delegate.claimStartChat(hold))

        members.value = listOf(mockk(relaxed = true))
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { delegate.startChatHolds(alice).first { it.isEmpty() } }
        }
        assertTrue(delegate.claimStartChat(hold))
    }

    @Test
    fun `a start-chat hold is settled on its owner's DM, not the signed-in account's`() = runTest {
        // Bob is signed in now and already has a DM with Sally.
        val bobsDm = ChatIdGenerator().generate(ChatType.TIP_DM, bob, sally)
        val alicesDm = ChatIdGenerator().generate(ChatType.TIP_DM, alice, sally)
        coEvery { chatCoordinator.generateChatId(sally) } returns Result.success(bobsDm)
        every { chatCoordinator.observeMembers(bobsDm) } returns MutableStateFlow(listOf(mockk(relaxed = true)))
        val alicesMembers = MutableStateFlow<List<ChatMember>>(emptyList())
        every { chatCoordinator.observeMembers(alicesDm) } returns alicesMembers
        val delegate = buildDelegate()
        val hold = TipPaymentDelegate.StartChatHold(owner = alice, recipient = sally)
        delegate.claimStartChat(hold)

        assertEquals(alicesDm, delegate.startChatDm(hold))
        delegate.settleStartChatOnDm(hold)
        withContext(Dispatchers.Default) { delay(200) }
        assertFalse(delegate.claimStartChat(hold))

        alicesMembers.value = listOf(mockk(relaxed = true))
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { delegate.startChatHolds(alice).first { it.isEmpty() } }
        }
    }

    // region a transfer that has been accepted

    private suspend fun sendTip() =
        buildDelegate().send(listOf(1), verifiedFiat, token, source, TipOrigin.TIPCARD, TipAction.SEND)

    private suspend fun guarded(commit: () -> Unit = {}, guard: suspend () -> Unit = {}) =
        buildDelegate().sendGuarded(listOf(1), verifiedFiat, token, source, TipOrigin.TIPCARD, TipAction.SEND,
            commit = commit, beforeSubmit = guard)

    private fun verifyNoTransfer() = coVerify(exactly = 0) {
        transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
    }

    private fun transferSucceeds() {
        coEvery { chatCoordinator.generateChatId(any<List<Byte>>()) } returns Result.success(CHAT)
        coEvery { resolverController.resolve(any<List<Byte>>()) } returns Result.success(mockk())
        coEvery {
            transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(mockk())
    }

    private val verifiedFiat = mockk<VerifiedFiat>(relaxed = true) { every { verifiedState } returns mockk(relaxed = true) }
    private val token = mockk<Token>(relaxed = true)
    private val source = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns PublicKey(List(32) { 1 })
    }

    /** Another account: its own id, its own keys. */
    private val other = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns PublicKey(List(32) { 2 })
    }

    /** The account signed in. [source] is its money until a test signs someone else in. */
    private var signedInAs: AccountCluster? = source

    private fun signInAsOther() {
        signedIn = listOf(8)
        signedInAs = other
    }

    /** [send] held at its recipient lookup while [meanwhile] runs, then let go; its result. */
    private suspend fun TestScope.heldAtLookup(
        meanwhile: () -> Unit = {},
        send: suspend () -> Result<ChatId?> = { sendTip() },
    ): Result<ChatId?> {
        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        coEvery { resolverController.resolve(any<List<Byte>>()) } coAnswers {
            asked.complete(Unit)
            answer.await()
            Result.success(PublicKey(List(32) { 3 }))
        }
        val sending = async { send() }
        asked.await()
        meanwhile()
        answer.complete(Unit)
        return sending.await()
    }

    private fun assertPayerChanged(result: Result<*>) =
        assertTrue(result.exceptionOrNull() is TipPaymentDelegate.PayerChanged, "the result was $result")

    private fun nothingPaidOrSettled() {
        verifyNoTransfer()
        coVerify(exactly = 0) { tokenCoordinator.subtract(any<Token>(), any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
        coVerify(exactly = 0) { chatCoordinator.refreshFeed() }
    }

    @Test fun `local updates that fail after the transfer do not fail the payment`() = runTest {
        transferSucceeds()
        coEvery { tokenCoordinator.subtract(any<Token>(), any()) } throws IllegalStateException("db")
        coEvery { chatCoordinator.loadMessages(CHAT) } throws IllegalStateException("offline")
        assertEquals(CHAT, sendTip().getOrNull())
    }

    @Test fun `a guarded send does not wait for the chat sync`() = runTest {
        transferSucceeds()
        coEvery { chatCoordinator.loadMessages(CHAT) } coAnswers { awaitCancellation() }
        val result = guarded()
        assertEquals(CHAT, result.getOrNull())
    }

    @Test fun `a guarded send called off before submission moves no money`() = runTest {
        transferSucceeds()
        val result = guarded { error("changed") }
        assertTrue(result.isFailure)
        verifyNoTransfer()
    }

    @Test fun `a guarded send whose recipient lookup never answers moves no money`() = runTest {
        transferSucceeds()
        coEvery { resolverController.resolve(any<List<Byte>>()) } coAnswers { awaitCancellation() }
        val result = guarded()
        assertTrue(result.isFailure)
        assertEquals(10_000, currentTime)
        verifyNoTransfer()
    }

    @Test fun `a guarded send does not wait for the balance update`() = runTest {
        transferSucceeds()
        coEvery { tokenCoordinator.subtract(any<Token>(), any()) } coAnswers { awaitCancellation() }
        val result = withTimeout(1_000) { guarded() }
        assertEquals(CHAT, result.getOrNull())
    }

    @Test fun `a local cancellation after the transfer does not undo the payment`() = runTest {
        transferSucceeds()
        coEvery { tokenCoordinator.subtract(any<Token>(), any()) } throws CancellationException("write superseded")
        coEvery { chatCoordinator.loadMessages(CHAT) } throws CancellationException("sync superseded")
        assertEquals(CHAT, sendTip().getOrNull())
    }

    @Test fun `an account switched while paying gets neither the debit nor the chat`() = runTest {
        transferSucceeds()
        coEvery {
            transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            signedIn = listOf(8)
            Result.success(mockk())
        }
        assertEquals(CHAT, sendTip().getOrNull())
        coVerify(exactly = 0) { tokenCoordinator.subtract(any<Token>(), any()) }
        coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
        coVerify(exactly = 0) { chatCoordinator.refreshFeed() }
    }

    @Test fun `a guarded send runs its commit after the guard that suspends, straight before the transfer`() = runTest {
        transferSucceeds()
        val order = mutableListOf<String>()
        coEvery {
            transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            order += "transfer"
            Result.success(mockk())
        }
        guarded(commit = { order += "commit" }) {
            yield()
            order += "guard"
        }
        assertEquals(listOf("guard", "commit", "transfer"), order)
    }

    @Test fun `an account that changes inside the commit is told nothing was sent`() = runTest {
        transferSucceeds()
        var committed = false

        val result = guarded(commit = {
            committed = true
            signedIn = listOf(8)
        })

        assertTrue(committed)
        assertPayerChanged(result)
        nothingPaidOrSettled()
    }

    @Test fun `a transfer already entered keeps its own answer when the account changes meanwhile`() = runTest {
        transferSucceeds()
        coEvery {
            transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            signedIn = listOf(8)
            Result.failure(IllegalStateException("no answer"))
        }

        val result = guarded()

        assertEquals("no answer", result.exceptionOrNull()?.message)
    }

    @Test fun `a guarded send whose commit refuses moves no money`() = runTest {
        transferSucceeds()
        val result = guarded(commit = { error("changed as the guard returned") })
        assertTrue(result.isFailure)
        verifyNoTransfer()
        coVerify(exactly = 0) { tokenCoordinator.subtract(any<Token>(), any()) }
    }

    // region the account that pays is the account whose money it is

    @Test fun `a send whose account signs out during the recipient lookup moves no money`() = runTest {
        transferSucceeds()

        assertPayerChanged(heldAtLookup({ signInAsOther() }))
        nothingPaidOrSettled()
    }

    @Test fun `a guarded send whose account signs out during the recipient lookup moves no money`() = runTest {
        transferSucceeds()
        var committed = false

        assertPayerChanged(heldAtLookup({ signInAsOther() }) { guarded(commit = { committed = true }) })
        // Refused before the caller is asked to commit: a commit that ran would have been told
        // the payment was going out.
        assertFalse(committed)
        nothingPaidOrSettled()
    }

    @Test fun `a guarded send whose account signs out as its guard returns moves no money`() = runTest {
        transferSucceeds()
        val entered = CompletableDeferred<Unit>()
        val leave = CompletableDeferred<Unit>()

        val sending = async {
            guarded {
                entered.complete(Unit)
                leave.await()
            }
        }
        entered.await()
        // The guard's last suspension: the account changes in the turn that resumes it.
        signInAsOther()
        leave.complete(Unit)

        assertPayerChanged(sending.await())
        nothingPaidOrSettled()
    }

    @Test fun `a send whose account changes keys under the same id moves no money`() = runTest {
        transferSucceeds()

        assertPayerChanged(heldAtLookup({ signedInAs = other }))
        nothingPaidOrSettled()
    }

    /** A send by an account that [isNotThePayer] from the start: refused before the recipient is looked up. */
    private fun refusedBeforeTheLookup(isNotThePayer: () -> Unit) = runTest {
        transferSucceeds()
        isNotThePayer()

        assertPayerChanged(sendTip())
        coVerify(exactly = 0) { resolverController.resolve(any<List<Byte>>()) }
        nothingPaidOrSettled()
    }

    @Test fun `a send from money that is not the signed-in account's is refused before the lookup`() =
        refusedBeforeTheLookup { signedInAs = other }

    @Test fun `a send with nobody signed in is refused before the lookup`() = refusedBeforeTheLookup {
        every { userManager.accountId } returns null
        signedInAs = null
    }

    @Test fun `a send held at the recipient lookup with the same account pays once and settles it`() = runTest {
        transferSucceeds()

        assertEquals(CHAT, heldAtLookup().getOrNull())
        coVerify(exactly = 1) {
            transactionController.directTransfer(any(), any(), source, any(), any(), any(), any(), any())
        }
        coVerify(exactly = 1) { tokenCoordinator.subtract(token, any()) }
        coVerify(exactly = 1) { chatCoordinator.loadMessages(CHAT) }
    }

    // endregion

    /** The flags and the rate behind both the fee flow and the fee read at once. */
    private fun feeSources(presets: List<TipPresets>, rate: Rate): Pair<MutableStateFlow<ResolvedUserFlags>, MutableStateFlow<Rate>> {
        val flags = MutableStateFlow(resolvedFlagsWith(presets))
        val rates = MutableStateFlow(rate)
        every { userFlags.resolvedFlags } returns flags
        every { userFlags.currentFlags() } answers { flags.value }
        every { exchange.observePreferredRate() } returns rates
        every { exchange.preferredRate } answers { rates.value }
        return flags to rates
    }

    @Test fun `the fee read at once is the fee the flow states`() = runTest {
        val usd = listOf(TipPresets(region = "usd", minimum = 1.0, low = 2.0, medium = 5.0, high = 10.0))
        feeSources(usd, Rate(fx = 2.0, currency = CurrencyCode.EUR))
        every { exchange.rateToUsd(CurrencyCode.CAD) } returns Rate(fx = 0.5, currency = CurrencyCode.USD)
        every { exchange.rateFor(CurrencyCode.EUR) } returns Rate(fx = 2.0, currency = CurrencyCode.EUR)
        val delegate = buildDelegate()
        delegate.minTipAmount.first { it != null }
        listOf(recipient(Fiat(10.0, CurrencyCode.CAD)), recipient(fee = null), null).forEach { recipient ->
            assertEquals(
                delegate.startChattingFee(recipient).first { it != null },
                delegate.startChattingFeeNow(recipient),
            )
        }
    }

    @Test fun `the fee read at once follows a change no collector has seen yet`() = runTest {
        val (flags, rates) = feeSources(
            listOf(TipPresets(region = "usd", minimum = 1.0, low = 2.0, medium = 5.0, high = 10.0)),
            Rate(fx = 1.0, currency = CurrencyCode.USD),
        )
        val delegate = buildDelegate()
        assertEquals(Fiat(1.0, CurrencyCode.USD), delegate.startChattingFeeNow(null))
        // No coroutine runs between the change and the read.
        flags.value = resolvedFlagsWith(
            listOf(TipPresets(region = "usd", minimum = 3.0, low = 4.0, medium = 5.0, high = 10.0)),
        )
        assertEquals(Fiat(3.0, CurrencyCode.USD), delegate.startChattingFeeNow(null))
        every { exchange.rateToUsd(CurrencyCode.CAD) } returns Rate(fx = 0.5, currency = CurrencyCode.USD)
        every { exchange.rateFor(CurrencyCode.EUR) } returns Rate(fx = 2.0, currency = CurrencyCode.EUR)
        rates.value = Rate(fx = 2.0, currency = CurrencyCode.EUR)
        // CAD 10 → USD 5 → EUR 10.
        assertEquals(
            Fiat(10.0, CurrencyCode.EUR),
            delegate.startChattingFeeNow(recipient(Fiat(10.0, CurrencyCode.CAD))),
        )
    }

    // endregion

    private companion object {
        val CHAT = ChatId(List(32) { 5 })
    }
}
