package com.flipcash.app.messenger.internal.screens.profile

import android.content.res.Resources
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.flipcash.app.messenger.internal.RuleCurrency
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.SampledChatter
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** The public group profile's words, pulse and requirement tiles; iOS's `PublicGroupCopyTests`. */
@RunWith(RobolectricTestRunner::class)
class PublicGroupCopyTest {

    private val resources: Resources = ApplicationProvider.getApplicationContext<Context>().resources
    private val now = Instant.fromEpochSeconds(1_800_000_000)

    // Summary and pulse words

    @Test
    fun `the summary counts members once known`() {
        assertEquals("Public group", PublicGroupCopy.summary(resources, null))
        assertEquals("Public group", PublicGroupCopy.summary(resources, 0))
        assertEquals("Public group · 1 member", PublicGroupCopy.summary(resources, 1))
        assertEquals("Public group · 22 members", PublicGroupCopy.summary(resources, 22))
    }

    @Test
    fun `the headline counts this week's chatters, or reads quiet`() {
        assertEquals("Quiet this week", PublicGroupCopy.chatting(resources, 0))
        assertEquals("1 chatting this week", PublicGroupCopy.chatting(resources, 1))
        assertEquals("6 chatting this week", PublicGroupCopy.chatting(resources, 6))
    }

    @Test
    fun `a message's age rounds down to its largest whole unit`() {
        assertEquals(MessageAge.JustNow, MessageAge.of(now - 59.seconds, now))
        assertEquals(MessageAge.JustNow, MessageAge.of(now + 5.minutes, now))
        assertEquals(MessageAge.Minutes(1), MessageAge.of(now - 60.seconds, now))
        assertEquals(MessageAge.Minutes(59), MessageAge.of(now - 59.minutes - 59.seconds, now))
        assertEquals(MessageAge.Hours(1), MessageAge.of(now - 1.hours, now))
        assertEquals(MessageAge.Hours(23), MessageAge.of(now - 1.days + 1.seconds, now))
        assertEquals(MessageAge.Days(1), MessageAge.of(now - 1.days, now))
        assertEquals(MessageAge.Days(12), MessageAge.of(now - 12.days - 3.hours, now))
    }

    @Test
    fun `an age reads short under a day and in words from a day`() {
        assertEquals("just now", PublicGroupCopy.lastMessage(resources, MessageAge.JustNow))
        assertEquals("2m ago", PublicGroupCopy.lastMessage(resources, MessageAge.Minutes(2)))
        assertEquals("3h ago", PublicGroupCopy.lastMessage(resources, MessageAge.Hours(3)))
        assertEquals("1 day ago", PublicGroupCopy.lastMessage(resources, MessageAge.Days(1)))
        assertEquals("12 days ago", PublicGroupCopy.lastMessage(resources, MessageAge.Days(12)))
    }

    @Test
    fun `the meta line leaves out whichever part isn't known`() {
        val twoMinutes = now - 2.minutes
        assertEquals("Last message 2m ago · 22 members", PublicGroupCopy.pulseMeta(resources, twoMinutes, 22, now))
        assertEquals("Last message 2m ago", PublicGroupCopy.pulseMeta(resources, twoMinutes, null, now))
        assertEquals("22 members", PublicGroupCopy.pulseMeta(resources, null, 22, now))
        assertNull(PublicGroupCopy.pulseMeta(resources, null, 0, now))
    }

    @Test
    fun `each purpose has its caption`() {
        assertEquals("to join and chat", PublicGroupCopy.caption(resources, PublicGroupRequirementTile.Purpose.JoinAndChat))
        assertEquals("to join", PublicGroupCopy.caption(resources, PublicGroupRequirementTile.Purpose.Join))
        assertEquals("to chat", PublicGroupCopy.caption(resources, PublicGroupRequirementTile.Purpose.Chat))
    }

    // Pulse

    private fun chatter(name: String, ago: kotlin.time.Duration?, isCreator: Boolean = false) = SampledChatter(
        userProfile = UserProfile(displayName = name, socialAccounts = emptyList(), phoneNumber = null, email = null),
        lastSentAt = ago?.let { now - it },
        isCreator = isCreator,
    )

