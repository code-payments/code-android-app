package com.flipcash.services.internal.network.extensions

import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel
import com.flipcash.services.models.chat.ClientMessageId
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** `Message.client_message_id` and `Pointer.unread_seq` reaching the domain models, absence kept as null. */
class MessageAndPointerFieldMappingTest {

    private fun message(configure: MessagingModel.Message.Builder.() -> Unit = {}) =
        MessagingModel.Message.newBuilder()
            .setMessageId(MessagingModel.MessageId.newBuilder().setValue(7))
            .apply(configure)
            .build()

    private fun pointer(configure: MessagingModel.Pointer.Builder.() -> Unit = {}) =
        MessagingModel.Pointer.newBuilder()
            .setType(MessagingModel.Pointer.Type.READ)
            .setUserId(Common.UserId.newBuilder().setValue(ByteString.copyFrom(ByteArray(16) { 1 })))
            .setValue(MessagingModel.MessageId.newBuilder().setValue(41))
            .setTs(Timestamp.newBuilder().setSeconds(1_762_000_000))
            .apply(configure)
            .build()

    // region client_message_id

    @Test
    fun `an unset client_message_id maps to null`() {
        assertNull(message().toChatMessage().clientMessageId)
    }

    @Test
    fun `a set client_message_id maps to its bytes`() {
        val bytes = ByteArray(16) { (0x90 + it).toByte() }

        val mapped = message {
            setClientMessageId(MessagingModel.ClientMessageId.newBuilder().setValue(ByteString.copyFrom(bytes)))
        }.toChatMessage()

        assertEquals(ClientMessageId(bytes), mapped.clientMessageId)
    }

    @Test
    fun `client_message_id does not touch the local pending send id`() {
        val mapped = message {
            setClientMessageId(MessagingModel.ClientMessageId.newBuilder().setValue(ByteString.copyFrom(ByteArray(16))))
        }.toChatMessage()

        assertNull(mapped.pendingClientIdHex)
    }

    // endregion

    // region unread_seq

    @Test
    fun `an absent unread_seq maps to null`() {
        assertNull(pointer().toPointer().unreadSeq)
    }

    @Test
    fun `an unread_seq of 0 maps to 0, not null`() {
        // The default instance has presence set and value 0.
        val mapped = pointer { setUnreadSeq(MessagingModel.UnreadSequence.getDefaultInstance()) }.toPointer()

        assertEquals(0L, mapped.unreadSeq)
    }

    @Test
    fun `a set unread_seq maps to its value`() {
        val mapped = pointer { setUnreadSeq(MessagingModel.UnreadSequence.newBuilder().setValue(12)) }.toPointer()

        assertEquals(12L, mapped.unreadSeq)
        assertEquals(41L, mapped.value)
    }

    // endregion
}
