package com.flipcash.shared.chat.internal

import com.flipcash.shared.chat.ChatMessageCall
import com.flipcash.shared.chat.ChatSyncTrigger
import com.flipcash.shared.chat.planChatSync
import com.flipcash.shared.chat.testing.JSONObject
import com.flipcash.shared.chat.testing.readFixture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `test-vectors/chat_open_sync.json`, read in place through this module's test resources. It is a
 * verbatim copy of the orchestrator's fixture (flipcash-client-orchestrator#147), which iOS runs
 * too, so both apps make the same calls when a chat opens. A failure here is either a real
 * regression or a cross-platform decision that has to be made in that fixture and re-synced to
 * both platforms, never a local edit.
 *
 * `sync` runs [planChatSync], the rule the coordinator applies for the chat on screen. `seat` runs
 * [seatNewestPage], the rule a newest page's write applies before it moves the cursor. `lowerBound`
 * runs [storedNewestBelowPage], which picks the stored row the seat may anchor a gap on.
 */
class ChatOpenSyncVectorsTest {

    @Test
    fun `sync vectors match the chat open sync fixture`() {
        val vectors = fixture().getJSONArray("sync")
        assertTrue(vectors.length() > 0, "chat_open_sync.json loaded no sync vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val name = vector.getString("name")
            val expected = vector.getJSONObject("expected")

            val plan = planChatSync(
                trigger = TRIGGERS.getValue(vector.getString("trigger")),
                cursor = vector.getLong("cursor"),
                feedHead = if (vector.isNull("feedHead")) null else vector.getLong("feedHead"),
            )

            val call = when (expected.getString("call")) {
                "newestPage" -> ChatMessageCall.NewestPage
                "delta" -> ChatMessageCall.Delta(after = expected.getLong("deltaAfter"))
                "none" -> ChatMessageCall.None
                else -> error("$name: unknown call ${expected.getString("call")}")
            }
            assertEquals(call, plan.call, name)
            assertEquals(expected.getBoolean("refreshReactions"), plan.refreshReactions, "$name: reactions")
        }
    }

    @Test
    fun `seat vectors match the chat open sync fixture`() {
        val vectors = fixture().getJSONArray("seat")
        assertTrue(vectors.length() > 0, "chat_open_sync.json loaded no seat vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val name = vector.getString("name")
            val expected = vector.getJSONObject("expected")

            val seat = seatNewestPage(
                storedNewest = if (vector.isNull("storedNewest")) null else vector.getLong("storedNewest"),
                pageOldest = vector.getLong("pageOldest"),
                pageNewest = vector.getLong("pageNewest"),
                cursor = vector.getLong("cursor"),
            )

            val gap = if (expected.isNull("gap")) {
                null
            } else {
                val json = expected.getJSONObject("gap")
                HistoryGap(after = json.getLong("after"), before = json.getLong("before"))
            }
            assertEquals(gap, seat.gap, "$name: gap")
            assertEquals(expected.getLong("cursor"), seat.cursor, "$name: cursor")
        }
    }

    @Test
    fun `lower bound vectors match the chat open sync fixture`() {
        val vectors = fixture().getJSONArray("lowerBound")
        assertTrue(vectors.length() > 0, "chat_open_sync.json loaded no lowerBound vectors")

        for (i in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(i)
            val name = vector.getString("name")
            val expected = vector.getJSONObject("expected")
            val rows = vector.getJSONArray("rows").let { json ->
                (0 until json.length()).map { j ->
                    val row = json.getJSONObject(j)
                    StoredRow(id = row.getLong("id"), eventSequence = row.getLong("eventSequence"))
                }
            }
            val heldCursor = vector.getLong("heldCursor")
            val pageOldest = vector.getLong("pageOldest")

            val storedNewest = storedNewestBelowPage(rows, heldCursor, pageOldest)
            val expectedStoredNewest = if (expected.isNull("storedNewest")) null else expected.getLong("storedNewest")
            assertEquals(expectedStoredNewest, storedNewest, "$name: storedNewest")

            // The DAO hands over two rows, not the whole transcript: the newest vouched row below the
            // page and the newest row of any kind below it. Both inputs have to land on one answer.
            val narrowed = listOfNotNull(
                rows.filter { it.id in 1 until pageOldest && it.eventSequence in 1..heldCursor }.maxByOrNull { it.id },
                rows.filter { it.id in 1 until pageOldest }.maxByOrNull { it.id },
            )
            assertEquals(storedNewest, storedNewestBelowPage(narrowed, heldCursor, pageOldest), "$name: narrowed")

            val seat = seatNewestPage(storedNewest, pageOldest, pageNewest = pageOldest, cursor = heldCursor)
            val gap = if (expected.isNull("gap")) {
                null
            } else {
                val json = expected.getJSONObject("gap")
                HistoryGap(after = json.getLong("after"), before = json.getLong("before"))
            }
            assertEquals(gap, seat.gap, "$name: gap")
        }
    }

    private fun fixture(): JSONObject = JSONObject(readFixture("chat_open_sync.json"))

    private companion object {
        val TRIGGERS = mapOf(
            "open" to ChatSyncTrigger.Open,
            "resume" to ChatSyncTrigger.Resume,
            "reconnect" to ChatSyncTrigger.Reconnect,
        )
    }
}
