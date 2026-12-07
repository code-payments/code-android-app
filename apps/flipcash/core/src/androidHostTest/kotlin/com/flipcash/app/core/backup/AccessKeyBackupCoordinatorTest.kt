package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyFunding.FeedItem
import com.flipcash.app.core.backup.AccessKeyFunding.FeedKind
import com.flipcash.app.core.backup.AccessKeyFunding.FeedState
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.RequestState
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.cancel
import kotlin.test.assertNotNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec A1–A3 and B2/B5 as the coordinator applies them to a running session. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccessKeyBackupCoordinatorTest {

    private class MemoryStore(private val startedInGroupMoney: Boolean) : AccessKeyBackupStore {
        val records = mutableMapOf<String, AccessKeyBackupRecord>()
        var writes = 0

        /** Per-owner gates that hold a read open, to check what happens while it is in flight. */
        val readGates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun read(owner: String): AccessKeyBackupRecord? {
            readGates[owner]?.await()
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

    private val otherMint = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
    private val owner = "owner"

    private fun TestScope.coordinator(
        stored: AccessKeyBackupRecord?,
        startedInGroupMoney: Boolean = true,
        store: MemoryStore = MemoryStore(startedInGroupMoney),
    ): Pair<AccessKeyBackupCoordinator, MemoryStore> {
        if (stored != null) store.records[owner] = stored
        val coordinator = AccessKeyBackupCoordinator(
            store = store,
            scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
        )
        return coordinator to store
    }

    private suspend fun AccessKeyBackupCoordinator.openOwner() = open("owner")

    private val AccessKeyBackupCoordinator.isPresenting get() = state.value.isPresenting
    private val AccessKeyBackupCoordinator.record get() = state.value.record
    private val AccessKeyBackupCoordinator.allowsPushAsk get() = state.value.allowsPushAsk

    // A1

    @Test
    fun `A1 row 17a - the upgrade migration writes required for an account that started in Group Money`() = runTest {
        val (coordinator, store) = coordinator(stored = null)
        coordinator.openOwner()
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])
    }

    @Test
    fun `A1 row 17 - the upgrade migration writes nothing for an account made before Group Money`() = runTest {
        val (coordinator, store) = coordinator(stored = null, startedInGroupMoney = false)
        coordinator.openOwner()
        assertNull(coordinator.record)
        assertEquals(0, store.writes)
    }

    @Test
    fun `A1 - a signed-out session holds no record and never prompts`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.open(null)
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.appDidBecomeActive()
        coordinator.balanceDidChange(holdsBalance = true)
        assertNull(coordinator.record)
        assertFalse(coordinator.isPresenting)
    }

    // A2

    @Test
    fun `A2 row 1 - money arriving on the Groups root presents the prompt`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertFalse(coordinator.isPresenting)

        coordinator.balanceDidChange(holdsBalance = true)

        assertTrue(coordinator.isPresenting)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])
    }

    @Test
    fun `A2 row 1 - money arriving during a settling payment presents after it ends`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.beginSettling()

        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)

        coordinator.endSettling()
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `A2 row 2 - money arriving in a chat waits for the Groups root`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.appDidBecomeActive()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `A2 row 2 - money arriving in a chat presents on the next foreground`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)
        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)

        coordinator.appDidBecomeActive()
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `A2 - a foreground before the account is funded does not arm the prompt`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.appDidBecomeActive()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

        coordinator.balanceDidChange(holdsBalance = true)

        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `A2 row 4 - an account funded at upgrade presents at the next safe screen`() = runTest {
        val (coordinator, _) = coordinator(stored = null)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = true)
        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `A2 row 15 - an account backed up in Settings is never prompted`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.BackedUp)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.appDidBecomeActive()
        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `A2 rows 17 and 18 - an account made through the old onboarding is never prompted`() = runTest {
        val (coordinator, _) = coordinator(stored = null, startedInGroupMoney = false)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.appDidBecomeActive()
        coordinator.balanceDidChange(holdsBalance = true)
        assertFalse(coordinator.isPresenting)
        assertTrue(coordinator.allowsPushAsk)
    }

    @Test
    fun `A2 - funding stays latched when the balance returns to zero`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.balanceDidChange(holdsBalance = true)
        coordinator.balanceDidChange(holdsBalance = false)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])
    }

    // A3

    @Test
    fun `A3 row 6 - a prompt killed mid-way presents again at the next launch`() = runTest {
        val store = MemoryStore(startedInGroupMoney = true)
        val (first, _) = coordinator(stored = AccessKeyBackupRecord.Required, store = store)
        first.openOwner()
        first.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        first.balanceDidChange(holdsBalance = true)
        assertTrue(first.isPresenting)

        val (relaunched, _) = coordinator(stored = null, store = store)
        relaunched.openOwner()
        relaunched.appDidBecomeActive()
        relaunched.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)
        assertTrue(relaunched.isPresenting)
    }

    @Test
    fun `A3 - the prompt cannot finish before the backup is recorded`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)

        coordinator.promptDidFinish()
        assertTrue(coordinator.isPresenting)

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `A6 - the backup is stored before the success state ends`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)

        coordinator.recordBackup(AccessKeyBackupMethod.Photos)

        assertEquals(AccessKeyBackupRecord.BackedUp, store.records[owner])
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `A3 - an open sheet holds the prompt until it closes`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = true)
        assertFalse(coordinator.isPresenting)

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
    }

    // B5

    @Test
    fun `B5 row 28 - push asks wait while the prompt is pending`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        assertFalse(coordinator.allowsPushAsk)

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
        assertFalse(coordinator.allowsPushAsk)
    }

    @Test
    fun `B5 - push asks wait until the next foreground after the prompt completes`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        assertFalse(coordinator.allowsPushAsk)

        coordinator.appDidBecomeActive()
        assertTrue(coordinator.allowsPushAsk)
        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `B5 - the notifications card hides only while the prompt is pending or showing`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        assertFalse(coordinator.state.value.allowsNotificationsCard)

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
        assertFalse(coordinator.state.value.allowsNotificationsCard)

        // After completion pushes ask waits for the foreground, but the card does not.
        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        assertFalse(coordinator.allowsPushAsk)
        assertTrue(coordinator.state.value.allowsNotificationsCard)
    }

    @Test
    fun `B5 - an account that owes nothing allows push asks`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.BackedUp)
        coordinator.openOwner()
        assertTrue(coordinator.allowsPushAsk)
    }

    // B2

    @Test
    fun `B2 row 21 - Add Money does not ask for push while the account owes a backup`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        assertTrue(coordinator.allowsPushAsk)
        assertFalse(coordinator.state.value.allowsAddMoneyPushAsk)
    }

    @Test
    fun `B2 row 21 - Add Money stays held for a funded account that owes a backup, then follows the gate`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()
        // Backed up, but the gate waits for the next foreground (B5).
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))

        coordinator.appDidBecomeActive()
        assertTrue(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `B2 - the origin picks the rule, so a transaction ask is not held by an owed backup alone`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        assertTrue(coordinator.state.value.allowsPushAsk(PushAskOrigin.Transaction))
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `B5 - both origins are held while the prompt is pending`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.Transaction))
        assertFalse(coordinator.state.value.allowsPushAsk(PushAskOrigin.AddMoney))
    }

    @Test
    fun `B2 - Add Money asks for an account made through the old onboarding`() = runTest {
        val (coordinator, _) = coordinator(stored = null, startedInGroupMoney = false)
        coordinator.openOwner()
        assertTrue(coordinator.state.value.allowsAddMoneyPushAsk)
    }

    @Test
    fun `reset for testing puts the account back to owing a backup`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.recordBackup(AccessKeyBackupMethod.Photos)
        coordinator.promptDidFinish()

        coordinator.resetForTesting()

        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])
        assertFalse(coordinator.state.value.isPresenting)
    }

    // A1 (write-then-transition)

    @Test
    fun `a backup on a store that never answers shows success at once and is stored at the next foreground`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        val gate = CompletableDeferred<Unit>().also { store.gate = it }

        val result = async(UnconfinedTestDispatcher(testScheduler)) { coordinator.recordBackup(AccessKeyBackupMethod.Photos) }

        assertTrue(result.isCompleted, "recordBackup waited on a write that never answers")
        assertTrue(result.await())
        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])

        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        store.gate = null
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.BackedUp, store.records[owner])
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        gate.complete(Unit)
        collector.cancel()
    }

    @Test
    fun `a backup whose write fails still shows success and is stored at the next foreground`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        store.failWrites = true

        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])

        store.failWrites = false
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.BackedUp, store.records[owner])
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        collector.cancel()
    }

    @Test
    fun `an unsaved backup stands when the account is opened again before the store takes it`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        store.failWrites = true
        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        coordinator.open("other")
        store.failWrites = false
        coordinator.openOwner()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertEquals(AccessKeyBackupRecord.BackedUp, store.records[owner])
    }

    @Test
    fun `the funded latch moves the account only after its write completes`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        val gate = CompletableDeferred<Unit>().also { store.gate = it }

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.balanceDidChange(holdsBalance = true) }

        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertFalse(coordinator.isPresenting)

        gate.complete(Unit)
        job.join()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, coordinator.record)
        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `a failed latch write does not present the prompt`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        store.failWrites = true

        coordinator.balanceDidChange(holdsBalance = true)

        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `a funded latch on a store that never answers gives up within one timeout without prompting`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        val gate = CompletableDeferred<Unit>().also { store.gate = it }

        val job = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.balanceDidChange(holdsBalance = true) }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)

        assertTrue(job.isCompleted, "balanceDidChange waited past its timeout on a write that never answers")
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertFalse(coordinator.isPresenting)
        gate.complete(Unit)
    }

    @Test
    fun `a backup recorded while a funded latch write is in flight stays backed up`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        val gate = CompletableDeferred<Unit>().also { store.gate = it }
        val latch = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.balanceDidChange(holdsBalance = true) }

        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Settings))
        gate.complete(Unit)
        latch.join()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertEquals(AccessKeyBackupRecord.BackedUp, store.records[owner])
        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `an account that is already backed up reports success without a second event`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.BackedUp)
        coordinator.openOwner()
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }

        assertTrue(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        assertTrue(events.isEmpty())
        collector.cancel()
    }

    // A2 (account switch) and A3 (cold launch)

    @Test
    fun `switching accounts ends the previous prompt before the new record is read`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(coordinator.isPresenting)
        store.records["other"] = AccessKeyBackupRecord.BackedUp
        val gate = CompletableDeferred<Unit>().also { store.readGates["other"] = it }

        val opening = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.open("other") }

        assertEquals("other", coordinator.state.value.owner)
        assertFalse(coordinator.isPresenting)
        assertNull(coordinator.record)
        // The record is not known yet, so push asks keep waiting rather than reading as backed up.
        assertFalse(coordinator.allowsPushAsk)

        gate.complete(Unit)
        opening.join()

        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertTrue(coordinator.allowsPushAsk)
    }

    @Test
    fun `a read that returns after another switch is dropped`() = runTest {
        val (coordinator, store) = coordinator(stored = null)
        store.records["first"] = AccessKeyBackupRecord.RequiredFunded
        store.records["second"] = AccessKeyBackupRecord.BackedUp
        val gate = CompletableDeferred<Unit>().also { store.readGates["first"] = it }
        val late = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.open("first") }

        coordinator.open("second")
        gate.complete(Unit)
        late.join()

        assertEquals("second", coordinator.state.value.owner)
        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
    }

    @Test
    fun `a foreground that beats the first account load still arms the prompt`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.appDidBecomeActive()

        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

        assertTrue(coordinator.isPresenting)
    }

    @Test
    fun `a foreground that beats the load does not arm an account that is not yet funded`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.appDidBecomeActive()
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

        coordinator.balanceDidChange(holdsBalance = true)

        assertFalse(coordinator.isPresenting)
    }

    @Test
    fun `switching to another account drops the foreground arm`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = true)
        coordinator.appDidBecomeActive()
        store.records["other"] = AccessKeyBackupRecord.RequiredFunded

        coordinator.open("other")
        coordinator.updateSurface(isGroupsRootIdle = false, hasOpenPresentation = false)

        assertFalse(coordinator.isPresenting)
    }

    // Pass-through payments (spec, "Pass-through payments", rows 3–3n)

    private class FakeHoldStore : AccessKeyHoldStore {
        val stored = mutableMapOf<String, MutableMap<String, AccessKeyHoldRecord>>()

        /** Every call suspends until cancelled, as a wedged disk would. */
        var hang = false

        /** How many reads still fail, as a DataStore that can't be read does. */
        var failReads = 0
        var reads = 0

        /** Holds a read open after it has looked, so the answer it returns is already out of date. */
        var readGate: CompletableDeferred<Unit>? = null

        override suspend fun holds(owner: String): List<AccessKeyHoldRecord> {
            reads++
            if (hang) awaitCancellation()
            if (failReads > 0) {
                failReads--
                throw IllegalStateException("unreadable")
            }
            val snapshot = stored[owner].orEmpty().values.toList()
            readGate?.await()
            return snapshot
        }

        /** Holds a request's write open, with the store's lock taken, until completed. */
        val putGates = mutableMapOf<String, CompletableDeferred<Unit>>()

        override suspend fun putHold(owner: String, hold: AccessKeyHoldRecord) {
            if (hang) awaitCancellation()
            putGates[hold.requestId]?.await()
            stored.getOrPut(owner) { mutableMapOf() }[hold.requestId] = hold
        }

        override suspend fun removeHold(owner: String, requestId: String) {
            if (hang) awaitCancellation()
            stored[owner]?.remove(requestId)
        }

        fun of(owner: String) = stored[owner].orEmpty().values.toList()
    }

    /**
     * The top-ups kept per request. A landed or failed one is cleared once it is reported, as the
     * real check clears its record.
     */
    private class FakeTopUps : AccessKeyTopUpCheck {
        val kept = mutableMapOf<String, KeptTopUp>()
        var checks = 0

        /** Every check suspends until cancelled, as a wedged balance fetch would. */
        var hang = false

        override suspend fun check(owner: String, requestId: String): KeptTopUp {
            checks++
            if (hang) awaitCancellation()
            val top = kept[requestId] ?: return KeptTopUp.None
            if (top != KeptTopUp.Pending) kept.remove(requestId)
            return top
        }
    }

    /** The server: every request open and unpaid, no feed items and empty holdings, until set. */
    private class FakeSource : AccessKeyHoldSource {
        val facts = mutableMapOf<String, RequestFacts>()
        var factsFail = false
        var feed: List<FeedItem>? = emptyList()

        /** The feed read stopped at its page cap, so [feed] is not all of it. */
        var feedTruncated = false
        val balances = mutableMapOf<String, List<ULong>?>()

        /** Holdings with their mints, for a test that needs a token other than Dollars; wins over [balances]. */
        val holdings = mutableMapOf<String, List<Holding>?>()

        /** Holds the balance fetch open, to check what happens while a check loads. */
        var balanceGate: CompletableDeferred<Unit>? = null

        /** Every call suspends until cancelled, as a server that never answers would. */
        var hang = false

        override suspend fun feedCursor(owner: String): String {
            if (hang) awaitCancellation()
            return "cursor"
        }

        override suspend fun requestFacts(owner: String, requestId: String): RequestFacts {
            if (hang) awaitCancellation()
            if (factsFail) throw IllegalStateException("offline")
            return facts[requestId] ?: RequestFacts(IntentStatus.Ok, payerRecordPaid = false, RequestState.Open)
        }

        override suspend fun feedSince(owner: String, cursor: String?): FeedPage? {
            if (hang) awaitCancellation()
            return feed?.let { FeedPage(cursorKnown = cursor != null, items = it, isTruncated = feedTruncated) }
        }

        override suspend fun balances(owner: String): List<Holding>? {
            if (hang) awaitCancellation()
            balanceGate?.await()
            if (owner in holdings) return holdings[owner]
            val dollars = Mint.usdf.base58()
            return (if (owner in balances) balances[owner] else listOf(0uL))?.map { Holding(dollars, it) }
        }
    }

    /** One process: a kill cancels its scope, as the OS would, and a relaunch makes a new one. */
    private inner class Rig(
        val test: TestScope,
        val store: MemoryStore = MemoryStore(startedInGroupMoney = true),
        val holds: FakeHoldStore = FakeHoldStore(),
        val source: FakeSource = FakeSource(),
        val topUps: FakeTopUps = FakeTopUps(),
    ) {
        private var scope = TestScope(UnconfinedTestDispatcher(test.testScheduler))
        var coordinator = make()
            private set

        private fun make() = AccessKeyBackupCoordinator(
            store = store,
            scope = scope,
            holdStore = holds,
            topUps = topUps,
            now = { Epoch + test.testScheduler.currentTime },
        ).also { it.setHoldSource(source) }

        suspend fun launch(account: String = owner, safeScreen: Boolean = true) {
            coordinator.updateSurface(isGroupsRootIdle = safeScreen, hasOpenPresentation = !safeScreen)
            coordinator.open(account)
        }

        fun kill() {
            scope.cancel()
            scope = TestScope(UnconfinedTestDispatcher(test.testScheduler))
            coordinator = make()
        }

        val record get() = coordinator.state.value.record
        val prompts get() = coordinator.state.value.isPresenting
        val held get() = coordinator.state.value.isHeld
    }

    private val Epoch = 1_800_000_000_000L

    private fun TestScope.rig(record: AccessKeyBackupRecord = AccessKeyBackupRecord.Required) =
        Rig(this).also { it.store.records[owner] = record }

    private fun TestScope.pass(duration: Duration) {
        advanceTimeBy(duration)
        runCurrent()
    }

    /** Past the end-of-hold check's delay. */
    private fun TestScope.passCheckDelay() = pass(AccessKeyBackupCoordinator.HoldCheckDelay + 1.seconds)

    @Test
    fun `row 3 - money that passes through a direct Google Pay payment does not prompt`() = runTest {
        val rig = rig()
        rig.launch()

        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor() // Pay tapped
        rig.coordinator.balanceDidChange(holdsBalance = true) // the top-up landed
        hold.anchor()
        rig.coordinator.balanceDidChange(holdsBalance = false) // and paid the request
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
        assertFalse(rig.held)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `item 3 - a balance update while the end-of-hold check loads does not fund the account`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        val gate = CompletableDeferred<Unit>().also { rig.source.balanceGate = it }
        passCheckDelay()

        rig.coordinator.balanceDidChange(holdsBalance = true) // the cached balance, before the spend shows
        gate.complete(Unit)
        runCurrent()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
    }

    @Test
    fun `step 4 - a feed read cut off at its page cap makes the account eligible`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        rig.source.feedTruncated = true // nothing received in the pages read, and no balance

        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
    }

    @Test
    fun `step 4 - a complete feed read with nothing received stays not eligible`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()

        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
    }

    @Test
    fun `item 3 - a check that loads across a new hold drops its answer`() = runTest {
        val rig = rig()
        rig.launch()
        val first = assertNotNull(rig.coordinator.beginHold("r1"))
        first.paid()
        first.release()
        rig.source.balances[owner] = listOf(5_000_000uL)
        val gate = CompletableDeferred<Unit>().also { rig.source.balanceGate = it }
        passCheckDelay()

        assertNotNull(rig.coordinator.beginHold("r2")) // a second payment starts while it loads
        gate.complete(Unit)
        runCurrent()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertTrue(rig.held)
        assertEquals(listOf("r2"), rig.coordinator.state.value.holds.filter { it.isOpen }.map { it.requestId })
    }

    @Test
    fun `item 3 - a check for one account does not fund the next`() = runTest {
        val rig = rig()
        rig.store.records["other"] = AccessKeyBackupRecord.Required
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        rig.source.balances[owner] = listOf(5_000_000uL)
        val gate = CompletableDeferred<Unit>().also { rig.source.balanceGate = it }
        passCheckDelay()

        rig.coordinator.open("other")
        gate.complete(Unit)
        runCurrent()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertEquals(AccessKeyBackupRecord.Required, rig.store.records["other"])
        assertEquals(AccessKeyBackupRecord.Required, rig.store.records[owner])
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3a - a payment resumed after a kill does not prompt`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending

        rig.kill()
        rig.launch()
        rig.coordinator.balanceDidChange(holdsBalance = true) // the top-up, seen at launch
        assertTrue(rig.held)

        val resumed = assertNotNull(rig.coordinator.beginHold("r1"))
        resumed.anchor()
        rig.topUps.kept.remove("r1")
        resumed.paid()
        resumed.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3b - a kill after the charge holds while the outcome is unknown, then prompts on money`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending

        rig.kill()
        rig.launch()
        rig.coordinator.balanceDidChange(holdsBalance = true)
        pass(30.minutes)
        assertTrue(rig.held)
        assertFalse(rig.prompts)

        // The request expired unpaid, and the top-up is still in the wallet.
        rig.source.facts["r1"] = RequestFacts(IntentStatus.Ok, payerRecordPaid = false, RequestState.Expired)
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.coordinator.requestDidRefresh("r1")
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3b - a kill after the charge does not prompt once the payment is found paid`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending

        rig.kill()
        rig.source.facts["r1"] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = true, RequestState.Open)
        rig.launch()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.held)
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3c - a transfer received and spent during the hold prompts once it resolves`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.coordinator.balanceDidChange(holdsBalance = true) // a friend's transfer
        rig.coordinator.balanceDidChange(holdsBalance = false) // spent on the request
        rig.source.feed = listOf(
            FeedItem(FeedKind.DepositedCrypto, FeedState.Completed, timestampSeconds = 0, afterCursor = true),
            FeedItem(FeedKind.ReceivedCrypto, FeedState.Completed, timestampSeconds = 0, afterCursor = true),
        )
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3d - a send that timed out and lands within ten minutes does not prompt`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.coordinator.balanceDidChange(holdsBalance = true)
        hold.release() // the send timed out: no outcome

        pass(4.minutes)
        rig.source.facts["r1"] = RequestFacts(IntentStatus.Ok, payerRecordPaid = true, RequestState.Open)
        rig.coordinator.balanceDidChange(holdsBalance = false)
        assertTrue(rig.held)

        pass(AccessKeyFunding.HoldTimeout)
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
        assertFalse(rig.held)
    }

    @Test
    fun `row 3e - a failed payment's top-up prompts ten minutes after the last Pay tap, at the next safe screen`() = runTest {
        val rig = rig()
        rig.launch(safeScreen = false)
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.coordinator.balanceDidChange(holdsBalance = true)
        rig.source.balances[owner] = listOf(5_000_000uL)
        hold.release() // the send failed; the request stays open

        pass(AccessKeyFunding.HoldTimeout - 1.seconds)
        assertTrue(rig.held)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)

        pass(2.seconds)
        passCheckDelay()
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertFalse(rig.prompts) // a sheet is still open

        rig.coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(rig.prompts)
    }

    @Test
    fun `item 9 - a hold whose server calls fail times out at its deadline`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).release()
        rig.source.factsFail = true
        rig.source.balances[owner] = listOf(5_000_000uL)

        pass(AccessKeyFunding.HoldTimeout + 1.seconds)
        assertEquals(AccessKeyFunding.Resolution.TimedOut, rig.holds.of(owner).single().resolution)
        passCheckDelay()
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
    }

    @Test
    fun `row 3f - a stale screen on another account does not end the new account's hold`() = runTest {
        val rig = rig()
        rig.store.records["other"] = AccessKeyBackupRecord.Required
        rig.launch()
        val onA = assertNotNull(rig.coordinator.beginHold("r1"))

        rig.coordinator.open("other")
        val onB = assertNotNull(rig.coordinator.beginHold("r2"))
        rig.source.balances["other"] = listOf(5_000_000uL)
        onA.paid()
        onA.release()
        passCheckDelay()

        assertTrue(rig.held)
        assertTrue(rig.coordinator.state.value.holds.single().isOpen)
        rig.coordinator.balanceDidChange(holdsBalance = true)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
        onB.release()
    }

    @Test
    fun `item 5 - a stale screen on the same request does not end the newer hold`() = runTest {
        val rig = rig()
        rig.launch()
        val older = assertNotNull(rig.coordinator.beginHold("r1"))
        val newer = assertNotNull(rig.coordinator.beginHold("r1"))

        older.charged(AccessKeyFunding.Charge.Cancelled)
        older.paid()
        older.release()
        passCheckDelay()

        assertTrue(rig.held)
        assertTrue(rig.coordinator.state.value.holds.single().isOpen)
        newer.paid()
        newer.release()
        passCheckDelay()
        assertFalse(rig.held)
    }

    @Test
    fun `row 3g - a check whose fetch failed reruns at the next foreground and prompts if funded`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        rig.source.balances[owner] = null
        passCheckDelay()
        assertTrue(rig.coordinator.state.value.isHoldCheckOwed)
        assertEquals(1, rig.holds.of(owner).size)

        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `item 6 - a check whose write failed stays owed and keeps its holds`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.store.failWrites = true
        passCheckDelay()

        assertTrue(rig.coordinator.state.value.isHoldCheckOwed)
        assertEquals(1, rig.holds.of(owner).size)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)

        rig.store.failWrites = false
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.store.records[owner])
        assertTrue(rig.prompts)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `row 3h - a holding in another token worth less than a cent funds the account when the hold ends`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.source.holdings[owner] = listOf(Holding(Mint.usdf.base58(), 0uL), Holding(otherMint, 1uL))
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3p - Dollars below one cent left after a paid hold do not prompt`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.source.balances[owner] = listOf(9_999uL)
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `row 3p - exactly one cent of Dollars left after a paid hold prompts`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.source.balances[owner] = listOf(10_000uL)
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3p - the same dust after a hold that timed out prompts`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).release()
        rig.source.balances[owner] = listOf(9_999uL)

        pass(AccessKeyFunding.HoldTimeout + 1.seconds)
        assertEquals(AccessKeyFunding.Resolution.TimedOut, rig.holds.of(owner).single().resolution)
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3p - dust in a different token after a paid hold prompts`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.source.holdings[owner] = listOf(Holding(Mint.usdf.base58(), 0uL), Holding(otherMint, 9_999uL))
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3p - one hold that did not pay lets the dust count`() = runTest {
        val rig = rig()
        rig.launch()
        val paid = assertNotNull(rig.coordinator.beginHold("r1"))
        val declined = assertNotNull(rig.coordinator.beginHold("r2"))
        rig.source.balances[owner] = listOf(9_999uL)
        paid.paid()
        declined.charged(AccessKeyFunding.Charge.Declined)
        paid.release()
        declined.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
    }

    @Test
    fun `row 3i - a top-up left by a failed send prompts after a relaunch past the deadline`() = runTest {
        val rig = rig()
        rig.launch(safeScreen = false)
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        hold.anchor() // the top-up landed
        rig.topUps.kept.remove("r1")
        rig.source.balances[owner] = listOf(5_000_000uL)
        hold.release() // the send failed

        rig.kill()
        pass(15.minutes)
        rig.launch(safeScreen = false)
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertFalse(rig.prompts)
        rig.coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3j - a second Pay tap restarts the ten minutes`() = runTest {
        val rig = rig()
        rig.launch()
        rig.source.balances[owner] = listOf(5_000_000uL)
        val first = assertNotNull(rig.coordinator.beginHold("r1"))
        first.anchor()
        first.release() // failed

        pass(8.minutes)
        val second = assertNotNull(rig.coordinator.holdIfOpen("r1"))
        second.release() // failed again

        pass(AccessKeyFunding.HoldTimeout - 1.seconds)
        assertTrue(rig.held)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)

        pass(2.seconds)
        passCheckDelay()
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
    }

    @Test
    fun `row 3k - a payment resumed thirty minutes after a kill does not prompt`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending

        rig.kill()
        pass(30.minutes)
        rig.source.balances[owner] = listOf(5_000_000uL) // landed while the app was dead
        rig.launch()
        rig.coordinator.balanceDidChange(holdsBalance = true)
        passCheckDelay()
        assertTrue(rig.held)

        val resumed = assertNotNull(rig.coordinator.beginHold("r1"))
        resumed.anchor()
        rig.topUps.kept.remove("r1")
        rig.source.balances[owner] = listOf(0uL)
        resumed.paid()
        resumed.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3l - a top-up that takes twelve minutes then sends does not prompt`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending

        pass(12.minutes)
        assertTrue(rig.held)
        hold.anchor() // landed
        rig.topUps.kept.remove("r1")
        rig.coordinator.balanceDidChange(holdsBalance = true)
        rig.coordinator.balanceDidChange(holdsBalance = false)
        hold.paid()
        hold.release()
        passCheckDelay()

        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3m - a pending prompt still shows after a payment empties the wallet`() = runTest {
        val rig = rig()
        rig.launch(safeScreen = false)
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        rig.source.balances[owner] = listOf(5_000_000uL)
        hold.release()
        pass(AccessKeyFunding.HoldTimeout + 1.seconds)
        passCheckDelay()
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)

        // Pay again from the balance the top-up left, which empties it.
        rig.coordinator.holdIfOpen("r1")?.paid()
        rig.coordinator.beginHold("r1")?.paid()
        rig.coordinator.balanceDidChange(holdsBalance = false)
        passCheckDelay()
        rig.coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)

        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3n - a hold restored past its deadline resolves as paid when the server says so`() = runTest {
        val rig = rig()
        rig.launch()
        assertNotNull(rig.coordinator.beginHold("r1")).anchor()

        rig.kill()
        pass(20.minutes)
        rig.source.facts["r1"] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = false, RequestState.Open)
        rig.launch()
        runCurrent()

        assertEquals(AccessKeyFunding.Resolution.Paid, rig.holds.of(owner).single().resolution)
    }

    // Item 9: a timeout bounds every await in what it covers, so each of these never answers.

    @Test
    fun `item 9 - a hold whose server calls never answer still times out and leaves the check owed`() = runTest {
        val rig = rig()
        rig.launch()
        rig.source.hang = true
        // The cursor fetch never answers either: the hold starts without one.
        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(begun.await()).release()

        pass(AccessKeyFunding.HoldTimeout + 1.seconds)
        pass(AccessKeyBackupCoordinator.FetchTimeout * 2)
        assertEquals(AccessKeyFunding.Resolution.TimedOut, rig.holds.of(owner).single().resolution)

        passCheckDelay()
        pass(AccessKeyBackupCoordinator.FetchTimeout * 2)
        assertTrue(rig.coordinator.state.value.isHoldCheckOwed)

        rig.source.hang = false
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.coordinator.appDidBecomeActive()
        runCurrent()
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
    }

    @Test
    fun `item 9 - a hold store that never answers does not stop the next payment's hold`() = runTest {
        val rig = rig()
        rig.launch()
        rig.holds.hang = true

        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(begun.isCompleted, "beginHold waited on a store write that never answers")
        val hold = assertNotNull(begun.await())
        // Two writes, the paid flag and the hold's resolution, share one budget.
        val paid = async { hold.paid() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(paid.isCompleted, "paid() waited on a store write that never answers")
        hold.release()

        // The end-of-hold check's removes never answer either; the next hold still starts.
        passCheckDelay()
        pass(AccessKeyBackupCoordinator.FetchTimeout * 2)
        val next = async { rig.coordinator.beginHold("r2") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(next.isCompleted, "beginHold waited behind a check stuck on the store")
    }

    @Test
    fun `item 9 - a record write that never answers leaves the check owed`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.paid()
        hold.release()
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.store.gate = CompletableDeferred()

        passCheckDelay()
        pass(AccessKeyBackupCoordinator.FetchTimeout * 2)
        assertTrue(rig.coordinator.state.value.isHoldCheckOwed, "the check is still waiting on the write")
        assertEquals(1, rig.holds.of(owner).size)

        val next = async { rig.coordinator.beginHold("r2") }
        runCurrent()
        assertTrue(next.isCompleted, "beginHold waited behind the stuck write")
    }

    @Test
    fun `item 9 - each pay step answers within one timeout when the server and the store never answer`() = runTest {
        val rig = rig()
        rig.launch()
        rig.source.hang = true
        rig.holds.hang = true

        // The cursor fetch and the hold write share one budget, so Google Pay opens on time.
        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(begun.isCompleted, "beginHold took longer than one timeout")
        val hold = assertNotNull(begun.await())

        val anchored = async { hold.anchor() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(anchored.isCompleted, "anchor() took longer than one timeout")

        // The charge write and the resolution write share one budget, so the failure shows on time.
        val charged = async { hold.charged(AccessKeyFunding.Charge.TopUpFailed) }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(charged.isCompleted, "charged() took longer than one timeout")
        hold.release()
    }

    @Test
    fun `item 9 - a charge answers within one timeout when the top-up check never answers`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.source.hang = true
        rig.holds.hang = true
        rig.topUps.hang = true

        // The server, the top-up check and the resolution write share the charge's one budget.
        val charged = async { hold.charged(AccessKeyFunding.Charge.Authorized) }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(charged.isCompleted, "charged() took longer than one timeout")
        assertTrue(rig.held, "a top-up check that never answered reads as still pending")
        hold.release()
    }

    // Spec step 3, "Timed out": a top-up kept after its flow ended is settled at each resolve attempt.

    @Test
    fun `step 3 - an abandoned top-up that lands moves the anchor to the landing`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        hold.release() // the flow ended before the top-up landed
        pass(30.minutes)
        rig.coordinator.appDidBecomeActive()
        assertTrue(rig.held, "a pending top-up holds the deadline")

        val landedAt = Epoch + testScheduler.currentTime
        rig.topUps.kept["r1"] = KeptTopUp.Landed(landedAt)
        rig.coordinator.appDidBecomeActive()
        assertEquals(landedAt, rig.holds.of(owner).single().anchorAtMillis)
        assertNull(rig.holds.of(owner).single().resolution, "the landing starts a new window")

        pass(AccessKeyFunding.HoldTimeout - 1.seconds)
        assertTrue(rig.held)
        pass(2.seconds)
        assertEquals(AccessKeyFunding.Resolution.TimedOut, rig.holds.of(owner).single().resolution)
        passCheckDelay()
        assertFalse(rig.held)
    }

    @Test
    fun `step 3 - an abandoned top-up whose order failed resolves not charged`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        hold.release()
        pass(30.minutes)
        rig.coordinator.appDidBecomeActive()
        assertTrue(rig.held, "a pending top-up holds the deadline")

        rig.topUps.kept["r1"] = KeptTopUp.Failed
        rig.coordinator.appDidBecomeActive()
        assertEquals(AccessKeyFunding.Resolution.NotCharged, rig.holds.of(owner).single().resolution)
        passCheckDelay()
        assertFalse(rig.held)
    }

    @Test
    fun `step 3 - a top-up order that failed inside the window resolves not charged at once`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Failed
        hold.release()

        // Well inside the window: a failed order doesn't wait for the deadline.
        rig.coordinator.appDidBecomeActive()

        assertEquals(AccessKeyFunding.Resolution.NotCharged, rig.holds.of(owner).single().resolution)
        passCheckDelay()
        assertFalse(rig.held)
    }

    @Test
    fun `step 3 - a request the server reports paid resolves paid even when its top-up failed`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Failed
        rig.source.facts["r1"] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = true, RequestState.Open)
        hold.release()

        // Read before the end-of-hold check clears the resolved hold.
        rig.coordinator.appDidBecomeActive()

        assertEquals(AccessKeyFunding.Resolution.Paid, rig.holds.of(owner).single().resolution)
    }

    @Test
    fun `step 3 - a declined charge on a request the server reports paid resolves paid`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.source.facts["r1"] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = false, RequestState.Open)

        hold.charged(AccessKeyFunding.Charge.Declined)

        assertEquals(AccessKeyFunding.Resolution.Paid, rig.holds.of(owner).single().resolution)
    }

    @Test
    // Guards the fallback when requestFacts fails; it passed before the paid-first change too, so it is not a regression test for it.
    fun `step 3 - a declined charge falls back to not charged when the server can't be asked`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.source.factsFail = true

        hold.charged(AccessKeyFunding.Charge.Declined)

        assertEquals(AccessKeyFunding.Resolution.NotCharged, rig.holds.of(owner).single().resolution)
    }

    @Test
    fun `step 3 - a pending top-up is checked again at each resolve attempt`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        hold.release()
        pass(30.minutes)
        val before = rig.topUps.checks

        rig.coordinator.appDidBecomeActive()
        rig.coordinator.requestDidRefresh("r1")

        assertEquals(before + 2, rig.topUps.checks)
        assertTrue(rig.held)
    }

    @Test
    fun `item 9 - an end-of-hold check stuck on the store holds the next payment for one timeout at most`() = runTest {
        val rig = rig()
        rig.launch()
        listOf("r1", "r2").forEach { request ->
            val hold = assertNotNull(rig.coordinator.beginHold(request))
            hold.paid()
            hold.release()
        }
        rig.source.balances[owner] = listOf(5_000_000uL)
        runCurrent()
        assertEquals(2, rig.holds.of(owner).size)

        // The check writes the record, then each remove never answers.
        rig.holds.hang = true
        passCheckDelay()
        val next = async { rig.coordinator.beginHold("r3") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(next.isCompleted, "beginHold waited behind every remove in turn")
    }

    @Test
    fun `item 9 - a payment's hold waits one timeout at most behind background writes on a stuck store`() = runTest {
        val rig = rig()
        rig.launch()
        val held = listOf("r1", "r2").map { request ->
            rig.source.facts[request] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = true, RequestState.Open)
            assertNotNull(rig.coordinator.beginHold(request))
        }

        // Both releases resolve their hold in the background; each resolution write then never answers.
        rig.holds.hang = true
        held.forEach { it.release() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 100.milliseconds)
        val next = async { rig.coordinator.beginHold("r3") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(next.isCompleted, "beginHold waited behind each background write in turn")
    }

    @Test
    fun `item 9 - a hold the store missed is stored at the next foreground`() = runTest {
        val rig = rig()
        rig.launch()
        rig.holds.hang = true
        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(begun.await())
        assertTrue(rig.held, "the hold stays in memory when its write runs out of time")
        assertTrue(rig.holds.of(owner).isEmpty())

        rig.holds.hang = false
        rig.coordinator.appDidBecomeActive()
        runCurrent()
        assertEquals(listOf("r1"), rig.holds.of(owner).map { it.requestId })
    }

    @Test
    fun `a record read that never answers leaves the account unloaded until a foreground reads it`() = runTest {
        val rig = rig(AccessKeyBackupRecord.RequiredFunded)
        val gate = CompletableDeferred<Unit>().also { rig.store.readGates[owner] = it }

        val opening = async { rig.launch() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(opening.isCompleted, "open waited on a read that never answers")
        val state = rig.coordinator.state.value
        assertFalse(state.isLoaded)
        assertFalse(state.isPresenting)
        assertFalse(state.allowsPushAsk, "a failed read is not read as backed up")

        gate.complete(Unit)
        rig.coordinator.appDidBecomeActive()
        runCurrent()
        assertTrue(rig.coordinator.state.value.isLoaded)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `ak-hold-04 - a hold read that never answers is read as no holds once the window ends`() = runTest {
        val rig = rig(AccessKeyBackupRecord.RequiredFunded)
        rig.holds.stored[owner] = mutableMapOf("r1" to AccessKeyHoldRecord("r1", Epoch, Epoch, cursor = "cursor"))
        rig.holds.hang = true

        val opening = async { rig.launch() }
        pass(AccessKeyBackupCoordinator.HoldReadPolicy().window + 1.seconds)

        assertTrue(opening.isCompleted, "open waited on a hold read that never answers")
        assertTrue(rig.coordinator.state.value.isLoaded)
        assertFalse(rig.held)
        assertTrue(rig.prompts)
    }

    @Test
    fun `ak-hold-04 - a hold read that keeps failing is read as no holds, so a funded account prompts`() = runTest {
        val rig = rig(AccessKeyBackupRecord.RequiredFunded)
        rig.holds.failReads = Int.MAX_VALUE

        val opening = async { rig.launch() }
        pass(AccessKeyBackupCoordinator.HoldReadPolicy().window + 1.seconds)

        assertTrue(opening.isCompleted)
        assertTrue(rig.coordinator.state.value.isLoaded)
        assertEquals(AccessKeyBackupCoordinator.HoldReadPolicy().attempts, rig.holds.reads)
        assertTrue(rig.prompts)
    }

    @Test
    fun `ak-hold-04 - a hold read that fails and then answers keeps the stored hold`() = runTest {
        val rig = rig()
        rig.holds.stored[owner] = mutableMapOf("r1" to AccessKeyHoldRecord("r1", Epoch, Epoch, cursor = "cursor"))
        rig.holds.failReads = 2

        val opening = async { rig.launch() }
        pass(AccessKeyBackupCoordinator.HoldReadPolicy().window + 1.seconds)

        assertTrue(opening.isCompleted)
        assertTrue(rig.coordinator.state.value.isLoaded)
        assertEquals(3, rig.holds.reads)
        assertTrue(rig.held)
        rig.coordinator.balanceDidChange(holdsBalance = true)
        assertEquals(AccessKeyBackupRecord.Required, rig.record, "the stored hold still guards the balance")
    }

    @Test
    fun `a balance that arrived while the record read failed latches when a foreground read succeeds`() = runTest {
        val rig = rig()
        val gate = CompletableDeferred<Unit>().also { rig.store.readGates[owner] = it }
        val opening = async { rig.launch() }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertTrue(opening.isCompleted)
        assertFalse(rig.coordinator.state.value.isLoaded)
        rig.coordinator.balanceDidChange(holdsBalance = true) // dropped: the account is unloaded

        gate.complete(Unit)
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    @Test
    fun `a hold begun while the holds load is read is not replaced by that read`() = runTest {
        val rig = rig()
        val gate = CompletableDeferred<Unit>().also { rig.holds.readGate = it }
        val opening = async { rig.launch() }
        runCurrent()

        assertNotNull(rig.coordinator.beginHold("r1")) // the read has already looked, and saw none
        gate.complete(Unit)
        opening.await()
        runCurrent()
        rig.coordinator.balanceDidChange(holdsBalance = true)

        assertTrue(rig.held)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)
    }

    @Test
    fun `a hold the store missed survives an account switch and is stored at the next foreground`() = runTest {
        val rig = rig()
        rig.store.records["other"] = AccessKeyBackupRecord.Required
        rig.launch()
        rig.holds.hang = true
        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(begun.await())
        assertTrue(rig.holds.of(owner).isEmpty())

        rig.holds.hang = false
        rig.coordinator.open("other")
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(listOf("r1"), rig.holds.of(owner).map { it.requestId })
    }

    @Test
    fun `a hold the store missed is back when its account reopens`() = runTest {
        val rig = rig()
        rig.store.records["other"] = AccessKeyBackupRecord.Required
        rig.launch()
        rig.holds.hang = true
        val begun = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(begun.await())

        rig.holds.hang = false
        rig.coordinator.open("other")
        rig.coordinator.open(owner)
        runCurrent()

        assertTrue(rig.held)
        rig.coordinator.balanceDidChange(holdsBalance = true)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)
    }

    @Test
    fun `a hold begun while the load reads keeps the stored hold's start and cursor`() = runTest {
        val rig = rig()
        rig.holds.stored[owner] = mutableMapOf("r1" to AccessKeyHoldRecord("r1", Epoch, Epoch, cursor = "c0"))
        val gate = CompletableDeferred<Unit>().also { rig.holds.readGate = it }
        val opening = async { rig.launch() }
        runCurrent()
        pass(1.seconds)

        assertNotNull(rig.coordinator.beginHold("r1")) // the read has already looked, so it saw the stored hold
        gate.complete(Unit)
        opening.await()
        runCurrent()

        val hold = rig.coordinator.state.value.holds.single()
        assertEquals("c0", hold.cursor)
        assertEquals(Epoch, hold.startedAtMillis)
        assertEquals(Epoch + 1.seconds.inWholeMilliseconds, hold.anchorAtMillis)
    }

    @Test
    fun `a parked hold's write does not replace the hold its reopened account stored since`() = runTest {
        val rig = rig()
        rig.store.records["other"] = AccessKeyBackupRecord.Required
        rig.launch()
        rig.holds.hang = true
        val first = async { rig.coordinator.beginHold("r0") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(first.await())
        val second = async { rig.coordinator.beginHold("r1") }
        pass(AccessKeyBackupCoordinator.FetchTimeout + 1.seconds)
        assertNotNull(second.await())
        rig.holds.hang = false
        rig.source.facts["r1"] = RequestFacts(IntentStatus.AlreadyPaid, payerRecordPaid = false, RequestState.Open)
        rig.coordinator.open("other")

        // The foreground's write of r0 is open, with the store's lock taken, and r1's is next.
        val gate = CompletableDeferred<Unit>().also { rig.holds.putGates["r0"] = it }
        rig.coordinator.appDidBecomeActive()
        runCurrent()
        rig.coordinator.open(owner)
        runCurrent()
        gate.complete(Unit)
        runCurrent()

        assertEquals(AccessKeyFunding.Resolution.Paid, rig.holds.of(owner).single { it.requestId == "r1" }.resolution)
    }

    @Test
    fun `row 3o - a pending top-up's hold ends at the 1 hour cap on its own timer, with the server failing`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        rig.source.factsFail = true
        rig.source.balances[owner] = listOf(5_000_000uL)
        hold.release()

        // No foreground, no refresh: only the deadline wakes the hold.
        pass(AccessKeyBackupCoordinator.HoldCap + 1.seconds)
        passCheckDelay()

        assertFalse(rig.held)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
        assertEquals(KeptTopUp.Pending, rig.topUps.kept["r1"], "the cap clears the hold, not the pending top-up record")
    }

    @Test
    fun `row 3o - a pending top-up's hold stays held until the cap`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        rig.source.factsFail = true
        rig.source.balances[owner] = listOf(5_000_000uL)
        hold.release()

        pass(AccessKeyBackupCoordinator.HoldCap - 1.seconds)
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertTrue(rig.held)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)
        assertFalse(rig.prompts)
    }

    @Test
    fun `row 3o - the cap counts from the last anchor`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        rig.source.factsFail = true
        hold.release()
        pass(40.minutes)
        val resumed = assertNotNull(rig.coordinator.beginHold("r1")) // the top-up resumes: a new anchor
        resumed.anchor()
        resumed.release()

        pass(40.minutes) // 80 minutes since the first anchor, 40 since the last
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertTrue(rig.held)
        assertNull(rig.holds.of(owner).single().resolution)
    }

    @Test
    fun `row 3o - reopening the request after the cap resumes the top-up with a new hold and anchor`() = runTest {
        val rig = rig()
        rig.launch()
        val first = assertNotNull(rig.coordinator.beginHold("r1"))
        first.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        rig.source.factsFail = true
        first.release()
        pass(AccessKeyBackupCoordinator.HoldCap + 1.seconds)
        passCheckDelay()
        assertFalse(rig.held)

        val resumed = assertNotNull(rig.coordinator.beginHold("r1"))
        resumed.anchor()

        assertTrue(rig.held)
        val anchor = Epoch + testScheduler.currentTime
        val hold = rig.holds.of(owner).single()
        assertEquals(anchor, hold.anchorAtMillis)
        assertNull(hold.resolution)
        assertEquals(KeptTopUp.Pending, rig.topUps.kept["r1"])
    }

    @Test
    fun `row 3o - a hold restored past the cap with a pending top-up resolves at the first attempt`() = runTest {
        val rig = rig()
        rig.launch()
        val begun = assertNotNull(rig.coordinator.beginHold("r1"))
        begun.anchor()
        rig.topUps.kept["r1"] = KeptTopUp.Pending
        rig.source.factsFail = true
        rig.source.balances[owner] = listOf(5_000_000uL)
        begun.release()
        assertEquals(1, rig.holds.of(owner).size)
        rig.kill()
        pass(2.hours)

        rig.launch()
        runCurrent()
        passCheckDelay()

        assertFalse(rig.held)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record)
        assertTrue(rig.prompts)
    }

    // The end-of-hold check owed past the cap (spec, step 4 and row 3o): no account stays held behind it.

    /** A resolved hold whose check can't run: the feed fetch fails and a balance is already reported. */
    private suspend fun TestScope.owedCheck(rig: Rig) {
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.source.feed = null
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.coordinator.balanceDidChange(holdsBalance = true) // dropped while held, remembered
        hold.paid()
        hold.release()
        passCheckDelay()
        assertTrue(rig.held, "the failed fetch leaves the check owed")
    }

    @Test
    fun `row 3o - an owed end-of-hold check ends at the cap on the next foreground`() = runTest {
        val rig = rig()
        owedCheck(rig)

        pass(AccessKeyBackupCoordinator.HoldCap)
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertFalse(rig.held)
        assertTrue(rig.holds.of(owner).isEmpty())
        assertEquals(AccessKeyBackupRecord.RequiredFunded, rig.record, "the balance reported while held applies at once")
        assertTrue(rig.prompts)
    }

    @Test
    fun `row 3o - an owed end-of-hold check ends at the cap on its own timer`() = runTest {
        val rig = rig()
        owedCheck(rig)

        pass(AccessKeyBackupCoordinator.HoldCap)

        assertFalse(rig.held)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `row 3o - an end-of-hold check whose server never answers ends at the cap`() = runTest {
        val rig = rig()
        owedCheck(rig)
        rig.source.hang = true

        pass(AccessKeyBackupCoordinator.HoldCap)
        rig.coordinator.appDidBecomeActive()
        pass(AccessKeyBackupCoordinator.FetchTimeout * 2 + 1.seconds)

        assertFalse(rig.held)
        assertTrue(rig.holds.of(owner).isEmpty())
    }

    @Test
    fun `row 3o - an owed end-of-hold check stays owed before the cap`() = runTest {
        val rig = rig()
        owedCheck(rig)

        pass(AccessKeyBackupCoordinator.HoldCap - 1.minutes)
        rig.coordinator.appDidBecomeActive()
        runCurrent()

        assertTrue(rig.held)
        assertEquals(AccessKeyBackupRecord.Required, rig.record)
    }

    @Test
    fun `row 3o - an end-of-hold check whose record write fails ends at the cap`() = runTest {
        val rig = rig()
        rig.launch()
        val hold = assertNotNull(rig.coordinator.beginHold("r1"))
        hold.anchor()
        rig.source.balances[owner] = listOf(5_000_000uL)
        rig.store.failWrites = true
        hold.paid()
        hold.release()
        passCheckDelay()
        assertTrue(rig.held, "the failed write leaves the check owed")

        pass(AccessKeyBackupCoordinator.HoldCap)

        assertFalse(rig.held)
        assertTrue(rig.holds.of(owner).isEmpty())
    }
}
