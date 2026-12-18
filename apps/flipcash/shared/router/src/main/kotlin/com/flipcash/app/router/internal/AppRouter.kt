package com.flipcash.app.router.internal

import android.net.Uri
import androidx.core.net.toUri
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.GroupInviteSource
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.core.navigation.DeeplinkType
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.isUsernameShaped
import com.flipcash.app.core.navigation.Key
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.destinationRoute
import com.flipcash.app.core.navigation.homeRoute
import com.flipcash.app.core.navigation.fragments
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.verification.email.EmailDeeplinkOrigin
import com.flipcash.app.core.tipping.TipCardOwner
import com.flipcash.app.core.tokens.TokenInfoEntry
import com.flipcash.app.router.Router
import com.flipcash.app.router.internal.AppRouter.Companion.cashLink
import com.flipcash.app.router.internal.AppRouter.Companion.chat
import com.flipcash.app.router.internal.AppRouter.Companion.login
import com.flipcash.app.router.internal.AppRouter.Companion.tab
import com.flipcash.app.router.internal.AppRouter.Companion.tip
import com.flipcash.app.router.internal.AppRouter.Companion.token
import com.flipcash.app.router.internal.AppRouter.Companion.verification
import com.flipcash.services.user.AuthState
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.bytes
import com.getcode.solana.keys.Mint
import com.getcode.utils.TraceType
import com.getcode.utils.decodeBase64
import com.getcode.utils.decodeBase64UrlSafe
import com.getcode.chatcipher.InviteLink
import com.getcode.chatcipher.InviteLinkRoute
import com.getcode.utils.trace
import dev.theolm.rinku.DeepLink
import org.json.JSONObject
import java.util.UUID

