package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService.GetUserFlagsResponse
import com.codeinc.opencode.gen.account.v1.OcpAccountService.GetTokenAccountInfosRequest as AccountsRequest
import com.codeinc.opencode.gen.account.v1.OcpAccountService.GetTokenAccountInfosResponse as AccountsResponse
import com.codeinc.opencode.gen.account.v1.OcpAccountService.TokenAccountInfo
import com.codeinc.opencode.gen.common.v1.Model.AccountType
import com.codeinc.opencode.gen.common.v1.Model.ClientPong
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.flipcash.app.e2e.withdraw.NOT_WIRE_METHODS
import com.flipcash.app.e2e.withdraw.RESTART_SCENARIOS
import com.flipcash.app.e2e.withdraw.SALE_FUNDING
import com.flipcash.app.e2e.withdraw.SALE_SWAP
import com.flipcash.app.e2e.withdraw.SEND_FUNDING
import com.flipcash.app.e2e.withdraw.SEND_SWAP
import com.flipcash.app.e2e.withdraw.SESSION_RELEASE
import com.flipcash.app.e2e.withdraw.STATEFUL_SWAP
import com.flipcash.app.e2e.withdraw.Step
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.openFunding
import com.flipcash.app.e2e.withdraw.openSwap
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.network.api.intents.IntentStatefulSwap
import com.getcode.opencode.internal.network.extensions.initiate
import com.getcode.opencode.internal.network.extensions.requestToSubmitActions
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.grpc.CallOptions
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.stub.ClientCallStreamObserver
import io.grpc.stub.ClientCalls
import io.grpc.stub.ClientResponseObserver
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Where the full runs leave their logs, for `check_call_log.py` to judge. */
internal val WITHDRAW_LOGS = File("build/withdraw-logs")

@OptIn(InternalOpenCodeApi::class)
class ScriptedWithdrawTest {
    private val runs = mutableListOf<WithdrawRun>()

    private fun run(id: String, log: File = Files.createTempFile(id, ".log").toFile(), pingMillis: Long = 3_600_000) =
        WithdrawRun(id, log, pingMillis = pingMillis).also { runs += it }

    @AfterTest
    fun close() = runs.forEach { it.close() }

    private fun state(run: WithdrawRun, id: ByteString) = run.getSwap(id).swap.state

    @Test
    fun `hilt registers exactly the twelve scenarios`() {
        val ids = WithdrawModule::class.java.declaredMethods
            .filter { it.returnType == ScriptedFeature::class.java }
            .map { (it.invoke(WithdrawModule) as ScriptedFeature).id }
        assertEquals(12, ids.size)
        assertEquals(WITHDRAW_SCENARIOS, ids.toSet())
    }

    // Whole runs

    @Test
    fun `each scenario that pays accepts exactly its scripted money calls in order`() {
        val paying = WITHDRAW_SCENARIOS - RESTART_SCENARIOS - ZERO_MONEY
        assertEquals(5, paying.size)
        for (id in paying) {
            val run = run(id, WITHDRAW_LOGS.resolve("$id.log"))
            run.login()
            run.readEverything()
            if (id == "withdraw-changed-terms") run.server.releaseWithdrawal()
            val before = run.balances()
            val swaps = run.steps.map { run.complete(it) }

            val expected = run.steps.flatMap {
                if (it.isSale) listOf("$SALE_SWAP ok", "$SALE_FUNDING ok") else listOf("$SEND_SWAP ok", "$SEND_FUNDING ok")
            }
            assertEquals(expected, run.lines.filter { it.substringBefore(' ') in NOT_WIRE_METHODS }, id)
            for (alias in listOf(SALE_SWAP, SALE_FUNDING, SEND_SWAP, SEND_FUNDING)) {
                assertEquals(run.armed.scenario.calls[alias]?.script?.size ?: 0, run.count(alias), "$id $alias")
            }

            val after = run.balances()
            val seed = run.ledger.seed
            assertEquals(
                before.getValue(Mint.usdf.key()) + seed.sales.sumOf { it.deliveredUsdfQuarks } - seed.send!!.usdfQuarks,
                after.getValue(Mint.usdf.key()),
                id,
            )
            run.steps.filter { it.isSale }.forEach {
                val mint = it.token.address.key()
                assertEquals(before.getValue(mint) - it.swapQuarks, after.getValue(mint), id)
            }

            if (id == "withdraw-pending") {
                assertEquals(Transaction.SwapMetadata.State.SUBMITTING, state(run, swaps.last()))
                assertEquals(0, run.pendingSwaps().swapsCount, "a funded send is not pending")
                run.server.releaseWithdrawal()
            }
            swaps.forEach { assertEquals(Transaction.SwapMetadata.State.FINALIZED, state(run, it), id) }
            assertEquals(Transaction.GetPendingSwapsResponse.Result.NOT_FOUND, run.pendingSwaps().result)
            assertEquals(0, run.count(SESSION_RELEASE), id)
            assertEquals(emptyList(), run.violations, id)
        }
    }

