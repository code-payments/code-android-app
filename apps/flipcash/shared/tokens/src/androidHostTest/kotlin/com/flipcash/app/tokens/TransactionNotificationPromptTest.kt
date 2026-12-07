package com.flipcash.app.tokens

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.flipcash.app.core.backup.PushAskOrigin
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransactionNotificationPromptTest {

    private val dir: File = Files.createTempDirectory("prompt-test").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val marker = File(dir, "initialized")

    private fun dataStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope, produceFile = { File(dir, "prompt.preferences_pb") })

    private fun store(ds: DataStore<Preferences> = dataStore()) = DataStoreShownStore(ds, marker)

    @AfterTest
    fun tearDown() {
        scope.cancel()
        dir.deleteRecursively()
    }

    @Test
    fun `request is held as state until consumed`() {
        val prompt = TransactionNotificationPrompt(store())
        assertNull(prompt.pending.value)

        // No collector yet: the request is not lost.
        prompt.request(PushAskOrigin.AddMoney)
        assertEquals(PushAskOrigin.AddMoney, prompt.pending.value)

        assertEquals(PushAskOrigin.AddMoney, prompt.consume())
        assertNull(prompt.pending.value)
        assertNull(prompt.consume())
    }

    @Test
    fun `a request defaults to the transaction origin`() {
        val prompt = TransactionNotificationPrompt(store())
        prompt.request()
        assertEquals(PushAskOrigin.Transaction, prompt.consume())
    }

    private val oneCent = listOf(Holding(Mint.usdf.base58(), 10_000uL))

    private class MemoryBackupStore(private val record: AccessKeyBackupRecord) : AccessKeyBackupStore {
        override suspend fun read(owner: String) = record
        override suspend fun write(owner: String, record: AccessKeyBackupRecord) = Unit
        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) = Unit
    }

    private fun TestScope.openedCoordinator(record: AccessKeyBackupRecord): AccessKeyBackupCoordinator {
        val coordinator = AccessKeyBackupCoordinator(
            store = MemoryBackupStore(record),
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
        )
        runBlocking { coordinator.open("owner") }
        return coordinator
    }

    @Test
    fun `B2 row 21 - Add Money is held while a backup is owed but a transaction ask is not`() = runTest {
        val prompt = TransactionNotificationPrompt(store(), openedCoordinator(AccessKeyBackupRecord.Required))
        assertTrue(prompt.allowsAsk(PushAskOrigin.Transaction))
        assertFalse(prompt.allowsAsk(PushAskOrigin.AddMoney))
        assertFalse(prompt.observeAllowsAsk(PushAskOrigin.AddMoney).first())
    }

    @Test
    fun `B5 row 28 - every ask is held while the Access Key prompt is owed`() = runTest {
        val coordinator = openedCoordinator(AccessKeyBackupRecord.Required)
        coordinator.balanceDidChange(oneCent, isServerLoaded = true)
        val prompt = TransactionNotificationPrompt(store(), coordinator)
        assertFalse(prompt.allowsAsk(PushAskOrigin.Transaction))
        assertFalse(prompt.allowsAsk(PushAskOrigin.AddMoney))
    }

    /** Holds [shown] until the test releases it, so the gate can change while it loads. */
    private class GatedShownStore : TransactionNotificationPrompt.ShownStore {
        val gate = CompletableDeferred<Unit>()
        var marked = false
        override suspend fun shown(): Boolean {
            gate.await()
            return false
        }
        override suspend fun markShown() {
            marked = true
        }
    }

    @Test
    fun `B5 - an ask the Access Key prompt closes while shown loads is dropped`() = runTest {
        val coordinator = openedCoordinator(AccessKeyBackupRecord.Required)
        val store = GatedShownStore()
        val prompt = TransactionNotificationPrompt(store, coordinator)
        prompt.request(PushAskOrigin.Transaction)

        val claim = async { prompt.claim(permissionNotRequested = { true }) }
        testScheduler.runCurrent()
        // Money lands while the shown flag loads: the Access Key prompt is now due.
        coordinator.balanceDidChange(oneCent, isServerLoaded = true)
        assertFalse(prompt.allowsAsk(PushAskOrigin.Transaction))
        store.gate.complete(Unit)

        assertNull(claim.await())
        assertFalse(store.marked)
    }

    @Test
    fun `a claim marks the explainer shown and returns its origin`() = runTest {
        val store = GatedShownStore().apply { gate.complete(Unit) }
        val prompt = TransactionNotificationPrompt(store, openedCoordinator(AccessKeyBackupRecord.BackedUp))
        prompt.request(PushAskOrigin.AddMoney)

        assertEquals(PushAskOrigin.AddMoney, prompt.claim(permissionNotRequested = { true }))
        assertTrue(store.marked)
        assertNull(prompt.claim(permissionNotRequested = { true }))
    }

    @Test
    fun `a claim is dropped once the OS has been asked`() = runTest {
        val store = GatedShownStore().apply { gate.complete(Unit) }
        val prompt = TransactionNotificationPrompt(store, openedCoordinator(AccessKeyBackupRecord.BackedUp))
        prompt.request()

        assertNull(prompt.claim(permissionNotRequested = { false }))
        assertFalse(store.marked)
        assertNull(prompt.pending.value)
    }

    @Test
    fun `an account with no backup record allows every ask`() = runTest {
        val prompt = TransactionNotificationPrompt(store(), openedCoordinator(AccessKeyBackupRecord.BackedUp))
        assertTrue(prompt.allowsAsk(PushAskOrigin.Transaction))
        assertTrue(prompt.allowsAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `shown is persisted and survives a new instance`() = runTest {
        val ds = dataStore()
        val prompt = TransactionNotificationPrompt(store(ds))
        assertFalse(prompt.hasBeenShown())

        prompt.markShown()
        assertTrue(prompt.hasBeenShown())

        assertTrue(TransactionNotificationPrompt(store(ds)).hasBeenShown())
    }

    @Test
    fun `restored shown flag is cleared on a fresh install`() = runTest {
        val ds = dataStore()
        // Simulates a backup restore: preferences exist but the noBackupFilesDir marker does not.
        marker.createNewFile()
        TransactionNotificationPrompt(store(ds)).markShown()
        marker.delete()

        val restored = TransactionNotificationPrompt(store(ds))
        assertFalse(restored.hasBeenShown())
        assertTrue(marker.exists())

        restored.markShown()
        assertEquals(true, TransactionNotificationPrompt(store(ds)).hasBeenShown())
    }
}