internal class AppRouter(
    private val authStateProvider: () -> AuthState,
    private val currentUserProvider: () -> CurrentUser,
) : Router {

    /**
     * How the signed-in account can be addressed, for matching a tip card or profile link against itself.
     * Both nullable and read together: see [TipCardOwner.isSelf] for why the id and the handle
     * cannot be sourced from one profile.
     */
    internal data class CurrentUser(val id: ID?, val username: String?)

    companion object {
        val login = listOf("login")
        val cashLink = listOf("c", "cash")
        val verification = listOf("verify")
        val token = listOf("token")
        val chat = listOf("chat")
        val tip = listOf("tip")
        val tab = listOf("tab")

        /**
         * The `{name}` in `/tab/{name}`, matched case-insensitively. "you" maps to the TipCard
         * button, but the link lands on [ownProfile], not on that button's Menu tab.
         */
        internal val tabNames: Map<String, NavBarButton> = mapOf(
            "scan" to NavBarButton.Scanner,
            "chats" to NavBarButton.Chats,
            "wallet" to NavBarButton.Wallet,
            "you" to NavBarButton.TipCard,
        )

        /** The custom scheme. The route sits in the host slot: `flipcash://tab/scan`. */
        const val CUSTOM_SCHEME = "flipcash"

        /**
         * Redirector host. It carries no route of its own — the real link is percent-encoded in
         * the fragment as `#source=<url>`. See [DeepLink.unwrapJumpTarget].
         */
        const val JUMP_HOST = "jump.flipcash.com"

        /**
         * The bare host, which serves the website *and* every user's profile link — by handle
         * (`flipcash.com/sally_streamer`) or by account id (`flipcash.com/{uuid}`). Distinct from
         * the `app.` / `send.` hosts, whose whole path space belongs to the app.
         */
        const val PROFILE_HOST = "flipcash.com"

        /**
         * Paths on [PROFILE_HOST] that belong to the website rather than to a person. Every one of
         * them is charset-valid as a username, and the server reserves them — so a link to one
         * could only ever fail to resolve, but it would fail *inside* the app, having taken the tap
         * away from the browser. Ruling them out here keeps `flipcash.com/download` a web link.
         *
         * This is the whole of the narrowing. An intent filter can only widen — its `data` elements
         * OR together and there is no exclude form — so the manifest's `pathAdvancedPattern` can
         * hold the claim to the handle *shape* but not subtract these particular words from it.
         * The AASA's `exclude` entries are how iOS says the same thing, which is why this list is
         * kept in step with them: that file is the website's own statement of what it serves.
         * Only its handle-shaped entries appear here — it also excludes paths the filter could
         * never match (`/favicon.ico`, `/robots.txt`, anything multi-segment).
         */
        val reservedProfilePaths: Set<String> =
            // The website's own pages.
            setOf(
                "download", "privacy", "terms", "support", "help", "about", "blog", "legal",
                "currencycreator",
            ) +
                // Static roots and the web API, served off the apex alongside the pages.
                setOf("app", "api", "assets", "fonts", "icons", "js", "v1") +
                // Routes belonging to the app hosts. The apex answers for them too, so a link
                // naming one is a mis-hosted route, not somebody's handle.
                setOf("pool", "wallet") +
                login + cashLink + verification + token + chat + tip + tab
    }

    override fun dispatch(deepLink: DeepLink): DeeplinkAction {
        // An invite-shaped link that no route claimed (`/chat/invite/extra#s=…`) is a broken
        // invite, not a page for the browser: handing it on would send its fragment, the key,
        // to whatever opens it.
        val type = classify(deepLink)
            ?: if (deepLink.mayCarryInviteSecret()) DeeplinkType.InvalidGroupInvite else return deepLink.withAppOrigin().unrouted()

        // Not logged in — redirect to login (or login deeplink itself)
        if (authStateProvider() !is AuthState.Ready) {
            return when (type) {
                is DeeplinkType.Login -> DeeplinkAction.Navigate(
                    listOf(AppRoute.OnboardingFlow(seed = type.entropy, fromDeeplink = true))
                )
                else -> DeeplinkAction.Navigate(listOf(AppRoute.OnboardingFlow()))
            }
        }

        // Logged in — resolve action
        return when (type) {
            is DeeplinkType.Login -> DeeplinkAction.Login(type.entropy)

            is DeeplinkType.CashLink -> DeeplinkAction.OpenCashLink(type.entropy)

            // Not a plain Navigate: under v2 a token link lands as the wallet's expanded card, not
            // as a pushed screen. The route form is carried along for v1, which has no expansion.
            // See DeeplinkAction.OpenToken.
            is DeeplinkType.TokenInfo -> DeeplinkAction.OpenToken(
                mint = type.mint,
                routes = listOf(
                    AppRoute.Tabs.Wallet,
                    AppRoute.Token.Info(type.mint, TokenInfoEntry.Deeplink),
                ),
            )

            is DeeplinkType.EmailVerification -> resolveEmailVerification(type)

            is DeeplinkType.TipChat -> DeeplinkAction.Navigate(
                listOf(AppRoute.Tabs.Chats, AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(type.chatId)))
            )

            // The same destination a group push tap resolves to (see ChatTapTargetPlanner): the
            // chat screen is the gated preview when the viewer is not a member, so an invite and
            // a push land on one screen rather than on two that would have to agree.
            is DeeplinkType.GroupInvite -> DeeplinkAction.Navigate(
                listOf(AppRoute.Tabs.Chats, AppRoute.Messaging.GroupInvite(type.secret, GroupInviteSource.Link))
            )

            is DeeplinkType.InvalidGroupInvite -> DeeplinkAction.Navigate(
                listOf(AppRoute.Tabs.Chats, AppRoute.Messaging.GroupInvite(null, GroupInviteSource.Link))
            )

            is DeeplinkType.GroupChatInvite -> DeeplinkAction.Navigate(
                listOf(
                    AppRoute.Tabs.Chats,
                    AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(type.chatId), isGroupLink = true),
                )
            )

            // The chat, opened scrolled to the message. A group link keeps the invite's handling
            // (gated preview, dead link closes); a DM link opens the way a DM does.
            is DeeplinkType.ChatMessage -> DeeplinkAction.Navigate(
                listOf(
                    AppRoute.Tabs.Chats,
                    AppRoute.Messaging.Chat(
                        ChatIdentifier.ByChatId(type.chatId),
                        isGroupLink = type.isGroup,
                        jumpToMessageId = type.messageId,
                    ),
                )
            )

            is DeeplinkType.Tipcard -> tipCard(TipCardOwner.ById(type.userId))

            is DeeplinkType.Profile -> profile(type.address)

            is DeeplinkType.Tab -> when (type.button) {
                NavBarButton.TipCard -> ownProfile()
                else -> DeeplinkAction.Navigate(listOf(type.button.destinationRoute()))
            }
        }
    }

    /**
     * You, pushed over Money's root, for every link that shows the signed-in account: `/tab/you`,
     * your own profile link and your own tip card. As on iOS (`AppRouter.showOwnProfileOverMoney`).
     *
     * Leading with the home tab makes the list a tab switch, so an open sheet animates out first
     * and Back from You lands on Money. On a cold launch the stack is the same, since a list that
     * leads with a tab replaces the launch base. Without it, a cold-started You would be the whole
     * stack and its Back would depend on OffBarTabs swapping in a tab.
     */
    private fun ownProfile(): DeeplinkAction =
        DeeplinkAction.Navigate(listOf(homeRoute, AppRoute.Menu.OwnProfile))

    /**
     * Where a person's `flipcash.com` link goes: their profile, over the Chats tab, so its
     * Message shortcut opens the DM from the tab that holds it — the same stack a tip chat link
     * lands on.
     *
     * Your own goes where your own tip card link does, and for the same reason: there's no DM
     * with yourself, and You ([ownProfile]) is the page that shows you. A handle can only be matched
     * once this account's profile has arrived, so a cold-started self-link by handle gets past
     * this check and is caught by the screen instead, against the id the lookup returns.
     */
    private fun profile(address: ProfileAddress): DeeplinkAction {
        val self = currentUserProvider()
        return if (address.isSelf(self.id, self.username)) {
            ownProfile()
        } else {
            DeeplinkAction.Navigate(
                listOf(AppRoute.Tabs.Chats, AppRoute.Messaging.Profile(address))
            )
        }
    }

    /**
     * Where a tip card link goes. Your own leads nowhere payable, so instead of presenting a card
     * that can't be acted on it lands on You ([ownProfile]), the page that owns your tip card.
     *
     * The self-check belongs here and not after resolution: the session announces a self-tip
     * through a replay-less event that only the scanner collects, so a link opened onto any other
     * tab — a cold start lands on the wallet — would drop it and do nothing at all.
     */
    private fun tipCard(owner: TipCardOwner): DeeplinkAction {
        val self = currentUserProvider()
        return if (owner.isSelf(self.id, self.username)) {
            ownProfile()
        } else {
            DeeplinkAction.PresentTipCard(owner)
        }
    }

    override fun classify(deepLink: DeepLink): DeeplinkType? {
        // Deeplink payloads are attacker-controllable (every handled host is `autoVerify`) and both
        // callers of dispatch/classify run where a throw is fatal — inside composition (MainRoot)
        // and inside a LaunchedEffect (App). A parse failure must degrade to "no deeplink", loudly
        // in logs, never to a crash.
        return runCatching { classifyOrThrow(deepLink) }
            .onFailure { traceClassifyFailure(deepLink, it) }
            .getOrNull()
    }

    private fun classifyOrThrow(deepLink: DeepLink): DeeplinkType? {
        // A jump link may carry the real URL percent-encoded in `#source=`. Unwrap once and
        // classify that; a jump pointing at another jump is malformed and falls through rather
        // than recursing. Mirrors iOS DeepLinkController.
        val link = deepLink.withAppOrigin()
        if (link.isJump()) {
            link.unwrapJumpTarget()
                ?.takeUnless { it.isJump() }
                ?.let { return classifyOrThrow(it) }
        }
        return link.classifyByPath()
    }

    /**
     * Classify a link by its path. Every route below is matched on path alone except
     * [DeepLink.isProfileLink], which is host-gated to [PROFILE_HOST] because only the bare host
     * gives a person's handle a whole path segment.
     *
     * That is why an unwrappable jump link lands here too: [JUMP_HOST] is a redirector the app
     * claims whole, and it mirrors the app's path space rather than owning one of its own. The
     * website's tip interstitial sends `jump.flipcash.com/tip/{id}` with no fragment at all, and
     * a fragment-only reading would drop it — the link opens the app and nothing happens, since
     * [unrouted] hands only [PROFILE_HOST] back to the browser.
     */
    private fun DeepLink.classifyByPath(): DeeplinkType? {
        val deepLink = this
        return when {
            deepLink.isLogin() -> deepLink.handleLoginLink()
            deepLink.isCashLink() -> deepLink.handleCashLink()
            deepLink.isToken() -> deepLink.handleTokenLink()
            deepLink.isEmailVerification() -> deepLink.handleEmailVerification()
            deepLink.isTab() -> deepLink.handleTab()
            deepLink.isTipChat() -> deepLink.handleTipChat()
            deepLink.isTipCard() -> deepLink.handleTipCard()
            // Ahead of every other `/chat/` route: `/chat/invite` has a secret in its fragment and
            // must never fall through to a chat, whether or not the secret parses.
            deepLink.isGroupInvite() -> deepLink.handleGroupInvite()
            // Before the invite, which matches any path under a group's `/chat/{uuid}` and would
            // otherwise open a group's message link as the bare group.
            deepLink.isChatMessage() -> deepLink.handleChatMessage()
            // Checked before the profile link, which is host-gated to the apex and so cannot
            // match this one, but the ordering is what keeps that true if either widens.
            deepLink.isGroupChatInvite() -> deepLink.handleGroupChatInvite()
            deepLink.isProfileLink() -> deepLink.handleProfileLink()
            else -> null
        }
    }

    /**
     * What to do with a link the app was handed but has no route for.
     *
     * For every host but the bare one that is "nothing": those hosts belong to the app, and a path
     * it doesn't know is a link it was never meant to receive. `flipcash.com` is different — its
     * path space is shared with the website, and the App Link filter can only narrow it to the
     * handle charset, which `/download` and `/privacy` also satisfy (and which the platform ignores
     * below API 31). Send those back to a browser instead of dead-ending on the home screen.
     */
    private fun DeepLink.unrouted(): DeeplinkAction =
        if (host.removePrefix("www.").equals(PROFILE_HOST, ignoreCase = true)) {
            DeeplinkAction.OpenExternally(data)
        } else {
            DeeplinkAction.None
        }

    private fun resolveEmailVerification(type: DeeplinkType.EmailVerification): DeeplinkAction {
        val origin = EmailDeeplinkOrigin.deserialize(type.origin.orEmpty())
        val routes: List<AppRoute> = when (origin) {
            is EmailDeeplinkOrigin.OnRamp -> when (val source = origin.source) {
                is AppRoute.Token.Swap -> {
                    val mint = (source.purpose as? SwapPurpose.Buy)?.mint
                        ?: return DeeplinkAction.None
                    listOf(
                        AppRoute.Token.Info(mint),
                        AppRoute.Token.Swap(SwapPurpose.Buy(mint)),
                    ) + AppRoute.Verification(
                        origin = AppRoute.Token.Swap(SwapPurpose.Buy(mint)),
                        includePhone = false,
                        email = type.email,
                        emailVerificationCode = type.code
                    )
                }
                else -> emptyList()
            }

            // Back through the page the email row lives on: the Account category under You, over
            // Money. The origin must stay one that EmailDeeplinkOrigin.fromRoute maps back to
            // MyAccount, so a code resent from this screen sends the same client_data.
            // "myaccount" doesn't say which category the send started from; Account is where
            // Account Info is.
            EmailDeeplinkOrigin.MyAccount ->
                listOf(
                    homeRoute,
                    AppRoute.Menu.OwnProfile,
                    AppRoute.Menu.SettingsAccount,
                ) + AppRoute.Verification(
                    origin = AppRoute.Menu.SettingsAccount,
                    includePhone = false,
                    email = type.email,
                    emailVerificationCode = type.code
                )

            null -> emptyList()
        }

        return if (routes.isNotEmpty()) {
            DeeplinkAction.Navigate(routes)
        } else {
            DeeplinkAction.None
        }
    }
}

