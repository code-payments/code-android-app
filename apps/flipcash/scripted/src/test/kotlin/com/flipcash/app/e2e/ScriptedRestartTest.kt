package com.flipcash.app.e2e

import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.flipcash.app.e2e.withdraw.RESTART_SCENARIOS
import com.flipcash.app.e2e.withdraw.SESSION_RESUME
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.hex
import com.flipcash.app.e2e.withdraw.openFunding
import com.flipcash.app.e2e.withdraw.openSwap
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.google.protobuf.ByteString
import io.grpc.Status
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The hand-over between the two processes of a `withdraw-restart-*` run. Both halves run in this
 * one JVM, so these tests cover the ticket and the state it carries, not a process restart.
 */
@OptIn(InternalOpenCodeApi::class)
class ScriptedRestartTest {
    private val runs = mutableListOf<WithdrawRun>()
    private val dir = Files.createTempDirectory("restart").toFile()
    private val log = File(dir, "cache/calls.log")
    private val kept = File(dir, "files/account")
    private val ticketFile = File(dir, RestartTicket.NAME)

    @AfterTest
    fun close() {
        runs.forEach { it.close() }
        dir.deleteRecursively()
    }

    private class Paid(val run: WithdrawRun, val swaps: List<ByteString>)

    /** The first process: a scripted launch, a login and the scenario's money calls. */
    private fun paid(id: String, log: File = this.log): Paid {
        ScriptedSessionGuard.apply(dir, armed = true)
        kept.apply { parentFile!!.mkdirs() }.writeText("signed in")
        val run = WithdrawRun(id, log).also { runs += it }
        run.login()
        run.readEverything()
        return Paid(run, run.steps.map { run.complete(it) })
    }

    private fun seal(run: WithdrawRun, scenario: String = run.id) = RestartTicket(
        scenario,
        "1@100",
        run.lines.size,
        run.responder.withState { withdrawal!!.sealForRestart(owner) },
    )

    private fun ticket(id: String = "withdraw-restart-success") = seal(paid(id).run)

    @Test
    fun `each restart scenario reads the same withdrawal after its restart`() {
        for (id in RESTART_SCENARIOS) {
            val log = WITHDRAW_LOGS.resolve("$id.log")
            val first = paid(id, log)
            assertEquals(Transaction.SwapMetadata.State.SUBMITTING, first.run.getSwap(first.swaps.last()).swap.state)
            val before = first.run.getSwap(first.swaps.last()).swap
            val balances = first.run.balances()
            val supplies = supplies(first.run)
            seal(first.run).write(dir)
            val lines = first.run.lines

            val ticket = assertNotNull(RestartTicket.take(dir, log, "2@200"), id)
            val second = WithdrawRun(id, log, ticket, first.run.signer).also { runs += it }
            assertTrue(second.armed.isResumed)
            assertEquals(lines + "$SESSION_RESUME ok", second.lines.take(lines.size + 1))
            assertEquals(balances, second.balances())
            assertEquals(supplies, supplies(second), id)
            val read = second.getSwap(first.swaps.last()).swap
            assertEquals(before.verifiedMetadata, read.verifiedMetadata)
            assertEquals(before.signature, read.signature)
            first.swaps.dropLast(1).forEach {
                assertEquals(Transaction.SwapMetadata.State.FINALIZED, second.getSwap(it).swap.state)
            }
            if ("failed" in id) {
                assertEquals(Transaction.SwapMetadata.State.SUBMITTING, read.state)
                assertEquals(0, second.pendingSwaps().swapsCount, "a funded send is not pending")
                second.server.releaseWithdrawal()
                assertEquals(Transaction.SwapMetadata.State.FAILED, second.getSwap(first.swaps.last()).swap.state)
            } else {
                assertEquals(Transaction.SwapMetadata.State.FINALIZED, read.state)
                assertFailsWith<ScriptedViolation> { second.server.releaseWithdrawal() }
            }
            assertEquals(Transaction.GetPendingSwapsResponse.Result.NOT_FOUND, second.pendingSwaps().result)
            assertEquals(1, second.count(SESSION_RESUME))
            assertEquals(emptyList(), first.run.violations + second.violations, id)
        }
    }

    /** Each currency's supply, which a mint read and the open price stream must agree on. */
    private fun supplies(run: WithdrawRun): Map<ByteString, Long> {
        val streamed = run.ledger.seed.tokens.map { run.ledger.tokens.getValue(it.id).address }
            .associate { it.key() to run.reserve(it).reserveState.supplyFromBonding }
        val read = run.mints().values.filter { it.hasLaunchpadMetadata() }
            .associate { it.address.value to it.launchpadMetadata.supplyFromBonding }
        assertEquals(streamed, read, run.id)
        return read
    }

