package com.flipcash.shared.chat

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.Split
import com.getcode.opencode.model.financial.CurrencyCode
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * The sealed title's placeholder is sized from the ciphertext alone. The lengths are the
 * `texts` cases of `payment_request_text.json` (canonical copy in the orchestrator's
 * `test-vectors/`, app copy in `:libs:encryption:chat-cipher`'s test resources).
 */
class SealedTitleTest {

    private fun sealed(ciphertextBytes: Int) = PaymentRequest(
        id = List(16) { 9 },
        creator = List(16) { 1 },
        createdAt = Instant.fromEpochSeconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = 1,
        kind = PaymentRequest.Kind.GroupSplit(
            chatId = ChatId(ByteArray(32) { 3 }),
            split = Split(
                PaymentRequestText.Encrypted(PaymentRequestText.SCHEME_CHAT_KEY_XCHACHA20POLY1305, ByteArray(24), ByteArray(ciphertextBytes)),
                CurrencyCode.USD,
                Instant.fromEpochSeconds(1_000),
                emptyList(),
            ),
        ),
    )

    private fun lengthFor(ciphertextBytes: Int) = SealedTitle.placeholderFor(sealed(ciphertextBytes))!!.length

    @Test
    fun `a title that fits one line is as long as its bytes`() {
        // "title only": "Saturday Request", 16 bytes, 34 sealed.
        assertEquals(16, lengthFor(34))
    }

    @Test
    fun `a multi-byte title that could still fit one line is one line long`() {
        // "non-ASCII title": 23 bytes, 41 sealed.
        assertEquals(SealedTitle.ONE_LINE_PLACEHOLDER_LENGTH, lengthFor(41))
        // The most bytes a one-line title can take is still one line.
        assertEquals(SealedTitle.ONE_LINE_PLACEHOLDER_LENGTH, lengthFor(SealedTitle.ONE_LINE_TEXT_BYTES + 2 + 16))
    }

    @Test
    fun `text past a full line is as long as its bytes`() {
        // "title and description": 9-byte title and 29-byte description, 42 bytes of fields, 58
        // sealed. Only the title field's header is known to subtract, so the description's two
        // header bytes count toward the length, as on iOS.
        assertEquals(40, lengthFor(58))
        assertEquals(SealedTitle.ONE_LINE_TEXT_BYTES + 1, lengthFor(SealedTitle.ONE_LINE_TEXT_BYTES + 1 + 2 + 16))
    }

    @Test
    fun `the longest text is capped`() {
        // "maximum lengths": 100-character title, 500-character description, 621 sealed.
        assertEquals(100, lengthFor(621))
    }

    @Test
    fun `an empty sealed title still draws a placeholder`() {
        assertEquals(1, lengthFor(16 + 2))
    }

    @Test
    fun `placeholders are five-letter words that never end in a space`() {
        assertEquals("xxxxxx", SealedTitle.placeholder(6))
        assertEquals("xxxxx xxxxx x", SealedTitle.placeholder(13))
        assertEquals("xxxxx xxxxx xxxxx xxxxx", SealedTitle.placeholder(23))
        (1..100).forEach { assertEquals(it, SealedTitle.placeholder(it).length) }
    }

    @Test
    fun `text that isn't sealed has no placeholder`() {
        val plain = sealed(34).let { it.copy(kind = (it.kind as PaymentRequest.Kind.GroupSplit).let { k -> k.copy(split = k.split.copy(text = PaymentRequestText.Plain("Dinner", ""))) }) }
        assertNull(SealedTitle.placeholderFor(plain))
    }
}
