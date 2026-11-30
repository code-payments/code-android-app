package com.flipcash.shared.chat.internal

import com.flipcash.app.persistence.converters.MessagePointerSerialized
import com.flipcash.app.persistence.converters.mergePointer
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.shared.chat.testing.JSONObject
import com.flipcash.shared.chat.testing.readFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * `test-vectors/unread_count.json`, read in place through this module's test resources. It is a
 * verbatim copy of the orchestrator's fixture (flipcash-client-orchestrator#143), which iOS runs
 * too, so both apps show the same count. A failure here is either a real regression or a
 * cross-platform decision that has to be made in that fixture and re-synced to both platforms,
 * never a local edit.
 *
 * `count` runs [unreadRule] and [countUnread], the core of the chat list's count; the Android-only
 * layers around it ([unreadCount]'s own-message and group guards, [UnreadBasis]) are not in the
 * fixture. `merge` runs [mergePointer], the rule the feed write and a local advance both apply to
 * the stored pointer.
 */
class UnreadCountVectorsTest {

    @Test
    fun `count vectors match the unread count fixture`() {
        val vectors = fixture().getJSONArray("count")
        assertTrue(vectors.length() > 0, "unread_count.json loaded no count vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val name = vector.getString("name")
            val latest = vector.getJSONObject("latest")
            val pointer = if (vector.isNull("pointer")) null else readPointer(vector.getJSONObject("pointer"))
            val expected = vector.getJSONObject("expected")

            val lookups = mutableListOf<Long>()
            val count = countUnread(
                latestId = latest.getLong("id"),
                latestUnreadSeq = latest.getLong("unreadSeq"),
                pointer = pointer,
            ) { messageId ->
                lookups += messageId
                if (vector.has("fetchedUnreadSeq")) vector.getLong("fetchedUnreadSeq") else null
            }

            assertEquals(expected.getLong("count"), count, name)
            assertEquals(RULES.getValue(expected.getInt("rule")), unreadRule(latest.getLong("id"), pointer), name)
            val fetched = if (expected.getBoolean("fetch")) listOfNotNull(pointer?.value) else emptyList()
            assertEquals(fetched, lookups, "$name: lookups")
        }
    }

    @Test
    fun `merge vectors match the unread count fixture`() {
        val vectors = fixture().getJSONArray("merge")
        assertTrue(vectors.length() > 0, "unread_count.json loaded no merge vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val name = vector.getString("name")
            val held = if (vector.isNull("held")) null else readStored(vector.getJSONObject("held"))
            // A `local` copy is the pointer a local advance writes: the message's id and its stamp,
            // merged by the same rule as the server's copy.
            val copy = readStored(vector.getJSONObject("copy"))

            assertEquals(readStored(vector.getJSONObject("expected")), mergePointer(held, copy), name)
        }
    }

    private fun readPointer(json: JSONObject) = MessagePointer(
        type = PointerType.READ,
        userId = SELF,
        value = json.getLong("value"),
        timestamp = Instant.fromEpochSeconds(0),
        unreadSeq = json.optStamp(),
    )

    private fun readStored(json: JSONObject) = MessagePointerSerialized(
        type = PointerType.READ.name,
        userIdHex = SELF_HEX,
        value = json.getLong("value"),
        unreadSeq = json.optStamp(),
    )

    // Absent is not 0: the fixture's "real 0" cases tell them apart.
    private fun JSONObject.optStamp(): Long? = if (has("unreadSeq")) getLong("unreadSeq") else null

    private fun fixture(): JSONObject = JSONObject(readFixture("unread_count.json"))

    private companion object {
        val SELF = listOf<Byte>(1, 2, 3)
        const val SELF_HEX = "010203"

        // The fixture numbers the rules in the order they are tried.
        val RULES = mapOf(
            1 to UnreadRule.NoPointer,
            2 to UnreadRule.PointerAtLatest,
            3 to UnreadRule.PointerStamp,
            4 to UnreadRule.LookedUpStamp,
        )
    }
}
