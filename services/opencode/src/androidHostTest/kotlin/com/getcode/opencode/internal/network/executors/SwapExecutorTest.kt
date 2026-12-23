package com.getcode.opencode.internal.network.executors

import com.codeinc.opencode.gen.common.v1.Model
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.ErrorDetails
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.InvalidSignatureErrorDetails
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapResponse
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.extensions.toPublicKey
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.network.extensions.toProps
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.LaunchpadMetadata
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.opencode.model.transactions.StatefulSwapRequest
import com.getcode.opencode.model.transactions.StatefulSwapResponseServerParameters
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapProgram
import com.getcode.opencode.model.transactions.SwapResult
import com.getcode.opencode.model.transactions.SwapRoute
import com.getcode.opencode.solana.TransactionBuilder
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.utils.BreadcrumbSink
import com.getcode.utils.TraceManager
import com.getcode.utils.TraceType
import com.google.protobuf.ByteString
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

class SwapExecutorTest {

    private val api = mockk<TransactionApi>()
    private val executor = SwapExecutor(api)
    private val owner = AccountCluster.newInstance(
        DerivedKey(DerivePath.primary, Ed25519.createKeyPair(ByteArray(32) { 1 }))
    )
    private val swapAuthority = Ed25519.createKeyPair(ByteArray(32) { 2 })

    private val bought = MintMetadata(
        address = Mint(key(7).bytes),
        decimals = 6,
        name = "Target",
        symbol = "TGT",
        description = "",
        createdAt = Instant.parse("2024-01-01T00:00:00Z"),
        imageUrl = "",
        vmMetadata = VmMetadata(vm = key(5), authority = key(6), lockDurationInDays = 21),
        launchpadMetadata = LaunchpadMetadata(
            currencyConfig = key(10),
            liquidityPool = key(11),
            seed = key(12),
            authority = key(13),
            mintVault = key(14),
            coreMintVault = key(15),
            currentCirculatingSupplyQuarks = 0,
            sellFeeBps = 0,
            price = Fiat.MIN_VALUE,
            marketCap = Fiat.MIN_VALUE,
        ),
        billCustomizations = null,
        socialLinks = emptyList(),
        holderMetrics = HolderMetrics.None,
    )

    private val serverParameters =
        StatefulSwapResponse.ServerParameters.ReserveExistingCurrencyServerParameters.newBuilder()
            .setPayer(accountId(1))
            .setNonce(accountId(2))
            .setBlockhash(Model.Blockhash.newBuilder().setValue(bytes(32, 3)))
            .setMemoryAccount(accountId(4))
            .build()

    @Test
    fun `an invalid signature before any server parameters ends the swap with the server's error`() = runTest {
        serverAnswers(signatureError())

        assertIs<SwapError.Signature>(swapError(swap()))
    }

    @Test
    fun `a malformed expected transaction doesn't hide the server's error`() = runTest {
        serverAnswers(parameters(), signatureError(expectedTransaction = bytes(5, 0xFF)))

        assertIs<SwapError.Signature>(swapError(swap()))
    }

    /**
     * The builder refuses this route with these parameters, so signing fails first and that
     * failure is the swap's result. The server's error then has nothing to be compared with, and
     * runTest fails if that throws.
     */
    @Test
    fun `an invalid signature for a transaction we can't build is still logged`() = runTest {
        serverAnswers(parameters(), signatureError())

        val lines = tracing {
            val error = swapError(swap(SwapRoute.WithdrawUsdc))
            assertIs<SwapError.Other>(error)
            assertIs<IllegalArgumentException>(error.cause)
        }

        val line = lines.single { "Action index: 3" in it }
        assertContains(line, "Comparison failed: IllegalArgumentException")
    }

