package com.flipcash.shared.payments.withdrawal

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DataStoreWithdrawalStoreTest {

    private val dir: File = createTempDirectory("withdrawal-attempts").toFile()
    private var owner: String? = "aa01"
    private val store = DataStoreWithdrawalStore(
        dataStore = PreferenceDataStoreFactory.create(produceFile = { File(dir, "attempts.preferences_pb") }),
        currentOwner = { owner },
    )

    private val attempt = WithdrawalAttempt(
        startedAtMillis = 1_700_000_000_000,
        terms = WithdrawalTerms(
            currency = CurrencyCode.CAD,
            amountMicros = 8_000_000,
            receiveMicros = 7_000_000,
            flatFeeUsdMicros = 500_000,
            destination = PublicKey(List(32) { 22 }),
            destinationOwner = PublicKey(List(32) { 21 }),
        ),
        fx = 1.3712345,
        sells = listOf(WithdrawalSellRecord(Mint(List(32) { 7 }), SwapId(List(32) { 3 }), List(32) { 6 })),
        completedSells = 1,
        withdrawal = WithdrawalSendRecord(SwapId(List(32) { 8 }), List(32) { 9 }, 5_834_012),
    )

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun `an attempt reads back exactly, ids and rate included`() = runTest {
        assertTrue(store.put(attempt))

        val read = store.attempt()

        assertEquals(attempt, read)
        assertEquals(attempt.fx, read?.fx)
    }

    @Test
    fun `an attempt with no rate, sells or send reads back`() = runTest {
        val bare = attempt.copy(fx = null, sells = emptyList(), completedSells = 0, withdrawal = null)
        store.put(bare)

        assertEquals(bare, store.attempt())
    }

    @Test
    fun `only the first finish for an attempt reports it`() = runTest {
        store.put(attempt)

        assertFalse(store.finish(attempt.startedAtMillis + 1))
        assertTrue(store.finish(attempt.startedAtMillis))
        assertFalse(store.finish(attempt.startedAtMillis))
        assertNull(store.attempt())
    }

    @Test
    fun `attempts are kept per account`() = runTest {
        store.put(attempt)

        owner = "bb02"
        assertNull(store.attempt())
        assertFalse(store.finish(attempt.startedAtMillis))

        owner = "aa01"
        assertEquals(attempt, store.attempt())
    }

    @Test
    fun `nothing is kept while signed out`() = runTest {
        owner = null

        assertFalse(store.put(attempt))
        assertNull(store.attempt())
    }

    @Test
    fun `an unreadable record reads as none`() {
        assertNull(DataStoreWithdrawalStore.decode("v1\nstarted=x"))
        assertNull(DataStoreWithdrawalStore.decode("v9"))
        assertEquals(attempt, DataStoreWithdrawalStore.decode(DataStoreWithdrawalStore.encode(attempt)))
    }
}
