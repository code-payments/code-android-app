package com.flipcash.services.models.chat

import com.getcode.opencode.model.core.ID

/**
 * Parameters for starting a new chat. The variant selects the kind of chat created.
 *
 * Group chats (public or private) and DMs are creatable through StartChat. A DM can also be opened by resolving a
 * [ChatId], and then comes into existence on the server the first time a message is sent.
 */
sealed interface StartChatParameters {
    /** Parameters for creating a group chat. */
    data class Group(
        /** Title for the chat. */
        val title: String,
        /** Description for the chat, up to 160 characters. Optional; null or empty sets none. */
        val description: String? = null,
        /** The blob holding the ORIGINAL picture the caller uploaded. Optional. */
        val picture: BlobId? = null,
        /**
         * Participation requirements for the chat. Optional; if not set, the chat has no
         * participation requirements. The caller must satisfy the rules for the chat to start.
         */
        val rules: ChatRules? = null,
        /** The blob holding the ORIGINAL cover picture. Optional; must be owned by the caller and READY. */
        val coverPicture: BlobId? = null,
    ) : StartChatParameters

    /**
     * Parameters for creating a private group: the creator admits each member from a lobby and
     * messages are end-to-end encrypted. Creation is two steps: after StartChat returns, the
     * caller generates the chat key and stores its own envelope with `setKeyEnvelope`, retrying
     * until it succeeds. Until then the group has no key and nothing can happen in it. A private
     * group has no rules.
     */
    data class PrivateGroup(
        /** Title for the chat. */
        val title: String,
        /** Description for the chat, up to 160 characters. Optional; null or empty sets none. */
        val description: String? = null,
        /** The blob holding the ORIGINAL picture the caller uploaded. Optional. */
        val picture: BlobId? = null,
        /** The blob holding the ORIGINAL cover picture. Optional; must be owned by the caller and READY. */
        val coverPicture: BlobId? = null,
    ) : StartChatParameters

    /**
     * Parameters for starting a DM with [recipient]. The DM is free of the tip fee when [rosterProof] is a
     * private group both the caller and [recipient] belong to; otherwise the server answers DENIED. A DM
     * opened this way never offers a payment return.
     */
    data class Dm(
        /** The user to message. */
        val recipient: ID,
        /** The private group both users belong to, as proof the DM may start free of the tip fee. */
        val rosterProof: ChatId,
    ) : StartChatParameters
}
