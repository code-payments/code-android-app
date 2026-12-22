package com.getcode.opencode.solana

import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.solana.ShortVec
import com.getcode.opencode.internal.solana.extensions.deriveAssociatedAccount
import com.getcode.opencode.internal.solana.extensions.deriveDepositAccount
import com.getcode.opencode.internal.solana.extensions.deriveVirtualMachineAccount
import com.getcode.opencode.model.transactions.AddressLookupTable
import com.getcode.solana.keys.AccountMeta
import com.getcode.solana.keys.Hash
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Rules a transaction must keep for any accounts and instructions, legacy or v0, checked over
 * generated inputs. The vector tests pin exact bytes for chosen inputs; these cover the inputs
 * nobody chose.
 *
 * The seed is fixed, so a failure reproduces.
 */
class SolanaTransactionPropertyTest {

    private val random = Random(SEED)

    @Test
    fun an_encoded_length_decodes_to_itself_and_leaves_the_rest() = repeat(CASES) {
        val length = anyLength()
        val rest = anyBytes(random.nextInt(0..4))

        assertEquals(length to rest, ShortVec.decodeLen(ShortVec.encodeLen(length) + rest), "length=$length")
    }

    @Test
    fun a_transaction_survives_encode_and_decode() = repeat(CASES) {
        val built = anyTransaction()
        val encoded = built.transaction.encode()
        val decoded = assertNotNull(SolanaTransaction.fromList(encoded), "refused $built")

        assertEquals(built.transaction.message.accountKeys, decoded.message.accountKeys, "account keys of $built")
        assertEquals(encoded, decoded.encode(), "encoded again: $built")
    }

    @Test
    fun a_transaction_cut_short_is_refused() = repeat(CASES) {
        val built = anyTransaction()
        val encoded = built.transaction.encode()
        // Few random cuts land where the signature count and the header are, so aim some of them there.
        val messageStart = encoded.size - built.transaction.message.encode().size
        val kept = when (random.nextInt(4)) {
            0 -> random.nextInt(5)
            1 -> messageStart + random.nextInt(5)
            else -> random.nextInt(encoded.size)
        }

        assertNull(SolanaTransaction.fromList(encoded.take(kept)), "decoded $kept of ${encoded.size} bytes of $built")
    }

    @Test
    fun every_account_gets_the_access_its_instructions_asked_for() = repeat(CASES) {
        val built = anyTransaction()

        val granted = built.accountsAsTheRuntimeLoadsThem()
        assertEquals(granted.size, granted.map { it.key }.toSet().size, "an account is listed twice: $built")
        assertEquals(built.payer, granted.first().key, "the first account of $built")
        assertEquals(built.requestedAccess(), granted.associate { it.key to it.access }, "access in $built")
    }

    @Test
    fun every_instruction_keeps_its_program_accounts_and_data() = repeat(CASES) {
        val built = anyTransaction()
        val loaded = built.accountsAsTheRuntimeLoadsThem().map { it.key }

        val resolved = built.transaction.message.instructions.map { instruction ->
            RequestedInstruction(
                program = loaded[instruction.programIndex.toInt() and 0xFF],
                accounts = instruction.accountIndexes.map { loaded[it.toInt() and 0xFF] },
                data = instruction.data,
            )
        }
        val requested = built.instructions.map { instruction ->
            RequestedInstruction(instruction.program, instruction.accounts.map { it.publicKey }, instruction.data)
        }
        assertEquals(requested, resolved, "instructions of $built")
    }

    @Test
    fun a_derived_address_is_never_a_public_key() = repeat(CASES) {
        val first = anyKey()
        val second = anyKey()
        val derived = when (random.nextInt(3)) {
            0 -> PublicKey.deriveAssociatedAccount(owner = first, mint = second)
            1 -> PublicKey.deriveDepositAccount(vm = first, depositor = second)
            else -> PublicKey.deriveVirtualMachineAccount(mint = first, authority = second, lockout = 21u)
        }

        assertFalse(
            Ed25519.onCurve(derived.publicKey.byteArray),
            "${derived.publicKey.base58()} from ${first.base58()} and ${second.base58()} is on the curve",
        )
    }

    private data class Access(val signer: Boolean, val writable: Boolean)

    private data class LoadedAccount(val key: PublicKey, val access: Access)

    private data class RequestedInstruction(val program: PublicKey, val accounts: List<PublicKey>, val data: List<Byte>)

