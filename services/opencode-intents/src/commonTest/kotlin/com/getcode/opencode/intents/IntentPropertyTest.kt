package com.getcode.opencode.intents

import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.network.api.intents.IntentDistribution
import com.getcode.opencode.internal.network.api.intents.IntentMultiTransfer
import com.getcode.opencode.internal.network.api.intents.IntentWithdraw
import com.getcode.opencode.internal.network.api.intents.actions.ActionFeePayment
import com.getcode.opencode.internal.network.api.intents.actions.ActionPublicTransfer
import com.getcode.opencode.internal.network.api.intents.actions.ActionPublicWithdraw
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Distribution
import com.getcode.opencode.model.financial.Fee
import com.getcode.opencode.model.financial.FeeType
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.TransactionMetadata
import com.getcode.opencode.model.transactions.VerifiedExchangeState
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.opencode.solana.intents.actions.ActionType
import com.getcode.opencode.solana.keys.ProgramDerivedAccount
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.random.nextLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Rules an intent must keep for any amounts and accounts, checked over generated inputs. The vector
 * tests pin exact bytes for chosen inputs; these cover the inputs nobody chose.
 *
 * The seed is fixed, so a failure reproduces. Add the failing input to
 * `test-vectors/multi_payment_intent.json` when you fix it.
 */
class IntentPropertyTest {

    private val random = Random(SEED)

    @Test
    fun a_withdrawal_and_its_fee_add_up_to_the_amount_entered() = repeat(CASES) {
        val entered = anyQuarks()
        val fee = if (random.nextInt(4) == 0) null else random.nextLong(0L..entered)
        val intent = anyWithdrawal(entered, fee)

        val sent = assertIs<ActionPublicTransfer>(intent.actions.first()).amount.quarks
        val charged = intent.actions.drop(1).map { assertIs<ActionFeePayment>(it).fee.fiat.quarks }
        val inputs = "entered=$entered fee=$fee sent=$sent charged=$charged"

        assertEquals(listOfNotNull(fee), charged, inputs)
        assertEquals(entered, sent + charged.sum(), inputs)
    }

    @Test
    fun every_payment_keeps_its_amount_destination_and_place() = repeat(CASES) {
        val source = anyCluster()
        val payments = List(random.nextInt(2..10)) { anyKey() to anyQuarks() }
        val transfers = payments.mapIndexed { id, (destination, quarks) -> Payment(id, "transfer", destination, quarks) }

        val transfer = multiTransfer(source, payments)
        assertEquals(transfers, transfer.actions.map { it.payment() }, "multi-transfer of $payments")
        assertEquals(
            payments,
            assertIs<TransactionMetadata.SendPublicMultiPayment>(transfer.metadata).payments
                .map { it.destination to it.verifiedExchangeData?.quarks },
            "metadata of a multi-transfer of $payments",
        )

        // The last payment of a distribution empties the account, so that it can be closed.
        val closing = transfers.dropLast(1) + transfers.last().copy(action = "withdraw")
        assertEquals(closing, distribution(source, payments).actions.map { it.payment() }, "distribution of $payments")
    }

    /** Closing an account sends whatever it holds, so its message carries no amount. */
    @Test
    fun a_signature_covers_every_field_of_its_action() = repeat(CASES) {
        val fields = SignedFields(anyCluster(), anyKey(), anyQuarks(), anyKey(), anyKey())
        val changes = listOf(
            "source" to fields.copy(source = AccountCluster(fields.source.authority, timelock(fields.source.authority, anyKey()))),
            "destination" to fields.copy(destination = aBitAway(fields.destination)),
            "nonce" to fields.copy(nonce = aBitAway(fields.nonce)),
            "nonce value" to fields.copy(nonceValue = aBitAway(fields.nonceValue)),
            "amount" to fields.copy(quarks = fields.quarks xor (1L shl random.nextInt(63))),
        )
        val actions = listOf<Pair<String, (SignedFields) -> ActionType>>(
            "transfer" to ::transferAction,
            "fee payment" to ::feeAction,
            "withdraw" to ::withdrawAction,
        )

        for ((name, build) in actions) {
            val action = build(fields)
            val message = action.compactMessages().single()
            val signature = action.signatures().single().byteArray
            val authority = fields.source.authorityPublicKey.byteArray
            assertTrue(Ed25519.verify(signature, message, authority), "$name $fields is not signed by its source")

            for ((field, changed) in changes) {
                val other = build(changed).compactMessages().single().toList()
                if (name == "withdraw" && field == "amount") {
                    assertEquals(message.toList(), other, "$name $fields signs its amount, here changed: $changed")
                } else {
                    assertNotEquals(message.toList(), other, "$name $fields signs the same message with another $field: $changed")
                }
            }
        }
    }

    @Test
    fun parameters_that_do_not_match_the_actions_are_refused() = repeat(CASES) {
        val payments = List(random.nextInt(2..10)) { anyKey() to anyQuarks() }
        val intent = when (random.nextInt(3)) {
            0 -> multiTransfer(anyCluster(), payments)
            1 -> distribution(anyCluster(), payments)
            else -> anyWithdrawal(entered = 100, fee = if (random.nextBoolean()) 1 else null)
        }
        val needed = intent.actions.size
        val given = (0..needed + 2).filter { it != needed }.random(random)
        val inputs = "$given parameters for $needed actions"

        assertFailsWith<Exception>(inputs) { intent.apply(List(given) { parameter(it) }) }
        assertTrue(intent.actions.all { it.serverParameter == null }, "$inputs: some were applied")

        val parameters = List(needed) { parameter(it) }
        intent.apply(parameters)
        assertEquals(parameters, intent.actions.map { it.serverParameter }, "$needed parameters for $needed actions")
    }