/**
 * `flipcash://{route}/…` carries the route in the host slot. Rewrite it onto the app origin so
 * every route below classifies it exactly as the https link it mirrors. Anything else is returned
 * as is.
 */
private fun DeepLink.withAppOrigin(): DeepLink {
    val scheme = data.substringBefore("://", missingDelimiterValue = "")
    if (!scheme.equals(AppRouter.CUSTOM_SCHEME, ignoreCase = true)) return this
    val rest = data.substringAfter("://")
    return DeepLink("https://app.flipcash.com/$rest")
}

private fun DeepLink.isJump(): Boolean = host.equals(AppRouter.JUMP_HOST, ignoreCase = true)

/**
 * `jump.flipcash.com/#source=<percent-encoded url>` is a redirector used by the web app to hand a
 * link off to the native app. Pull the wrapped URL back out so it can be classified as if it had
 * arrived directly. Returns null when the fragment is absent, empty, or not a parseable URL.
 */
private fun DeepLink.unwrapJumpTarget(): DeepLink? {
    val fragment = data.substringAfter('#', missingDelimiterValue = "")
    if (!fragment.startsWith(JUMP_SOURCE_PARAM)) return null

    // Everything after `source=`, not up to the next `&` — the wrapped URL may carry its own
    // query string with `&` separators that the producer left unencoded. iOS does the same.
    val encoded = fragment.removePrefix(JUMP_SOURCE_PARAM).takeIf { it.isNotBlank() } ?: return null

    // Uri.decode, not URLDecoder: the payload is a URL, and `+` in it (a `user+tag@` email in a
    // /verify query, say) is a literal plus, not a space.
    val target = Uri.decode(encoded)?.takeIf { it.isNotBlank() } ?: return null

    return runCatching { DeepLink(target) }.getOrNull()
}