    @Test
    fun `both converted restarts keep a supply below the seeded one`() {
        val converted = RESTART_SCENARIOS.filter { "converted" in it }
        assertEquals(2, converted.size)
        for (id in converted) {
            val run = paid(id, File(dir, "$id.log")).run
            val seeded = run.ledger.seed.tokens.sumOf { it.supplyQuarks }
            val sold = run.steps.filter { it.isSale }.sumOf { it.swapQuarks }
            assertTrue(sold > 0, id)
            assertEquals(seeded - sold, supplies(run).values.sum(), id)
        }
    }

    @Test
    fun `no SubmitIntent is taken once the run is sealed or resumed`() {
        val first = paid("withdraw-restart-success").run
        val openAccounts = SubmitIntentRequest.newBuilder().setSubmitActions(
            SubmitIntentRequest.SubmitActions.newBuilder().setMetadata(
                Transaction.Metadata.newBuilder().setOpenAccounts(Transaction.OpenAccountsMetadata.getDefaultInstance()),
            ),
        ).build()
        assertEquals(Status.Code.OK, first.attempt(SUBMIT_INTENT, openAccounts).status)
        val step = first.steps.single()
        val funding = first.funding(first.swap(step))

        seal(first).write(dir)
        assertEquals(Status.Code.PERMISSION_DENIED, first.attempt(SUBMIT_INTENT, openAccounts).status)
        assertEquals("$SUBMIT_INTENT violation", first.lines.last())
        assertEquals(Status.Code.PERMISSION_DENIED, first.sendFunding(funding).status)
        assertEquals("the run is sealed for its restart", first.refusal { openFunding(ByteArray(0), it) })

        val second = WithdrawRun(first.id, log, RestartTicket.take(dir, log, "2@200"), first.signer).also { runs += it }
        val balances = second.balances()
        assertEquals(Status.Code.PERMISSION_DENIED, second.attempt(SUBMIT_INTENT, openAccounts).status)
        assertEquals("$SUBMIT_INTENT violation", second.lines.last())
        assertEquals(Status.Code.PERMISSION_DENIED, second.sendFunding(second.funding(second.swap(step))).status)
        assertEquals("a restarted run may only read", second.refusal { openFunding(ByteArray(0), it) })
        assertEquals(balances, second.balances())
    }

    @Test
    fun `a resumed run only reads`() {
        val first = paid("withdraw-restart-success").run
        seal(first).write(dir)
        val ticket = RestartTicket.take(dir, log, "2@200")
        val second = WithdrawRun(first.id, log, ticket, first.signer).also { runs += it }
        assertEquals("a restarted run may only read", second.refusal { openSwap(ByteArray(0), it) })
        assertEquals(Status.Code.PERMISSION_DENIED, second.sendSwap(second.swap(second.steps.single())).status)
        assertEquals(
            Status.Code.PERMISSION_DENIED,
            second.attempt("flipcash.account.v1.Account/Login", second.loginRequest()).status,
        )
        assertFailsWith<ScriptedViolation> { second.responder.withState { withdrawal!!.sealForRestart(owner) } }
    }

    @Test
    fun `sealing ends the first process's money calls`() {
        val run = paid("withdraw-restart-success").run
        seal(run)
        assertEquals("the run is sealed for its restart", run.refusal { openSwap(ByteArray(0), it) })
        assertFailsWith<ScriptedViolation> { seal(run) }
    }

    @Test
    fun `only a restart scenario with a funded send can restart`() {
        for (id in WITHDRAW_SCENARIOS - RESTART_SCENARIOS) {
            val run = WithdrawRun(id, File(dir, "$id.log")).also { runs += it }
            run.login()
            assertEquals("$id does not restart", assertFailsWith<ScriptedViolation> { seal(run) }.reason)
        }
        val unpaid = WithdrawRun("withdraw-restart-failed", File(dir, "unpaid.log")).also { runs += it }
        unpaid.login()
        assertEquals("a restart needs a funded send", assertFailsWith<ScriptedViolation> { seal(unpaid) }.reason)
        assertFailsWith<ScriptedViolation> { unpaid.server.releaseWithdrawal() }
    }

    @Test
    fun `the ticket holds no key`() {
        val run = paid("withdraw-restart-success-converted").run
        seal(run).write(dir)
        val text = ticketFile.readText()
        val private = run.signer.privateKeyBytes
        for (secret in listOfNotNull(
            run.signer.privateKey, run.signer.seed, private.hex(), private.copyOf(32).hex(),
        )) {
            assertFalse(secret in text)
            assertFalse(secret in log.readText())
        }
    }

