package com.flipcash.app.core.backup

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
    fun `the backup is not reported until its write completes`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        val gate = CompletableDeferred<Unit>().also { store.gate = it }

        val result = async(UnconfinedTestDispatcher(testScheduler)) { coordinator.recordBackup(AccessKeyBackupMethod.Photos) }

        assertEquals(AccessKeyBackupRecord.RequiredFunded, coordinator.record)
        assertTrue(events.isEmpty())
        assertFalse(result.isCompleted)

        gate.complete(Unit)

        assertTrue(result.await())
        assertEquals(AccessKeyBackupRecord.BackedUp, coordinator.record)
        assertEquals(listOf(AccessKeyBackupMethod.Photos), events)
        collector.cancel()
    }

    @Test
    fun `a failed write leaves the account owing a backup and sends no event`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.RequiredFunded)
        coordinator.openOwner()
        val events = mutableListOf<AccessKeyBackupMethod>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.backups.collect { events += it } }
        store.failWrites = true

        assertFalse(coordinator.recordBackup(AccessKeyBackupMethod.Photos))

        assertEquals(AccessKeyBackupRecord.RequiredFunded, coordinator.record)
        assertTrue(events.isEmpty())
        collector.cancel()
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

    // A2 row 3: a direct Google Pay request payment

    /** Stands in for a balance fetch: [holds] is what a fresh fetch reads, null when it fails. */
    private class BalanceCheck(var holds: Boolean?) {
        var calls = 0
        val check: suspend () -> Boolean? = {
            calls++
            holds
        }
    }

    private fun TestScope.passTail() {
        advanceTimeBy(AccessKeyBackupCoordinator.DirectPaymentTail)
        runCurrent()
    }

    @Test
    fun `A2 row 3 - money that passes through a direct payment does not fund the account`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        val balance = BalanceCheck(holds = false)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true) // the top-up landed
        coordinator.balanceDidChange(holdsBalance = false) // and paid the request
        coordinator.endDirectPayment()
        passTail()

        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])
        assertEquals(1, balance.calls)
    }

    @Test
    fun `A2 row 3 - money still held when the tail ends funds the account`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        val balance = BalanceCheck(holds = true)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true)
        coordinator.balanceDidChange(holdsBalance = false)
        coordinator.endDirectPayment()
        // An incoming transfer during the tail is ignored as it arrives, then counted once it ends.
        coordinator.balanceDidChange(holdsBalance = true)
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)

        passTail()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, coordinator.record)
        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])
    }

    @Test
    fun `A2 row 3 - a top-up kept by a failed payment funds the account when the tail ends`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        val balance = BalanceCheck(holds = true)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true) // the top-up landed; the payment then failed
        coordinator.endDirectPayment()
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)

        passTail()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])
    }

    @Test
    fun `A2 row 3 - a second direct payment during the tail cancels the pending check`() = runTest {
        val (coordinator, _) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        // Mid-way through the second payment its top-up is held, so a check then would latch.
        val balance = BalanceCheck(holds = true)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true)
        coordinator.balanceDidChange(holdsBalance = false)
        coordinator.endDirectPayment()
        advanceTimeBy(AccessKeyBackupCoordinator.DirectPaymentTail / 2)
        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true)
        passTail()

        assertEquals(0, balance.calls)
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)

        balance.holds = false
        coordinator.balanceDidChange(holdsBalance = false)
        coordinator.endDirectPayment()
        passTail()

        assertEquals(1, balance.calls)
        assertEquals(AccessKeyBackupRecord.Required, coordinator.record)
    }

    @Test
    fun `A2 row 3 - a stale held balance cannot fund the account when the fetch fails`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        // Backgrounded after the top-up landed: the last balance seen holds money, the spend's
        // update never arrives, and the fetch at the tail's end gets no answer.
        val balance = BalanceCheck(holds = null)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true)
        coordinator.endDirectPayment()
        passTail()

        assertEquals(1, balance.calls)
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])

        // Back in the foreground the check runs again, and the fresh balance shows the money left.
        balance.holds = false
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(2, balance.calls)
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])
    }

    @Test
    fun `A2 row 3 - a check that failed runs again at the next foreground and counts held money`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        coordinator.openOwner()
        val balance = BalanceCheck(holds = null)
        coordinator.setBalanceCheck(balance.check)

        coordinator.beginDirectPayment()
        coordinator.balanceDidChange(holdsBalance = true)
        coordinator.endDirectPayment()
        passTail()
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])

        balance.holds = true
        coordinator.appDidBecomeActive()
        runCurrent()

        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records[owner])

        // Once answered, later foregrounds check nothing.
        coordinator.appDidBecomeActive()
        runCurrent()
        assertEquals(2, balance.calls)
    }

    @Test
    fun `switching accounts ends a direct payment's hold`() = runTest {
        val (coordinator, store) = coordinator(stored = AccessKeyBackupRecord.Required)
        store.records["other"] = AccessKeyBackupRecord.Required
        coordinator.openOwner()
        coordinator.setBalanceCheck(BalanceCheck(holds = true).check)

        coordinator.beginDirectPayment()
        coordinator.open("other")
        coordinator.balanceDidChange(holdsBalance = true)

        assertEquals(AccessKeyBackupRecord.RequiredFunded, store.records["other"])
        assertEquals(AccessKeyBackupRecord.Required, store.records[owner])
    }
}