private const val JUMP_SOURCE_PARAM = "source="

private fun DeepLink.isLogin(): Boolean = login.contains(pathSegments.getOrNull(0))
private fun DeepLink.isCashLink(): Boolean = cashLink.contains(pathSegments.getOrNull(0))
private fun DeepLink.isToken(): Boolean = token.contains(pathSegments.getOrNull(0))

private fun DeepLink.isEmailVerification(): Boolean = verification.contains(pathSegments.getOrNull(0))
        && data.toUri().getQueryParameter("email") != null

// https://app.flipcash.com/tip/chat/{url encoded chatId}
private fun DeepLink.isTipChat(): Boolean =
    tip.contains(pathSegments.getOrNull(0)) && chat.contains(pathSegments.getOrNull(1))

// https://app.flipcash.com/tab/{scan|chats|wallet|you}: exactly two segments and a known name.
// Anything else is no link at all, not a profile — `tab` is in reservedProfilePaths.
private fun DeepLink.isTab(): Boolean =
    tab.contains(pathSegments.getOrNull(0)?.lowercase()) &&
        pathSegments.size == 2 &&
        AppRouter.tabNames.containsKey(pathSegments[1].lowercase())

private fun DeepLink.handleTab(): DeeplinkType.Tab? =
    AppRouter.tabNames[pathSegments.getOrNull(1)?.lowercase()]?.let { DeeplinkType.Tab(it) }