    private data class SignedFields(
        val source: AccountCluster,
        val destination: PublicKey,
        val quarks: Long,
        val nonce: PublicKey,
        val nonceValue: PublicKey,
    ) {
        override fun toString() = "source=${source.vaultPublicKey.bytes} destination=${destination.bytes} " +
            "quarks=$quarks nonce=${nonce.bytes} nonceValue=${nonceValue.bytes}"
    }

    private fun transferAction(fields: SignedFields): ActionType =
        ActionPublicTransfer.newInstance(
            amount = Fiat(fields.quarks),
            mint = MINT,
            source = fields.source.vaultPublicKey,
            owner = fields.source.authority.keyPair,
            destination = fields.destination,
        ).apply { serverParameter = parameter(id, fields.nonce, fields.nonceValue) }

    private fun feeAction(fields: SignedFields): ActionType =
        ActionFeePayment.newInstance(
            fee = Fee(Fiat(fields.quarks), FeeType.CreateOnSendWithdrawal),
            source = fields.source,
            mint = MINT,
        ).apply {
            serverParameter = parameter(id, fields.nonce, fields.nonceValue, ServerParameter.Parameter.FeePayment(fields.destination))
        }

    private fun withdrawAction(fields: SignedFields): ActionType =
        ActionPublicWithdraw.newInstance(
            amount = Fiat(fields.quarks),
            mint = MINT,
            owner = fields.source,
            source = fields.source,
            destination = fields.destination,
            canAutoReturn = false,
        ).apply { serverParameter = parameter(id, fields.nonce, fields.nonceValue) }

    private data class Payment(val id: Int, val action: String, val destination: PublicKey, val quarks: Long)

    private fun ActionType.payment(): Payment = when (this) {
        is ActionPublicTransfer -> Payment(id, "transfer", destination, amount.quarks)
        is ActionPublicWithdraw -> Payment(id, "withdraw", destination, amount.quarks)
        else -> error("unexpected action $this")
    }

    private fun anyWithdrawal(entered: Long, fee: Long?): IntentType = IntentWithdraw.create(
        amount = localFiat(entered),
        mint = MINT,
        sourceCluster = anyCluster(),
        destination = anyKey(),
        destinationOwner = anyKey(),
        fee = fee?.let { Fee(Fiat(it), FeeType.CreateOnSendWithdrawal) },
        verifiedState = State,
        intentId = anyKey(),
    )

    private fun multiTransfer(source: AccountCluster, payments: List<Pair<PublicKey, Long>>): IntentType =
        IntentMultiTransfer.create(
            shares = payments.map { (destination, quarks) -> IntentMultiTransfer.Share(destination, anyKey(), localFiat(quarks)) },
            mint = MINT,
            sourceCluster = source,
            verifiedState = State,
            intentId = anyKey(),
        )

    private fun distribution(source: AccountCluster, payments: List<Pair<PublicKey, Long>>): IntentType =
        IntentDistribution.create(
            owner = source,
            source = source,
            distributions = payments.map { (destination, quarks) -> Distribution(destination, Fiat(quarks)) },
            mint = MINT,
            intentId = anyKey(),
        )

    /** The native amount is drawn apart from [quarks], so that neither can stand in for the other. */
    private fun localFiat(quarks: Long) = LocalFiat(
        underlyingTokenAmount = Fiat(quarks),
        nativeAmount = Fiat(anyQuarks(), CurrencyCode.CAD),
        rate = Rate(random.nextDouble(1.1, 100.0), CurrencyCode.CAD),
        mint = MINT,
    )

    private fun parameter(
        actionId: Int,
        nonce: PublicKey = anyKey(),
        nonceValue: PublicKey = anyKey(),
        parameter: ServerParameter.Parameter? = null,
    ) = ServerParameter(actionId, parameter, listOf(ServerParameter.Config(nonce, nonceValue)))

    private fun anyCluster(): AccountCluster {
        val authority = DerivedKey(DerivePath.primary, Ed25519.createKeyPair(random.nextBytes(32)))
        return AccountCluster(authority, timelock(authority, vault = anyKey()))
    }

    private fun timelock(authority: DerivedKey, vault: PublicKey) = TimelockDerivedAccounts(
        owner = PublicKey(authority.keyPair.publicKeyBytes.toList()),
        state = ProgramDerivedAccount(anyKey(), 0),
        vault = ProgramDerivedAccount(vault, 0),
    )

    private fun anyKey() = PublicKey(random.nextBytes(32).toList())

    private fun aBitAway(key: PublicKey): PublicKey {
        val bit = random.nextInt(key.bytes.size * 8)
        return PublicKey(key.bytes.mapIndexed { i, byte -> if (i == bit / 8) (byte.toInt() xor (1 shl (bit % 8))).toByte() else byte })
    }

    private fun anyQuarks(): Long = when (random.nextInt(10)) {
        0 -> random.nextLong(0L..2L)
        1 -> Long.MAX_VALUE - random.nextLong(0L..2L)
        else -> random.nextLong(0L..(1L shl random.nextInt(1..62)))
    }

    private object State : VerifiedExchangeState {
        override val currencyCode = CurrencyCode.CAD.name
        override val exchangeRate = 1.4
        override val encodedRate = ByteArray(0)
        override val encodedReserve: ByteArray? = null
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
        val MINT = Mint.usdf
    }
}
