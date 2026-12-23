package com.flipcash.app.e2e

import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.libs.currency.math.CurveTestInitializer
import io.grpc.ManagedChannel
import java.io.File
import java.nio.file.Files
import javax.inject.Provider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [ScriptedProcessState.isServingWithdrawal] is the one condition that lets a withdrawal reach the
 * flow and trust a settlement. Each condition is taken away alone to show it is required.
 */
class ScriptedServingWithdrawalTest {
    private val dir = Files.createTempDirectory("serving").toFile()
    private val process = ScriptedProcessState()
    private val channels = mutableListOf<ManagedChannel>()
    private var launches = 0

    @BeforeTest
    fun setUp() = CurveTestInitializer.initialize()

    @AfterTest
    fun tearDown() {
        channels.forEach { it.shutdownNow() }
        process.server?.shutdown()
        dir.deleteRecursively()
    }

    private fun arm(spec: String) = process.arm(spec) {
        ScriptedArming({ File("src/main/assets", it).readText() }, File(dir, "${launches++}.log"))
    }

    private fun channel(): ManagedChannel? {
        val features = Provider {
            val id = process.arming!!.armed!!.scenario.id
            if (id in WITHDRAW_SCENARIOS) setOf<ScriptedFeature>(WithdrawFeature(id)) else emptySet()
        }
        return process.channel(features) { error(it) }?.also { channels += it }
    }

    @Test
    fun `an armed strict withdrawal with a running server and an open channel is serving`() {
        for (id in WITHDRAW_SCENARIOS) {
            val state = ScriptedProcessState()
            val log = File(dir, "$id.log")
            state.arm(id) { ScriptedArming({ File("src/main/assets", it).readText() }, log) }
            val features = Provider { setOf<ScriptedFeature>(WithdrawFeature(id)) }
            val opened = state.channel(features) { error(it) }!!
            try {
                assertTrue(state.isServingWithdrawal, id)
            } finally {
                opened.shutdownNow()
                state.server?.shutdown()
            }
        }
    }

    @Test
    fun `nothing armed is not serving`() {
        assertFalse(process.isServingWithdrawal)
        assertTrue(channel() == null)
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `armed with no channel yet is not serving`() {
        arm("withdraw-dollars")
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `a record run is not serving`() {
        arm("withdraw-dollars:record")
        channel()
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `a manual launch is not serving`() {
        arm("withdraw-dollars")
        process.noteManualLaunch()
        channel()
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `a scenario that is not a withdrawal is not serving`() {
        arm("scripted-base")
        assertTrue(channel() != null)
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `it ends with the last channel`() {
        arm("withdraw-dollars")
        val first = channel()!!
        val second = channel()!!
        first.shutdownNow()
        assertTrue(process.isServingWithdrawal)
        second.shutdownNow()
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `it ends with the server, though a channel is still open`() {
        arm("withdraw-dollars")
        val open = channel()!!
        assertTrue(process.isServingWithdrawal)
        process.server!!.shutdown()
        assertFalse(open.isShutdown)
        assertFalse(process.isServingWithdrawal)
    }

    @Test
    fun `a server that could not start is not serving`() {
        arm("withdraw-dollars")
        assertFailsWith<IllegalStateException> { process.channel(Provider { error("no features") }) { } }
        assertFalse(process.isServingWithdrawal)
    }
}