private fun DeepLink.isTipCard(): Boolean =  tip.contains(pathSegments.getOrNull(0))

/**
 * A person's link on the bare host: one path segment naming them, either as a handle
 * (`flipcash.com/sally_streamer`) or as an account id (`flipcash.com/{uuid}`).
 *
 * A handle has to clear two more conditions than the id does — the server's charset, and not being
 * one of the website's own pages — because it shares a shape with `/download` and `/privacy`. A
 * UUID can't collide with either, so its shape is the whole test.
 *
 * The manifest claims this host for those two path shapes only, but a `pathAdvancedPattern` is
 * ignored below API 31, so on those versions the whole host arrives here and this is the only
 * place the distinction is made.
 */
private fun DeepLink.isProfileLink(): Boolean {
    if (!host.removePrefix("www.").equals(AppRouter.PROFILE_HOST, ignoreCase = true)) return false
    val segment = pathSegments.singleOrNull()?.lowercase() ?: return false
    return segment.isUuidShaped() ||
            (segment.isUsernameShaped() && segment !in AppRouter.reservedProfilePaths)
}

private fun DeepLink.handleProfileLink(): DeeplinkType? {
    // Lowercased, not just matched case-insensitively: handles are lowercase on the wire and a
    // UUID is written lowercase, and this string is what the lookup is keyed by.
    val segment = pathSegments.singleOrNull()?.lowercase() ?: return null
    val address = if (segment.isUuidShaped()) {
        ProfileAddress.ById(UUID.fromString(segment).bytes)
    } else {
        ProfileAddress.ByUsername(segment)
    }
    return DeeplinkType.Profile(address)
}

