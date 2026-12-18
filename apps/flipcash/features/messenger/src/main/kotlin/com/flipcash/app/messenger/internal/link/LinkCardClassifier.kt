package com.flipcash.app.messenger.internal.link

import android.net.Uri
import androidx.core.net.toUri
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.GroupInviteSource
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.links.FIRST_PARTY_HOSTS
import com.flipcash.app.core.navigation.DeeplinkType
import com.flipcash.app.router.Router
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.chat.ui.DetectedUrl
import dev.theolm.rinku.DeepLink
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject

/**
 * Which link in a message, if any, becomes a card.
 *
 * Three gates, in this order.
 *
 * **Unwrap.** `jump.flipcash.com` carries the real link percent-encoded in `#source=`. It is
 * unwrapped here, before anything else looks at the host, because the redirector's own host says
 * nothing about where the link goes.
 *
 * **Host.** [CARD_HOSTS] is checked on an exact match, against the unwrapped URL.
 * [Router.classify] matches on path alone — deliberately, since every URL it normally sees
 * arrived through an `autoVerify` intent filter — so on its own it would classify
 * `send.flipcash.com.evil.com/c/#/e=…` as a cash link. Message text has passed no such gate.
 * `AppRouter` is not widened for this: its own rules are right for routing, and a chat-rendering
 * problem should not change where a tapped link goes.
 *
 * **Route.** Whatever survives goes to the real classifier, which holds the reserved-path list
 * that keeps `flipcash.com/download` a plain link. No second path parser is written. Five routes
 * become cards: a cash link, a token, a group invite, and a person's link by id or by handle.
 *
 * `/login` and `/verify` are excluded by omission — they carry the account seed and a
 * verification secret, and a card with a tap target in front of either is a phishing aid.
 */