    @Test
    fun `a changed flat fee is served only after the release`() {
        val run = run("withdraw-flat-fee-changed", WITHDRAW_LOGS.resolve("withdraw-flat-fee-changed.log"))
        run.login()
        run.readEverything()
        assertEquals(250_000, run.userFlags().userFlags.withdrawalFeeAmount)
        run.server.releaseWithdrawal()
        assertEquals("$SESSION_RELEASE ok", run.lines.last())
        assertEquals(500_000, run.userFlags().userFlags.withdrawalFeeAmount)
        assertFailsWith<ScriptedViolation> { run.server.releaseWithdrawal() }
        assertEquals(1, run.count(SESSION_RELEASE))
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `an unavailable flat fee still lets the login read it first`() {
        val run = run("withdraw-flat-fee-unavailable", WITHDRAW_LOGS.resolve("withdraw-flat-fee-unavailable.log"))
        run.login()
        run.readEverything()
        val before = run.userFlags()
        assertEquals(GetUserFlagsResponse.Result.OK, before.result)
        assertTrue(before.userFlags.isRegisteredAccount)
        assertEquals(250_000, before.userFlags.withdrawalFeeAmount)
        run.server.releaseWithdrawal()
        val after = run.userFlags()
        assertEquals(GetUserFlagsResponse.Result.DENIED, after.result)
        assertFalse(after.hasUserFlags())
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `a changed pool fee is served by the next mint read`() {
        val run = run("withdraw-pool-fee-changed", WITHDRAW_LOGS.resolve("withdraw-pool-fee-changed.log"))
        run.login()
        run.readEverything()
        fun fee() = run.mints().values.single { it.hasLaunchpadMetadata() }.launchpadMetadata.sellFeeBps
        assertEquals(100, fee())
        run.server.releaseWithdrawal()
        assertEquals(101, fee())
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `the fee scenarios take no money call`() {
        for (id in ZERO_MONEY) {
            val run = run(id)
            run.login()
            assertEquals(emptyList(), run.steps, id)
            val out = Replies().also { run.server.handle(STATEFUL_SWAP, it) }
            assertEquals(Status.Code.FAILED_PRECONDITION, out.status, id)
            assertEquals("$STATEFUL_SWAP violation", run.lines.last(), id)
            // The device tests count money calls this way, so a raw call no alias names must be in it.
            assertEquals(listOf("$STATEFUL_SWAP violation"), run.armed.log.moneyCalls(), id)
            assertEquals(1, run.violations.size, id)
        }
    }

    // Prices

    @Test
    fun `new terms reach the open price stream and the old rate stops paying`() {
        val run = run("withdraw-changed-terms")
        run.login()
        val old = run.rate()
        assertEquals(1.4, old.exchangeRate.exchangeRate)
        val sale = run.steps.first()
        val stale = run.swap(sale)
        run.server.releaseWithdrawal()
        assertEquals(1.6, run.rate().exchangeRate.exchangeRate)
        assertEquals(null, run.prices.status)

        assertEquals(Status.Code.OK, run.sendSwap(stale).status)
        val funding = run.funding(stale).requestToSubmitActions(run.signer).toByteArray()
        assertEquals("funding rate is not one this server serves", run.refusal { openFunding(funding, it) })
    }

    @Test
    fun `terms cannot change once money moved`() {
        val run = run("withdraw-changed-terms")
        run.login()
        assertEquals(Status.Code.OK, run.sendSwap(run.swap(run.steps.first())).status)
        assertFailsWith<ScriptedViolation> { run.server.releaseWithdrawal() }
        assertEquals(1.4, run.rate().exchangeRate.exchangeRate)
    }

    @Test
    fun `nothing is funded before the scenario's terms change`() {
        val run = run("withdraw-changed-terms")
        run.login()
        val before = run.balances()
        val swap = run.swap(run.steps.first())
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val funding = run.funding(swap)
        val request = funding.requestToSubmitActions(run.signer).toByteArray()
        assertEquals("funding is priced before the terms changed", run.refusal { openFunding(request, it) })
        assertEquals(Status.Code.PERMISSION_DENIED, run.sendFunding(funding).status)
        assertEquals(before, run.balances())
    }

    @Test
    fun `the changed send is worth fourteen Canadian dollars at the new rate`() {
        val run = run("withdraw-changed-terms")
        run.login()
        val old = run.rate()
        run.server.releaseWithdrawal()
        val (sale, send) = run.steps
        run.complete(sale)
        val swap = run.swap(send)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val sent = run.funding(swap).requestToSubmitActions(run.signer).submitActions.metadata.sendPublicPayment.clientExchangeData
        assertEquals("cad", sent.coreMintFiatExchangeRate.exchangeRate.currencyCode.lowercase())
        assertEquals(1.6, sent.coreMintFiatExchangeRate.exchangeRate.exchangeRate)
        assertEquals(14.0, sent.nativeAmount, 0.0000025)
        assertFalse(sent.hasLaunchpadCurrencyReserveState())

        fun reason(edit: Transaction.VerifiedExchangeData.Builder.() -> Unit) = run.termsRefusal(swap, edit)
        val worth = "native amount is not what the funding is worth"
        assertEquals("funding is not priced in CAD", reason { coreMintFiatExchangeRate = run.rate("usd"); nativeAmount = 8.75 })
        assertEquals("funding rate is not one this server serves", reason { coreMintFiatExchangeRate = old; nativeAmount = 12.25 })
        assertEquals("funding rate is not one this server serves", reason { coreMintFiatExchangeRate = old })
        for (wrong in listOf(12.25, 8.75, 13.6, 13.99, 14.01, 14.00001, 0.0, -14.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertEquals(worth, reason { nativeAmount = wrong }, "$wrong")
        }
        assertEquals(
            "a send of USDF has no reserve state",
            reason { launchpadCurrencyReserveState = run.reserve(sale.token.address) },
        )
        assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
    }

    @Test
    fun `a sale is worth its own tokens, not what it delivers or the whole amount`() {
        val run = run("withdraw-changed-terms")
        run.login()
        run.server.releaseWithdrawal()
        val sale = run.steps.first()
        val swap = run.swap(sale)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val delivered = sale.deliveredQuarks!! / 1_000_000.0 * 1.6
        val gross = run.funding(swap).requestToSubmitActions(run.signer)
            .submitActions.metadata.sendPublicPayment.clientExchangeData.nativeAmount
        assertTrue(gross > delivered, "the curve value is before the pool fee")
        for (wrong in listOf(delivered, 14.0, gross / 1.6, gross / 1.6 * 1.4, gross + 0.00001)) {
            assertEquals("native amount is not what the funding is worth", run.termsRefusal(swap) { nativeAmount = wrong }, "$wrong")
        }
        assertEquals("funding is not priced in CAD", run.termsRefusal(swap) { coreMintFiatExchangeRate = run.rate("usd") })
        assertEquals(
            "funding reserve state is not one this server served",
            run.termsRefusal(swap) { clearLaunchpadCurrencyReserveState() },
        )
        assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
    }

    @Test
    fun `a sale lowers the supply in mint reads and on the open price stream`() {
        val run = run("withdraw-two-sales")
        run.login()
        val late = Replies().also { run.server.handle(LIVE_MINT_DATA, it) }
        fun read(step: Step) = run.mints().values
            .single { it.address.value == step.token.address.key() }.launchpadMetadata.supplyFromBonding
        fun streamed(step: Step) = run.reserve(step.token.address).reserveState.supplyFromBonding
        val (first, second, send) = run.steps
        val supplies = mutableMapOf(first to streamed(first), second to streamed(second))

        for (sale in listOf(first, second)) {
            val swap = run.swap(sale)
            val pushed = run.prices.messages.size
            assertEquals(Status.Code.OK, run.sendSwap(swap).status)
            assertEquals(pushed, run.prices.messages.size, "an unfunded swap sells nothing")
            assertEquals(supplies[sale], read(sale))
            val lines = run.lines
            assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
            assertEquals(lines + "$SALE_FUNDING ok", run.lines, "the new prices are not logged")
            supplies[sale] = supplies.getValue(sale) - sale.swapQuarks
            assertEquals(supplies, mapOf(first to streamed(first), second to streamed(second)))
            assertEquals(supplies, mapOf(first to read(first), second to read(second)))
        }
        assertEquals(run.prices.messages.map { it.toList() }.takeLast(2), late.messages.map { it.toList() }.takeLast(2))

        val pushed = run.prices.messages.size
        run.complete(send)
        assertEquals(pushed, run.prices.messages.size, "a send changes no supply")
        assertEquals(null, run.prices.status)
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `a sale that is not funded leaves the supply and the price stream alone`() {
        val run = run("withdraw-mixed")
        run.login()
        val sale = run.steps.first()
        val swap = run.swap(sale)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val supply = run.reserve(sale.token.address).reserveState.supplyFromBonding
        val pushed = run.prices.messages.size

        val refused = Replies()
        val tagged = run.edited(run.funding(swap)) {
            metadata = metadata.edit { appMetadata = appMetadata.edit { value = ByteString.copyFromUtf8("x") } }
        }
        run.server.handle(SUBMIT_INTENT, refused).onNext(tagged)
        assertEquals(Status.Code.PERMISSION_DENIED, refused.status)
        val cancelled = CancelledCall()
        run.server.handle(SUBMIT_INTENT, cancelled).onNext(run.funding(swap).requestToSubmitActions(run.signer).toByteArray())
        cancelled.cancel()
        assertEquals(listOf("$SALE_FUNDING violation", "$SALE_FUNDING violation"), run.lines.takeLast(2))

        assertEquals(pushed, run.prices.messages.size)
        val mint = run.mints().values.single { it.address.value == sale.token.address.key() }
        assertEquals(supply, mint.launchpadMetadata.supplyFromBonding)
        assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
        assertEquals(supply - sale.swapQuarks, run.reserve(sale.token.address).reserveState.supplyFromBonding)
    }

    @Test
    fun `only a swap waiting for its funding is pending`() {
        val run = run("withdraw-mixed")
        run.login()
        assertEquals(Transaction.GetPendingSwapsResponse.Result.NOT_FOUND, run.pendingSwaps().result)
        for (step in run.steps) {
            val swap = run.swap(step)
            assertEquals(Status.Code.OK, run.sendSwap(swap).status)
            val pending = run.pendingSwaps()
            assertEquals(Transaction.GetPendingSwapsResponse.Result.OK, pending.result)
            assertEquals(run.getSwap(swap.swapId()).swap, pending.swapsList.single())
            assertEquals(Transaction.SwapMetadata.State.CREATED, pending.swapsList.single().state)
            assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
            assertEquals(Transaction.GetPendingSwapsResponse.Result.NOT_FOUND, run.pendingSwaps().result)
        }
    }

    @Test
    fun `a destination is checked for the USDF mint only`() {
        val run = run("withdraw-dollars")
        run.login()
        val request = run.canWithdrawRequest(run.destination())
        for (mint in listOf(null, Mint.usdc)) {
            mint?.let { request.setMint(accountId(it.key())) }
            assertEquals(Status.Code.PERMISSION_DENIED, run.attempt(CAN_WITHDRAW, request.build()).status, "$mint")
            assertEquals("$CAN_WITHDRAW violation", run.lines.last())
        }
        assertEquals(emptyList(), run.violations)
        assertTrue(run.canWithdrawTo(run.destination()).isValidPaymentDestination)
    }

    @Test
    fun `reserve states cover every token the scenario holds`() {
        val run = run("withdraw-two-sales")
        for (token in run.ledger.seed.tokens) {
            val mint = run.ledger.tokens.getValue(token.id).address
            assertEquals(token.supplyQuarks, run.reserve(mint).reserveState.supplyFromBonding)
        }
    }

    // Refusals

    @Test
    fun `a sale with other terms is refused`() {
        val run = run("withdraw-mixed")
        run.login()
        val swap = run.swap(run.steps.first())
        fun reason(edit: Transaction.StatefulSwapRequest.Initiate.Builder.() -> Unit): String {
            val request = run.edited(swap, edit)
            return run.refusal { openSwap(request, it) }
        }
        assertEquals("sale amount is not the scenario's", reason { reserve = reserve.edit { swapAmount += 1 } })
        assertEquals("sale is of the wrong token", reason { reserve = reserve.edit { fromMint = accountId(Mint.usdc.key()) } })
        assertEquals("sale does not pay out USDF", reason { reserve = reserve.edit { toMint = accountId(Mint.usdc.key()) } })
        assertEquals("a sale carries no fee", reason { reserve = reserve.edit { feeAmount = 1 } })
        assertEquals("swap authority is not its own key", reason { swapAuthority = accountId(run.owner) })
        assertEquals("swap proof signature does not verify", reason { proofSignature = proofSignature.edit { value = ByteString.copyFrom(ByteArray(64)) } })
    }

    @Test
    fun `a send with other terms is refused`() {
        val run = run("withdraw-dollars")
        run.login()
        val swap = run.swap(run.steps.single())
        fun reason(edit: Transaction.StatefulSwapRequest.Initiate.Builder.() -> Unit): String {
            val request = run.edited(swap, edit)
            return run.refusal { openSwap(request, it) }
        }
        assertEquals("send goes to the wrong destination", reason { stablecoin = stablecoin.edit { destinationOwner = accountId(run.owner) } })
        assertEquals("send amount is not the scenario's", reason { stablecoin = stablecoin.edit { swapAmount -= 1 } })
        assertEquals("send fee is not the scenario's", reason { stablecoin = stablecoin.edit { feeAmount += 1 } })
        assertEquals("send does not pay out USDC", reason { stablecoin = stablecoin.edit { toMint = accountId(Mint.usdf.key()) } })
    }

    @Test
    fun `a swap signed by another owner is refused`() {
        val run = run("withdraw-dollars")
        run.login()
        val stranger = WithdrawRun("withdraw-dollars", Files.createTempFile("stranger", ".log").toFile()).also { runs += it }
        val request = stranger.swap(stranger.steps.single()).initiate()
        assertEquals("swap owner is not the login owner", run.refusal { openSwap(request.toByteArray(), it) })
        val claimed = request.edit { initiate = initiate.edit { owner = accountId(run.owner) } }
        assertEquals("Initiate signature does not verify", run.refusal { openSwap(claimed.toByteArray(), it) })
        assertEquals("no login owner", run.refusal { openSwap(request.toByteArray(), null) })
    }

    @Test
    fun `money steps run in order and only once`() {
        val run = run("withdraw-two-sales")
        run.login()
        val (first, second, send) = run.steps
        val early = run.swap(send).initiate().toByteArray()
        assertEquals("a sale is due, not a send", run.refusal { openSwap(early, it) })
        val wrongSale = run.swap(second).initiate().toByteArray()
        assertEquals("sale is of the wrong token", run.refusal { openSwap(wrongSale, it) })

        val swap = run.swap(first)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val again = run.swap(first).initiate().toByteArray()
        assertEquals("this step already has a swap", run.refusal { openSwap(again, it) })
        val funding = run.funding(swap)
        assertEquals(Status.Code.OK, run.sendFunding(funding).status)
        val repeated = run.funding(swap).requestToSubmitActions(run.signer).toByteArray()
        assertEquals("the swap is already funded", run.refusal { openFunding(repeated, it) })

        run.complete(second)
        val lateSale = run.swap(first).initiate().toByteArray()
        assertEquals("the send is due, not a sale", run.refusal { openSwap(lateSale, it) })
        run.complete(send)
        val extra = run.swap(send).initiate().toByteArray()
        assertEquals("every money step is done", run.refusal { openSwap(extra, it) })
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `a used swap or funding id is refused`() {
        val run = run("withdraw-mixed")
        run.login()
        val (sale, send) = run.steps
        val sold = run.swap(sale)
        assertEquals(Status.Code.OK, run.sendSwap(sold).status)
        assertEquals(Status.Code.OK, run.sendFunding(run.funding(sold)).status)
        val used = sold.initiate().initiate.reserve
        fun reason(edit: Transaction.StatefulSwapRequest.Initiate.Builder.() -> Unit): String {
            val request = run.edited(run.swap(send)) {
                edit()
                // The proof covers the swap's terms, so it is signed again too.
                val terms = Transaction.VerifiedSwapMetadata.newBuilder().setStablecoin(
                    Transaction.VerifiedCoinbaseStableSwapperSwapMetadata.newBuilder().setClientParameters(stablecoin),
                ).build()
                proofSignature = proofSignature.edit { value = ByteString.copyFrom(Ed25519.sign(terms.toByteArray(), run.signer)) }
            }
            return run.refusal { openSwap(request, it) }
        }
        assertEquals("swap id is missing or already used", reason { stablecoin = stablecoin.edit { id = used.id } })
        assertEquals("funding id is missing or already used", reason { stablecoin = stablecoin.edit { fundingId = used.fundingId } })
    }

    @Test
    fun `funding must match the swap it names`() {
        val run = run("withdraw-dollars")
        run.login()
        val swap = run.swap(run.steps.single())
        val unnamed = run.funding(swap).requestToSubmitActions(run.signer).toByteArray()
        assertEquals("funding names no accepted swap", run.refusal { openFunding(unnamed, it) })
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)

        fun reason(edit: Transaction.SubmitIntentRequest.SubmitActions.Builder.() -> Unit): String {
            val request = run.edited(run.funding(swap), edit)
            return run.refusal { openFunding(request, it) }
        }
        assertEquals("funding is not a withdrawal", reason { metadata = metadata.edit { sendPublicPayment = sendPublicPayment.edit { isWithdrawal = false } } })
        assertEquals(
            "funding destination is not the swap account",
            reason { metadata = metadata.edit { sendPublicPayment = sendPublicPayment.edit { destination = accountId(run.destination()) } } },
        )
        assertEquals(
            "funding amount is not the swap plus its fee",
            reason { setActions(0, getActions(0).edit { noPrivacyTransfer = noPrivacyTransfer.edit { amount -= 250_000 } }) },
        )
        assertEquals(
            "native amount is not what the funding is worth",
            reason { metadata = metadata.edit { sendPublicPayment = sendPublicPayment.edit { clientExchangeData = clientExchangeData.edit { nativeAmount = 9.0 } } } },
        )
        assertEquals(
            "funding rate is not one this server serves",
            reason {
                metadata = metadata.edit { sendPublicPayment = sendPublicPayment.edit {
                    clientExchangeData = clientExchangeData.edit {
                        coreMintFiatExchangeRate = coreMintFiatExchangeRate.edit {
                            exchangeRate = exchangeRate.edit { exchangeRate = 2.0 }
                        }
                    }
                } }
            },
        )
        assertEquals(
            "funding carries app metadata",
            reason { metadata = metadata.edit { appMetadata = appMetadata.edit { value = ByteString.copyFromUtf8("x") } } },
        )
        assertEquals("not exactly one funding action", reason { addActions(getActions(0)) })
    }

    @Test
    fun `a sale is funded only at a reserve state this server sent`() {
        val run = run("withdraw-mixed")
        run.login()
        val swap = run.swap(run.steps.first())
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val request = run.edited(run.funding(swap)) {
            metadata = metadata.edit { sendPublicPayment = sendPublicPayment.edit {
                clientExchangeData = clientExchangeData.edit {
                    launchpadCurrencyReserveState = launchpadCurrencyReserveState.edit {
                        reserveState = reserveState.edit { supplyFromBonding += 1 }
                    }
                }
            } }
        }
        assertEquals("funding reserve state is not one this server served", run.refusal { openFunding(request, it) })
    }

    @Test
    fun `a refused swap is logged once, moves nothing and leaves the step open`() {
        val run = run("withdraw-dollars")
        run.login()
        val before = run.balances()
        val swap = run.swap(run.steps.single())
        val refused = run.sendSwap(swap) { sent ->
            sent.edit {
                submitSignatures = submitSignatures.edit { setTransactionSignatures(1, getTransactionSignatures(0)) }
            }
        }
        assertEquals(Status.Code.PERMISSION_DENIED, refused.status)
        assertEquals("$SEND_SWAP violation", run.lines.last())
        assertEquals(before, run.balances())
        assertEquals(Transaction.GetSwapResponse.Result.NOT_FOUND, run.getSwap(swap.swapId()).result)

        val short = run.sendSwap(run.swap(run.steps.single())) { sent ->
            sent.edit { submitSignatures = submitSignatures.edit { removeTransactionSignatures(1) } }
        }
        assertEquals(Status.Code.PERMISSION_DENIED, short.status)
        assertEquals(2, run.count(SEND_SWAP))

        run.complete(run.steps.single())
        assertNotEquals(before, run.balances())
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `only one money stream opens at a time`() {
        val run = run("withdraw-dollars")
        run.login()
        val waiting = Replies()
        val stream = run.server.handle(STATEFUL_SWAP, waiting)
        stream.onNext(run.swap(run.steps.single()).initiate().toByteArray())
        assertEquals(null, waiting.status)
        assertEquals(Status.Code.PERMISSION_DENIED, run.sendSwap(run.swap(run.steps.single())).status)
        stream.onCompleted()
        assertEquals(Status.Code.PERMISSION_DENIED, waiting.status)
        run.complete(run.steps.single())
    }

    @Test
    fun `a cancel before the signatures commits nothing and frees the step`() {
        val run = run("withdraw-dollars")
        run.login()
        val before = run.balances()
        val step = run.steps.single()

        val swapCall = CancelledCall()
        run.server.handle(STATEFUL_SWAP, swapCall).onNext(run.swap(step).initiate().toByteArray())
        assertEquals(1, swapCall.written)
        swapCall.cancel()
        assertEquals("$SEND_SWAP violation", run.lines.last())

        val swap = run.swap(step)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)
        val fundingCall = CancelledCall()
        run.server.handle(SUBMIT_INTENT, fundingCall)
            .onNext(run.funding(swap).requestToSubmitActions(run.signer).toByteArray())
        assertEquals(1, fundingCall.written)
        fundingCall.cancel()
        assertEquals("$SEND_FUNDING violation", run.lines.last())
        assertEquals(before, run.balances())

        assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
        assertNotEquals(before, run.balances())
        assertEquals(emptyList(), run.violations)
    }

    @Test
    fun `a cancel while a money stream opens commits nothing and frees the step`() {
        fun calls() = listOf(CancelledCall(cancelled = true), CancelledCall(cancelOnWrite = true))
        val run = run("withdraw-dollars")
        run.login()
        val before = run.balances()
        val step = run.steps.single()

        calls().forEachIndexed { index, call ->
            run.server.handle(STATEFUL_SWAP, call).onNext(run.swap(step).initiate().toByteArray())
            assertEquals("$SEND_SWAP violation", run.lines.last())
            assertEquals(index + 1, run.count(SEND_SWAP), "one line for each cancelled call")
        }
        val swap = run.swap(step)
        assertEquals(Status.Code.OK, run.sendSwap(swap).status)

        calls().forEachIndexed { index, call ->
            run.server.handle(SUBMIT_INTENT, call)
                .onNext(run.funding(swap).requestToSubmitActions(run.signer).toByteArray())
            assertEquals("$SEND_FUNDING violation", run.lines.last())
            assertEquals(index + 1, run.count(SEND_FUNDING), "one line for each cancelled call")
        }
        assertEquals(before, run.balances())
        assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
        assertNotEquals(before, run.balances())
        assertEquals(emptyList(), run.violations)
    }

    // Accounts

    @Test
    fun `accounts are the owner's locked primary vaults on the service's ledger`() {
        val run = run("withdraw-two-sales")
        run.login()
        val response = run.accounts()
        assertEquals(AccountsResponse.Result.OK, response.result)
        assertEquals(run.ledger.holdings().size, response.tokenAccountInfosCount)
        run.ledger.holdings().forEach { (token, quarks) ->
            val vault = run.ledger.vault(run.owner, token)
            val account = response.tokenAccountInfosMap.getValue(vault.base58())
            assertEquals(vault.key(), account.address.value)
            assertEquals(run.owner, account.owner.value)
            assertEquals(run.owner, account.authority.value)
            assertEquals(token.address.key(), account.mint.value)
            assertEquals(AccountType.PRIMARY, account.accountType)
            assertEquals(TokenAccountInfo.BalanceSource.BALANCE_SOURCE_CACHE, account.balanceSource)
            assertEquals(TokenAccountInfo.ManagementState.MANAGEMENT_STATE_LOCKED, account.managementState)
            assertEquals(quarks, account.balance)
        }
    }

    @Test
    fun `an empty Dollars account is still listed, and a finalized sale is in the next read`() {
        val run = run("withdraw-two-sales")
        run.login()
        fun dollars() = run.accounts { filterByMintAddress = accountId(Mint.usdf.key()) }.tokenAccountInfosMap.values.single()
        assertEquals(0L, dollars().balance)
        assertEquals(TokenAccountInfo.BalanceSource.BALANCE_SOURCE_CACHE, dollars().balanceSource)

        var credited = 0L
        for (sale in run.steps.filter { it.isSale }) {
            val swap = run.swap(sale)
            assertEquals(Status.Code.OK, run.sendSwap(swap).status)
            assertEquals(credited, dollars().balance, "an unfunded sale credits nothing")
            assertEquals(Status.Code.OK, run.sendFunding(run.funding(swap)).status)
            assertEquals(Transaction.SwapMetadata.State.FINALIZED, state(run, swap.swapId()))
            credited += sale.deliveredQuarks!!
            assertEquals(credited, dollars().balance)
        }
        assertEquals(10_000_000L, credited)
    }

    @Test
    fun `accounts honor the request's filter`() {
        val run = run("withdraw-mixed")
        run.login()
        val token = run.steps.first().token
        val vault = run.ledger.vault(run.owner, token)
        fun mints(filter: AccountsRequest.Builder.() -> Unit) =
            run.accounts(filter).tokenAccountInfosMap.values.map { it.mint.value }.toSet()

        assertEquals(run.balances().keys, mints { filterByAccountType = AccountType.PRIMARY })
        assertEquals(setOf(token.address.key()), mints { filterByMintAddress = accountId(token.address.key()) })
        assertEquals(setOf(token.address.key()), mints { filterByTokenAddress = accountId(vault.key()) })

        val unmatched = listOf<AccountsRequest.Builder.() -> Unit>(
            // The deposit sweep looks for a USDC account, which this owner does not have.
            { filterByMintAddress = accountId(Mint.usdc.key()) },
            { filterByAccountType = AccountType.ASSOCIATED_TOKEN_ACCOUNT },
            { filterByTokenAddress = accountId(run.owner) },
        )
        for (filter in unmatched) {
            val response = run.accounts(filter)
            assertEquals(AccountsResponse.Result.NOT_FOUND, response.result)
            assertEquals(0, response.tokenAccountInfosCount)
        }
    }

    @Test
    fun `accounts need the login owner and both signatures`() {
        val run = run("withdraw-dollars")
        val stranger = Ed25519.createKeyPair()
        val signed = run.accountsRequest()
        assertEquals(Status.Code.PERMISSION_DENIED, run.attempt(TOKEN_ACCOUNTS, signed).status, "before the login")
        run.login()

        val refused = mapOf(
            "unsigned" to signed.edit { clearSignature(); clearRequestingOwnerSignature() },
            "no owner signature" to signed.edit { clearSignature() },
            "no requesting signature" to signed.edit { clearRequestingOwnerSignature() },
            "requesting signature without its owner" to signed.edit { clearRequestingOwner() },
            "signed by another key" to signed.edit { signature = run.sign(signed, stranger) },
            "requesting signature by another key" to signed.edit { requestingOwnerSignature = run.sign(signed, stranger) },
            "filter added after signing" to signed.edit { filterByAccountType = AccountType.PRIMARY },
            "another owner" to run.accountsRequest(by = stranger, requestedBy = stranger),
            "another requesting owner" to run.accountsRequest(requestedBy = stranger),
        )
        for ((why, request) in refused) {
            val lines = run.lines
            assertEquals(Status.Code.PERMISSION_DENIED, run.attempt(TOKEN_ACCOUNTS, request).status, why)
            assertEquals(lines + "$TOKEN_ACCOUNTS violation", run.lines, why)
        }
        assertEquals(Status.Code.OK, run.attempt(TOKEN_ACCOUNTS, signed).status)
        assertEquals("$TOKEN_ACCOUNTS ok", run.lines.last())
        assertEquals(emptyList(), run.violations)
    }

    // Pings

    @Test
    fun `an open price stream is pinged until the client cancels it`() {
        val run = run("withdraw-dollars", pingMillis = 200)
        // The run opened its own stream, which holds the prices and then one ping.
        val prices = run.prices.messages.size - 1
        val received = LinkedBlockingQueue<ByteArray>()
        val ended = CompletableFuture<Status.Code>()
        val channel = run.server.channelBuilder().build()
        val method = MethodDescriptor.newBuilder(Bytes, Bytes)
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName(LIVE_MINT_DATA).build()
        lateinit var call: ClientCallStreamObserver<ByteArray>
        ClientCalls.asyncBidiStreamingCall(
            channel.newCall(method, CallOptions.DEFAULT),
            object : ClientResponseObserver<ByteArray, ByteArray> {
                override fun beforeStart(requestStream: ClientCallStreamObserver<ByteArray>) { call = requestStream }
                override fun onNext(value: ByteArray) { received += value }
                override fun onError(t: Throwable) { ended.complete(Status.fromThrowable(t).code) }
                override fun onCompleted() { ended.complete(Status.Code.OK) }
            },
        )
        try {
            fun next() = received.poll(5, TimeUnit.SECONDS) ?: error("no message")
            assertTrue(prices > 0)
            repeat(prices) {
                assertTrue(Currency.StreamLiveMintDataResponse.parseFrom(next()).hasData(), "the prices come first")
            }
            repeat(5) { number ->
                val response = Currency.StreamLiveMintDataResponse.parseFrom(next())
                assertTrue(response.hasPing())
                assertTrue(response.ping.timestamp.seconds > 0)
                assertEquals(200_000_000, response.ping.pingDelay.nanos)
                // The app answers each ping, and a half-close does not end the stream.
                if (number < 2) call.onNext(pong())
                if (number == 2) call.onCompleted()
            }
            // The run's own stream is the other one.
            assertEquals(2, run.server.openLiveStreams.first)

            call.cancel("client cancelled", null)
            assertEquals(Status.Code.CANCELLED, ended.get(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (run.server.openLiveStreams.first != 1 && System.nanoTime() < deadline) Thread.sleep(5)
            assertEquals(1, run.server.openLiveStreams.first)
            assertEquals(List(2) { "$LIVE_MINT_DATA held" }, run.lines, "pings and pongs are not calls")
            assertEquals(emptyList(), run.violations)
        } finally {
            channel.shutdownNow()
        }
    }

    @Test
    fun `a stream that closed or a server that stopped sends no more pings`() {
        val run = run("withdraw-dollars", pingMillis = 20)
        val dead = CancelledCall(cancelled = true)
        val dying = CancelledCall(cancelOnWrite = true)
        val closed = CancelledCall()
        listOf(dead, dying, closed).forEach { run.server.handle(LIVE_MINT_DATA, it) }
        closed.cancel()
        assertEquals(1, run.server.openLiveStreams.first)
        val written = listOf(dead, dying, closed).map { it.written }
        val pushed = run.prices.messages.size
        Thread.sleep(200)
        assertEquals(written, listOf(dead, dying, closed).map { it.written })
        assertTrue(run.prices.messages.size > pushed, "the open stream is still pinged")

        run.close()
        Thread.sleep(100)
        val last = run.prices.messages.size
        Thread.sleep(200)
        assertEquals(last, run.prices.messages.size)
        assertEquals(0, run.server.openLiveStreams.second)
    }

    @Test
    fun `the app is told to expect a ping every five seconds`() {
        val run = run("withdraw-dollars")
        val server = ScriptedServer(run.armed) { run.violations += it }
        try {
            val out = Replies().also { server.handle(LIVE_MINT_DATA, it) }
            val ping = Currency.StreamLiveMintDataResponse.parseFrom(out.messages.last()).ping
            assertEquals(5, ping.pingDelay.seconds)
            assertEquals(0, ping.pingDelay.nanos)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `a closed price stream gets no new prices`() {
        val run = run("withdraw-changed-terms")
        val closed = CancelledCall()
        run.server.handle(LIVE_MINT_DATA, closed)
        val written = closed.written
        assertTrue(written > 0)
        closed.cancel()
        run.server.releaseWithdrawal()
        assertEquals(written, closed.written)
        assertEquals(1.6, run.rate().exchangeRate.exchangeRate)
    }

    @Test
    fun `a price stream that ends while it opens gets no new prices`() {
        val run = run("withdraw-changed-terms")
        val dead = CancelledCall(cancelled = true)
        val dying = CancelledCall(cancelOnWrite = true)
        run.server.handle(LIVE_MINT_DATA, dead)
        run.server.handle(LIVE_MINT_DATA, dying)
        val written = listOf(dead.written, dying.written)
        run.server.releaseWithdrawal()
        run.login()
        run.complete(run.steps.first())
        assertEquals(written, listOf(dead.written, dying.written))
        assertEquals(1.6, run.rate().exchangeRate.exchangeRate)
    }

    @Test
    fun `the log names cannot be called`() {
        for (id in WITHDRAW_SCENARIOS) {
            val run = run(id)
            val names = run.armed.scenario.calls.keys.filter { it in NOT_WIRE_METHODS }
            assertTrue(names.isNotEmpty(), id)
            for (name in names) {
                val out = Replies()
                run.server.handle(name, out)
                assertEquals(Status.Code.FAILED_PRECONDITION, out.status, "$id $name")
                assertEquals("$name violation", run.lines.last())
            }
            assertEquals(names.size, run.violations.size, id)
        }
    }

    @Test
    fun `reads need the login owner`() {
        val run = run("withdraw-dollars")
        val early = Transaction.GetPendingSwapsRequest.newBuilder().setOwner(accountId(run.owner)).build()
        assertEquals(Status.Code.PERMISSION_DENIED, run.attempt("ocp.transaction.v1.Transaction/GetPendingSwaps", early).status)
        run.login()
        assertEquals(Status.Code.PERMISSION_DENIED, run.attempt("ocp.transaction.v1.Transaction/GetPendingSwaps", early).status)
        assertFalse(run.canWithdrawTo(run.owner).isValidPaymentDestination)
        assertTrue(run.canWithdrawTo(run.destination()).isValidPaymentDestination)
    }

    private fun pong() = Currency.StreamLiveMintDataRequest.newBuilder()
        .setPong(ClientPong.newBuilder().setTimestamp(Timestamp.newBuilder().setSeconds(1)))
        .build().toByteArray()

    private object Bytes : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = value.inputStream()
        override fun parse(stream: InputStream): ByteArray = stream.readBytes()
    }

    /** Why [swap]'s funding is refused with [edit] made to what it says it is worth, and signed again. */
    private fun WithdrawRun.termsRefusal(
        swap: IntentStatefulSwap,
        edit: Transaction.VerifiedExchangeData.Builder.() -> Unit,
    ): String {
        val request = edited(funding(swap)) {
            metadata = metadata.edit {
                sendPublicPayment = sendPublicPayment.edit { clientExchangeData = clientExchangeData.edit(edit) }
            }
        }
        return refusal { openFunding(request, it) }
    }

    private companion object {
        val ZERO_MONEY = setOf("withdraw-flat-fee-changed", "withdraw-flat-fee-unavailable", "withdraw-pool-fee-changed")
    }
}