    @Test
    fun `the pulse counts the week's senders, newest first, and keeps the last message outside it`() {
        val chatters = listOf(
            chatter("Host", null, isCreator = true),
            chatter("Old", 8.days),
            chatter("B", 3.hours),
            chatter("A", 2.minutes),
            chatter("Edge", 7.days),
        )
        val pulse = PublicGroupPulse.of(chatters, now)
        assertEquals(listOf("A", "B", "Edge"), pulse.faces.map { it.userProfile.displayName })
        assertEquals(3, pulse.chattingCount)
        assertEquals(0, pulse.overflow)
        assertEquals(now - 2.minutes, pulse.lastMessageAt)

        val quiet = PublicGroupPulse.of(listOf(chatter("Old", 9.days)), now)
        assertEquals(0, quiet.chattingCount)
        assertEquals(now - 9.days, quiet.lastMessageAt)
    }

    @Test
    fun `the facepile shows five and counts the rest`() {
        val pulse = PublicGroupPulse.of((1..8).map { chatter("C$it", it.minutes) }, now)
        assertEquals(listOf("C1", "C2", "C3", "C4", "C5"), pulse.faces.map { it.userProfile.displayName })
        assertEquals(8, pulse.chattingCount)
        assertEquals(3, pulse.overflow)
    }

    // Requirement tiles

    private fun mint(seed: Byte) = Mint(ByteArray(32) { seed }.toList())

    private fun minimum(dollars: Double, vararg mints: PublicKey, currency: CurrencyCode = CurrencyCode.USD) =
        ChatRuleRequirement.MinimumBalance(Fiat(dollars, currency), mints.toList())

    @Test
    fun `equal rules collapse to one tile, compared on the rules themselves`() {
        val rule = minimum(10.0, mint(1))
        assertEquals(
            listOf(PublicGroupRequirementTile(PublicGroupRequirementTile.Purpose.JoinAndChat, rule)),
            PublicGroupRequirementTile.tiles(GroupBalanceRequirements(rule, minimum(10.0, mint(1)))),
        )
    }

    @Test
    fun `different rules get a tile each, join first`() {
        val join = minimum(10.0, mint(1))
        for (chat in listOf(minimum(25.0, mint(1)), minimum(10.0, mint(2)), minimum(10.0, mint(1), currency = CurrencyCode.CAD))) {
            assertEquals(
                listOf(PublicGroupRequirementTile.Purpose.Join, PublicGroupRequirementTile.Purpose.Chat),
                PublicGroupRequirementTile.tiles(GroupBalanceRequirements(join, chat)).map { it.purpose },
            )
        }
    }

    @Test
    fun `a lone rule is one tile for its purpose, and none is no tiles`() {
        assertEquals(
            listOf(PublicGroupRequirementTile.Purpose.Chat),
            PublicGroupRequirementTile.tiles(GroupBalanceRequirements(null, minimum(5.0))).map { it.purpose },
        )
        assertEquals(
            listOf(PublicGroupRequirementTile.Purpose.Join),
            PublicGroupRequirementTile.tiles(GroupBalanceRequirements(minimum(5.0), null)).map { it.purpose },
        )
        assertEquals(emptyList(), PublicGroupRequirementTile.tiles(GroupBalanceRequirements(null, null)))
    }

    @Test
    fun `a tile names a token but never the dollar token or an any-holding rule`() {
        val tokens = mapOf(mint(1).bytes to RuleCurrency(name = "Jeffy", isReserve = false, imageUrl = "logo"))
        val purpose = PublicGroupRequirementTile.Purpose.Join

        assertEquals(PublicGroupToken(mint(1), "Jeffy", "logo"), PublicGroupRequirementTile(purpose, minimum(5.0, mint(1))).token(tokens))
        assertEquals(mint(2), PublicGroupRequirementTile(purpose, minimum(5.0, mint(2))).mintNeedingName)
        assertNull(PublicGroupRequirementTile(purpose, minimum(5.0, mint(2))).token(tokens))
        assertNull(PublicGroupRequirementTile(purpose, minimum(5.0, Mint.usdf)).mintNeedingName)
        assertNull(PublicGroupRequirementTile(purpose, minimum(5.0)).mintNeedingName)
    }
}