internal class LinkCardClassifier @Inject constructor(
    private val router: Router,
) {

    /**
     * The first card-eligible link wins; at most one card per message.
     *
     * The card comes out loading, never resolved: classifying is all that can be done from the
     * message text, and the lookup that fills the rest in belongs to the card that draws it.
     *
     * Takes the detected links rather than their URLs because the card carries the span it came
     * from: the bubble draws the card in place of that text, and only the detection pass knows
     * where it sat.
     */
    fun firstCard(links: List<DetectedUrl>): LinkCard? =
        links.firstNotNullOfOrNull { classify(it) } ?: links.firstNotNullOfOrNull { web(it) }

    /**
     * An outside https link, or a page of the website (parity decision P25). Every other card host
     * never falls through to here, whatever its path, and that includes a jump wrapper around an
     * outside target.
     */
    private fun web(link: DetectedUrl): LinkCard.Web? {
        if (WebLinks.hasEscapedHost(link.url)) return null
        val url = link.url.toHttpUrlOrNull() ?: return null
        // An explicit port other than 443 gets no card (parity decision D12).
        if (url.scheme != "https" || url.port != 443) return null
        if (url.host in CARD_HOSTS && !url.isWebsitePage()) return null
        if (!WebLinks.isEligibleHost(url.host)) return null
        return LinkCard.Web(url = link.url, start = link.start, end = link.end)
    }

    /**
     * A link on the website's hosts that is not a Flipcash card (P25). The router matches
     * `/login`, `/c`, `/cash` and `/verify` on any host, so `flipcash.com/login/e=<seed>` would
     * otherwise be fetched with the seed in its path; those segments never fall through, and
     * neither does a link with a fragment, where entropy travels.
     */
    private fun HttpUrl.isWebsitePage(): Boolean =
        host in WEBSITE_HOSTS &&
            fragment == null &&
            pathSegments.first().lowercase() !in SECRET_SEGMENTS &&
            !isInvitePath()

    /** `/chat/invite` in any case: an invite URL is never unfurled, with its fragment or without. */
    private fun HttpUrl.isInvitePath(): Boolean =
        pathSegments.size >= 2 &&
            pathSegments[0].equals("chat", ignoreCase = true) &&
            pathSegments[1].equals("invite", ignoreCase = true)

    /**
     * The message a tapped link points at, when it is a message link on our hosts (wrapped in a
     * jump link or not). The transcript follows these itself rather than through the system, so the
     * hop keeps the chat it was tapped in to come back to.
     */
    fun messageLink(url: String): DeeplinkType.ChatMessage? {
        val target = unwrapJumpTarget(url) ?: url
        val host = runCatching { target.toUri().host }.getOrNull() ?: return null
        if (host.lowercase() !in CARD_HOSTS) return null
        return router.classify(DeepLink(target)) as? DeeplinkType.ChatMessage
    }

    /**
     * The invite landing a tapped `/chat/invite` link on our hosts opens, or null for any other link.
     * The transcript opens it in the app rather than handing the URL to the system, so the secret in
     * the fragment never reaches a browser. A link with no valid secret opens the broken-link state.
     */
    fun inviteRoute(url: String): AppRoute? {
        val target = unwrapJumpTarget(url) ?: url
        val host = runCatching { target.toUri().host }.getOrNull() ?: return null
        if (host.lowercase() !in CARD_HOSTS) return null
        return when (val type = router.classify(DeepLink(target))) {
            is DeeplinkType.GroupInvite -> AppRoute.Messaging.GroupInvite(type.secret, GroupInviteSource.ChatCard)
            is DeeplinkType.InvalidGroupInvite -> AppRoute.Messaging.GroupInvite(null, GroupInviteSource.ChatCard)
            else -> null
        }
    }

    /**
     * The secret of a `/chat/invite` link on our hosts, for its card's lookup, or null when the
     * link is not one or its fragment carries no valid secret.
     */
    fun inviteSecret(url: String): ByteArray? {
        val target = unwrapJumpTarget(url) ?: url
        val host = runCatching { target.toUri().host }.getOrNull() ?: return null
        if (host.lowercase() !in CARD_HOSTS) return null
        return (router.classify(DeepLink(target)) as? DeeplinkType.GroupInvite)?.secret
    }

    /**
     * The entropy of [text] when the whole message is one cash link, or null. A message link's card
     * draws such a message as the payment it carries rather than as a raw URL; a link with any
     * other text around it is not one.
     */
    fun wholeCashLink(text: String): String? {
        val url = text.trim().takeIf { it.isNotEmpty() && it.none(Char::isWhitespace) } ?: return null
        val target = unwrapJumpTarget(url) ?: url
        val host = runCatching { target.toUri().host }.getOrNull() ?: return null
        if (host.lowercase() !in CARD_HOSTS) return null
        return (router.classify(DeepLink(target)) as? DeeplinkType.CashLink)?.entropy?.takeIf { it.isNotBlank() }
    }

    private fun classify(link: DetectedUrl): LinkCard? {
        val target = unwrapJumpTarget(link.url) ?: link.url
        val host = runCatching { target.toUri().host }.getOrNull() ?: return null
        if (host.lowercase() !in CARD_HOSTS) return null

        return when (val type = router.classify(DeepLink(target))) {
            is DeeplinkType.CashLink -> type.entropy
                .takeIf { it.isNotBlank() }
                ?.let {
                    LinkCard.Cash(
                        url = target,
                        start = link.start,
                        end = link.end,
                        entropy = it,
                        state = LinkCard.Cash.State.Loading,
                    )
                }
            is DeeplinkType.TokenInfo -> LinkCard.TokenInfo(
                url = target,
                start = link.start,
                end = link.end,
                mint = type.mint,
                state = LinkCard.TokenInfo.State.Loading,
            )
            // A group's invite, and only the bare `/chat/{uuid}`. The router claims anything under
            // it, so the send-cash path beneath (`/chat/{uuid}/send`, iOS's `chatSendCash`) is
            // refused here by shape: it opens a payment, not the group. `TipChat` falls to `else`.
            is DeeplinkType.GroupChatInvite -> LinkCard.GroupInvite(
                url = target,
                start = link.start,
                end = link.end,
                chatId = type.chatId,
                state = LinkCard.GroupInvite.State.Loading,
            ).takeIf { target.toUri().pathSegments.size == GROUP_INVITE_SEGMENTS }
            // A private group's invite link. Its card is drawn from GetInvite, never from the web
            // page (Decision 6). A link with no valid secret gets no card; a tap still opens the
            // broken-link state.
            is DeeplinkType.GroupInvite -> LinkCard.InviteLink(
                url = target,
                start = link.start,
                end = link.end,
                state = LinkCard.InviteLink.State.Loading,
            )
            // A person's link by id, the legacy `/tip/<uuid>`. Whether anyone owns the id is the
            // lookup's question.
            is DeeplinkType.Tipcard -> LinkCard.User(
                url = target,
                start = link.start,
                end = link.end,
                identity = LinkCard.User.Identity.ById(type.userId),
                state = LinkCard.User.State.Loading,
            )
            // A person's link on the bare host: by handle, or by id for the no-handle
            // `flipcash.com/<uuid>`. The router has already refused the website's own pages
            // (`AppRouter.reservedProfilePaths`), which is what keeps `/download` a plain link.
            is DeeplinkType.Profile -> LinkCard.User(
                url = target,
                start = link.start,
                end = link.end,
                identity = when (val address = type.address) {
                    is ProfileAddress.ById -> LinkCard.User.Identity.ById(address.userId)
                    is ProfileAddress.ByUsername -> LinkCard.User.Identity.ByUsername(address.username)
                },
                state = LinkCard.User.State.Loading,
            )
            // `/chat/{id}/m/{seq}`: the router has already matched the shape and told a group's
            // UUID from a DM's base64url id.
            is DeeplinkType.ChatMessage -> LinkCard.Message(
                url = target,
                start = link.start,
                end = link.end,
                chatId = type.chatId,
                messageId = type.messageId,
                isGroup = type.isGroup,
            )
            else -> null
        }
    }

    /**
     * Mirrors `AppRouter`'s own unwrap, which is private to that module. Duplicated rather than
     * exported because the card needs the unwrapped URL as a *value* — it is what the card stands
     * for and what resolution is given — not just as an input to classification.
     *
     * Returns null when this is not a jump link, when the fragment is absent or empty, or when the
     * target is itself a jump link. Unwrapping once and refusing to recurse matches the router and
     * iOS `DeepLinkController`; a jump pointing at a jump is malformed.
     */
    private fun unwrapJumpTarget(url: String): String? {
        val uri = runCatching { url.toUri() }.getOrNull() ?: return null
        if (!uri.host.equals(JUMP_HOST, ignoreCase = true)) return null

        val fragment = url.substringAfter('#', missingDelimiterValue = "")
        if (!fragment.startsWith(JUMP_SOURCE_PARAM)) return null

        // Everything after `source=`, not up to the next `&` — the wrapped URL may carry its own
        // query string with `&` separators that the producer left unencoded. iOS does the same.
        val encoded = fragment.removePrefix(JUMP_SOURCE_PARAM).takeIf { it.isNotBlank() } ?: return null

        // Uri.decode, not URLDecoder: the payload is a URL, and `+` in it is a literal plus.
        val target = Uri.decode(encoded)?.takeIf { it.isNotBlank() } ?: return null

        val targetHost = runCatching { target.toUri().host }.getOrNull()
        if (targetHost.equals(JUMP_HOST, ignoreCase = true)) return null

        return target
    }

    companion object {
        /** `chat`, then the id. */
        private const val GROUP_INVITE_SEGMENTS = 2

        private const val JUMP_HOST = "jump.flipcash.com"

        /** Hosts whose non-card links are website pages (P25). */
        private val WEBSITE_HOSTS = setOf("flipcash.com", "www.flipcash.com")

        /** First path segments that carry a seed, entropy or a verification code (P25). */
        private val SECRET_SEGMENTS = setOf("login", "verify", "c", "cash")
        private const val JUMP_SOURCE_PARAM = "source="

        /**
         * Flipcash's own hosts, shared with the external-link warning. `www.flipcash.com` is
         * Android-only for routing and is here anyway: whether a link *is* a Flipcash link is not a
         * question about which app opens it, and the cross-platform fixture has to agree on one
         * answer.
         */
        val CARD_HOSTS = FIRST_PARTY_HOSTS
    }
}
