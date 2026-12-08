package com.flipcash.app.core.backup

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class NotificationsCardModelTest {

    private class MemoryStore : PushPromptStore {
        var denied: Long? = null
        var dismissed: Long? = null
        var askDone = false
        override suspend fun firstMessageAskDone() = askDone
        override suspend fun markFirstMessageAskDone() { askDone = true }
        override suspend fun deniedAt() = denied
        override suspend fun setDeniedAt(time: Long) { denied = time }
        override suspend fun dismissedAt() = dismissed
        override suspend fun setDismissedAt(time: Long) { dismissed = time }
        override suspend fun reset() { askDone = false; denied = null; dismissed = null }
    }

    private val standard = NotificationsCardCadence.Standard
    private val debug = NotificationsCardCadence.Debug
    private val start = 1_000_000_000L

    private class Clock(var time: Long) {
        fun advance(ms: Long) { time += ms }
    }

    private fun model(store: MemoryStore = MemoryStore(), clock: Clock = Clock(start)) =
        NotificationsCardModel(store) { clock.time } to clock

    private fun NotificationsCardModel.shows(cadence: NotificationsCardCadence, allowsPushAsk: Boolean = true) =
        isVisible(notificationsEnabled = false, allowsPushAsk = allowsPushAsk, cadence = cadence)

    @Test
    fun `B4 row 22 - a denial just observed shows no card until the first wait has passed`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        assertFalse(model.shows(standard))

        clock.advance(standard.afterDenial.inWholeMilliseconds - 1)
        model.refresh()
        assertFalse(model.shows(standard))
    }

    @Test
    fun `B4 row 23 - the card shows once the wait has passed and the screen re-evaluates`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)

        clock.advance(standard.afterDenial.inWholeMilliseconds)
        // Judged against the last evaluation, so it stays hidden until a refresh.
        assertFalse(model.shows(standard))
        model.refresh()
        assertTrue(model.shows(standard))
    }

    @Test
    fun `B4 row 24 - the X hides the card for the dismissal wait and it returns after`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.refresh()
        assertTrue(model.shows(standard))

        model.dismiss()
        assertFalse(model.shows(standard))
        assertEquals(clock.time + standard.afterDismissal.inWholeMilliseconds, model.dueAt(standard))

        clock.advance(standard.afterDismissal.inWholeMilliseconds - 1)
        model.refresh()
        assertFalse(model.shows(standard))
        clock.advance(1)
        model.refresh()
        assertTrue(model.shows(standard))
    }

    @Test
    fun `B4 row 23 - millisUntilDue gives the wait left, and none before a denial or once evaluated as due`() = runTest {
        val (model, clock) = model()
        assertNull(model.millisUntilDue(standard))

        model.observe(notificationsEnabled = false)
        assertEquals(standard.afterDenial.inWholeMilliseconds, model.millisUntilDue(standard))
        assertEquals(debug.afterDenial.inWholeMilliseconds, model.millisUntilDue(debug))

        clock.advance(standard.afterDenial.inWholeMilliseconds - 1_000)
        assertEquals(1_000L, model.millisUntilDue(standard))

        // Due since the last evaluation: wait nothing, so the refresh runs now.
        clock.advance(5_000)
        assertEquals(0L, model.millisUntilDue(standard))

        // Evaluated as due: the state already shows the card, nothing left to schedule.
        model.refresh()
        assertNull(model.millisUntilDue(standard))
    }

    @Test
    fun `B4 row 24 - a dismissal pushes the due moment out by the dismissal wait`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.refresh()
        model.dismiss()

        assertEquals(standard.afterDismissal.inWholeMilliseconds, model.millisUntilDue(standard))
        clock.advance(standard.afterDismissal.inWholeMilliseconds)
        assertEquals(0L, model.millisUntilDue(standard))
    }

    @Test
    fun `B4 row 24 - every later dismissal waits the full week again`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        clock.advance(10.days.inWholeMilliseconds)
        model.dismiss()
        clock.advance(standard.afterDismissal.inWholeMilliseconds)
        model.refresh()
        assertTrue(model.shows(standard))

        model.dismiss()
        clock.advance(standard.afterDismissal.inWholeMilliseconds - 1)
        model.refresh()
        assertFalse(model.shows(standard))
    }

    @Test
    fun `B4 row 25 - the card hides as soon as notifications are on`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.refresh()
        assertTrue(model.shows(standard))

        model.observe(notificationsEnabled = true)
        assertFalse(model.isVisible(notificationsEnabled = true, allowsPushAsk = true, cadence = standard))
    }

    @Test
    fun `B4 row 27 - the debug cadence shows after 3 minutes and waits 7 minutes after the X`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)

        clock.advance(3.minutes.inWholeMilliseconds - 1)
        model.refresh()
        assertFalse(model.shows(debug))
        clock.advance(1)
        model.refresh()
        assertTrue(model.shows(debug))

        model.dismiss()
        clock.advance(7.minutes.inWholeMilliseconds - 1.seconds.inWholeMilliseconds)
        model.refresh()
        assertFalse(model.shows(debug))
        clock.advance(1.seconds.inWholeMilliseconds)
        model.refresh()
        assertTrue(model.shows(debug))
    }

    @Test
    fun `B5 row 28 - the card is hidden while the Access Key prompt owns the screen`() = runTest {
        val (model, clock) = model()
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.refresh()

        assertFalse(model.shows(standard, allowsPushAsk = false))
        assertTrue(model.shows(standard, allowsPushAsk = true))
    }

    @Test
    fun `B4 - a later denial keeps the first date`() = runTest {
        val store = MemoryStore()
        val (model, clock) = model(store)
        model.observe(notificationsEnabled = false)
        val first = clock.time
        clock.advance(1.days.inWholeMilliseconds)
        model.observe(notificationsEnabled = false)

        assertEquals(first, model.state.value.deniedAt)
        assertEquals(first, store.denied)
    }

    @Test
    fun `B4 - notifications on before any denial records nothing`() = runTest {
        val store = MemoryStore()
        val (model, _) = model(store)
        model.observe(notificationsEnabled = true)

        assertNull(model.state.value.deniedAt)
        assertNull(store.denied)
        assertNull(model.dueAt(standard))
    }

    @Test
    fun `B4 - the dates persist per install and load into a new model`() = runTest {
        val store = MemoryStore()
        val (model, clock) = model(store)
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.dismiss()

        val (reopened, _) = model(store, clock)
        reopened.load()
        assertEquals(model.state.value.deniedAt, reopened.state.value.deniedAt)
        assertEquals(model.state.value.dismissedAt, reopened.state.value.dismissedAt)
    }

    @Test
    fun `debug reset clears the stored dates and the live card at once`() = runTest {
        val store = MemoryStore().apply { askDone = true }
        val (model, clock) = model(store)
        model.observe(notificationsEnabled = false)
        clock.advance(4.days.inWholeMilliseconds)
        model.refresh()
        assertTrue(model.shows(standard))

        model.reset()

        assertFalse(model.shows(standard))
        assertNull(store.denied)
        assertNull(store.dismissed)
        assertFalse(store.askDone)
    }
}
