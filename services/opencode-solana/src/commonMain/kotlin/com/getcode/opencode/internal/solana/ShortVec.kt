package com.getcode.opencode.internal.solana

import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.utils.DataSlice.tail

@InternalOpenCodeApi public object ShortVec {
    /** Solana lengths are 16-bit, which takes three groups of 7 bits. */
    private const val MAX_LEN_BYTES = 3

    /**
     * decodeLen decodes a ShortVec encoded length from the [input].
     *
     * @param input - the bytes the length is encoded in
     * @return - returns the decoded length of the ShortVec and Offset
     * @throws IllegalArgumentException if the input ends mid-length, or the length runs past [MAX_LEN_BYTES]
     */
    private fun decodeLen(input: ByteArray): Pair<Int, Int> {
        var offset = 0
        var value = 0

        while (true) {
            require(offset < input.size) { "The input ends inside a length" }
            require(offset < MAX_LEN_BYTES) { "A length takes at most $MAX_LEN_BYTES bytes" }
            val byte = input[offset].toInt()

            value = value or (byte and 0x7f shl (offset * 7))
            offset++

            if ((byte and 0x80) == 0) {
                break
            }
        }

        return Pair(value, offset)
    }

    /**
     * decodeLen decodes a ShortVec encoded length from the [input].
     *
     * @param input - the input list that the length is encoded in
     * @return - returns the decoded length of the ShortVec and the bytes after it
     * @throws IllegalArgumentException if the input ends mid-length, or the length is too long
     */
    fun decodeLen(input: List<Byte>): Pair<Int, List<Byte>> {
        val l = decodeLen(input.toByteArray())
        return Pair(l.first, input.tail(l.second))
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
