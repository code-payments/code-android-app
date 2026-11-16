package com.flipcash.sdk

import com.flipcash.client.ChatMessage
import com.flipcash.client.EmojiReaction
import com.flipcash.client.Id
import com.flipcash.client.ReactionSummary
import com.flipcash.client.ReactionUpdate
import com.flipcash.client.Reactor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class BoostTrackerTest {

    private val chat = "c1"
    private val alice = Id(byteArrayOf(1))
    private val bob = Id(byteArrayOf(2))
    private val at = Instant.fromEpochSeconds(1_700_000_000)

    private fun boosted(messageId: Long, actor: Id, actorTotal: Long, emoji: String = "🔥") =
        ReactionUpdate(messageId, emoji, actor, ReactionUpdate.Action.BOOSTED, 1, 1, at, actorTotal, actorTotal)

    private fun reactor(id: Id, cents: Long) = Reactor(id, at, 1, cents)

    private fun message(id: Long, vararg reactions: EmojiReaction) = ChatMessage(
        messageId = id,
        senderId = bob,
        content = emptyList(),
        timestamp = at,
        unreadSeq = 0,
        lastEditedTs = null,
        eventSequence = 0,
        reactions = if (reactions.isEmpty()) null else ReactionSummary(id, reactions.toList()),
        redacted = false,
    )

    private fun reaction(count: Long, vararg sample: Reactor, emoji: String = "🔥") =
        EmojiReaction(emoji, count, null, sample.toList(), 1, sample.sumOf { it.boostCents })

    @Test
    fun aBoostOnAMessageNeverSeenIsNotReported() {
        val tracker = BoostTracker()
        // Alice's total is $1.00, but nothing says what it was before: the amount is unknown.
        assertNull(tracker.boosted(chat, boosted(7, alice, 100)))
        // Once recorded, her next boost is measured from it.
        assertEquals(50L to 150L, tracker.boosted(chat, boosted(7, alice, 150)))
    }

    @Test
    fun aMessageTheBotPostedStartsAtZero() {
        val tracker = BoostTracker()
        tracker.posted(chat, 7)
        assertEquals(100L to 100L, tracker.boosted(chat, boosted(7, alice, 100)))
        assertEquals(25L to 125L, tracker.boosted(chat, boosted(7, alice, 125)))
    }

    @Test
    fun aReplayedOrLowerTotalIsDropped() {
        val tracker = BoostTracker()
        tracker.posted(chat, 7)
        assertEquals(100L to 100L, tracker.boosted(chat, boosted(7, alice, 100)))
        assertNull(tracker.boosted(chat, boosted(7, alice, 100)))
        assertNull(tracker.boosted(chat, boosted(7, alice, 60)))
        // A lower total doesn't lower the known one, so the next real boost is measured from $1.00.
        assertEquals(20L to 120L, tracker.boosted(chat, boosted(7, alice, 120)))
    }

    @Test
    fun aMessageSeenWithNoReactionsStartsAtZero() {
        val tracker = BoostTracker()
        tracker.seen(chat, message(7))
        assertEquals(100L to 100L, tracker.boosted(chat, boosted(7, alice, 100)))
    }

    @Test
    fun aSummaryGivesTotalsForTheReactorsItLists() {
        val tracker = BoostTracker()
        // Two reactors, one sampled: Alice's total is known, Bob's is not.
        tracker.seen(chat, message(7, reaction(2, reactor(alice, 40))))
        assertEquals(60L to 100L, tracker.boosted(chat, boosted(7, alice, 100)))
        assertNull(tracker.boosted(chat, boosted(7, bob, 100)))
    }

    @Test
    fun aCompleteSummaryMeansAnUnlistedActorHasPaidNothing() {
        val tracker = BoostTracker()
        tracker.seen(chat, message(7, reaction(1, reactor(alice, 40))))
        assertEquals(30L to 30L, tracker.boosted(chat, boosted(7, bob, 30)))
        // The list is complete only for that emoji.
        assertNull(tracker.boosted(chat, boosted(7, bob, 30, emoji = "💸")))
    }

    @Test
    fun aResetForgetsEverythingAndHandsBackTheBotsMessagesToReseed() {
        val tracker = BoostTracker()
        tracker.posted(chat, 7)
        tracker.seen(chat, message(8))
        assertEquals(100L to 100L, tracker.boosted(chat, boosted(7, alice, 100)))

        val reseed = tracker.reset()
        assertEquals(listOf(Triple(chat, 7L, setOf("🔥"))), reseed)
        // In the gap Alice may have boosted again, so until a reseed nothing is reported.
        assertNull(tracker.boosted(chat, boosted(7, alice, 300)))
        assertNull(tracker.boosted(chat, boosted(8, alice, 100)))
    }

    @Test
    fun aReseedSetsTotalsAndCompletesTheEmoji() {
        val tracker = BoostTracker()
        tracker.posted(chat, 7)
        tracker.boosted(chat, boosted(7, alice, 100))
        tracker.reset()
        tracker.reseed(chat, 7, "🔥", listOf(reactor(alice, 250)))
        assertEquals(50L to 300L, tracker.boosted(chat, boosted(7, alice, 300)))
        // Bob isn't in the full reactor list, so he had paid nothing.
        assertEquals(10L to 10L, tracker.boosted(chat, boosted(7, bob, 10)))
    }

    @Test
    fun aReseedForAMessageNoLongerTrackedIsIgnored() {
        val tracker = BoostTracker()
        tracker.reseed(chat, 99, "🔥", listOf(reactor(alice, 0)))
        assertNull(tracker.boosted(chat, boosted(99, alice, 100)))
    }

    @Test
    fun theOldestMessageIsForgottenPastTheLimit() {
        val tracker = BoostTracker(maxMessages = 2)
        tracker.posted(chat, 1)
        tracker.posted(chat, 2)
        tracker.posted(chat, 3)
        assertNull(tracker.boosted(chat, boosted(1, alice, 100)))
        assertEquals(100L to 100L, tracker.boosted(chat, boosted(3, alice, 100)))
    }

    @Test
    fun chatsAreTrackedApart() {
        val tracker = BoostTracker()
        tracker.posted("c1", 7)
        assertNull(tracker.boosted("c2", boosted(7, alice, 100)))
    }
}