    @Test
    fun `a ticket is good for one take`() {
        ticket().write(dir)
        assertNotNull(RestartTicket.take(dir, log, "2@200"))
        assertFalse(ticketFile.exists())
        assertNull(RestartTicket.take(dir, log, "3@300"))
    }

    @Test
    fun `a ticket that does not fit is consumed and ignored`() {
        val good = ticket()
        fun taken(ticket: RestartTicket, process: String = "2@200", log: File = this.log): RestartTicket? {
            ticket.write(dir)
            return RestartTicket.take(dir, log, process).also { assertFalse(ticketFile.exists()) }
        }
        assertNull(taken(good, process = good.process), "same process")
        assertNull(taken(good, log = File(dir, "missing.log")), "no log")
        assertNull(taken(RestartTicket(good.scenario, good.process, good.logLines + 1, good.snapshot)), "shorter log")
        assertNull(taken(RestartTicket("withdraw-dollars", good.process, good.logLines, good.snapshot)), "scenario")
        assertNull(taken(RestartTicket(good.scenario, good.process, good.logLines, good.snapshot, version = 2)), "version")
        ticketFile.writeText("{")
        assertNull(RestartTicket.take(dir, log, "2@200"), "malformed")
        assertFalse(ticketFile.exists())
        assertNotNull(taken(good), "the unchanged ticket is good")
    }

    @Test
    fun `a second ticket is refused`() {
        val ticket = ticket()
        ticket.write(dir)
        assertFailsWith<ScriptedViolation> { ticket.write(dir) }
    }

    @Test
    fun `a ticket arms only its own scenario, strictly and first`() {
        val ticket = ticket()
        fun arming() = ScriptedArming({ File("src/main/assets", it).readText() }, log)
        for (spec in listOf("withdraw-restart-failed", "withdraw-dollars", "${ticket.scenario}:record")) {
            assertEquals(
                "the restart ticket is for another run",
                assertFailsWith<ScriptedViolation> { arming().arm(spec, ticket) }.reason,
            )
        }
        val process = ScriptedProcessState()
        process.resume(ticket, ::arming)
        assertFailsWith<ScriptedViolation> { process.arm("withdraw-dollars", ::arming) }
        val armedFirst = ScriptedProcessState()
        armedFirst.arm("scripted-base", ::arming)
        assertFailsWith<ScriptedViolation> { armedFirst.resume(ticket, ::arming) }
    }

    @Test
    fun `state that does not fit the scenario is refused`() {
        val dollars = ticket()
        val forged = RestartTicket("withdraw-restart-success-converted", dollars.process, dollars.logLines, dollars.snapshot)
        assertFailsWith<ScriptedViolation> { WithdrawRun(forged.scenario, log, forged) }
    }

    // The session guard

    @Test
    fun `a resumed launch keeps the data and the launch after it resets`() {
        ticket().write(dir)
        assertNotNull(RestartTicket.take(dir, log, "2@200"))
        val never: (String) -> Unit = { error("armed $it") }
        assertEquals(ScriptedSessionGuard.Outcome.Resumed, prepareSession(dir, armed = true, resumed = true, arm = never))
        assertEquals("signed in", kept.readText())

        assertEquals(ScriptedSessionGuard.Outcome.Reset, prepareSession(dir, armed = true, arm = never))
        assertFalse(kept.exists())
    }

    @Test
    fun `a plain launch discards the ticket and clears the data`() {
        ticket().write(dir)
        assertEquals(ScriptedSessionGuard.Outcome.Cleared, prepareSession(dir, armed = false) { error("armed $it") })
        assertFalse(ticketFile.exists())
        assertFalse(kept.exists())
    }

    @Test
    fun `an armed launch that did not take the ticket resets`() {
        ticket().write(dir)
        assertEquals(ScriptedSessionGuard.Outcome.Reset, prepareSession(dir, armed = true) { error("armed $it") })
        assertFalse(ticketFile.exists())
        assertFalse(kept.exists())
    }

    @Test
    fun `a resume without the scripted marker is refused and keeps the data`() {
        val real = Files.createTempDirectory("real").toFile()
        val file = File(real, "files/account").apply { parentFile!!.mkdirs() }.also { it.writeText("real user") }
        assertFailsWith<ScriptedViolation> { prepareSession(real, armed = true, resumed = true) { error("armed $it") } }
        assertEquals("real user", file.readText())
        real.deleteRecursively()
    }

    @Test
    fun `a resumed run may not ask for a login`() {
        assertNotNull(scriptedResumeProblem(isResumed = true, data = ScriptedLogin.TRIGGER))
        assertNull(scriptedResumeProblem(isResumed = true, data = null))
        assertNull(scriptedResumeProblem(isResumed = false, data = ScriptedLogin.TRIGGER))
    }
}
