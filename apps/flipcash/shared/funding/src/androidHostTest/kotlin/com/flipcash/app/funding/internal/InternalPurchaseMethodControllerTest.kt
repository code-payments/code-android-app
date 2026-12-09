package com.flipcash.app.funding.internal

import com.flipcash.app.tokens.core.ReservesBalanceProvider
import com.flipcash.app.userflags.Field
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.app.userflags.UserFlagsFiles
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.internal.model.thirdparty.OnRampType
import com.flipcash.services.models.UserFlags
import com.flipcash.services.user.UserManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * Drives the real [UserFlagsCoordinator] (backed by a temp DataStore) into the real
 * [InternalPurchaseMethodController], so the `override_coinbase_on_ramp` key is checked end to end:
 * written by `set`, read back into [PurchaseMethodState], and removed by `clearAll`.
 *
 * Left uncovered: the "Add Dollars With" sheet and `StartChattingPayer`, which consume the state
 * this test asserts, and the Labs UI (checked on a device).
 */
class InternalPurchaseMethodControllerTest {

    private val dir = File.createTempFile("coinbase-override", "").apply {
        delete()
        mkdirs()
        deleteOnExit()
    }

    private val files = object : UserFlagsFiles {
        override val noBackupDir: File = dir
        override fun dataStoreFile(name: String): File = File(dir, "$name.preferences_pb")
    }

    private val dispatchers = object : DispatcherProvider {
        override val Default: CoroutineDispatcher = Dispatchers.Default
        override val Main: CoroutineDispatcher = Dispatchers.Default
        override val IO: CoroutineDispatcher = Dispatchers.IO
    }

    private fun serverOffering(coinbase: Boolean) = UserFlags.Default.copy(
        supportedOnRampProviders = if (coinbase) {
            listOf(OnRampProvider.ManualDeposit, OnRampProvider.Coinbase(OnRampType.Virtual))
        } else {
            listOf(OnRampProvider.ManualDeposit)
        },
    )

    private class Rig(
        val flags: UserFlagsCoordinator,
        val controller: InternalPurchaseMethodController,
    ) {
        suspend fun awaitAvailable(expected: Boolean) = withTimeout(10.seconds) {
            controller.state.first { it.coinbaseOnRampAvailable == expected && it.coinbaseOnRampSettled }
        }
    }

    private fun rig(serverCoinbase: Boolean): Rig {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.state } returns MutableStateFlow(
            UserManager.State(flags = serverOffering(serverCoinbase)),
        )
        val flags = UserFlagsCoordinator(files, userManager, dispatchers)
        val reserves = mockk<ReservesBalanceProvider>()
        every { reserves.observeReservesBalance() } returns emptyFlow()
        val exchange = mockk<com.getcode.opencode.exchange.Exchange>(relaxed = true)
        every { exchange.observePreferredRate() } returns emptyFlow()
        val controller = InternalPurchaseMethodController(
            userFlags = flags,
            reservesBalanceProvider = reserves,
            exchange = exchange,
            resources = mockk(relaxed = true),
            userManager = userManager,
            analytics = mockk(relaxed = true),
        )
        return Rig(flags, controller)
    }

    @Test
    fun `unset follows a server that offers Coinbase`() = runBlocking<Unit> {
        val state = rig(serverCoinbase = true).awaitAvailable(true)
        assertEquals(false, state.coinbaseOnRampOff)
    }

    @Test
    fun `unset follows a server that does not offer Coinbase`() = runBlocking<Unit> {
        val state = rig(serverCoinbase = false).awaitAvailable(false)
        assertEquals(true, state.coinbaseOnRampOff)
    }

    @Test
    fun `toggled off hides Coinbase while the server offers it, and clearing brings it back`() = runBlocking<Unit> {
        val rig = rig(serverCoinbase = true)
        rig.awaitAvailable(true)

        rig.flags.set(Field.CoinbaseOnRamp, false)
        val off = rig.awaitAvailable(false)
        assertEquals(true, off.coinbaseOnRampOff)

        rig.flags.clearAll()
        val cleared = rig.awaitAvailable(true)
        assertEquals(false, cleared.coinbaseOnRampOff)
    }

    @Test
    fun `toggled on offers Coinbase where the server does not, and clearing removes it`() = runBlocking<Unit> {
        val rig = rig(serverCoinbase = false)
        rig.awaitAvailable(false)

        rig.flags.set(Field.CoinbaseOnRamp, true)
        val on = rig.awaitAvailable(true)
        assertEquals(false, on.coinbaseOnRampOff)

        rig.flags.clear(Field.CoinbaseOnRamp)
        rig.awaitAvailable(false)
    }
}