/**
 * Canonical 8-4-4-4-12 lowercase hex — the exact shape `Linkify.tipcard` writes and the manifest's
 * `pathAdvancedPattern` claims.
 *
 * Not `UUID.fromString`, which also accepts short groups (`1-1-1-1-1`): a link the app doesn't
 * recognise on this host goes back to the browser, and claiming a shape the website might serve
 * would take that tap away from it.
 */
private fun String.isUuidShaped(): Boolean = UuidPattern.matches(this)

private val UuidPattern = Regex("^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")

private fun DeepLink.handleLoginLink(): DeeplinkType.Login? {
    val uri = data.toUri()
    var entropy = uri.fragments[Key.entropy]
    if (entropy == null) {
        entropy = uri.getQueryParameter("data")
    }

    entropy ?: return null

    return DeeplinkType.Login(entropy)
}

private fun DeepLink.handleCashLink(): DeeplinkType.CashLink? {
    val entropy = data.toUri().fragments[Key.entropy] ?: return null

    return DeeplinkType.CashLink(entropy)
}

private fun DeepLink.handleTokenLink(): DeeplinkType.TokenInfo? {
    val uri = data.toUri()
    val segment = uri.pathSegments.getOrNull(1) ?: return null
    // A link with a truncated or non-base58 address would otherwise reach the token fetch as a
    // short mint and fail the server's 32-byte rule.
    val mint = runCatching { Mint(segment) }.getOrNull()?.takeIf { it.isValid } ?: return null
    return DeeplinkType.TokenInfo(mint)
}

// https://app.flipcash.com/tip/chat/{url encoded chatId}
private fun DeepLink.handleTipChat(): DeeplinkType.TipChat? {
    val uri = data.toUri()
    // Tip chats are always addressed by canonical chat id (base64 url-safe bytes),
    // never by phone number, so there is no ByContact branch here.
    val chatTarget = uri.pathSegments.getOrNull(2) ?: return null
    val chatId = ChatId(chatTarget.decodeBase64UrlSafe().toList())

    return DeeplinkType.TipChat(chatId)
}

/**
 * A group chat invite: `app.flipcash.com/chat/{uuid}`.
 *
 * Shape-checked here rather than only in [handleGroupChatInvite] so that a `/chat/` path which is
 * not an invite falls through to [DeepLink.unrouted] instead of being claimed and dropped.
 *
 * `/tip/chat/{id}` cannot reach this: [DeepLink.isTipChat] matches `tip` at segment 0 and is tested
 * first, and this requires `chat` at segment 0.
 */
private fun DeepLink.isGroupChatInvite(): Boolean =
    chat.contains(pathSegments.getOrNull(0)) &&
            pathSegments.getOrNull(1)?.lowercase()?.isUuidShaped() == true

private fun DeepLink.handleGroupChatInvite(): DeeplinkType.GroupChatInvite? {
    val segment = pathSegments.getOrNull(1)?.lowercase() ?: return null
    val chatId = runCatching { ChatId(UUID.fromString(segment).bytes) }.getOrNull() ?: return null
    return DeeplinkType.GroupChatInvite(chatId)
}

/**
 * One message in a chat: `app.flipcash.com/chat/{chatId}/m/{seq}`, exactly four segments.
 *
 * The chat id is a dashed UUID for a group or base64url for a DM, the forms `/chat/{id}` and
 * `/tip/chat/{id}` already take. A tail that doesn't fit (`/chat/{uuid}/m`, a non-numeric seq) is
 * not claimed here, so a group's falls through to the invite as it did before this route existed.
 */
private fun DeepLink.isChatMessage(): Boolean =
    chat.contains(pathSegments.getOrNull(0)) &&
            pathSegments.size == CHAT_MESSAGE_SEGMENTS &&
            pathSegments[2] == MESSAGE_SEGMENT &&
            pathSegments[3].toLongOrNull()?.let { it >= 0 } == true

