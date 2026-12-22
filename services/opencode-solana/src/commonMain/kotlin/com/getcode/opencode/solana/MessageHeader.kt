package com.getcode.opencode.solana

import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.utils.DataSlice.byteToUnsignedInt


open class MessageHeader(
    val requiredSignatures: Int,
    val readOnlySigners: Int,
    val readOnly: Int
) {
    fun encode(): ByteArray {
        return byteArrayOf(
            requiredSignatures.toByte(),
            readOnlySigners.toByte(),
            readOnly.toByte()
        )
    }

    /**
     * Whether a message with this header, these account counts and these [instructions] passes the
     * checks that Solana's `Message::sanitize` makes for legacy and v0 alike.
     */
    internal fun fits(
        staticAccounts: Int,
        loadedAccounts: Int,
        instructions: List<CompiledInstruction>,
    ): Boolean {
        if (requiredSignatures + readOnly > staticAccounts) return false
        // The first signer pays the fee, so it has to be writable.
        if (readOnlySigners >= requiredSignatures) return false

        return instructions.all { instruction ->
            // A program can't be the fee payer, or come from a lookup table.
            instruction.programIndex.byteToUnsignedInt() in 1 until staticAccounts &&
                    instruction.accountIndexes.all { it.byteToUnsignedInt() < staticAccounts + loadedAccounts }
        }
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other == null || this::class != other::class) return false

        other as MessageHeader

        if (requiredSignatures != other.requiredSignatures) return false
        if (readOnlySigners != other.readOnlySigners) return false
        if (readOnly != other.readOnly) return false

        return true
    }

    override fun hashCode(): Int {
        var result = requiredSignatures
        result = 31 * result + readOnlySigners
        result = 31 * result + readOnly
        return result
    }

    companion object {
        const val length: Int = 3

        fun fromList(list: List<Byte>): MessageHeader {
            val data = list.map { it.byteToUnsignedInt() }
            return MessageHeader(
                requiredSignatures = data[0],
                readOnlySigners = data[1],
                readOnly = data[2]
            )
        }
    }
}

@InternalOpenCodeApi public val MessageHeader.description: String
    get() = "H{$requiredSignatures, $readOnlySigners, $readOnly}"