    private class Built(
        val payer: PublicKey,
        val instructions: List<Instruction>,
        val tables: List<AddressLookupTable>?,
        private val requested: Map<PublicKey, Access>,
        val transaction: SolanaTransaction,
    ) {
        fun requestedAccess(): Map<PublicKey, Access> = requested

        /** Reads access from each account's position and the header, as the Solana runtime does. */
        fun accountsAsTheRuntimeLoadsThem(): List<LoadedAccount> {
            val message = transaction.message
            val header = message.header
            val static = message.accountKeys.mapIndexed { index, key ->
                val signer = index < header.requiredSignatures
                val writable = if (signer) {
                    index < header.requiredSignatures - header.readOnlySigners
                } else {
                    index < message.accountKeys.size - header.readOnly
                }
                LoadedAccount(key, Access(signer, writable))
            }

            fun loaded(indexes: List<Byte>, table: PublicKey, writable: Boolean): List<LoadedAccount> {
                val addresses = tables.orEmpty().first { it.publicKey == table }.addresses
                return indexes.map { LoadedAccount(addresses[it.toInt() and 0xFF], Access(signer = false, writable)) }
            }

            val lookups = message.addressLookupTables
            return static +
                lookups.flatMap { loaded(it.writableIndexes, it.publicKey, writable = true) } +
                lookups.flatMap { loaded(it.readonlyIndexes, it.publicKey, writable = false) }
        }

        override fun toString(): String = buildString {
            append(if (tables == null) "legacy" else "v0 with tables of ${tables.map { it.addresses.size }}")
            append(", payer ${payer.base58()}, ${requested.size} accounts, instructions ")
            append(instructions.map { "${it.accounts.size} accounts + ${it.data.size} bytes" })
            append(", bytes ")
            append(transaction.encode().toByteArray().toHex())
        }
    }

    private fun anyTransaction(): Built {
        val payer = anyKey()
        val programs = List(random.nextInt(1..3)) { anyKey() }
        // Now and then enough accounts that an index no longer fits a signed byte.
        val poolSize = if (random.nextInt(20) == 0) random.nextInt(125..200) else random.nextInt(1..12)
        val pool = List(poolSize) { anyKey() }

        val instructions = List(random.nextInt(1..4)) { index ->
            // The pool is used in full once it is large, and repeats accounts otherwise.
            val keys = if (index == 0 && poolSize >= 125) pool else List(random.nextInt(0..8)) { pool.random(random) }
            val accounts = keys.map { key ->
                AccountMeta(
                    publicKey = key,
                    isSigner = random.nextInt(8) == 0,
                    isWritable = random.nextBoolean(),
                    isPayer = false,
                    isProgram = false,
                )
            }
            // Instructions often name the payer, or a program they call into, as a plain account.
            val payerAccount = listOfNotNull(AccountMeta.writable(payer, signer = true).takeIf { random.nextBoolean() })
            val programAccount = listOfNotNull(AccountMeta.readonly(programs.random(random)).takeIf { random.nextBoolean() })
            Instruction(
                program = programs.random(random),
                accounts = payerAccount + accounts + programAccount,
                data = anyBytes(if (random.nextInt(10) == 0) random.nextInt(120..300) else random.nextInt(0..16)),
            )
        }

        // Taken before building: the builder merges flags into the metas it was given.
        val requested = mutableMapOf(payer to Access(signer = true, writable = true))
        fun request(key: PublicKey, signer: Boolean, writable: Boolean) {
            val before = requested[key] ?: Access(signer = false, writable = false)
            requested[key] = Access(before.signer || signer, before.writable || writable)
        }
        instructions.forEach { instruction ->
            request(instruction.program, signer = false, writable = false)
            instruction.accounts.forEach { request(it.publicKey, it.isSigner, it.isWritable) }
        }

        val blockhash = Hash(anyBytes(32))
        val tables = if (random.nextBoolean()) List(random.nextInt(0..3)) { anyTable(pool) } else null
        val transaction = if (tables == null) {
            SolanaTransaction.newInstance(payer, blockhash, instructions)
        } else {
            SolanaTransaction.newV0Instance(payer, blockhash, tables, instructions)
        }
        return Built(payer, instructions, tables, requested, transaction)
    }

    /** Holds some of the [pool] among addresses the transaction never uses, up to a full table of 256. */
    private fun anyTable(pool: List<PublicKey>): AddressLookupTable {
        val used = pool.filter { random.nextBoolean() }
        val unused = List(if (random.nextInt(10) == 0) 256 - used.size else random.nextInt(0..4)) { anyKey() }
        return AddressLookupTable(publicKey = anyKey(), addresses = (used + unused).shuffled(random))
    }

    private fun anyKey(): PublicKey = PublicKey(anyBytes(32))

    private fun anyBytes(count: Int): List<Byte> = random.nextBytes(count).toList()

    /** Weighted to the lengths where the encoding grows by a byte. */
    private fun anyLength(): Int = when (random.nextInt(3)) {
        0 -> random.nextInt(0..MAX_LENGTH)
        1 -> random.nextInt(126..129)
        else -> random.nextInt(16_382..16_385)
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000

        /** Solana's lengths are 16-bit. */
        const val MAX_LENGTH = 0xFFFF
    }
}
