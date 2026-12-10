package com.flipcash.app.auth.internal.accounts

import com.getcode.utils.encodeBase64
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

// `encodeBase64` is a KMP actual over `android.util.Base64`. The module sets
// `unitTests.isReturnDefaultValues = true`, so on the plain JVM runner it returns null rather
// than throwing. Robolectric supplies the real implementation, as it does in
// `libs/encryption/utils`' own `Base64ExtensionsTest`.
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class BlockStoreAccountStoreTest {

    /**
     * Reads and writes fail independently, because Block Store's failure modes are not symmetric:
     * a read can fail on its own, and that is the case that can cost the list its contents.
     */
    private class FakeBlockStoreBytes(var stored: ByteArray? = null) : BlockStoreBytes {
        var canRead = true
        var canWrite = true
        override suspend fun read(): ByteArray? =
            if (canRead) stored ?: ByteArray(0) else null
        override suspend fun write(bytes: ByteArray): Boolean {
            if (!canWrite) return false
            stored = bytes
            return true
        }
        override suspend fun delete() { stored = null }
    }

    private fun entropy(seed: Int): String = Random(seed).nextBytes(16).encodeBase64()

    private fun store(
        bytes: FakeBlockStoreBytes = FakeBlockStoreBytes(),
        clock: () -> Long = { 1_000L },
    ) = BlockStoreAccountStore(bytes, clock)

    @Test
    fun `starts empty`() = runTest {
        assertEquals(emptyList(), store().all())
    }

    @Test
    fun `upsert inserts an account`() = runTest {
        val store = store()
        store.upsert(entropy(1))

        val all = store.all()
        assertEquals(1, all.size)
        assertEquals(entropy(1), all.first().entropy)
        assertEquals(1_000L, all.first().creationDate)
        assertEquals(1_000L, all.first().lastSeen)
        assertNull(all.first().deletionDate)
    }

    @Test
    fun `upsert of a known account bumps lastSeen and keeps creationDate`() = runTest {
        var now = 1_000L
        val bytes = FakeBlockStoreBytes()
        store(bytes) { now }.upsert(entropy(1))

        now = 5_000L
        val store = store(bytes) { now }
        store.upsert(entropy(1))

        val all = store.all()
        assertEquals(1, all.size)
        assertEquals(1_000L, all.first().creationDate)
        assertEquals(5_000L, all.first().lastSeen)
    }

    @Test
    fun `setDeleted hides the account from all but keeps the record`() = runTest {
        val store = store()
        store.upsert(entropy(1))
        store.setDeleted(entropy(1), deleted = true)

        assertTrue(store.all().isEmpty())
        assertEquals(1, store.allIncludingDeleted().size)
    }

    @Test
    fun `upsert undeletes and preserves the original creationDate`() = runTest {
        var now = 1_000L
        val bytes = FakeBlockStoreBytes()
        store(bytes) { now }.let {
            it.upsert(entropy(1))
            it.setDeleted(entropy(1), deleted = true)
        }

        now = 9_000L
        val store = store(bytes) { now }
        store.upsert(entropy(1))

        val all = store.all()
        assertEquals(1, all.size)
        assertEquals(1_000L, all.first().creationDate)
        assertNull(all.first().deletionDate)
    }

    @Test
    fun `all returns newest created first`() = runTest {
        var now = 1_000L
        val bytes = FakeBlockStoreBytes()
        store(bytes) { now }.upsert(entropy(1))
        now = 2_000L
        store(bytes) { now }.upsert(entropy(2))

        assertEquals(listOf(entropy(2), entropy(1)), store(bytes).all().map { it.entropy })
    }

    @Test
    fun `clear empties the store`() = runTest {
        val bytes = FakeBlockStoreBytes()
        val store = store(bytes)
        store.upsert(entropy(1))
        store.clear()

        assertTrue(store.all().isEmpty())
        assertNull(bytes.stored)
    }

    @Test
    fun `degrades to empty when the store is unavailable`() = runTest {
        val bytes = FakeBlockStoreBytes().apply {
            canRead = false
            canWrite = false
        }
        val store = store(bytes)

        store.upsert(entropy(1))

        assertEquals(emptyList(), store.all())
    }

    /**
     * The failure that costs accounts: a read fails while the write still lands. Rewriting the
     * entry from an unread list would replace every account with the one this mutation produces.
     */
    @Test
    fun `leaves the stored list alone when the read fails and the write would succeed`() = runTest {
        var now = 1_000L
        val bytes = FakeBlockStoreBytes()
        store(bytes) { now }.upsert(entropy(1))
        now = 2_000L
        store(bytes) { now }.upsert(entropy(2))
        val before = bytes.stored

        bytes.canRead = false
        store(bytes).upsert(entropy(3))

        bytes.canRead = true
        assertContentEquals(before, bytes.stored)
        assertEquals(listOf(entropy(2), entropy(1)), store(bytes).all().map { it.entropy })
    }

    // Two stores: Block Store and the system account. Clear storage deletes Block Store's entry
    // and leaves the system account; uninstall does the reverse when Backup is on.

    private fun mirrored(
        blockStore: FakeBlockStoreBytes,
        systemAccount: FakeBlockStoreBytes,
        clock: () -> Long = { 1_000L },
    ) = BlockStoreAccountStore(listOf(blockStore, systemAccount), clock)

    @Test
    fun `a list wiped from one store is read from the other and written back`() = runTest {
        var now = 1_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        now = 2_000L
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(2))

        blockStore.stored = null
        val store = mirrored(blockStore, systemAccount) { 3_000L }

        assertEquals(listOf(entropy(2), entropy(1)), store.all().map { it.entropy })

        store.upsert(entropy(1))
        assertEquals(
            listOf(entropy(2), entropy(1)),
            store(blockStore).all().map { it.entropy },
        )
    }

    @Test
    fun `an account removed before a wipe stays removed`() = runTest {
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount).let {
            it.upsert(entropy(1))
            it.upsert(entropy(2))
            it.setDeleted(entropy(1), deleted = true)
        }

        blockStore.stored = null

        assertEquals(listOf(entropy(2)), mirrored(blockStore, systemAccount).all().map { it.entropy })
    }

    @Test
    fun `a store that cannot be read is not written while the other is`() = runTest {
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount).upsert(entropy(1))
        val blockStoreBefore = blockStore.stored

        blockStore.canRead = false
        mirrored(blockStore, systemAccount).upsert(entropy(2))

        assertContentEquals(blockStoreBefore, blockStore.stored)
        assertEquals(
            setOf(entropy(1), entropy(2)),
            store(systemAccount).all().map { it.entropy }.toSet(),
        )
    }

    @Test
    fun `writes nothing when neither store can be read`() = runTest {
        val blockStore = FakeBlockStoreBytes().apply { canRead = false }
        val systemAccount = FakeBlockStoreBytes().apply { canRead = false }

        mirrored(blockStore, systemAccount).upsert(entropy(1))

        assertNull(blockStore.stored)
        assertNull(systemAccount.stored)
    }

    @Test
    fun `clear empties every store`() = runTest {
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        val store = mirrored(blockStore, systemAccount)
        store.upsert(entropy(1))

        store.clear()

        assertNull(blockStore.stored)
        assertNull(systemAccount.stored)
        assertTrue(store.allIncludingDeleted().isEmpty())
    }

    /** A removal one store missed must not hide an account the other saw signed in to since. */
    @Test
    fun `a later sign-in outweighs a removal the other store still holds`() = runTest {
        var now = 1_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        now = 2_000L
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)

        now = 3_000L
        systemAccount.canWrite = false
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        systemAccount.canWrite = true

        val all = mirrored(blockStore, systemAccount).all()
        assertEquals(listOf(entropy(1)), all.map { it.entropy })
        assertEquals(3_000L, all.single().lastSeen)
    }

    /** The reverse: a removal one store missed still stands when it is the latest event. */
    @Test
    fun `a removal outweighs an earlier sign-in the other store still holds`() = runTest {
        var now = 1_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))

        now = 2_000L
        systemAccount.canWrite = false
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)
        systemAccount.canWrite = true

        assertTrue(mirrored(blockStore, systemAccount).all().isEmpty())
    }

    /** Both stores agree on the removal, so the timestamps are never compared. */
    @Test
    fun `a removal stands when the clock went backwards before it`() = runTest {
        var now = 5_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))

        now = 1_000L
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)

        assertTrue(mirrored(blockStore, systemAccount).all().isEmpty())
    }

    /** The stores disagree here, so the removal must still date after the sign-in it follows. */
    @Test
    fun `a removal one store missed stands when the clock went backwards before it`() = runTest {
        var now = 5_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))

        now = 1_000L
        systemAccount.canWrite = false
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)
        systemAccount.canWrite = true

        assertTrue(mirrored(blockStore, systemAccount).all().isEmpty())
    }

    /** The reverse: a sign-in one store missed must date after the removal it undoes. */
    @Test
    fun `a sign-in one store missed stands when the clock went backwards before it`() = runTest {
        var now = 1_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        now = 5_000L
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)

        now = 2_000L
        systemAccount.canWrite = false
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        systemAccount.canWrite = true

        assertEquals(listOf(entropy(1)), mirrored(blockStore, systemAccount).all().map { it.entropy })
    }

    /** A sign-in after the clock went back must not date before an older removal one store holds. */
    @Test
    fun `a sign-in with the clock set back keeps outweighing a removal one store missed`() = runTest {
        var now = 1_000L
        val blockStore = FakeBlockStoreBytes()
        val systemAccount = FakeBlockStoreBytes()
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        now = 5_000L
        mirrored(blockStore, systemAccount) { now }.setDeleted(entropy(1), deleted = true)

        systemAccount.canWrite = false
        now = 6_000L
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        now = 2_000L
        mirrored(blockStore, systemAccount) { now }.upsert(entropy(1))
        systemAccount.canWrite = true

        assertEquals(listOf(entropy(1)), mirrored(blockStore, systemAccount).all().map { it.entropy })
    }
}
