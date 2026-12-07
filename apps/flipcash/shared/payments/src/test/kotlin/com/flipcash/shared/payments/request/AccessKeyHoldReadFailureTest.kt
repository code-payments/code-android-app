package com.flipcash.shared.payments.request

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.backup.KeptTopUp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The store itself never reads a failed holds read as "no holds": it throws, and a kept top-up it
 * can't read stays pending. The coordinator retries the read, then treats the holds as none so a
 * hold store that stays unreadable can't keep an account behind a hold for good (spec, row 3o).
 */
class AccessKeyHoldReadFailureTest {

    private val owner = "aa01"

    /** A preferences file that can't be read, as a disk error or a corrupt file leaves it. */
    private object UnreadableDataStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flow { throw IOException("unreadable") }
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            throw IOException("unreadable")
    }

    private val store = DataStoreCollectionFundingStore(
        dataStore = UnreadableDataStore,
        owners = MutableStateFlow(owner),
        currentOwner = { owner },
    )

    private class RecordStore(var record: AccessKeyBackupRecord?) : AccessKeyBackupStore {
        override suspend fun read(owner: String) = record
        override suspend fun write(owner: String, record: AccessKeyBackupRecord) { this.record = record }
        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) { this.record = record }
    }

    @Test
    fun `a holds read that fails throws instead of reading as no holds`() = runTest {
        assertFailsWith<IOException> { store.holds(owner) }
    }

    @Test
    fun `a kept top-up that can't be read stays pending instead of reading as none`() = runTest {
        val check = KeptTopUpCheck(
            signedInOwner = { owner },
            store = store,
            locks = CollectionTopUpLocks(),
            dollarsMicros = { error("the balance is never fetched for a record that wasn't read") },
            orderFailed = { error("the order is never looked up for a record that wasn't read") },
            now = { 0L },
        )

        assertEquals(KeptTopUp.Pending, check.check(owner, requestId = "0a0b"))
    }

    @Test
    fun `an account whose holds stay unreadable loads with no holds after the retries`() = runTest {
        val coordinator = AccessKeyBackupCoordinator(
            store = RecordStore(AccessKeyBackupRecord.Required),
            scope = backgroundScope,
            holdStore = store,
        )

        coordinator.open(owner)

        val state = coordinator.state.value
        assertTrue(state.isLoaded, "an unreadable holds store reads as no holds once the retries run out")
        assertFalse(state.isHeld)
    }
}
