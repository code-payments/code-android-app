package com.getcode.opencode.internal.solana

import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.utils.DataSlice.tail

@InternalOpenCodeApi public object ShortVec {
    /** Solana lengths are 16-bit, which takes three groups of 7 bits. */
    private const val MAX_LEN_BYTES = 3
    private const val MAX_LEN = 0xFFFF

    /**
     * Decodes a ShortVec encoded length from the start of the [input], as strictly as Solana does.
     *
     * @param input - the input list that the length is encoded in
     * @return - returns the decoded length of the ShortVec and the bytes after it, or null if the
     * input ends mid-length, or the length is above [MAX_LEN] or takes more bytes than it needs
     */
    fun decodeLenOrNull(input: List<Byte>): Pair<Int, List<Byte>>? {
        var value = 0

        for (offset in 0 until MAX_LEN_BYTES) {
            val byte = input.getOrNull(offset)?.toInt() ?: return null
            if (byte == 0 && offset > 0) return null

            value = value or (byte and 0x7f shl (offset * 7))

            if ((byte and 0x80) == 0) {
                return if (value <= MAX_LEN) Pair(value, input.tail(offset + 1)) else null
            }
        }

        return null
    }

    /** [decodeLenOrNull], for input that is known to start with a length. */
    fun decodeLen(input: List<Byte>): Pair<Int, List<Byte>> {
        return requireNotNull(decodeLenOrNull(input)) { "The input doesn't start with a length" }
    }

    /**
     * encodeLen ShortVec encodes [length].
     *
     * @param length - the length
     * @return - returns ShortVec encoded length
     */
    fun encodeLen(length: Int): List<Byte> {
        val data = mutableListOf<Byte>()
        var remaining = length

        while (true) {
            var byte = (remaining and 0x7f).toByte()
            remaining = remaining shr 7

            if (remaining == 0) {
                data.add(byte)
                return data
            }

            byte = (byte.toInt() or 0x80).toByte()
            data.add(byte)
        }
    }

    /**
     * encodeLen ShortVec encodes [list].
     *
     * @param list - the input list
     * @return - returns ShortVec encoded list
     */
    fun encodeList(list: List<List<Byte>>): List<Byte> {
        val container = encodeLen(list.size).toMutableList()
        list.forEach { container.addAll(it) }
        return container
    }

    /**
     * encodeLen ShortVec encodes [list].
     *
     * @param list - the input list
     * @return - returns ShortVec encoded list
     */
    fun encode(list: List<Byte>): List<Byte> {
        val container = encodeLen(list.size).toMutableList()
        container.addAll(list)
        return container
    }
}
