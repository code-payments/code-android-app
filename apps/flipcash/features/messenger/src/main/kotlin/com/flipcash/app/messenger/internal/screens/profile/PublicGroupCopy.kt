package com.flipcash.app.messenger.internal.screens.profile

import android.content.res.Resources
import com.flipcash.app.messenger.internal.RuleCurrency
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.SampledChatter
import com.getcode.solana.keys.Mint
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The words the public group profile shows; iOS's `PublicGroupCopy`. */
internal object PublicGroupCopy {

    /** The line under the group's name: "Public group · 22 members", or "Public group" before the count is known. */
    fun summary(resources: Resources, memberCount: Long?): String {
        if (memberCount == null || memberCount <= 0) return resources.getString(R.string.subtitle_publicGroup)
        return resources.getString(R.string.subtitle_publicGroupMembers, memberCountText(resources, memberCount))
    }

    /** The pulse card's headline: "6 chatting this week", or "Quiet this week" when nobody is. */
    fun chatting(resources: Resources, count: Int): String =
        if (count > 0) {
            resources.getQuantityString(R.plurals.title_publicGroupChattingThisWeek, count, count)
        } else {
            resources.getString(R.string.title_publicGroupQuietThisWeek)
        }

    /** How long ago the last message was: "just now", "2m ago", "3h ago", "1 day ago" or "12 days ago". */
    fun lastMessage(resources: Resources, age: MessageAge): String = when (age) {
        MessageAge.JustNow -> resources.getString(R.string.label_publicGroupJustNow)
        is MessageAge.Minutes -> resources.getString(R.string.label_publicGroupMinutesAgo, age.count)
        is MessageAge.Hours -> resources.getString(R.string.label_publicGroupHoursAgo, age.count)
        is MessageAge.Days -> resources.getQuantityString(R.plurals.label_publicGroupDaysAgo, age.count, age.count)
    }

    /**
     * The pulse card's meta line: "Last message 2m ago · 22 members", leaving out whichever part
     * isn't known, and null when neither is.
     */
    fun pulseMeta(resources: Resources, lastMessageAt: Instant?, memberCount: Long?, now: Instant): String? {
        val last = lastMessageAt?.let {
            resources.getString(R.string.label_publicGroupLastMessage, lastMessage(resources, MessageAge.of(it, now)))
        }
        val members = memberCount?.takeIf { it > 0 }?.let { memberCountText(resources, it) }
        return when {
            last != null && members != null -> resources.getString(R.string.label_publicGroupPulseMeta, last, members)
            else -> last ?: members
        }
    }

    /** The caption under a requirement's amount: "to join and chat", "to join" or "to chat". */
    fun caption(resources: Resources, purpose: PublicGroupRequirementTile.Purpose): String = resources.getString(
        when (purpose) {
            PublicGroupRequirementTile.Purpose.JoinAndChat -> R.string.label_publicGroupToJoinAndChat
            PublicGroupRequirementTile.Purpose.Join -> R.string.label_publicGroupToJoin
            PublicGroupRequirementTile.Purpose.Chat -> R.string.label_publicGroupToChat
        }
    )

    private fun memberCountText(resources: Resources, count: Long): String =
        resources.getQuantityString(R.plurals.subtitle_memberCount, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), count.toString())
}

/** How long ago a message was sent, as the pulse card words it. */
internal sealed interface MessageAge {
    data object JustNow : MessageAge
    data class Minutes(val count: Int) : MessageAge
    data class Hours(val count: Int) : MessageAge
    data class Days(val count: Int) : MessageAge

    companion object {
        /** The age of a message sent [at], as of [now]; a time in the future reads as just now. */
        fun of(at: Instant, now: Instant): MessageAge {
            val elapsed = (now - at).coerceAtLeast(Duration.ZERO)
            return when {
                elapsed < 1.minutes -> JustNow
                elapsed < 1.hours -> Minutes(elapsed.inWholeMinutes.toInt())
                elapsed < 1.days -> Hours(elapsed.inWholeHours.toInt())
                else -> Days(elapsed.inWholeDays.toInt())
            }
        }
    }
}

/**
 * What a public group's pulse card says about the last week of chat, read from the server's sample
 * of at most 100 chatters rather than the full roster, so a very busy group undercounts, as on iOS.
 */
internal data class PublicGroupPulse(
    /** The people who chatted this week, newest first, up to [FaceLimit]. */
    val faces: List<SampledChatter>,
    /** How many sampled chatters sent a message within the week. */
    val chattingCount: Int,
    /** When the most recent sampled message was sent, even if it falls outside the week. */
    val lastMessageAt: Instant?,
) {
    /** How many chatters the facepile doesn't show. */
    val overflow: Int
        get() = (chattingCount - faces.size).coerceAtLeast(0)

    companion object {
        /** The faces the card draws at most. */
        const val FaceLimit = 5

        /** How far back "this week" reaches. */
        val Window: Duration = 7.days

        /** The pulse of [chatters] as of [now]. */
        fun of(chatters: List<SampledChatter>, now: Instant): PublicGroupPulse {
            val cutoff = now - Window
            val recent = chatters
                .filter { (it.lastSentAt ?: return@filter false) >= cutoff }
                .sortedByDescending { it.lastSentAt }
            return PublicGroupPulse(
                faces = recent.take(FaceLimit),
                chattingCount = recent.size,
                lastMessageAt = chatters.mapNotNull { it.lastSentAt }.maxOrNull(),
            )
        }
    }
}

/** A token a requirement names, for the tile's "of ◉ Jeffy". */
internal data class PublicGroupToken(
    /** The token's mint, which opens its info page. */
    val mint: Mint,
    /** The token's display name. */
    val name: String,
    /** The token's logo, when it has one. */
    val imageUrl: String?,
)

/** One tile of the requirements card: the rule to hold and what it is for. */
internal data class PublicGroupRequirementTile(
    val purpose: Purpose,
    val rule: ChatRuleRequirement.MinimumBalance,
) {
    enum class Purpose { JoinAndChat, Join, Chat }

    /**
     * The token the rule names, or null for a dollar or any-holding rule, or one whose name
     * isn't known yet.
     */
    fun token(tokens: Map<List<Byte>, RuleCurrency>): PublicGroupToken? {
        val mint = mintNeedingName ?: return null
        val currency = tokens[mint.bytes] ?: return null
        return PublicGroupToken(mint = mint, name = currency.name, imageUrl = currency.imageUrl)
    }

    /** The token the tile names beside its amount, once known: any mint but the dollar token. */
    val mintNeedingName: Mint?
        get() = rule.mints.firstOrNull()?.let { Mint(it.bytes) }?.takeUnless { it == Mint.usdf }

    companion object {
        /**
         * The tiles for [requirements]: one reading "to join and chat" when both rules are the same
         * amount in the same tokens, else one per rule. Compared on the rules themselves, never on
         * how they format.
         */
        fun tiles(requirements: GroupBalanceRequirements): List<PublicGroupRequirementTile> {
            val join = requirements.join
            val chat = requirements.chat
            if (join != null && join == chat) return listOf(PublicGroupRequirementTile(Purpose.JoinAndChat, join))
            return listOfNotNull(
                join?.let { PublicGroupRequirementTile(Purpose.Join, it) },
                chat?.let { PublicGroupRequirementTile(Purpose.Chat, it) },
            )
        }
    }
}