private fun DeepLink.handleChatMessage(): DeeplinkType.ChatMessage? {
    val segment = pathSegments.getOrNull(1) ?: return null
    val messageId = pathSegments.getOrNull(3)?.toLongOrNull() ?: return null
    val isGroup = segment.lowercase().isUuidShaped()
    val chatId = runCatching {
        if (isGroup) {
            ChatId(UUID.fromString(segment).bytes)
        } else {
            ChatId(segment.decodeBase64UrlSafe().toList())
        }
    }.getOrNull()?.takeIf { it.bytes.isNotEmpty() } ?: return null
    return DeeplinkType.ChatMessage(chatId = chatId, messageId = messageId, isGroup = isGroup)
}

private const val CHAT_MESSAGE_SEGMENTS = 4
private const val MESSAGE_SEGMENT = "m"

private fun DeepLink.handleTipCard(): DeeplinkType.Tipcard? {
    val uri = data.toUri()
    val userId = uri.pathSegments.getOrNull(1)
        ?.let { runCatching { UUID.fromString(it).bytes }.getOrNull() }
        ?: return null

    return DeeplinkType.Tipcard(userId)
}

//  https://app.flipcash.com/verify?email={email}&code={code}&client_data={data}
private fun DeepLink.handleEmailVerification(): DeeplinkType.EmailVerification? {
    val uri = data.toUri()
    // No urlDecode here: getQueryParameter already percent-decodes. Decoding twice mangles a
    // plus-tagged address (`user%2Btag@` -> `user tag@`) and a base64 client_data payload (`+`
    // is in the standard alphabet), and URLDecoder throws outright once a `%25` has become a
    // bare `%` -- which would drop the whole link.
    val email = uri.getQueryParameter("email")
    val code = uri.getQueryParameter("code")
    // client_data is optional and untrusted: a malformed or absent payload just means "no origin",
    // which resolveEmailVerification already handles. Never let it fail the whole link.
    val clientData = uri.getQueryParameter("client_data")
        ?.let { runCatching { JSONObject(it) }.getOrNull() }

    val origin = clientData?.optString("origin")
        ?.takeIf { it.isNotEmpty() }
        ?.let { encoded ->
            runCatching { String(encoded.decodeBase64(), Charsets.UTF_8) }.getOrNull()
        }
    if (code != null && email != null) {
        return DeeplinkType.EmailVerification(
            email = email,
            code = code,
            origin = origin,
        )
    }

    return null
}

/** `app.flipcash.com/chat/invite`, with or without a usable fragment. */
private fun DeepLink.isGroupInvite(): Boolean =
    chat.contains(pathSegments.getOrNull(0)) &&
        pathSegments.getOrNull(1).equals("invite", ignoreCase = true) &&
        pathSegments.size == 2

private fun DeepLink.handleGroupInvite(): DeeplinkType =
    // InviteLink owns the fragment grammar; it only reads links on the app origin, so the host is
    // pinned to it here the same way the other routes are matched on path alone.
    when (val route = InviteLink.route(asAppOrigin())) {
        is InviteLinkRoute.Invite -> DeeplinkType.GroupInvite(route.secret)
        else -> DeeplinkType.InvalidGroupInvite
    }

private fun DeepLink.asAppOrigin(): String {
    val tail = data.substringAfter(host, missingDelimiterValue = "")
    return "https://app.flipcash.com$tail"
}

private fun DeepLink.mayCarryInviteSecret(): Boolean =
    data.contains("chat/invite", ignoreCase = true) || data.contains("chat%2Finvite", ignoreCase = true)

/**
 * An invite link's fragment is its key, and an exception raised while parsing it may quote the URL.
 * So for anything shaped like one the trace carries the exception type and nothing else: no
 * message, no stack, and no hand-off to the error reporters.
 */
internal fun traceClassifyFailure(deepLink: DeepLink, error: Throwable) {
    if (deepLink.mayCarryInviteSecret()) {
        trace(
            tag = "AppRouter",
            message = "Failed to classify an invite-shaped deeplink; ignoring it (${error::class.simpleName})",
            type = TraceType.Error,
        )
    } else {
        trace(
            tag = "AppRouter",
            message = "Failed to classify deeplink; ignoring it",
            error = error,
            type = TraceType.Error,
        )
    }
}
