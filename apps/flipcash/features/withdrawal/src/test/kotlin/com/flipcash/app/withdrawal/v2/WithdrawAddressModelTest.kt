package com.flipcash.app.withdrawal.v2

import app.cash.turbine.test
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawAddressModelTest {

    private val key = PublicKey(List(32) { (it + 1).toByte() })
    private val address = "4Nd1mBQtrMJVYVfKf2PJy9NZUZdTAsp7D4xWLs4gDB4T"

    private class FakeClipboard(var text: String?) : ClipboardGateway {
        var reads = 0
        override fun hasText() = text != null
        override fun readText(): String? { reads++; return text }
    }

    private fun availability(
        valid: Boolean = true,
        kind: WithdrawalAvailability.Kind = WithdrawalAvailability.Kind.OwnerAccount,
        requiresInit: Boolean = false,
        fee: Fiat? = null,
    ) = WithdrawalAvailability(
        destination = key,
        isValid = valid,
        kind = kind,
        hasResolvedDestination = kind == WithdrawalAvailability.Kind.OwnerAccount,
        resolvedDestination = key,
        requiresInitialization = requiresInit,
        feeAmount = fee,
    )

    private class Harness(
        scope: TestScope,
        val clipboard: FakeClipboard,
        amountMicros: Long = 5_000_000,
        flatFeeMicros: Long = 250_000,
        val requests: MutableList<String> = mutableListOf(),
        respond: suspend (String) -> Result<WithdrawalAvailability>,
    ) {
        val model = WithdrawAddressModel(
            // Not backgroundScope: advanceUntilIdle skips background-only work, which hides the check.
            scope = CoroutineScope(StandardTestDispatcher(scope.testScheduler) + SupervisorJob()),
            clipboard = clipboard,
            check = { requests += it; respond(it) },
            amountMicros = amountMicros,
            flatFeeMicros = flatFeeMicros,
        )
    }

    @Test
    fun `clipboard is not read until Paste is tapped and then read exactly once`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability()) }
        h.model.refreshClipboard()
        assertTrue(h.model.state.value.canPaste, "Paste enables from the clip description")
        assertEquals(0, h.clipboard.reads)

        h.model.onPaste()
        advanceUntilIdle()

        assertEquals(1, h.clipboard.reads)
        assertEquals(AddressStatus.Valid, h.model.state.value.status)
    }

    @Test
    fun `a pasted address is checked immediately without a focus change`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability()) }
        h.model.onPaste()
        runCurrent()
        assertEquals(listOf(address), h.requests)
    }

    @Test
    fun `a typed address is checked on blur and not while typing`() = runTest {
        val h = Harness(this, FakeClipboard(null)) { Result.success(availability()) }
        h.model.onFocusChanged(true)
        h.model.onTextChanged(address)
        advanceUntilIdle()
        assertTrue(h.requests.isEmpty())
        assertEquals(AddressStatus.Unchecked, h.model.state.value.status)

        h.model.onFocusChanged(false)
        advanceUntilIdle()
        assertEquals(listOf(address), h.requests)
        assertEquals(AddressStatus.Valid, h.model.state.value.status)
    }

    @Test
    fun `checking indicator waits 300 ms`() = runTest {
        val gate = CompletableDeferred<Result<WithdrawalAvailability>>()
        val h = Harness(this, FakeClipboard(address)) { gate.await() }
        h.model.onPaste()
        runCurrent()
        assertEquals(AddressStatus.Checking, h.model.state.value.status)

        advanceTimeBy(WithdrawAddressModel.CHECKING_DELAY_MS - 1)
        assertFalse(h.model.state.value.showChecking)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(h.model.state.value.showChecking)

        gate.complete(Result.success(availability()))
        advanceUntilIdle()
        assertFalse(h.model.state.value.showChecking)
    }

    @Test
    fun `a check that returns inside 300 ms never shows the indicator`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { delay(299); Result.success(availability()) }
        h.model.state.test {
            awaitItem()
            h.model.onPaste()
            advanceUntilIdle()
            val seen = cancelAndConsumeRemainingEvents()
                .filterIsInstance<app.cash.turbine.Event.Item<AddressState>>()
            assertTrue(seen.none { it.value.showChecking })
        }
        assertEquals(AddressStatus.Valid, h.model.state.value.status)
    }

    @Test
    fun `Next is enabled only for a valid address`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability(valid = false, kind = WithdrawalAvailability.Kind.Unknown)) }
        assertFalse(h.model.state.value.canProceed)
        h.model.onPaste()
        advanceUntilIdle()
        assertEquals(AddressStatus.Invalid, h.model.state.value.status)
        assertFalse(h.model.state.value.canProceed)
    }

    @Test
    fun `text that cannot be a Solana key is invalid without a request`() = runTest {
        val h = Harness(this, FakeClipboard("not an address")) { Result.success(availability()) }
        h.model.onPaste()
        advanceUntilIdle()
        assertTrue(h.requests.isEmpty())
        assertEquals(AddressStatus.Invalid, h.model.state.value.status)
    }

    @Test
    fun `a token account is told apart from an offline check and keeps Next off`() = runTest {
        val tokenAccount = Harness(this, FakeClipboard(address)) {
            Result.success(availability(valid = true, kind = WithdrawalAvailability.Kind.TokenAccount))
        }
        tokenAccount.model.onPaste()
        advanceUntilIdle()
        assertEquals(AddressStatus.TokenAccount, tokenAccount.model.state.value.status)
        assertFalse(tokenAccount.model.state.value.canProceed)

        val offline = Harness(this, FakeClipboard(address)) { Result.failure(RuntimeException("offline")) }
        offline.model.onPaste()
        advanceUntilIdle()
        assertEquals(AddressStatus.CheckFailed, offline.model.state.value.status)
        assertFalse(offline.model.state.value.canProceed)
    }

    @Test
    fun `Retry keeps the typed address and checks again`() = runTest {
        var attempts = 0
        val h = Harness(this, FakeClipboard(address)) {
            if (++attempts == 1) Result.failure(RuntimeException("offline")) else Result.success(availability())
        }
        h.model.onPaste()
        advanceUntilIdle()
        assertEquals(AddressStatus.CheckFailed, h.model.state.value.status)
        assertEquals(address, h.model.state.value.text)

        h.model.onRetry()
        advanceUntilIdle()
        assertEquals(address, h.model.state.value.text)
        assertEquals(AddressStatus.Valid, h.model.state.value.status)
        assertEquals(2, h.requests.size)
    }

    @Test
    fun `a new account with a creation fee reads as a plain valid address`() = runTest {
        val h = Harness(this, FakeClipboard(address)) {
            Result.success(availability(valid = true, requiresInit = true, fee = Fiat(0.20, CurrencyCode.USD)))
        }
        h.model.onPaste()
        advanceUntilIdle()
        assertEquals(AddressStatus.Valid, h.model.state.value.status)
        assertTrue(h.model.state.value.canProceed)
    }

    @Test
    fun `editing a checked address drops its result`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability()) }
        h.model.onPaste()
        advanceUntilIdle()
        h.model.onTextChanged(address.dropLast(1))
        assertEquals(AddressStatus.Unchecked, h.model.state.value.status)
        assertNull(h.model.state.value.availability)
        assertFalse(h.model.state.value.canProceed)
    }

    @Test
    fun `a stale result for replaced text is ignored`() = runTest {
        val first = CompletableDeferred<Result<WithdrawalAvailability>>()
        var call = 0
        val h = Harness(this, FakeClipboard(address)) { if (++call == 1) first.await() else Result.success(availability()) }
        h.model.onPaste()
        runCurrent()
        h.model.onClear()
        first.complete(Result.success(availability()))
        advanceUntilIdle()
        assertEquals(AddressStatus.Empty, h.model.state.value.status)
    }

    @Test
    fun `Next proceeds with the address on a valid check`() = runTest {
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability()) }
        h.model.effects.test {
            h.model.onPaste()
            advanceUntilIdle()
            h.model.onNext()
            val effect = awaitItem()
            assertIs<AddressEffect.Proceed>(effect)
            assertEquals(address, effect.address)
        }
    }

    @Test
    fun `a flat fee that covers the amount opens the larger amount tray instead of proceeding`() = runTest {
        val h = Harness(this, FakeClipboard(address), amountMicros = 250_000, flatFeeMicros = 250_000) { Result.success(availability()) }
        h.model.effects.test {
            h.model.onPaste()
            advanceUntilIdle()
            h.model.onNext()
            assertEquals(AddressEffect.FeeCoversAmount, awaitItem())
        }
    }

    @Test
    fun `the user's own address gets no special case`() = runTest {
        // Q9: the check decides, so an address the server accepts proceeds like any other.
        val h = Harness(this, FakeClipboard(address)) { Result.success(availability()) }
        h.model.onPaste()
        advanceUntilIdle()
        assertTrue(h.model.state.value.canProceed)
    }
}