    @Test
    fun `the swap has its result before the two transactions are logged`() = runTest {
        // Differs from the swap's own transaction only in the amount.
        val expected = TransactionBuilder.swap(
            response = assertIs<StatefulSwapResponseServerParameters.ExistingCurrency>(
                serverParameters.toProps()
            ),
            authority = owner.authorityPublicKey,
            swapAuthority = swapAuthority.toPublicKey(),
            route = SwapRoute.Buy(bought),
            amount = SWAP_AMOUNT + 1,
            feeAmount = 0,
        )
        serverAnswers(
            parameters(),
            signatureError(expectedTransaction = ByteString.copyFrom(expected.encode().toByteArray())),
        )

        val swapping = swap()
        var endedWhenLogged: Boolean? = null
        val lines = tracing(
            onLine = {
                if ("Action index: 3" in it) {
                    runCurrent()
                    endedWhenLogged = swapping.isCompleted
                }
            }
        ) {
            assertIs<SwapError.Signature>(swapError(swapping))
        }

        assertEquals(true, endedWhenLogged, "ended by the time the error was logged")
        val line = lines.single { "Action index: 3" in it }
        val (loggedExpected, loggedProduced) = line
            .substringAfter("Transaction expected: ")
            .split("\nAndroid produced: ")
        assertContains(loggedExpected, amountData(SWAP_AMOUNT + 1))
        assertContains(loggedProduced, amountData(SWAP_AMOUNT))
    }

    /** [amount] as it prints inside an instruction's data: eight little-endian bytes. */
    private fun amountData(amount: Long) = List(8) { (amount shr (8 * it)).toByte() }.joinToString()

    private fun serverAnswers(vararg responses: StatefulSwapResponse) {
        every { api.swap(any()) } returns flowOf(*responses)
    }

    private fun TestScope.swap(route: SwapRoute = SwapRoute.Buy(bought)): Deferred<SwapResult> {
        val request = StatefulSwapRequest(
            owner = owner,
            swapAuthority = swapAuthority,
            program = SwapProgram.Reserve(
                fromMint = Mint.usdf,
                toMint = bought.address,
                fundingSource = SwapFundingSource.SubmitIntent(key(30).bytes),
            ),
            route = route,
            swapAmount = LocalFiat(
                underlyingTokenAmount = Fiat(quarks = SWAP_AMOUNT),
                nativeAmount = Fiat(quarks = SWAP_AMOUNT),
                rate = Rate.oneToOne,
                mint = Mint.usdf,
            ),
            feeAmount = null,
            swapId = SwapId(key(31).bytes),
            verifiedState = mockk<VerifiedState>(relaxed = true),
        )
        return async { executor.execute(backgroundScope, request) }
    }

    /** There is no timeout to wait for: a swap that hasn't ended by now never does. */
    private suspend fun TestScope.swapError(swapping: Deferred<SwapResult>): Throwable? {
        runCurrent()
        assertTrue(swapping.isCompleted, "ended without waiting")
        return swapping.await().exceptionOrNull()
    }

    /** The lines traced while [block] runs, each also handed to [onLine] as it is logged. */
    private suspend fun tracing(
        onLine: (String) -> Unit = {},
        block: suspend () -> Unit,
    ): List<String> {
        val lines = mutableListOf<String>()
        val sink = object : BreadcrumbSink {
            override fun record(message: String, metadata: Map<String, Any>, type: TraceType) {
                lines += message
                onLine(message)
            }
        }
        TraceManager.initialize()
        TraceManager.addSink(sink)
        try {
            block()
        } finally {
            TraceManager.removeSink(sink)
        }
        return lines
    }

    private fun parameters() = StatefulSwapResponse.newBuilder()
        .setServerParameters(
            StatefulSwapResponse.ServerParameters.newBuilder()
                .setReserveExistingCurrency(serverParameters)
        )
        .build()

    private fun signatureError(expectedTransaction: ByteString = ByteString.EMPTY) =
        StatefulSwapResponse.newBuilder()
            .setError(
                StatefulSwapResponse.Error.newBuilder()
                    .setCode(StatefulSwapResponse.Error.Code.SIGNATURE_ERROR)
                    .addErrorDetails(
                        ErrorDetails.newBuilder().setInvalidSignature(
                            InvalidSignatureErrorDetails.newBuilder()
                                .setActionId(3)
                                .setExpectedTransaction(
                                    Model.Transaction.newBuilder().setValue(expectedTransaction)
                                )
                                .setProvidedSignature(
                                    Model.Signature.newBuilder().setValue(bytes(64, 0xFF))
                                )
                        )
                    )
            )
            .build()

    private fun key(seed: Int) = PublicKey(List(32) { seed.toByte() })
    private fun bytes(size: Int, value: Int) = ByteString.copyFrom(ByteArray(size) { value.toByte() })
    private fun accountId(seed: Int) = Model.SolanaAccountId.newBuilder().setValue(bytes(32, seed)).build()

    private companion object {
        const val SWAP_AMOUNT = 500_000L
    }
}
