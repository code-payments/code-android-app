package com.flipcash.services.chat

import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals

/**
 * The bytes sealed for a request's text are the shared vectors' `plaintext`: a `PaymentRequestText`
 * proto with the title in field 1 and the description in field 2, left off the wire when empty.
 * Hex is copied from the `texts` cases of `payment_request_text.json` (canonical copy in the
 * orchestrator's `test-vectors/`). The real XChaCha20 side of those vectors runs in
 * `:libs:encryption:chat-cipher`'s device test; here [FakeChatCipher] keeps the plaintext as the
 * ciphertext's suffix, so what [GroupContentCrypto] handed to the cipher can be read back.
 */
class PaymentRequestTextPlaintextTest {

    private val chatId = ChatId(ByteArray(32) { 3 })
    private val creator: ID = List(16) { 1 }
    private val groupKey = ByteArray(32) { 5 }
    private val crypto = GroupContentCrypto(FakeChatCipher, GroupKeySource { Result.success(groupKey) })

    // Fake layout: one label byte, then group key, chat id and creator id, then the plaintext.
    private val headerSize = 1 + groupKey.size + chatId.bytes.size + creator.size

    private suspend fun sealedPlaintextHex(title: String, description: String): String {
        val sealed = crypto.sealPaymentRequestText(chatId, creator, title, description).getOrThrow()
        return sealed.ciphertext.copyOfRange(headerSize, sealed.ciphertext.size)
            .joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `a title with an empty description leaves the description off the wire`() = runTest {
        // "title only, empty description left off the wire"
        assertEquals("0a1053617475726461792052657175657374", sealedPlaintextHex("Saturday Request", ""))
    }

    @Test
    fun `a title and description are fields one and two`() = runTest {
        // "title and description"
        assertEquals(
            "0a09556265722072696465121d416972706f72742072756e2c2073706c697420666f757220776179732e",
            sealedPlaintextHex("Uber ride", "Airport run, split four ways."),
        )
    }

    @Test
    fun `a non-ASCII title is its UTF-8 bytes`() = runTest {
        // "non-ASCII title"
        assertEquals(
            "0a17436166c3a920e29895202620e5afbfe58fb820f09f8da3",
            sealedPlaintextHex("Café ☕ & 寿司 🍣", ""),
        )
    }
}
